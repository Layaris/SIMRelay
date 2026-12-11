package com.simrelay.poc.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.cycle.CycleConfig
import com.simrelay.poc.cycle.CycleService
import com.simrelay.poc.cycle.CycleState
import com.simrelay.poc.diag.Diagnostics
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import com.simrelay.privileged.EngineStatus
import com.simrelay.privileged.PrivilegedClient
import com.simrelay.privileged.ServiceStateSnapshot
import com.simrelay.privileged.SubscriptionSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import org.json.JSONObject

data class SimRow(
    val sub: SubscriptionSnapshot,
    val serviceState: ServiceStateSnapshot?,
    /** Visibile anche a un'app ordinaria (READ_PHONE_STATE)? null = permesso mancante. */
    val visibleUnprivileged: Boolean?,
    val isDefaultData: Boolean,
    val isDefaultVoice: Boolean,
)

data class UiState(
    val engine: EngineStatus = EngineStatus.NOT_RUNNING,
    val shizukuVersion: String? = null,
    val serverUid: Int? = null,
    val deviceInfo: Map<String, String> = emptyMap(),
    val uiccInfo: String? = null,
    val sims: List<SimRow> = emptyList(),
    val selfTestReport: String? = null,
    val canDisablePhysical: Boolean? = null,
    val airplane: Boolean? = null,
    val busy: String? = null,
    val message: String? = null,
    val verdicts: Map<String, String> = emptyMap(),
    val config: CycleConfig = CycleConfig(emptyList()),
    val lastCycle: CycleState? = null,
    val nextAlarmAt: Long = 0,
    val permissions: Map<String, Boolean> = emptyMap(),
    val events: List<EventLog.Event> = emptyList(),
    val diagOutput: String = "",
    val snapshotA: List<String>? = null,
    val snapshotDiff: List<String>? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx get() = getApplication<Application>()
    private val client = PrivilegedClient.get(app)
    private val sim = SimController(app)
    private val prefs = Prefs(app)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    val cycleRunning = CycleService.running
    val cycleProgress = CycleService.progress

    init {
        viewModelScope.launch {
            client.status.collect { s ->
                _state.update { it.copy(engine = s) }
                if (s == EngineStatus.READY) refreshSims()
            }
        }
        _state.update { it.copy(config = CycleConfig.fromJson(prefs.cycleConfigJson) ?: CycleConfig(emptyList())) }
        refreshAll()
    }

    fun refreshAll() {
        client.refreshStatus()
        _state.update {
            it.copy(
                shizukuVersion = client.shizukuVersionName(),
                serverUid = client.serverUid(),
                permissions = Diagnostics.permissionStatus(ctx),
                lastCycle = CycleState.fromJson(prefs.cycleStateJson),
                nextAlarmAt = prefs.nextAlarmAt,
            )
        }
        if (client.status.value == EngineStatus.READY) refreshSims()
        refreshEvents()
    }

    /** Il registro può arrivare a 1 MB: lettura e parsing fuori dal thread dell'interfaccia. */
    private fun refreshEvents() {
        viewModelScope.launch {
            val events = withContext(Dispatchers.IO) { EventLog.read(300).reversed() }
            _state.update { it.copy(events = events) }
        }
    }

    fun refreshSims() = launchBusy("Lettura stato SIM", quiet = true) {
        val info = JSONObject(sim.raw { it.deviceInfo })
        val map = info.keys().asSequence().filter { it != "ok" }.associateWith { info.optString(it) }
        val subs = sim.subscriptions()
        val visible = sim.subIdsVisibleWithoutPrivileges()
        val rows = subs.subscriptions
            .sortedWith(compareByDescending<SubscriptionSnapshot> { it.inAvailable }.thenBy { it.slotIndex })
            .map { s ->
                SimRow(
                    sub = s,
                    serviceState = if (s.inAvailable) sim.serviceState(s.slotIndex) else null,
                    visibleUnprivileged = visible?.contains(s.subId),
                    isDefaultData = s.subId == subs.defaultDataSubId,
                    isDefaultVoice = s.subId == subs.defaultVoiceSubId,
                )
            }
        _state.update {
            it.copy(deviceInfo = map, sims = rows, canDisablePhysical = subs.canDisablePhysicalSubscription, uiccInfo = runCatching {
                JSONObject(sim.raw { s -> s.uiccInfo }).toString(2)
            }.getOrNull(), airplane = sim.airplaneMode())
        }
    }

    fun requestShizukuPermission() = client.requestPermission()

    /** Attiva/disattiva e VERIFICA lo stato reale. */
    fun setSim(row: SimRow, enable: Boolean, method: ControlMethod) = launchBusy(
        "${if (enable) "Attivazione" else "Disattivazione"} ${row.sub.label}", touchesSims = true
    ) {
        val op = sim.setEnabled(row.sub, enable, method)
        if (!op.ok) {
            putVerdict(row.sub.key, "Chiamata fallita: ${op.error}")
            return@launchBusy
        }
        val slotHint = row.sub.slotIndex.takeIf { it >= 0 }
        val verdict = if (enable) {
            val active = sim.waitFor(Target.ACTIVE, row.sub.key, method, 90_000, slotHint) { v ->
                _state.update { it.copy(busy = "Verifica: ${v.summary()}") }
            }
            if (!active.verified) active
            else sim.waitFor(Target.REGISTERED, row.sub.key, method, 120_000, slotHint) { v ->
                _state.update { it.copy(busy = "Attesa registrazione: ${v.summary()}") }
            }
        } else {
            sim.waitFor(Target.DISABLED, row.sub.key, method, 60_000, slotHint) { v ->
                _state.update { it.copy(busy = "Verifica: ${v.summary()}") }
            }
        }
        putVerdict(row.sub.key, "${method.label}: ${verdict.summary()}")
        refreshSimsInline()
    }

    fun setAirplane(enable: Boolean) = launchBusy("Modalità aereo", touchesSims = true) {
        val op = sim.setAirplaneMode(enable)
        delay(2_000)
        val now = sim.airplaneMode()
        val verified = now == enable
        EventLog.log("verify", "Modalità aereo ${if (verified) "VERIFICATA" else "NON verificata"}: atteso $enable, letto $now")
        _state.update { it.copy(airplane = now, message = "Aereo: comando ${if (op.ok) "ok" else "errore ${op.error}"}, stato verificato=$verified") }
    }

    /**
     * Test fallback modalità aereo: OFF → attesa registrazione SIM attive → permanenza → ON.
     * Registra lo stato Wi-Fi prima e dopo.
     */
    fun airplaneCycleTest(holdSeconds: Int = 60) = launchBusy("Test ciclo modalità aereo", touchesSims = true) {
        val wifiBefore = wifiConnected()
        val airplaneBefore = sim.airplaneMode()
        EventLog.log("airplane_test", "Inizio test aereo, aereo iniziale: $airplaneBefore, Wi-Fi connesso: $wifiBefore")
        var regResults: List<Pair<String, Boolean>> = emptyList()
        var cycleOk: Boolean? = null
        try {
            // Ciclo del fallback: aereo OFF → registrazione → permanenza → aereo ON (verificato)
            sim.setAirplaneMode(false)
            val activeKeys = sim.subscriptions().subscriptions.filter { it.inActive }.map { it.key }
            regResults = activeKeys.map { key ->
                key to sim.waitFor(Target.REGISTERED, key, ControlMethod.UICC_APPS, 120_000).verified
            }
            _state.update { it.copy(busy = "Permanenza ${holdSeconds}s con aereo OFF") }
            delay(holdSeconds * 1000L)
            sim.setAirplaneMode(true)
            delay(3_000)
            cycleOk = sim.airplaneMode() == true
        } finally {
            // Stato iniziale SEMPRE ripristinato (prima il test lasciava l'aereo attivo), anche se interrotto.
            withContext(NonCancellable) {
                runCatching { if (airplaneBefore != null) sim.setAirplaneMode(airplaneBefore) else sim.setAirplaneMode(false) }
            }
        }
        delay(3_000)
        val airplaneNow = sim.airplaneMode()
        val wifiAfter = wifiConnected()
        val msg = "Test aereo: registrate ${regResults.count { it.second }}/${regResults.size}, " +
            "aereo riattivato a fine ciclo=$cycleOk, stato iniziale ripristinato=${airplaneNow == (airplaneBefore ?: false)} " +
            "(aereo ora $airplaneNow), Wi-Fi prima=$wifiBefore dopo=$wifiAfter"
        EventLog.log("airplane_test", msg)
        _state.update { it.copy(message = msg) }
        refreshSimsInline()
    }

    private fun wifiConnected(): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    // ------------------------------------------------------------------ ciclo

    fun updateConfig(transform: (CycleConfig) -> CycleConfig) {
        val c = transform(_state.value.config)
        prefs.cycleConfigJson = c.toJson()
        _state.update { it.copy(config = c) }
    }

    fun toggleSimInCycle(key: String) = updateConfig { c ->
        c.copy(simKeys = if (key in c.simKeys) c.simKeys - key else c.simKeys + key)
    }

    fun runCycleNow() {
        CycleService.start(ctx, CycleService.ACTION_RUN_NOW)
        _state.update { it.copy(message = "Ciclo avviato: segui la notifica") }
    }

    fun scheduleIn(minutes: Int) {
        val mode = AlarmScheduler.scheduleCycle(ctx, System.currentTimeMillis() + minutes * 60_000L,
            _state.value.config.useAlarmClock)
        _state.update { it.copy(nextAlarmAt = prefs.nextAlarmAt, message = "Pianificato tra $minutes min ($mode). Ora spegni lo schermo / blocca il telefono.") }
    }

    fun cancelSchedule() {
        AlarmScheduler.cancelCycle(ctx)
        _state.update { it.copy(nextAlarmAt = 0) }
    }

    fun recoverNow() = CycleService.start(ctx, CycleService.ACTION_RECOVER)

    fun disableAllManaged() = launchBusy("Disattivazione SIM gestite", touchesSims = true) {
        val cfg = _state.value.config
        val subs = sim.subscriptions().subscriptions
        val results = cfg.simKeys.mapNotNull { key -> sim.pick(subs, key) }.map { s ->
            sim.setEnabled(s, false, cfg.method)
            s.label to sim.waitFor(Target.DISABLED, s.key, cfg.method, 60_000).verified
        }
        _state.update { it.copy(message = "Disattivate e verificate: ${results.count { it.second }}/${results.size}") }
        refreshSimsInline()
    }

    // ------------------------------------------------------------------ diagnostica

    fun runDiagnostic(id: String) = launchBusy("Diagnostica $id") {
        val o = JSONObject(sim.raw { it.runDiagnostic(id) })
        _state.update { it.copy(diagOutput = o.optString("text", "errore: " + o.optString("error"))) }
    }

    /** Collaudo automatico sul telefono (nessun computer necessario). */
    fun runSelfTest(toggles: Boolean, airplane: Boolean) = launchBusy("Collaudo automatico", touchesSims = true) {
        val report = com.simrelay.poc.diag.SelfTest(ctx, sim).run(
            com.simrelay.poc.diag.SelfTest.Options(toggles, airplane)
        ) { step -> _state.update { it.copy(busy = "Collaudo: $step") } }
        _state.update { it.copy(selfTestReport = report, message = "Collaudo terminato: condividi il report") }
        refreshSimsInline()
    }

    fun shareSelfTest() {
        _state.value.selfTestReport?.let { Diagnostics.share(ctx, it, "simrelay-collaudo") }
    }

    fun exportReport(includeDumps: Boolean) = launchBusy("Generazione report") {
        val text = Diagnostics.fullReport(ctx, includeDumps)
        Diagnostics.share(ctx, text)
    }

    fun takeSnapshotA() = launchBusy("Snapshot A") {
        val snap = Diagnostics.snapshot(ctx)
        _state.update { it.copy(snapshotA = snap, snapshotDiff = null, message = "Snapshot A: ${snap.size} righe. Ora cambia lo stato nel SIM Manager Samsung, poi premi Snapshot B.") }
    }

    fun takeSnapshotBAndDiff() = launchBusy("Snapshot B e confronto") {
        val a = _state.value.snapshotA ?: return@launchBusy
        val b = Diagnostics.snapshot(ctx)
        val d = Diagnostics.diff(a, b)
        EventLog.log("snapshot", "Differenze snapshot: ${d.size} righe", JSONObject().put("diff", d.joinToString("\n")))
        _state.update { it.copy(snapshotDiff = d) }
    }

    fun clearLog() {
        EventLog.clear()
        refreshAll()
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    // ------------------------------------------------------------------ helper

    private fun putVerdict(key: String, text: String) =
        _state.update { it.copy(verdicts = it.verdicts + (key to text), message = text) }

    private suspend fun refreshSimsInline() {
        val subs = sim.subscriptions()
        val visible = sim.subIdsVisibleWithoutPrivileges()
        val rows = subs.subscriptions
            .sortedWith(compareByDescending<SubscriptionSnapshot> { it.inAvailable }.thenBy { it.slotIndex })
            .map { s ->
                SimRow(s, if (s.inAvailable) sim.serviceState(s.slotIndex) else null, visible?.contains(s.subId),
                    s.subId == subs.defaultDataSubId, s.subId == subs.defaultVoiceSubId)
            }
        _state.update { it.copy(sims = rows) }
        refreshEvents()
    }

    private fun launchBusy(label: String, quiet: Boolean = false, touchesSims: Boolean = false, block: suspend () -> Unit) {
        if (touchesSims && CycleService.running.value) {
            // Il servizio (ciclo, recupero, controllo post-riavvio) sta già agendo sulle SIM
            _state.update { it.copy(message = "Ciclo o recupero in corso: attendi la fine (vedi notifica)") }
            return
        }
        if (_state.value.busy != null) {
            if (!quiet) _state.update { it.copy(message = "Operazione già in corso: ${it.busy}") }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(busy = label) }
            try {
                block()
            } catch (t: Throwable) {
                EventLog.log("ui", "Errore in '$label': ${t.javaClass.simpleName}: ${t.message}")
                _state.update { it.copy(message = "Errore: ${t.message}") }
            } finally {
                _state.update { it.copy(busy = null) }
                refreshEvents()
            }
        }
    }
}
