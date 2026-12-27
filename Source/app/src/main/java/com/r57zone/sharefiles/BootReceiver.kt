package com.r57zone.sharefiles

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Starts Wi-Fi monitoring after boot or app update, if enabled. */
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
