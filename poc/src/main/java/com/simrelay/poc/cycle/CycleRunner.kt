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
        // Mai sovrascrivere uno stato con SIM ancora da spegnere: si perderebbe la traccia.
        CycleState.fromJson(prefs.cycleStateJson)?.takeIf { it.needsRecovery }?.let { pending ->
            EventLog.log("cycle", "Ciclo non avviato ($trigger): recupero in sospeso per ${pending.leftOnKeys.size} SIM")
            scheduleRetry(pending.safetyAttempts)
            return pending
        }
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

        // Verifica finale: ogni SIM gestita presente deve risultare disattivata. Se l'elenco non è
        // leggibile, nessuna SIM è considerata verificata (mai "tutte disattivate" per ipotesi).
        val present = try {
            sim.subscriptions().subscriptions.map { it.key }.toSet()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        val notOff = mutableListOf<String>()
        for (key in config.simKeys) {
            if (present != null && key !in present) continue // SIM non presente: non può essere accesa
            val v = sim.waitFor(Target.DISABLED, key, config.method, 10_000)
            if (!v.verified) notOff += key
        }
        if (notOff.isNotEmpty()) {
            save(state!!.copy(leftOnKeys = (state!!.leftOnKeys + notOff).distinct()))
            scheduleRetry(0)
        }
        val outcome = when {
            present == null -> "completato: verifica finale NON possibile (stato SIM non leggibile)"
            notOff.isEmpty() -> "completato: tutte le SIM gestite risultano disattivate"
            else -> "completato con anomalie: ${notOff.size} SIM non verificate come disattivate"
        }
        return finish(outcome, notifyReport = true)
    }

    private suspend fun runOne(key: String, config: CycleConfig): SimCycleResult {
        val sub = sim.findByKey(key)
            ?: return SimCycleResult(key, key, error = "SIM non trovata (rimossa o profilo non accessibile)")
        var result = SimCycleResult(key, sub.label)
        val slotHint = sub.slotIndex.takeIf { it >= 0 } ?: prefs.lastSlot(key)
        val method = sim.resolve(sub, config.method)
        onProgress("${sub.label}: attivazione")

        var registeredAt: Long? = null
        val firstEnableAt = AppClock.now()
        val attemptsMax = config.retries + 1
        for (attempt in 1..attemptsMax) {
            result = result.copy(attempts = attempt)
            val enableStart = AppClock.now()
            // Persistenza PRIMA dell'azione + watchdog
            save(state!!.copy(phase = "attivazione ${sub.label}",
                leftOnKeys = (state!!.leftOnKeys + key).distinct(), enabledAt = enableStart))
            AlarmScheduler.scheduleSafety(context, enableStart + config.maxPerSimMs())

            val op = sim.setEnabled(sub, true, method)
            if (!op.ok) {
                result = result.copy(error = "attivazione: ${op.error}")
                continue
            }
            val timeout = config.registrationTimeoutSec * 1000L
            val active = sim.waitFor(Target.ACTIVE, key, method, timeout, slotHint)
            result = result.copy(activated = active.verified)
            if (!active.verified) {
                result = result.copy(error = "attivazione non verificata: ${active.summary()}")
                if (attempt < attemptsMax) disableAndVerify(key, config.method, slotHint)
                continue
            }
            onProgress("${sub.label}: attesa registrazione rete")
            val remaining = (enableStart + timeout - AppClock.now()).coerceAtLeast(15_000)
            val reg = sim.waitFor(Target.REGISTERED, key, method, remaining, slotHint)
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

    /**
     * Spegne e verifica; un secondo tentativo se la prima verifica fallisce (in AUTO con il metodo
     * alternativo). La chiave lascia l'insieme delle SIM accese SOLO dopo la propria verifica; il
     * watchdog viene annullato solo quando l'insieme è vuoto.
     */
    private suspend fun disableAndVerify(key: String, requested: ControlMethod, slotHint: Int?): Boolean {
        var tried: ControlMethod? = null
        repeat(2) { attempt ->
            val sub = sim.findByKey(key)
            val hint = slotHint?.takeIf { it >= 0 } ?: sub?.slotIndex?.takeIf { it >= 0 } ?: prefs.lastSlot(key)
            var method = requested
            if (sub != null) {
                method = if (attempt == 0 || requested != ControlMethod.AUTO) sim.resolve(sub, requested)
                else sim.alternative(sub, tried ?: sim.resolve(sub, requested)) ?: sim.resolve(sub, requested)
                tried = method
                val op = sim.setEnabled(sub, false, method)
                if (!op.ok) EventLog.log("cycle", "Disattivazione tentativo ${attempt + 1} (${method.label}) fallita: ${op.error}")
            }
            val v = sim.waitFor(Target.DISABLED, key, method, 60_000, hint)
            if (v.verified) {
                if (sub != null && method != ControlMethod.AUTO) sim.rememberOffMethod(key, method)
                val remaining = state!!.leftOnKeys - key
                save(state!!.copy(leftOnKeys = remaining, enabledAt = if (remaining.isEmpty()) null else state!!.enabledAt))
                if (remaining.isEmpty()) AlarmScheduler.cancelSafety(context)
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
     * Recupero (watchdog, riavvio, crash, force-stop, motore tornato disponibile): spegne in
     * sicurezza TUTTE le SIM lasciate accese e chiude lo stato. Finché resta una SIM accesa
     * ripianifica un nuovo tentativo: ogni 15 minuti per 8 volte, poi ogni ora (mai abbandonato).
     */
    suspend fun recover(reason: String): String {
        val s = CycleState.fromJson(prefs.cycleStateJson) ?: return "nessun ciclo da recuperare"
        if (!s.needsRecovery) return "ultimo ciclo già terminato"
        state = s
        EventLog.log("recover", "Recupero ($reason): ${s.leftOnKeys.size} SIM da spegnere, ciclo ${if (s.finished) "terminato" else "interrotto in fase ${s.phase}"}")
        if (s.leftOnKeys.isEmpty()) {
            finish("interrotto ($reason) — nessuna SIM lasciata accesa dal ciclo")
            return "chiuso senza azioni"
        }
        if (!awaitEngine(ENGINE_WAIT_MS)) {
            val attempt = s.safetyAttempts + 1
            save(s.copy(safetyAttempts = attempt))
            scheduleRetry(attempt)
            if (attempt == 1 || attempt == MAX_FAST_ATTEMPTS) Notifier.alert(context, Notifier.ID_ENGINE, "SIM forse rimasta attiva",
                "Un ciclo ha lasciato ${s.leftOnKeys.size} SIM accesa/e e Shizuku non è attivo. Riavvia Shizuku: " +
                    "lo spegnimento verrà completato automaticamente.")
            return "motore non disponibile: nuovo tentativo pianificato"
        }
        val stillOn = mutableListOf<String>()
        for (key in s.leftOnKeys) if (!disableAndVerify(key, s.config.method, null)) stillOn += key
        if (!state!!.finished) {
            finish("interrotto ($reason) — SIM accese dal ciclo: ${s.leftOnKeys.size}, spente e verificate: ${s.leftOnKeys.size - stillOn.size}",
                notifyReport = true)
        }
        if (stillOn.isEmpty()) {
            save(state!!.copy(safetyAttempts = 0))
            AlarmScheduler.cancelSafety(context)
            EventLog.log("recover", "Tutte le SIM lasciate accese ora spente e verificate")
            return "SIM spente in sicurezza"
        }
        val attempt = state!!.safetyAttempts + 1
        save(state!!.copy(safetyAttempts = attempt))
        scheduleRetry(attempt)
        if (attempt == MAX_FAST_ATTEMPTS) Notifier.alert(context, Notifier.ID_ENGINE, "SIM ancora accesa",
            "Dopo $attempt tentativi ${stillOn.size} SIM risultano ancora attive. Nuovi tentativi ogni ora; " +
                "spegnile dal SIM Manager se necessario e controlla la diagnostica.")
        return "spegnimento non verificato per ${stillOn.size} SIM (tentativo $attempt)"
    }

    /** Watchdog: 15 minuti per i primi [MAX_FAST_ATTEMPTS] tentativi, poi ogni ora. */
    private fun scheduleRetry(attempt: Int) {
        val delay = if (attempt < MAX_FAST_ATTEMPTS) SAFETY_RETRY_MS else SAFETY_RETRY_SLOW_MS
        AlarmScheduler.scheduleSafety(context, AppClock.now() + delay)
    }

    companion object {
        const val MAX_FAST_ATTEMPTS = 8
        const val SAFETY_RETRY_MS = 15 * 60_000L
        const val SAFETY_RETRY_SLOW_MS = 60 * 60_000L
        const val ENGINE_WAIT_MS = 60_000L
    }
}
