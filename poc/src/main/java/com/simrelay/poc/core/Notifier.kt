package com.simrelay.poc.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.simrelay.poc.ui.MainActivity

object Notifier {
    const val CH_CYCLE = "cycle"
    const val CH_ALERT = "alert"
    const val ID_CYCLE = 10
    const val ID_ENGINE = 20
    const val ID_RESULT = 30

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_CYCLE, "Ciclo SIM in corso", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERT, "Avvisi e risultati", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun cycleNotification(context: Context, text: String): Notification =
        Notification.Builder(context, CH_CYCLE)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("SIM Relay PoC — ciclo attivo")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openApp(context))
            .build()

    fun alert(context: Context, id: Int, title: String, text: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return
        nm.notify(id, Notification.Builder(context, CH_ALERT)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .build())
    }
}
