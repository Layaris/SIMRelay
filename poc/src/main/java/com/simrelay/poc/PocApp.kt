package com.simrelay.poc

import android.app.Application
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Notifier
import com.simrelay.privileged.PrivilegedClient

class PocApp : Application() {
    override fun onCreate() {
        super.onCreate()
        EventLog.init(this)
        Notifier.createChannels(this)
        // Registra subito i listener Shizuku (binder ricevuto/morto) per l'intero processo.
        PrivilegedClient.get(this)
    }
}
