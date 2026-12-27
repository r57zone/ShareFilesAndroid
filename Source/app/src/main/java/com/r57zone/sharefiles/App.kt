package com.r57zone.sharefiles

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        AppSettings.applyTheme(AppSettings(this).theme)
        // New process = server is not running. Correct a widget that may still show "ON".
        FtpWidgetProvider.updateAll(this)
    }
}
