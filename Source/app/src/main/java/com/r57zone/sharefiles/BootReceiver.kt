package com.r57zone.sharefiles

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Startet die WLAN-Überwachung nach dem Booten bzw. App-Update, falls aktiviert. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            if (AppSettings(context).autoStart) {
                FtpService.send(context, FtpService.ACTION_SYNC)
            }
        }
    }
}
