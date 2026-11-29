package com.simrelay.poc.cycle

import android.content.Context
import android.os.BatteryManager
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Notifier
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import com.simrelay.privileged.EngineStatus
import com.simrelay.privileged.PrivilegedClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Ciclo sequenziale: per ogni SIM → attiva → attende registrazione → permanenza → disattiva
 * → verifica. Un errore su una SIM non blocca il ciclo. Ogni passo è persistito.
 */
class CycleRunner(
    private val context: Context,
    private val sim: SimController = SimController(context),
    /** true quando il motore privilegiato è pronto (Shizuku in produzione). */
    private val engineReady: suspend () -> Boolean = {
        PrivilegedClient.get(context).refreshStatus() == EngineStatus.READY
    },
    private val onProgress: (String) -> Unit = {},
) {

    private val prefs = Prefs(context)

    private var state: CycleState? = null

    private fun save(s: CycleState) {
        state = s
        prefs.cycleStateJson = s.toJson()
    }

    suspend fun run(config: CycleConfig, trigger: String): CycleState {
        val start = AppClock.now()
        save(CycleState(id = start, trigger = trigger, startedAt = start, config = config))
        val battery = batteryLevel()
        EventLog.log("cycle", "Ciclo avviato ($trigger), SIM: ${config.simKeys.size}, batteria $battery%",
            JSONObject().put("cycleId", start))

        if (!awaitEngine(60_000)) {
            return finish("Motore privilegiato non disponibile: nessuna SIM modificata")
        }

        config.simKeys.forEachIndexed { index, key ->
            save(state!!.copy(currentIndex = index, phase = "sim ${index + 1}/${config.simKeys.size}"))
            val result = try {
                runOne(key, config)
            } catch (e: CancellationException) {
                // Servizio fermato a metà ciclo: spegnimento garantito, poi interruzione.
                // Lo stato resta "non terminato" e verrà chiuso dal recupero.
                withContext(NonCancellable) { disableAndVerify(key, config.method, null) }
                throw e
            } catch (e: Exception) {
                EventLog.log("cycle", "Errore imprevisto su SIM: ${e.message}")
                // Garanzia: tentativo di spegnimento anche in caso di eccezione
                withContext(NonCancellable) { disableAndVerify(key, config.method, null) }
                SimCycleResult(key, key, error = e.message)
            }
            save(state!!.copy(results = state!!.results + result))
        }

        // Verifica finale: tutte le SIM selezionate ancora presenti devono risultare disattivate
        val present = runCatching { sim.subscriptions().subscriptions.map { it.key }.toSet() }.getOrDefault(emptySet())
        val notOff = mutableListOf<String>()
        for (key in config.simKeys.filter { it in present }) {
            val v = sim.waitFor(Target.DISABLED, key, config.method, 10_000)
            if (!v.verified) notOff += key
        }
        val outcome = if (notOff.isEmpty()) "completato: tutte le SIM gestite risultano disattivate"
        else "completato con anomalie: ${notOff.size} SIM non verificate come disattivate"
        return finish(outcome, notifyReport = true)
    }

    private suspend fun runOne(key: String, config: CycleConfig): SimCycleResult {
        val sub = sim.findByKey(key)
            ?: return SimCycleResult(key, key, error = "SIM non trovata (rimossa o profilo non accessibile)")
        var result = SimCycleResult(key, sub.label)
        val slotHint = sub.slotIndex.takeIf { it >= 0 }
        onProgress("${sub.label}: attivazione")

        var registeredAt: Long? = null
        val firstEnableAt = AppClock.now()
        val attemptsMax = config.retries + 1
        for (attempt in 1..attemptsMax) {
            result = result.copy(attempts = attempt)
            val enableStart = AppClock.now()
            // Persistenza PRIMA dell'azione + watchdog
            save(state!!.copy(phase = "attivazione ${sub.label}", enabledByUsKey = key, enabledAt = enableStart))
            AlarmScheduler.scheduleSafety(context, enableStart + config.maxPerSimMs())

            val op = sim.setEnabled(sub, true, config.method)
            if (!op.ok) {
                result = result.copy(error = "attivazione: ${op.error}")
                continue
            }
            val timeout = config.registrationTimeoutSec * 1000L
            val active = sim.waitFor(Target.ACTIVE, key, config.method, timeout, slotHint)
            result = result.copy(activated = active.verified)
            if (!active.verified) {
                result = result.copy(error = "attivazione non verificata: ${active.summary()}")
                if (attempt < attemptsMax) disableAndVerify(key, config.method, slotHint)
                continue
            }
            onProgress("${sub.label}: attesa registrazione rete")
            val remaining = (enableStart + timeout - AppClock.now()).coerceAtLeast(15_000)
            val reg = sim.waitFor(Target.REGISTERED, key, config.method, remaining, slotHint)
            if (reg.verified) {
                registeredAt = AppClock.now()
                result = result.copy(
                    registered = true, error = null,
                    registrationSeconds = (registeredAt - enableStart) / 1000,
                )
                break
            }
            result = result.copy(error = "registrazione non riuscita entro il timeout: ${reg.summary()}")
            if (attempt < attemptsMax) disableAndVerify(key, config.method, slotHint)
        }

        if (registeredAt != null) {
            val holdMs = config.holdMinutes * 60_000L
            save(state!!.copy(phase = "permanenza ${sub.label} (${config.holdMinutes} min)"))
            EventLog.log("cycle", "${sub.label} registrata in ${result.registrationSeconds}s, permanenza ${config.holdMinutes} min")
            val end = registeredAt + holdMs
            while (AppClock.now() < end) {
                val left = (end - AppClock.now()) / 1000
                onProgress("${sub.label}: ricezione SMS, ${left / 60}:${"%02d".format(left % 60)} rimanenti")
                delay(minOf(30_000L, (end - AppClock.now()).coerceAtLeast(1)))
            }
        }

        onProgress("${sub.label}: disattivazione")
        val off = withContext(NonCancellable) { disableAndVerify(key, config.method, slotHint) }
        // SMS arrivati su questa SIM in tutta la finestra di attività (attivazione → spegnimento)
        val sms = EventLog.read(limit = 2000, since = firstEnableAt, type = "sms")
            .count { it.data.optInt("subId", -2) == sub.subId && !it.data.optBoolean("duplicate") }
        return result.copy(disabledVerified = off, smsReceived = sms)
    }

    /** Spegne e verifica; un secondo tentativo se la prima verifica fallisce. */
    private suspend fun disableAndVerify(key: String, method: ControlMethod, slotHint: Int?): Boolean {
        repeat(2) { attempt ->
            val sub = sim.findByKey(key)
            if (sub != null) {
                val op = sim.setEnabled(sub, false, method)
                if (!op.ok) EventLog.log("cycle", "Disattivazione tentativo ${attempt + 1} fallita: ${op.error}")
            }
            val v = sim.waitFor(Target.DISABLED, key, method, 60_000, slotHint ?: sub?.slotIndex)
            if (v.verified) {
                save(state!!.copy(enabledByUsKey = null, enabledAt = null))
                AlarmScheduler.cancelSafety(context)
                return true
            }
        }
        return false
    }

    private suspend fun awaitEngine(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) {
            while (!engineReady()) delay(5_000)
            true
        } ?: false

    private fun finish(outcome: String, notifyReport: Boolean = false): CycleState {
        val s = state!!.copy(finishedAt = AppClock.now(), outcome = outcome, phase = "terminato")
        save(s)
        val report = buildReport(s)
        EventLog.log("cycle", "Ciclo $outcome", JSONObject().put("cycleId", s.id).put("report", report))
        if (notifyReport) Notifier.alert(context, Notifier.ID_RESULT, "SIM Relay — report ciclo", report)
        else Notifier.alert(context, Notifier.ID_RESULT, "SIM Relay — ciclo non eseguito", outcome)
        return s
    }

    private fun batteryLevel(): Int =
        context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    /** Report basato esclusivamente su dati verificati. */
    fun buildReport(s: CycleState): String = buildString {
        val r = s.results
        appendLine("SIM controllate: ${r.count { it.activated }}/${s.config.simKeys.size}")
        appendLine("SIM registrate sulla rete: ${r.count { it.registered }}/${s.config.simKeys.size}")
        appendLine("SMS ricevuti: ${r.sumOf { it.smsReceived }}")
        appendLine("Disattivazione verificata: ${r.count { it.disabledVerified }}/${s.config.simKeys.size}")
        appendLine("Batteria: ${batteryLevel()}%")
        s.finishedAt?.let { appendLine("Durata ciclo: ${(it - s.startedAt) / 60_000} min") }
        r.forEach { x ->
            appendLine("• ${x.label}: att=${yn(x.activated)} reg=${yn(x.registered)}" +
                (x.registrationSeconds?.let { " (${it}s)" } ?: "") +
                " sms=${x.smsReceived} off=${yn(x.disabledVerified)}" + (x.error?.let { " — $it" } ?: ""))
        }
        append("Stato: ${s.outcome}")
    }

    private fun yn(b: Boolean) = if (b) "sì" else "no"

    /**
     * Ciclo terminato ma una SIM non è stata verificata come spenta: nuovo tentativo, con
     * watchdog ripianificato ogni 15 minuti fino a [MAX_SAFETY_ATTEMPTS] tentativi.
     */
    private suspend fun retryLeftOn(s: CycleState, key: String, reason: String): String {
        val attempt = s.safetyAttempts + 1
        EventLog.log("recover", "SIM rimasta accesa dopo il ciclo: tentativo di spegnimento $attempt ($reason)")
        if (!awaitEngine(60_000)) {
            save(s.copy(safetyAttempts = attempt))
            if (attempt < MAX_SAFETY_ATTEMPTS) AlarmScheduler.scheduleSafety(context, AppClock.now() + SAFETY_RETRY_MS)
            return "motore non disponibile: nuovo tentativo pianificato"
        }
        val ok = disableAndVerify(key, s.config.method, null)
        if (ok) {
            EventLog.log("recover", "SIM rimasta accesa ora spenta e verificata")
            return "SIM spenta in sicurezza"
        }
        save(state!!.copy(safetyAttempts = attempt))
        if (attempt < MAX_SAFETY_ATTEMPTS) {
            AlarmScheduler.scheduleSafety(context, AppClock.now() + SAFETY_RETRY_MS)
        } else {
            Notifier.alert(context, Notifier.ID_ENGINE, "SIM ancora accesa",
                "Dopo $attempt tentativi una SIM risulta ancora attiva. Spegnila dal SIM Manager e controlla la diagnostica.")
        }
        return "spegnimento non verificato (tentativo $attempt)"
    }

    companion object {
        const val MAX_SAFETY_ATTEMPTS = 8
        const val SAFETY_RETRY_MS = 15 * 60_000L
    }

    /**
     * Recupero dopo interruzione (crash, force-stop, riavvio): non riprende il ciclo, ma
     * spegne in sicurezza la SIM eventualmente lasciata accesa e chiude lo stato.
     */
    suspend fun recover(reason: String): String {
        val s = CycleState.fromJson(prefs.cycleStateJson) ?: return "nessun ciclo da recuperare"
        if (!s.needsRecovery) return "ultimo ciclo già terminato"
        state = s
        val key = s.enabledByUsKey
        if (s.finished && key != null) return retryLeftOn(s, key, reason)
        EventLog.log("recover", "Recupero ciclo interrotto ($reason), fase: ${s.phase}")
        if (key == null) {
            finish("interrotto ($reason) — nessuna SIM lasciata accesa dal ciclo")
            return "chiuso senza azioni"
        }
        if (!awaitEngine(5 * 60_000)) {
            Notifier.alert(context, Notifier.ID_ENGINE, "SIM forse rimasta attiva",
                "Un ciclo è stato interrotto con una SIM accesa e Shizuku non è attivo. " +
                    "Riavvia Shizuku dall'app per completare lo spegnimento in sicurezza.")
            return "motore non disponibile: recupero rimandato"
        }
        val ok = disableAndVerify(key, s.config.method, null)
        finish("interrotto ($reason) — SIM accesa dal ciclo ${if (ok) "spenta e verificata" else "NON verificata come spenta"}",
            notifyReport = true)
        return if (ok) "SIM spenta in sicurezza" else "spegnimento non verificato"
    }
}
