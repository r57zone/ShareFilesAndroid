package com.r57zone.sharefiles

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.r57zone.sharefiles.ftp.FtpServer
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Vordergrunddienst, der den FTP-Server betreibt und (optional) den WLAN-Status überwacht.
 *
 * Alle Aktionen laufen nacheinander auf einem einzelnen Worker-Thread, damit Start, Stopp und
 * WLAN-Ereignisse sich nie überschneiden.
 */
class FtpService : Service() {

    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var lastStartId = 0

    // Zustand: wird nur auf dem Worker-Thread verändert
    @Volatile
    private var server: FtpServer? = null
    private var autoStarted = false
    private var userStopped = false
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val wifiNetworks = HashSet<Network>()

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // Muss sofort passieren, sonst beendet Android die App nach startForegroundService().
        startForeground(NOTIF_ID, buildNotification())
        val action = intent?.action
        worker.execute {
            try {
                handleAction(action)
            } catch (e: Exception) {
                Log.e(TAG, "Aktion fehlgeschlagen: $action", e)
            }
            main.post { updateLifecycle() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNetworkCallback()
        val srv = server
        server = null
        try {
            srv?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Stopp fehlgeschlagen", e)
        }
        releaseLocks()
        FtpState.set(false, 0, null)
        FtpWidgetProvider.updateAll(this)
        worker.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ Aktionen

    private fun handleAction(action: String?) {
        when (action) {
            ACTION_START -> {
                userStopped = false
                startServer(false)
            }
            ACTION_STOP -> {
                userStopped = true
                stopServer()
            }
            ACTION_TOGGLE -> {
                if (server != null) {
                    userStopped = true
                    stopServer()
                } else {
                    userStopped = false
                    startServer(false)
                }
            }
            else -> {
                // ACTION_SYNC (Einstellung geändert, Boot) oder Neustart durch das System
                userStopped = false
            }
        }
        syncMonitoring()
    }

    private fun startServer(auto: Boolean) {
        if (server != null) return
        val s = AppSettings(this)
        val error = validate(s)
        if (error != null) {
            fail(error)
            return
        }
        try {
            val config = FtpServer.Config(
                File(s.effectiveRoot()), s.port, s.anonymous, s.username, s.password, s.readOnly
            )
            val srv = FtpServer(config, FtpServer.Listener { t ->
                Log.e(TAG, "FTP-Server unerwartet beendet", t)
                worker.execute { onServerDied(t) }
            })
            // CPU nur während tatsächlicher Übertragungen wach halten (spart Akku).
            srv.setActivityListener(FtpServer.ActivityListener { active -> setTransferWakeLock(active) })
            // Neue/geänderte/gelöschte Dateien der Medienbibliothek melden (Galerie, Musik-Apps usw.).
            srv.setFileListener(FtpServer.FileListener { f ->
                MediaScannerConnection.scanFile(applicationContext, arrayOf(f.absolutePath), null, null)
            })
            srv.start()
            server = srv
            autoStarted = auto
            acquireWifiLock(auto)
            getSystemService(NotificationManager::class.java).cancel(ERROR_NOTIF_ID)
            FtpState.set(true, s.port, null)
            FtpWidgetProvider.updateAll(this)
        } catch (e: Exception) {
            Log.e(TAG, "Start fehlgeschlagen", e)
            val reason = if (e is java.net.BindException) {
                getString(R.string.err_port_in_use, s.port)
            } else {
                e.message ?: e.javaClass.simpleName
            }
            fail(reason)
        }
    }

    private fun stopServer() {
        val srv = server
        server = null
        autoStarted = false
        try {
            srv?.stop()
        } catch (e: Exception) {
            Log.e(TAG, "Stopp fehlgeschlagen", e)
        }
        releaseLocks()
        FtpState.set(false, 0, null)
        FtpWidgetProvider.updateAll(this)
    }

    private fun onServerDied(t: Throwable) {
        server = null
        autoStarted = false
        releaseLocks()
        fail(t.message ?: t.javaClass.simpleName)
        main.post { updateLifecycle() }
    }

    private fun validate(s: AppSettings): String? {
        if (!Storage.hasAccess(this)) return getString(R.string.err_no_storage)
        val root = File(s.effectiveRoot())
        if (!root.isDirectory || !root.canRead()) return getString(R.string.err_root, root.absolutePath)
        if (s.port !in 1024..65535) return getString(R.string.err_port)
        if (!s.anonymous && (s.username.isEmpty() || s.password.isEmpty())) {
            return getString(R.string.err_credentials)
        }
        return null
    }

    private fun fail(message: String) {
        FtpState.set(false, 0, message)
        FtpWidgetProvider.updateAll(this)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ERROR)
            .setSmallIcon(R.drawable.ic_stat_ftp)
            .setContentTitle(getString(R.string.notif_error_title))
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(ERROR_NOTIF_ID, n)
    }

    // --------------------------------------------------------- WLAN-Überwachung

    /** Registriert/entfernt die WLAN-Überwachung passend zur Einstellung. */
    private fun syncMonitoring() {
        val want = AppSettings(this).autoStart
        if (want && networkCallback == null) {
            registerNetworkCallback()
        } else if (!want && networkCallback != null) {
            unregisterNetworkCallback()
            autoStarted = false
        }
    }

    private fun registerNetworkCallback() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnWorker { onWifiAvailable(network) }
            }

