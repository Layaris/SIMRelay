package com.simrelay.poc.cycle

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Notifier
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.diag.SelfTest
import com.simrelay.poc.sim.SimController
import com.simrelay.privileged.EngineStatus
import com.simrelay.privileged.PrivilegedClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * Foreground service attivo SOLO durante un ciclo, un recupero o il controllo post-avvio.
 * Si ferma da solo al termine: nessun servizio permanente.
 */
class CycleService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_RECOVER
        goForeground("Avvio: ${labelFor(action)}")
        lastStartId = startId
        val prefs = Prefs(this)
        val config = CycleConfig.fromJson(prefs.cycleConfigJson)

        if (action == ACTION_RUN_SCHEDULED) {
            // Prima di tutto: la catena delle ripetizioni non deve dipendere dall'esito (o dalla
            // durata) del ciclo; un allarme singolo già scattato non va ripetuto dopo un riavvio.
            if (config != null && config.repeatMinutes > 0) {
                AlarmScheduler.scheduleCycle(this, System.currentTimeMillis() + config.repeatMinutes * 60_000L, config.useAlarmClock)
            } else {
                prefs.nextAlarmAt = 0
            }
        }
        if (job?.isActive == true) {
            EventLog.log("service", "Richiesta '$action' non eseguita: attività già in corso (il watchdog resta armato)")
            return START_NOT_STICKY
        }
        val estimatedMs = config?.let { it.maxPerSimMs() * it.simKeys.size + 5 * 60_000 } ?: 15 * 60_000L
        acquireWakeLock(estimatedMs)

        job = scope.launch {
            try {
                when (action) {
                    ACTION_RUN_NOW, ACTION_RUN_SCHEDULED -> {
                        recoverIfNeeded("prima di un nuovo ciclo")
                        when {
                            // Collaudo in corso nell'app: due attori sulle stesse SIM falserebbero le
                            // verifiche di entrambi. Il ciclo viene rinviato, non perso.
                            SelfTest.running -> {
                                EventLog.log("cycle", "Ciclo rinviato di 10 minuti: collaudo automatico in corso")
                                AlarmScheduler.scheduleCycle(this@CycleService,
                                    System.currentTimeMillis() + 10 * 60_000L, config?.useAlarmClock ?: false)
                            }
                            CycleState.fromJson(prefs.cycleStateJson)?.needsRecovery == true ->
                                EventLog.log("cycle", "Ciclo non avviato: recupero delle SIM rimaste accese in sospeso")
                            config == null || config.simKeys.isEmpty() ->
                                EventLog.log("cycle", "Nessuna configurazione ciclo: niente da fare")
                            else -> CycleRunner(this@CycleService, onProgress = ::updateNotification)
                                .run(config, if (action == ACTION_RUN_NOW) "manuale" else "pianificato")
                        }
                    }
                    ACTION_SAFETY -> {
                        EventLog.log("watchdog", "Watchdog SIM scattato")
                        recoverIfNeeded("watchdog")
                        enforceManagedOffIfPending()
                        recoverSelfTestIfPending()
                    }
                    ACTION_RECOVER -> {
                        recoverIfNeeded("avvio servizio")
                        enforceManagedOffIfPending()
                        recoverSelfTestIfPending()
                    }
                    ACTION_BOOT_CHECK -> bootCheck()
                }
            } catch (t: Throwable) {
                EventLog.log("service", "Errore servizio: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                // Rete di sicurezza: se resta una SIM da spegnere, nuovo tentativo tra 15 minuti
                // (anche dopo eccezioni, annullamento del servizio o motore non disponibile).
                val pending = CycleState.fromJson(prefs.cycleStateJson)?.needsRecovery == true || prefs.enforceOffPending ||
                    prefs.selfTestPending().isNotEmpty()
                if (pending) AlarmScheduler.scheduleSafety(this@CycleService, System.currentTimeMillis() + CycleRunner.SAFETY_RETRY_MS)
                _running.value = false
                stopSelfResult(lastStartId)
            }
        }
        _running.value = true
        return START_NOT_STICKY
    }

    private suspend fun recoverIfNeeded(reason: String) {
        val s = CycleState.fromJson(Prefs(this).cycleStateJson) ?: return
        if (!s.needsRecovery) return
        updateNotification("Recupero: spegnimento SIM in sicurezza")
        val r = CycleRunner(this, onProgress = ::updateNotification).recover(reason)
        EventLog.log("recover", "Esito recupero: $r")
    }

    /**
     * SIM gestite trovate accese dopo un riavvio (es. spente via alimentazione, che non
     * sopravvive al riavvio): vengono rispente e verificate appena il motore è disponibile.
     */
    private suspend fun enforceManagedOffIfPending() {
        val prefs = Prefs(this)
        if (!prefs.enforceOffPending) return
        val cfg = CycleConfig.fromJson(prefs.cycleConfigJson)
        if (cfg == null || !cfg.keepManagedOff || cfg.simKeys.isEmpty()) { prefs.enforceOffPending = false; return }
        if (PrivilegedClient.get(this).refreshStatus() != EngineStatus.READY) return
        val sim = SimController(this)
        val subs = try {
            sim.subscriptions()
        } catch (e: Exception) {
            EventLog.log("boot", "Verifica SIM gestite non possibile: ${e.javaClass.simpleName}")
            return
        }
        var allOff = true
        for (key in cfg.simKeys) {
            val sub = sim.pick(subs.subscriptions, key) ?: continue
            if (!sub.inActive) continue
            updateNotification("Rispegnimento ${sub.label}")
            val method = sim.resolve(sub, cfg.method)
            EventLog.log("boot", "SIM gestita ${sub.label} accesa fuori ciclo: spegnimento via ${method.label}")
            sim.setEnabled(sub, false, method)
            val v = sim.waitFor(com.simrelay.poc.sim.Target.DISABLED, key, method, 60_000, sub.slotIndex.takeIf { it >= 0 })
            if (v.verified) sim.rememberOffMethod(key, method) else allOff = false
        }
        if (allOff) prefs.enforceOffPending = false
    }

    /** Dopo il riavvio: attende Shizuku (max 5 min), registra lo stato SIM, recupera i cicli interrotti. */
    private suspend fun bootCheck() {
        val prefs = Prefs(this)
        prefs.lastBootCheckAt = System.currentTimeMillis()
        CycleConfig.fromJson(prefs.cycleConfigJson)?.let { cfg ->
            if (cfg.keepManagedOff && cfg.simKeys.isNotEmpty()) prefs.enforceOffPending = true
        }
        // Ripristina la pianificazione (gli allarmi non sopravvivono al riavvio)
        CycleConfig.fromJson(prefs.cycleConfigJson)?.let { cfg ->
            val next = prefs.nextAlarmAt
            if (next > 0) {
                val at = if (next > System.currentTimeMillis()) next else System.currentTimeMillis() + 60_000
                AlarmScheduler.scheduleCycle(this, at, cfg.useAlarmClock)
            }
        }
        updateNotification("Controllo post-riavvio: attesa Shizuku")
        val client = PrivilegedClient.get(this)
        val waitedStart = System.currentTimeMillis()
        val ready = withTimeoutOrNull(5 * 60_000L) {
            while (client.refreshStatus() != EngineStatus.READY) delay(10_000)
            true
        } ?: false
        val waited = (System.currentTimeMillis() - waitedStart) / 1000
        if (!ready) {
            EventLog.log("boot", "Shizuku NON disponibile dopo ${waited}s dal riavvio (stato ${client.status.value})")
            Notifier.alert(this, Notifier.ID_ENGINE, "Shizuku non attivo dopo il riavvio",
                "Il controllo SIM è sospeso. Apri SIM Relay PoC → Dispositivo per riavviare Shizuku " +
                    "(Debug wireless) oppure abilita l'avvio automatico di Shizuku.")
            return
        }
        EventLog.log("boot", "Shizuku disponibile ${waited}s dopo il controllo post-avvio (uid server ${client.serverUid()})")
        val sim = SimController(this)
        val subsResult = runCatching { sim.subscriptions() }
        val subs = subsResult.getOrElse { e ->
            // Mai riportare "0 SIM" quando in realtà la lettura è fallita.
            EventLog.log("boot", "Lettura stato SIM dopo il riavvio FALLITA: ${e.javaClass.simpleName}: ${e.message}")
            recoverIfNeeded("riavvio del dispositivo")
            return
        }
        val arr = JSONArray()
        subs.subscriptions.filter { it.inAvailable }.forEach { s ->
            val ss = sim.serviceState(s.slotIndex)
            arr.put(JSONObject().put("key", s.key).put("label", s.label).put("active", s.inActive)
                .put("uiccAppsEnabled", s.uiccAppsEnabled).put("registered", ss?.registeredCellular))
        }
        EventLog.log("boot", "Stato SIM dopo il riavvio: ${arr.length()} disponibili", JSONObject().put("sims", arr))
        recoverIfNeeded("riavvio del dispositivo")
        enforceManagedOffIfPending()
        recoverSelfTestIfPending()
    }

    /** Collaudo automatico interrotto (es. processo ucciso): ripristino dello stato iniziale delle SIM. */
    private suspend fun recoverSelfTestIfPending() {
        if (Prefs(this).selfTestPending().isEmpty()) return
        if (PrivilegedClient.get(this).refreshStatus() != EngineStatus.READY) return
        updateNotification("Ripristino SIM dopo un collaudo interrotto")
        SelfTest.recoverPending(this)
    }

    private fun goForeground(text: String) {
        val n = Notifier.cycleNotification(this, text)
        if (android.os.Build.VERSION.SDK_INT < 34) {
            // Android 11-13: i tipi systemExempted/specialUse non esistono; tipo non obbligatorio.
            startForeground(Notifier.ID_CYCLE, n)
            return
        }
        // systemExempted è consentito alle app con permesso allarmi esatti; altrimenti specialUse.
        val preferred = if (AlarmScheduler.canExact(this)) ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        try {
            ServiceCompat.startForeground(this, Notifier.ID_CYCLE, n, preferred)
        } catch (e: Exception) {
            EventLog.log("service", "startForeground tipo $preferred fallito (${e.javaClass.simpleName}), uso specialUse")
            ServiceCompat.startForeground(this, Notifier.ID_CYCLE, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
    }

    private fun updateNotification(text: String) {
        _progress.value = text
        getSystemService(android.app.NotificationManager::class.java)
            .notify(Notifier.ID_CYCLE, Notifier.cycleNotification(this, text))
    }

    private fun acquireWakeLock(timeoutMs: Long) {
        // Wake lock parziale limitato alla durata stimata del ciclo (mai permanente).
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SimRelay:cycle")
            .apply { acquire(timeoutMs) }
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        EventLog.log("service", "Timeout del foreground service (tipo $fgsType): arresto")
        stopSelf()
    }

    companion object {
        const val ACTION_RUN_NOW = "run_now"
        const val ACTION_RUN_SCHEDULED = "run_scheduled"
        const val ACTION_SAFETY = "safety"
        const val ACTION_RECOVER = "recover"
        const val ACTION_BOOT_CHECK = "boot_check"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running
        private val _progress = MutableStateFlow("")
        val progress: StateFlow<String> = _progress

        fun start(context: Context, action: String) {
            try {
                context.startForegroundService(Intent(context, CycleService::class.java).setAction(action))
            } catch (e: Exception) {
                // Es. ForegroundServiceStartNotAllowedException: registrato per la diagnostica
                EventLog.log("service", "Avvio servizio '$action' non consentito: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        private fun labelFor(action: String) = when (action) {
            ACTION_RUN_NOW -> "ciclo manuale"
            ACTION_RUN_SCHEDULED -> "ciclo pianificato"
            ACTION_SAFETY -> "watchdog"
            ACTION_BOOT_CHECK -> "controllo post-riavvio"
            else -> "recupero"
        }
    }
}
