package com.r57zone.sharefiles

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews

/**
 * Homescreen-Widget mit zwei Zuständen (EIN/AUS). Ein Tipp auf das Icon schaltet den Server um,
 * das Widget verhält sich also wie eine Verknüpfung mit Statusanzeige.
 */
class FtpWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, buildViews(context))
    }

    companion object {
        fun buildViews(context: Context): RemoteViews {
            val running = FtpState.running
            val views = RemoteViews(context.packageName, R.layout.widget_ftp)
            views.setImageViewResource(
                R.id.widget_icon,
                if (running) R.drawable.ic_widget_on else R.drawable.ic_widget_off
            )
            views.setContentDescription(
                R.id.widget_icon,
                LocaleHelper.wrap(context).getString(if (running) R.string.widget_desc_on else R.string.widget_desc_off)
            )
            views.setTextViewText(R.id.widget_label, LocaleHelper.wrap(context).getString(R.string.widget_label))
            // Fehlt der Speicherzugriff, öffnet ein Tipp die App mit der Berechtigungsabfrage.
            val click = if (!running && !Storage.hasAccess(context)) {
                android.app.PendingIntent.getActivity(
                    context, 2,
                    android.content.Intent(context, MainActivity::class.java)
                        .putExtra(MainActivity.EXTRA_ASK_PERMISSION, true)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                )
            } else {
                FtpService.togglePendingIntent(context)
            }
            views.setOnClickPendingIntent(R.id.widget_root, click)
            return views
        }

        /** Aktualisiert alle platzierten Widgets mit dem aktuellen Serverzustand. */
        fun updateAll(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app)
            val ids = manager.getAppWidgetIds(ComponentName(app, FtpWidgetProvider::class.java))
            if (ids.isNotEmpty()) {
                manager.updateAppWidget(ids, buildViews(app))
            }
        }
    }
}
