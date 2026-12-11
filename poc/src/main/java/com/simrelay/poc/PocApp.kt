package com.simrelay.poc

import android.app.Application
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Notifier
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.cycle.CycleService
import com.simrelay.poc.cycle.CycleState
import rikka.shizuku.Shizuku
import com.simrelay.privileged.PrivilegedClient

class PocApp : Application() {
    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        Notifier.createChannels(this)
        // Registra subito i listener Shizuku (binder ricevuto/morto) per l'intero processo.
        PrivilegedClient.get(this)
        // Quando Shizuku torna disponibile (es. avvio automatico dopo il riavvio, che invia il
        // binder alle app autorizzate), completa subito eventuali spegnimenti in sospeso.
        Shizuku.addBinderReceivedListenerSticky {
            val prefs = Prefs(this)
            val pending = CycleState.fromJson(prefs.cycleStateJson)?.needsRecovery == true || prefs.enforceOffPending ||
                prefs.selfTestPending().isNotEmpty()
            if (pending && !CycleService.running.value) {
                EventLog.log("recover", "Shizuku disponibile: avvio del recupero in sospeso")
                CycleService.start(this, CycleService.ACTION_RECOVER)
            }
        }
    }
}
