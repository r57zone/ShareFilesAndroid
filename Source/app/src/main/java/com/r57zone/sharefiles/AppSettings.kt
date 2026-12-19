package com.r57zone.sharefiles

import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import androidx.appcompat.app.AppCompatDelegate
import java.security.SecureRandom

/** Persistente Einstellungen (SharedPreferences). */
class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        (context.applicationContext ?: context).getSharedPreferences("ftp_settings", Context.MODE_PRIVATE)

    /** "auto", "en", "ru" oder "de". */
    var language: String
        get() = prefs.getString(KEY_LANG, LANG_AUTO) ?: LANG_AUTO
        set(v) = prefs.edit().putString(KEY_LANG, v).apply()

    /** "auto", "dark" oder "light". */
    var theme: String
        get() = prefs.getString(KEY_THEME, THEME_AUTO) ?: THEME_AUTO
        set(v) = prefs.edit().putString(KEY_THEME, v).apply()

    var port: Int
        get() = prefs.getInt(KEY_PORT, DEFAULT_PORT)
        set(v) = prefs.edit().putInt(KEY_PORT, v).apply()

    /** Standard: anonyme Anmeldung aktiv. */
    var anonymous: Boolean
        get() = prefs.getBoolean(KEY_ANONYMOUS, true)
        set(v) = prefs.edit().putBoolean(KEY_ANONYMOUS, v).apply()

    var username: String
        get() = prefs.getString(KEY_USER, "ftp") ?: "ftp"
        set(v) = prefs.edit().putString(KEY_USER, v).apply()

    /** Beim ersten Start wird ein zufälliges Passwort erzeugt. */
    var password: String
        get() {
            val stored = prefs.getString(KEY_PASS, null)
            if (stored != null) return stored
            val generated = randomPassword()
            prefs.edit().putString(KEY_PASS, generated).apply()
            return generated
        }
        set(v) = prefs.edit().putString(KEY_PASS, v).apply()

    /** Leer = Standard (Stammverzeichnis des internen Speichers). */
    var rootDir: String
        get() = prefs.getString(KEY_ROOT, "") ?: ""
        set(v) = prefs.edit().putString(KEY_ROOT, v).apply()

    var readOnly: Boolean
        get() = prefs.getBoolean(KEY_READONLY, false)
        set(v) = prefs.edit().putBoolean(KEY_READONLY, v).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean(KEY_AUTOSTART, false)
        set(v) = prefs.edit().putBoolean(KEY_AUTOSTART, v).apply()

    /** Tatsächlich verwendeter Ordner (Standard, falls nichts gewählt wurde). */
    fun effectiveRoot(): String =
        rootDir.ifEmpty { defaultRoot() }

    companion object {
        const val DEFAULT_PORT = 5731
        const val LANG_AUTO = "auto"
        const val THEME_AUTO = "auto"
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"
        private const val KEY_THEME = "theme"
        private const val KEY_LANG = "language"
        private const val KEY_PORT = "port"
        private const val KEY_ANONYMOUS = "anonymous"
        private const val KEY_USER = "username"
        private const val KEY_PASS = "password"
        private const val KEY_ROOT = "root"
        private const val KEY_READONLY = "readonly"
        private const val KEY_AUTOSTART = "autostart"

        /** Wendet das gewählte Theme an (löst bei Änderung ein Neuzeichnen der Activity aus). */
        fun applyTheme(theme: String) {
            AppCompatDelegate.setDefaultNightMode(
                when (theme) {
                    THEME_DARK -> AppCompatDelegate.MODE_NIGHT_YES
                    THEME_LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
                    else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                }
            )
        }

        fun defaultRoot(): String = Environment.getExternalStorageDirectory().absolutePath

        private fun randomPassword(): String {
            val alphabet = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
            val rnd = SecureRandom()
            return (1..10).map { alphabet[rnd.nextInt(alphabet.length)] }.joinToString("")
        }
    }
}
