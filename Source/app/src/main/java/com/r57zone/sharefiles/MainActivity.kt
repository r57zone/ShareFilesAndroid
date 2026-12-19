package com.r57zone.sharefiles

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.appcompat.app.ActionBar
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import java.io.FileFilter

class MainActivity : AppCompatActivity() {

    private lateinit var settings: AppSettings

    private lateinit var tvStatus: TextView
    private lateinit var statusDot: View
    private lateinit var layoutAddresses: LinearLayout
    private lateinit var tvStaticIpHint: TextView
    private lateinit var spLanguage: Spinner
    private lateinit var spTheme: Spinner
    private lateinit var tvError: TextView
    private lateinit var btnToggle: Button
    private lateinit var tilPort: TextInputLayout
    private lateinit var etPort: TextInputEditText
    private lateinit var cbAnonymous: CheckBox
    private lateinit var layoutCreds: View
    private lateinit var tilUser: TextInputLayout
    private lateinit var etUser: TextInputEditText
    private lateinit var tilPass: TextInputLayout
    private lateinit var etPass: TextInputEditText
    private lateinit var tvFolder: TextView
    private lateinit var btnFolder: Button
    private lateinit var btnFolderDefault: Button
    private lateinit var cbReadOnly: CheckBox
    private lateinit var cbAutoStart: CheckBox

    /** Nach Erteilen der Speicherberechtigung automatisch starten. */
    private var pendingStart = false

    /** Nach Erteilen der Speicherberechtigung die WLAN-Überwachung aktivieren. */
    private var pendingSync = false

    private val stateListener: () -> Unit = { render() }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    // AppCompat 1.2+ überschreibt sonst die gewählte Sprache wieder.
    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        if (overrideConfiguration != null) {
            val uiMode = overrideConfiguration.uiMode
            overrideConfiguration.setTo(baseContext.resources.configuration)
            overrideConfiguration.uiMode = uiMode
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings(this)
        askNotificationPermission()

        supportActionBar?.let { bar ->
            bar.setDisplayShowTitleEnabled(false)
            val title = TextView(this)
            title.text = getString(R.string.app_name)
            title.setTextColor(Color.WHITE)
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            title.setTypeface(title.typeface, Typeface.BOLD)
            bar.setDisplayShowCustomEnabled(true)
            bar.setCustomView(
                title,
                ActionBar.LayoutParams(
                    ActionBar.LayoutParams.WRAP_CONTENT,
                    ActionBar.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            )
        }

        tvStatus = findViewById(R.id.tvStatus)
        statusDot = findViewById(R.id.statusDot)
        layoutAddresses = findViewById(R.id.layoutAddresses)
        tvStaticIpHint = findViewById(R.id.tvStaticIpHint)
        spLanguage = findViewById(R.id.spLanguage)
        spTheme = findViewById(R.id.spTheme)
        tvError = findViewById(R.id.tvError)
        btnToggle = findViewById(R.id.btnToggle)
        tilPort = findViewById(R.id.tilPort)
        etPort = findViewById(R.id.etPort)
        cbAnonymous = findViewById(R.id.cbAnonymous)
        layoutCreds = findViewById(R.id.layoutCreds)
        tilUser = findViewById(R.id.tilUser)
        etUser = findViewById(R.id.etUser)
        tilPass = findViewById(R.id.tilPass)
        etPass = findViewById(R.id.etPass)
        tvFolder = findViewById(R.id.tvFolder)
        btnFolder = findViewById(R.id.btnFolder)
        btnFolderDefault = findViewById(R.id.btnFolderDefault)
        cbReadOnly = findViewById(R.id.cbReadOnly)
        cbAutoStart = findViewById(R.id.cbAutoStart)

        // Werte laden, bevor die Listener gesetzt werden (sonst würde das Laden speichern).
        etPort.setText(settings.port.toString())
        cbAnonymous.isChecked = settings.anonymous
        etUser.setText(settings.username)
        etPass.setText(settings.password)
        cbReadOnly.isChecked = settings.readOnly
        cbAutoStart.isChecked = settings.autoStart

        etPort.doAfterTextChanged { text ->
            val p = text?.toString()?.toIntOrNull()
            if (p != null && p in 1024..65535) {
                settings.port = p
                tilPort.error = null
                renderAddresses()
            } else {
                tilPort.error = getString(R.string.err_port)
            }
        }
        cbAnonymous.setOnCheckedChangeListener { _, checked ->
            settings.anonymous = checked
            render()
        }
        etUser.doAfterTextChanged { text ->
            settings.username = text?.toString() ?: ""
            tilUser.error = null
            renderAddresses()
        }
        etPass.doAfterTextChanged { text ->
            settings.password = text?.toString() ?: ""
            tilPass.error = null
            renderAddresses()
        }
        cbReadOnly.setOnCheckedChangeListener { _, checked -> settings.readOnly = checked }
        cbAutoStart.setOnCheckedChangeListener { _, checked ->
            settings.autoStart = checked
            if (checked && !Storage.hasAccess(this)) {
                pendingSync = true
                askStoragePermission()
            } else {
                FtpService.send(this, FtpService.ACTION_SYNC)
            }
        }

        btnToggle.setOnClickListener {
            if (FtpState.running) {
                FtpService.send(this, FtpService.ACTION_STOP)
            } else {
                tryStart()
            }
        }
        btnFolder.setOnClickListener { pickFolder() }
        btnFolderDefault.setOnClickListener {
            settings.rootDir = ""
            render()
        }

        spLanguage.adapter = ArrayAdapter.createFromResource(
            this, R.array.language_entries, android.R.layout.simple_spinner_dropdown_item
        )
        spLanguage.setSelection(LocaleHelper.codes.indexOf(settings.language).coerceAtLeast(0), false)
        spLanguage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val code = LocaleHelper.codes[position]
                if (code != settings.language) {
                    settings.language = code
                    recreate()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val themeCodes = listOf(AppSettings.THEME_AUTO, AppSettings.THEME_DARK, AppSettings.THEME_LIGHT)
        spTheme.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item,
            listOf(getString(R.string.lang_auto), getString(R.string.theme_dark), getString(R.string.theme_light))
        )
        spTheme.setSelection(themeCodes.indexOf(settings.theme).coerceAtLeast(0), false)
        spTheme.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val code = themeCodes[position]
                if (code != settings.theme) {
                    settings.theme = code
                    AppSettings.applyTheme(code)
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    override fun onStart() {
        super.onStart()
        FtpState.addListener(stateListener)
    }

    override fun onStop() {
        FtpState.removeListener(stateListener)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (Storage.hasAccess(this)) {
            if (pendingStart) {
                pendingStart = false
                FtpService.send(this, FtpService.ACTION_START)
            }
            if (pendingSync) {
                pendingSync = false
                FtpService.send(this, FtpService.ACTION_SYNC)
            }
        }
        // Vom Widget geöffnet, weil der Speicherzugriff fehlt: Berechtigung anfordern, danach starten.
        if (intent?.getBooleanExtra(EXTRA_ASK_PERMISSION, false) == true) {
            intent.removeExtra(EXTRA_ASK_PERMISSION)
            if (!Storage.hasAccess(this)) {
                pendingStart = true
                askStoragePermission()
            }
        }
        FtpWidgetProvider.updateAll(this)
        render()
    }

    // ------------------------------------------------------------------ Anzeige

    private fun render() {
        val running = FtpState.running
        tvStatus.text = getString(if (running) R.string.status_running else R.string.status_stopped)
        statusDot.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (running) R.color.ok else R.color.stop)
        )
        btnToggle.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (running) R.color.stop else R.color.accent)
        )
        renderAddresses()