            override fun onLost(network: Network) {
                runOnWorker { onWifiLost(network) }
            }
        }
        try {
            // Meldet bereits verbundene WLANs sofort per onAvailable -> Autostart beim Aktivieren.
            cm.registerNetworkCallback(request, cb)
            networkCallback = cb
        } catch (e: Exception) {
            Log.e(TAG, "WLAN-Überwachung nicht möglich", e)
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        wifiNetworks.clear()
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb)
        } catch (e: Exception) {
            Log.w(TAG, "unregisterNetworkCallback", e)
        }
    }

    private fun runOnWorker(block: () -> Unit) {
        try {
            worker.execute {
                try {
                    block()
                } catch (e: Exception) {
                    Log.e(TAG, "Netzwerk-Ereignis fehlgeschlagen", e)
                }
                main.post { updateLifecycle() }
            }
        } catch (e: Exception) {
            // Dienst wird gerade beendet
        }
    }

    private fun onWifiAvailable(network: Network) {
        wifiNetworks.add(network)
        if (!userStopped && server == null && AppSettings(this).autoStart) {
            startServer(true)
        }
    }

    private fun onWifiLost(network: Network) {
        wifiNetworks.remove(network)
        if (wifiNetworks.isEmpty()) {
            userStopped = false
            // Nur automatisch gestartete Server werden mit dem WLAN wieder beendet.
            if (autoStarted && server != null) {
                stopServer()
            }
        }
    }

    // ------------------------------------------------------------ Lebenszyklus

    /** Läuft auf dem Main-Thread: Benachrichtigung aktualisieren oder Dienst beenden. */
    private fun updateLifecycle() {
        val keep = FtpState.running || AppSettings(this).autoStart
        if (keep) {
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification())
        } else {
            stopForeground(true)
            stopSelf(lastStartId)
        }
    }

    private val lockMonitor = Any()

    /**
     * WLAN-Sperre, solange der Server läuft. Manuell gestartet: volle Leistung für zuverlässige
     * Erreichbarkeit. Automatisch (WLAN-Überwachung): normaler Modus, spart Akku.
     */
    private fun acquireWifiLock(auto: Boolean) {
        synchronized(lockMonitor) {
            releaseLocks()
            try {
                val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
                @Suppress("DEPRECATION")
                val mode = if (auto) WifiManager.WIFI_MODE_FULL else WifiManager.WIFI_MODE_FULL_HIGH_PERF
                wifiLock = wm.createWifiLock(mode, "ShareFiles:ftp").apply {
                    setReferenceCounted(false)
                    acquire()
                }
            } catch (e: Exception) {
                Log.w(TAG, "WLAN-Sperre nicht verfügbar", e)
            }
            Unit
        }
    }

    /** CPU-Wake-Lock nur, solange mindestens eine Datenübertragung läuft. */
    private fun setTransferWakeLock(active: Boolean) {
        synchronized(lockMonitor) {
            try {
                if (active) {
                    val wl = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ShareFiles:transfer")
                        .also {
                            it.setReferenceCounted(false)
                            wakeLock = it
                        }
                    // Sicherheits-Timeout, falls das Freigeben je ausbliebe.
                    if (!wl.isHeld) wl.acquire(6 * 60 * 60 * 1000L)
                } else {
                    wakeLock?.takeIf { it.isHeld }?.release()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Wake-Lock", e)
            }
            Unit
        }
    }

    private fun releaseLocks() {
        synchronized(lockMonitor) {
            try {
                wifiLock?.takeIf { it.isHeld }?.release()
                wakeLock?.takeIf { it.isHeld }?.release()
            } catch (e: Exception) {
                Log.w(TAG, "Sperren lösen", e)
            }
            wifiLock = null
            wakeLock = null
        }
    }

    // ----------------------------------------------------------- Benachrichtigung

    private fun createChannels() = ensureChannels(this)

    private fun buildNotification(): Notification {
        val running = FtpState.running
        val title: String
        val text: String
        if (running) {
            val ip = Storage.ipv4Addresses().firstOrNull()
            title = getString(R.string.notif_running)
            text = if (ip != null) "ftp://$ip:${FtpState.port}" else getString(R.string.no_address)
        } else {
            title = getString(R.string.app_name)
            text = if (AppSettings(this).autoStart) getString(R.string.notif_waiting) else getString(R.string.notif_busy)
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_ftp)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (running) {
            val stop = PendingIntent.getForegroundService(
                this, 2, intent(this, ACTION_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            b.addAction(0, getString(R.string.action_stop), stop)
        }
        return b.build()
    }

    companion object {
        /** Legt die Benachrichtigungskanäle an (idempotent). Löst unter Android 13 auch die System-Abfrage aus. */
        fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, context.getString(R.string.channel_service), NotificationManager.IMPORTANCE_LOW)
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ERROR, context.getString(R.string.channel_error), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        private const val TAG = "ShareFiles"
        const val ACTION_START = "com.r57zone.sharefiles.action.START"
        const val ACTION_STOP = "com.r57zone.sharefiles.action.STOP"
        const val ACTION_TOGGLE = "com.r57zone.sharefiles.action.TOGGLE"
        const val ACTION_SYNC = "com.r57zone.sharefiles.action.SYNC"

        private const val CHANNEL_SERVICE = "ftp_service"
        private const val CHANNEL_ERROR = "ftp_error"
        private const val NOTIF_ID = 1
        private const val ERROR_NOTIF_ID = 2

        private fun intent(context: Context, action: String): Intent =
            Intent(context, FtpService::class.java).setAction(action)

        /** Sendet eine Aktion an den Dienst (startet ihn als Vordergrunddienst). */
        fun send(context: Context, action: String) {
            try {
                ContextCompat.startForegroundService(context, intent(context, action))
            } catch (e: Exception) {
                Log.e(TAG, "Dienst konnte nicht gestartet werden", e)
            }
        }

        /** Für das Widget: Tippen schaltet den Server um. */
        fun togglePendingIntent(context: Context): PendingIntent =
            PendingIntent.getForegroundService(
                context, 1, intent(context, ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
    }
}
