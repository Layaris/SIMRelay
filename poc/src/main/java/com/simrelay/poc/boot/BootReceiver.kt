package com.simrelay.poc.boot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.cycle.CycleService

/**
 * LOCKED_BOOT_COMPLETED: prima del primo sblocco (solo storage protetto del dispositivo).
 * BOOT_COMPLETED: dopo lo sblocco → controllo completo (Shizuku, stato SIM, recupero ciclo).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EventLog.init(context)
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED ->
                EventLog.log("boot", "LOCKED_BOOT_COMPLETED ricevuto (dispositivo non ancora sbloccato)")
            Intent.ACTION_BOOT_COMPLETED -> {
                EventLog.log("boot", "BOOT_COMPLETED ricevuto")
                CycleService.start(context, CycleService.ACTION_BOOT_CHECK)
            }
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                EventLog.log("boot", "App aggiornata: verifica stato")
                CycleService.start(context, CycleService.ACTION_RECOVER)
            }
        }
    }
}
