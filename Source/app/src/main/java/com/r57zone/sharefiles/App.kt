package com.r57zone.sharefiles

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.applyTheme(AppSettings(this).theme)
        // Neuer Prozess = Server läuft nicht. Ein evtl. noch "EIN" zeigendes Widget korrigieren.
        FtpWidgetProvider.updateAll(this)
    }
}
