package com.simrelay.poc.cycle

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.simrelay.poc.core.EventLog

class CycleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            AlarmScheduler.ACTION_CYCLE -> CycleService.ACTION_RUN_SCHEDULED
            AlarmScheduler.ACTION_SAFETY -> CycleService.ACTION_SAFETY
            else -> return
        }
        EventLog.log("alarm", "Allarme ricevuto: ${intent.action}")
        CycleService.start(context, action)
    }
}
