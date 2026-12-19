package com.r57zone.sharefiles

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Prozessweiter, tatsächlicher Zustand des FTP-Servers. Wird ausschließlich vom [FtpService]
 * gesetzt, nachdem der Server wirklich gestartet bzw. gestoppt wurde. Startet der Prozess neu,
 * ist der Zustand automatisch "aus" – genau wie der Server selbst.
 */
object FtpState {
    @Volatile
    var running: Boolean = false
        private set

    @Volatile
    var port: Int = 0
        private set

    /** Letzte Fehlermeldung eines fehlgeschlagenen Starts (null = kein Fehler). */
    @Volatile
    var lastError: String? = null
        private set

    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    fun set(running: Boolean, port: Int, error: String?) {
        this.running = running
        this.port = if (running) port else 0
        this.lastError = error
        main.post { listeners.forEach { it() } }
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }
}
