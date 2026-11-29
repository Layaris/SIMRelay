package com.simrelay.poc.cycle

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.ui.MainActivity
import java.text.DateFormat
import java.util.Date

/**
 * Pianificazione tramite AlarmManager. WorkManager NON viene usato per l'orario del ciclo
 * perché non garantisce l'esecuzione a un orario esatto (resta adatto alla coda di inoltro).
 */
object AlarmScheduler {

    const val ACTION_CYCLE = "com.simrelay.poc.ALARM_CYCLE"
    const val ACTION_SAFETY = "com.simrelay.poc.ALARM_SAFETY"

    /** Android 11 non richiede il permesso (introdotto con Android 12, API 31). */
    fun canExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun pi(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, action.hashCode(),
        Intent(context, CycleAlarmReceiver::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Restituisce una descrizione della modalità effettivamente usata. */
    fun scheduleCycle(context: Context, atMillis: Long, useAlarmClock: Boolean): String {
        val am = context.getSystemService(AlarmManager::class.java)
        val op = pi(context, ACTION_CYCLE)
        val mode = when {
            !canExact(context) -> {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, op)
                "INESATTO (permesso allarmi esatti non concesso)"
            }
            useAlarmClock -> {
                val show = PendingIntent.getActivity(context, 1, Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE)
                am.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, show), op)
                "setAlarmClock"
            }
            else -> {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, op)
                "setExactAndAllowWhileIdle"
            }
        }
        Prefs(context).nextAlarmAt = atMillis
        EventLog.log("schedule", "Ciclo pianificato alle ${fmt(atMillis)} ($mode)")
        return mode
    }

    fun cancelCycle(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pi(context, ACTION_CYCLE))
        Prefs(context).nextAlarmAt = 0
        EventLog.log("schedule", "Pianificazione ciclo annullata")
    }

    /** Watchdog: garantisce che una SIM accesa dal ciclo non resti accesa indefinitamente. */
    fun scheduleSafety(context: Context, atMillis: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val op = pi(context, ACTION_SAFETY)
        if (canExact(context)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, op)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, op)
    }

    fun cancelSafety(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pi(context, ACTION_SAFETY))
    }

    fun fmt(t: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(t))
}
