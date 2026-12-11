package com.simrelay.poc.diag

import android.content.Context
import android.os.Build
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import com.simrelay.poc.sim.Verdict
import com.simrelay.privileged.OpResult
import com.simrelay.privileged.EngineStatus
import com.simrelay.privileged.PrivilegedClient
import com.simrelay.privileged.Sanitizer
import com.simrelay.privileged.ServiceStateSnapshot
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Collaudo automatico eseguito interamente sul telefono, senza computer. Generico: non presume
 * modello, produttore, numero di SIM o tipo (fisica/eSIM). Produce un report testuale sanitizzato
 * da condividere (Telegram, email...), con una tabella "metodo × SIM: funziona / non funziona".
 *
 * Test attivi opzionali: per ogni SIM e ogni metodo applicabile, cambia lo stato (spegne se accesa,
 * accende se spenta), verifica lo stato reale, poi RIPRISTINA sempre lo stato iniziale.
 */
class SelfTest(
    private val context: Context,
    private val sim: SimController = SimController(context),
    private val engineStatus: () -> EngineStatus = { PrivilegedClient.get(context).refreshStatus() },
) {
    data class Options(val toggles: Boolean, val airplane: Boolean, val offTimeoutSec: Int = 90, val onTimeoutSec: Int = 180)

    private val sb = StringBuilder()
    private val summary = mutableListOf<String>()
    private fun line(s: String = "") { sb.appendLine(s) }

    suspend fun run(opt: Options, progress: (String) -> Unit): String {
        running = true
        try {
            return runInternal(opt, progress)
        } finally {
            running = false
        }
    }

    private suspend fun runInternal(opt: Options, progress: (String) -> Unit): String {
        val t0 = AppClock.now()
        line("# SIM Relay — collaudo automatico")
        line("Data: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT).format(Date())}")
        line("App: ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}")
        line("Test attivi: spegnimento/accensione=${opt.toggles}, modalità aereo=${opt.airplane}")
        line()
        progress("Dispositivo e permessi")
        line("## Dispositivo")
        line("- Produttore/modello: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        line("- Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}), patch ${Build.VERSION.SECURITY_PATCH}")
        line("- Build: ${Sanitizer.sanitize(Build.DISPLAY)}")
        line()
        line("## Permessi")
        Diagnostics.permissionStatus(context).forEach { (k, v) -> line("- $k: ${if (v) "sì" else "NO"}") }
        line()

        val client = PrivilegedClient.get(context)
        val status = engineStatus()
        line("## Motore privilegiato (Shizuku)")
        line("- Versione Shizuku: ${client.shizukuVersionName() ?: "non installato"}")
        line("- Stato: $status, uid server: ${client.serverUid() ?: "n/d"}")
        if (status != EngineStatus.READY) {
            line()
            line("Shizuku non pronto: test SIM non eseguibili. Avvia Shizuku (Debug wireless) e concedi il permesso, poi ripeti.")
            summary += "Motore privilegiato NON pronto ($status)"
            return finish(t0)
        }
        progress("Collegamento al servizio privilegiato")
        val identity = runCatching { JSONObject(sim.raw { it.identity }) }.getOrElse {
            line("- Collegamento al servizio FALLITO: ${it.message}")
            summary += "Servizio privilegiato non avviato"
            return finish(t0)
        }
        line("- Servizio privilegiato: uid ${identity.optInt("uid")} (2000 = shell), SDK ${identity.optInt("sdk")}")
        runCatching { JSONObject(sim.raw { it.deviceInfo }) }.getOrNull()?.let { d ->
            d.optString("ro.build.version.oneui").takeIf { it.isNotBlank() }?.toIntOrNull()?.let {
                line("- One UI: ${it / 10000}.${(it % 10000) / 100}")
            }
            d.optString("gsm.version.baseband").takeIf { it.isNotBlank() }?.let { line("- Baseband: $it") }
            d.optString("ro.csc.sales_code").takeIf { it.isNotBlank() }?.let { line("- CSC: $it") }
        }
        line()

        progress("Lettura SIM")
        val subs = runCatching { sim.subscriptions() }.getOrElse {
            line("Lettura delle SIM FALLITA: ${it.message}")
            summary += "Lettura SIM fallita"
            return finish(t0)
        }
        val available = subs.subscriptions.filter { it.inAvailable }
        line("## SIM")
        line("- Note al sistema: ${subs.subscriptions.size}, disponibili: ${available.size}, attive: ${available.count { it.inActive }}")
        line("- Spegnimento dinamico SIM fisiche supportato dal modem: ${subs.canDisablePhysicalSubscription ?: "sconosciuto"}")
        summary += "canDisablePhysicalSubscription = ${subs.canDisablePhysicalSubscription ?: "sconosciuto"}"
        for (s in available) {
            val ss = sim.serviceState(s.slotIndex)
            line("- ${s.label} [${s.typeLabel}] chiave ${s.key}: slot ${s.slotIndex}, porta ${s.portIndex}, attiva ${s.inActive}, " +
                "UICC ${s.uiccAppsEnabled}, registrata ${ss?.registeredCellular}, voce ${ServiceStateSnapshot.voiceStateLabel(ss?.voiceState)}, " +
                "operatore ${s.carrierName ?: "?"}, paese ${s.countryIso ?: "?"}")
        }
        runCatching { JSONObject(sim.raw { it.uiccInfo }) }.getOrNull()?.let { u ->
            val cards = u.optJSONArray("cards")
            for (i in 0 until (cards?.length() ?: 0)) {
                val c = cards!!.getJSONObject(i)
                line("- Card ${c.opt("cardId")}: eUICC ${c.opt("isEuicc")}, MEP ${c.opt("mepSupported")}, slot fisico ${c.opt("physicalSlot")}")
            }
        }
        line()

        if (opt.toggles) {
            line("## Test spegnimento/accensione (stato reale verificato, poi ripristino)")
            for (s in available) {
                for (method in sim.methodsFor(s).filter { it != ControlMethod.AUTO }) {
                    progress("${s.label}: ${method.label}")
                    testToggle(s.key, s.label, s.typeLabel, method, opt)
                }
            }
            line()
        }

        if (opt.airplane) {
            progress("Modalità aereo")
            line("## Modalità aereo")
            val before = sim.airplaneMode()
            val onOk = runCatching { sim.setAirplaneMode(true); waitRadioOff(available.map { it.slotIndex }) }.getOrDefault(false)
            withContext(NonCancellable) { if (before != true) sim.setAirplaneMode(false) }
            line("- Aereo ON: radio spenta su tutte le SIM = $onOk; stato iniziale ripristinato (${before ?: "?"})")
            summary += "Modalità aereo: ${if (onOk) "funziona" else "NON verificata"}"
            line()
        }
        return finish(t0)
    }

    private suspend fun waitRadioOff(slots: List<Int>): Boolean {
        val end = AppClock.now() + 60_000
        while (AppClock.now() < end) {
            val states = slots.filter { it >= 0 }.map { sim.serviceState(it) }
            if (states.all { it == null || !it.registeredCellular }) return true
            kotlinx.coroutines.delay(3_000)
        }
        return false
    }

    /** Cambia lo stato della SIM con [method], verifica, poi ripristina lo stato iniziale. */
    private suspend fun testToggle(key: String, label: String, type: String, method: ControlMethod, opt: Options) {
        val sub = sim.findByKey(key) ?: return
        val wasActive = sub.inActive
        val slot = sub.slotIndex.takeIf { it >= 0 }
        val start = AppClock.now()
        val firstTarget = if (wasActive) Target.DISABLED else Target.REGISTERED
        var firstOp: OpResult? = null
        var first: Verdict? = null
        var firstSec = 0L
        val restore: Verdict?
        val prefs = Prefs(context)
        // Persistito PRIMA di toccare la SIM + watchdog: se il processo viene ucciso durante il
        // collaudo, il recupero (watchdog, riavvio, ritorno di Shizuku) ripristina lo stato iniziale.
        prefs.putSelfTestPending(key, wasActive, method.name)
        AlarmScheduler.scheduleSafety(context, AppClock.now() + RECOVERY_DELAY_MS)
        try {
            firstOp = sim.setEnabled(sub, !wasActive, method)
            first = if (!firstOp.ok) null
            else sim.waitFor(firstTarget, key, method, (if (wasActive) opt.offTimeoutSec else opt.onTimeoutSec) * 1000L, slot)
            firstSec = (AppClock.now() - start) / 1000
        } finally {
            // Ripristino SEMPRE, anche se il primo passo non è verificato (es. flag UICC cambiato ma
            // modem invariato), fallisce con un'eccezione o il collaudo viene interrotto (uscita
            // dall'app durante l'attesa): prima la cancellazione saltava il ripristino.
            restore = withContext(NonCancellable) {
                runCatching {
                    val cur = sim.findByKey(key) ?: sub
                    val op = sim.setEnabled(cur, wasActive, method)
                    if (!op.ok) null
                    else sim.waitFor(if (wasActive) Target.REGISTERED else Target.DISABLED, key, method,
                        (if (wasActive) opt.onTimeoutSec else opt.offTimeoutSec) * 1000L, slot)
                }.getOrNull()
            }
            if (restore?.verified == true) prefs.removeSelfTestPending(key)
            else EventLog.log("selftest", "$label: ripristino non verificato, verrà ritentato dal recupero automatico")
        }
        val op1 = checkNotNull(firstOp)
        val action = if (wasActive) "spegnimento" else "accensione"
        val result = when {
            !op1.ok -> "ERRORE comando: ${op1.error}"
            first?.verified == true -> "FUNZIONA in ${firstSec}s"
            else -> "NON eseguito dal modem (comando ok, stato invariato)"
        }
        line("- $label [$type] · ${method.label} · $action: $result; ripristino: ${if (restore?.verified == true) "ok" else "NON verificato"}")
        first?.let { line("    ${it.summary()}") }
        summary += "$label [$type] ${method.label}: ${if (first?.verified == true) "funziona" else "non funziona"}" +
            if (restore?.verified != true) " — ATTENZIONE ripristino non verificato" else ""
        EventLog.log("selftest", "$label ${method.label} $action: $result")
    }

    private fun finish(t0: Long): String {
        val recentErrors = EventLog.read(200).filter { it.type in setOf("service", "recover", "boot") }.takeLast(15)
        line("## Eventi recenti (servizio, recupero, avvio)")
        recentErrors.forEach { line("- [${it.type}] ${it.message}") }
        line()
        line("Durata collaudo: ${(AppClock.now() - t0) / 1000}s")
        val head = StringBuilder()
        head.appendLine("=== RIEPILOGO ===")
        summary.forEach { head.appendLine("• $it") }
        head.appendLine()
        return Sanitizer.sanitize(head.toString() + sb.toString())
    }

    companion object {
        /** true mentre un collaudo è in corso in questo processo (il recupero non deve interferire). */
        @Volatile var running = false
            private set

        const val RECOVERY_DELAY_MS = 15 * 60_000L

        /**
         * Ripristina lo stato iniziale delle SIM lasciate a metà da un collaudo interrotto (processo
         * ucciso, ripristino non verificato). Restituisce true se non resta nulla da ripristinare.
         */
        suspend fun recoverPending(context: Context, sim: SimController = SimController(context)): Boolean {
            val prefs = Prefs(context)
            val pending = prefs.selfTestPending()
            if (pending.isEmpty()) return true
            if (running) return false // collaudo in corso: se ne occupa il collaudo stesso
            for ((key, v) in pending) {
                val (restoreActive, methodName) = v
                val method = runCatching { ControlMethod.valueOf(methodName) }.getOrDefault(ControlMethod.AUTO)
                val sub = sim.findByKey(key)
                if (sub == null) {
                    // SIM non più elencata (rimossa): non può essere accesa, niente da ripristinare.
                    EventLog.log("recover", "Collaudo interrotto: SIM non più presente, ripristino annullato")
                    prefs.removeSelfTestPending(key)
                    continue
                }
                if (sub.inActive != restoreActive) {
                    EventLog.log("recover", "Collaudo interrotto: ripristino ${sub.label} → ${if (restoreActive) "accesa" else "spenta"} via ${method.label}")
                    val op = sim.setEnabled(sub, restoreActive, method)
                    if (!op.ok) continue
                }
                val target = if (restoreActive) Target.ACTIVE else Target.DISABLED
                val v2 = sim.waitFor(target, key, method, if (restoreActive) 180_000 else 90_000, sub.slotIndex.takeIf { it >= 0 })
                if (v2.verified) {
                    prefs.removeSelfTestPending(key)
                    EventLog.log("recover", "Collaudo interrotto: stato iniziale di ${sub.label} ripristinato e verificato")
                }
            }
            return prefs.selfTestPending().isEmpty()
        }
    }
}