        val err = FtpState.lastError
        if (err != null && !running) {
            tvError.text = err
            tvError.visibility = View.VISIBLE
        } else {
            tvError.visibility = View.GONE
        }

        btnToggle.setText(if (running) R.string.action_stop else R.string.action_start)

        layoutCreds.visibility = if (cbAnonymous.isChecked) View.GONE else View.VISIBLE
        val editable = !running
        etPort.isEnabled = editable
        cbAnonymous.isEnabled = editable
        etUser.isEnabled = editable
        etPass.isEnabled = editable
        btnFolder.isEnabled = editable
        btnFolderDefault.isEnabled = editable && settings.rootDir.isNotEmpty()
        cbReadOnly.isEnabled = editable

        tvFolder.text = if (settings.rootDir.isEmpty()) {
            getString(R.string.folder_default, settings.effectiveRoot())
        } else {
            settings.rootDir
        }
    }

    // ---------------------------------------------------------------- Adressen

    private fun renderAddresses() {
        layoutAddresses.removeAllViews()
        val ips = Storage.ipv4Addresses()
        if (ips.isEmpty()) {
            layoutAddresses.addView(makeLine(getString(R.string.no_address), null))
            tvStaticIpHint.visibility = View.GONE
            return
        }
        val port = if (FtpState.running) FtpState.port else settings.port
        val useLogin = !settings.anonymous && settings.username.isNotEmpty()
        for (ip in ips) {
            val url = "ftp://$ip:$port/"
            val explorer = if (useLogin) {
                "%windir%\\explorer.exe ftp://${Uri.encode(settings.username)}:${Uri.encode(settings.password)}@$ip:$port/"
            } else {
                "%windir%\\explorer.exe $url"
            }
            layoutAddresses.addView(makeLine(url, explorer))
        }
        val mac = Storage.macOf(ips.first())
        tvStaticIpHint.text = if (mac != null) {
            getString(R.string.hint_static_ip, mac)
        } else {
            getString(R.string.hint_static_ip_nomac)
        }
        tvStaticIpHint.visibility = View.VISIBLE
    }

    /** Eine Zeile mit Text; Tippen kopiert [copyText] (falls gesetzt) in die Zwischenablage. */
    private fun makeLine(text: String, copyText: String?): TextView {
        val tv = TextView(this)
        tv.text = text
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        tv.setPadding(0, 12, 0, 12)
        tv.textDirection = View.TEXT_DIRECTION_LTR
        if (copyText != null) {
            tv.setTextColor(ContextCompat.getColor(this, R.color.accent))
            tv.setTypeface(tv.typeface, Typeface.BOLD)
            val out = TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            tv.setBackgroundResource(out.resourceId)
            tv.setOnClickListener { copyToClipboard(copyText) }
        }
        return tv
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("FTP", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ Start

    private fun tryStart() {
        val port = etPort.text?.toString()?.toIntOrNull()
        if (port == null || port !in 1024..65535) {
            tilPort.error = getString(R.string.err_port)
            return
        }
        if (!cbAnonymous.isChecked) {
            var bad = false
            if (etUser.text.isNullOrEmpty()) {
                tilUser.error = getString(R.string.err_required)
                bad = true
            }
            if (etPass.text.isNullOrEmpty()) {
                tilPass.error = getString(R.string.err_required)
                bad = true
            }
            if (bad) return
        }
        if (!Storage.hasAccess(this)) {
            pendingStart = true
            askStoragePermission()
            return
        }
        FtpService.send(this, FtpService.ACTION_START)
    }

    // ----------------------------------------------------------- Berechtigung

    /** Android 13+: Benachrichtigungen (für die Dienst-Anzeige) müssen ausdrücklich erlaubt werden. */
    private fun askNotificationPermission() {
        FtpService.ensureChannels(this)
        val perm = "android.permission.POST_NOTIFICATIONS"
        if (Build.VERSION.SDK_INT >= 33 &&
            androidx.core.content.ContextCompat.checkSelfPermission(this, perm)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(perm), REQ_NOTIF)
        }
    }

    private fun askStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            AlertDialog.Builder(this)
                .setTitle(R.string.perm_title)
                .setMessage(R.string.perm_message)
                .setPositiveButton(R.string.perm_open) { _, _ ->
                    try {
                        startActivity(
                            Intent(
                                android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:$packageName")
                            )
                        )
                    } catch (e: Exception) {
                        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                }
                .setNegativeButton(android.R.string.cancel) { _, _ ->
                    pendingStart = false
                    pendingSync = false
                }
                .show()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                REQ_STORAGE
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_STORAGE) {
            if (Storage.hasAccess(this)) {
                if (pendingStart) {
                    pendingStart = false
                    FtpService.send(this, FtpService.ACTION_START)
                }
                if (pendingSync) {
                    pendingSync = false
                    FtpService.send(this, FtpService.ACTION_SYNC)
                }
            } else {
                pendingStart = false
                pendingSync = false
            }
        }
    }

    // --------------------------------------------------------- Ordnerauswahl

    private fun pickFolder() {
        if (!Storage.hasAccess(this)) {
            askStoragePermission()
            return
        }
        val top = File(AppSettings.defaultRoot())
        val topPath = top.absolutePath

        fun inside(f: File) = f.absolutePath == topPath || f.absolutePath.startsWith("$topPath/")

        var current: File = File(settings.effectiveRoot()).takeIf { it.isDirectory && inside(it) } ?: top
        var entries: List<File?> = emptyList()
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        val list = ListView(this)
        list.adapter = adapter

        val dialog = AlertDialog.Builder(this)
            .setView(list)
            .setPositiveButton(R.string.folder_select) { _, _ ->
                settings.rootDir = if (current.absolutePath == topPath) "" else current.absolutePath
                render()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        fun load(dir: File) {
            current = dir
            val kids = dir.listFiles(FileFilter { it.isDirectory })
                ?.sortedBy { it.name.lowercase() }
                ?: emptyList()
            // ".." nur unterhalb des Stammverzeichnisses
            val up: List<File?> = if (dir.absolutePath != topPath) listOf<File?>(null) else emptyList()
            entries = up + kids
            adapter.clear()
            adapter.addAll(entries.map { if (it == null) ".." else it.name + "/" })
            dialog.setTitle(dir.absolutePath)
        }

        list.setOnItemClickListener { _, _, position, _ ->
            val entry = entries[position]
            val target = entry ?: current.parentFile
            if (target != null && inside(target)) load(target)
        }

        dialog.show()
        load(current)
    }

    companion object {
        const val EXTRA_ASK_PERMISSION = "ask_permission"
        private const val REQ_STORAGE = 100
        private const val REQ_NOTIF = 101
    }
}
