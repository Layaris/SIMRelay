package com.simrelay.poc.sim

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.esim.EuiccResultReceiver
import com.simrelay.privileged.OpResult
import com.simrelay.privileged.PrivilegedClient
import com.simrelay.privileged.ServiceStateSnapshot
import com.simrelay.privileged.SimJson
import com.simrelay.privileged.SubscriptionSnapshot
import com.simrelay.privileged.SubscriptionsResult
import com.simrelay.poc.core.AppClock
import com.simrelay.privileged.IPrivilegedService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Operazioni SIM ad alto livello: esegue l'azione tramite il servizio privilegiato e
 * verifica lo stato reale del dispositivo.
 */
class SimController(
    private val context: Context,
    /** Fornitore del servizio privilegiato (Shizuku in produzione, finto nei test). */
    private val serviceProvider: suspend () -> IPrivilegedService = { PrivilegedClient.get(context).await() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {

    private val prefs = Prefs(context)

    /** Ultimo valore noto di canDisablePhysicalSubscription (null = sconosciuto). */
    @Volatile var canDisablePhysical: Boolean? = null
        private set

    private suspend fun svc() = serviceProvider()

    /**
     * Risolve il metodo AUTO. Priorità: il metodo con cui la SIM è stata spenta l'ultima volta
     * (una SIM spenta via alimentazione si riaccende solo via alimentazione), poi tipo di SIM e
     * capacità del modem.
     */
    fun resolve(sub: SubscriptionSnapshot, method: ControlMethod): ControlMethod = when {
        method != ControlMethod.AUTO -> method
        else -> prefs.offMethod(sub.key)
            ?.let { runCatching { ControlMethod.valueOf(it) }.getOrNull() }
            ?.takeIf { it != ControlMethod.AUTO && (it != ControlMethod.ESIM_SWITCH || sub.isEmbedded) }
            ?: when {
                sub.isEmbedded -> ControlMethod.ESIM_SWITCH
                canDisablePhysical == false -> ControlMethod.SIM_POWER
                else -> ControlMethod.UICC_APPS
            }
    }

    /** Metodo alternativo da provare in AUTO quando il primo non è verificato (null = nessuno). */
    fun alternative(sub: SubscriptionSnapshot, tried: ControlMethod): ControlMethod? = when {
        sub.isEmbedded -> if (tried == ControlMethod.ESIM_SWITCH) ControlMethod.UICC_APPS else null
        tried == ControlMethod.UICC_APPS -> ControlMethod.SIM_POWER
        tried == ControlMethod.SIM_POWER -> ControlMethod.UICC_APPS
        else -> null
    }

    /** Registra il metodo che ha spento (verificato) la SIM, per riaccenderla con lo stesso. */
    fun rememberOffMethod(key: String, method: ControlMethod) = prefs.rememberOffMethod(key, method.name)

    suspend fun subscriptions(): SubscriptionsResult = withContext(io) {
        val res = SimJson.parseSubscriptions(svc().subscriptions)
        res.subscriptions.forEach { prefs.rememberSlot(it.key, it.slotIndex) }
        canDisablePhysical = res.canDisablePhysicalSubscription
        res
    }

    suspend fun serviceState(slot: Int): ServiceStateSnapshot? = withContext(io) {
        if (slot < 0) null else runCatching { SimJson.parseServiceState(svc().getServiceState(slot)) }.getOrNull()
    }

    suspend fun findByKey(key: String): SubscriptionSnapshot? = pick(subscriptions().subscriptions, key)

    /**
     * La stessa SIM (stessa chiave/ICCID) può comparire più volte nell'elenco completo di Android
     * (voci obsolete dopo reinserimento o riscaricamento del profilo). Si sceglie la voce attiva,
     * poi quella disponibile: prima si prendeva la prima trovata, anche se obsoleta.
     */
    fun pick(list: List<SubscriptionSnapshot>, key: String): SubscriptionSnapshot? =
        list.filter { it.key == key }.maxWithOrNull(compareBy({ it.inActive }, { it.inAvailable }, { it.slotIndex >= 0 }))

    /** Subscription id visibili a un'app ordinaria con READ_PHONE_STATE (senza privilegi). */
    @SuppressLint("MissingPermission")
    fun subIdsVisibleWithoutPrivileges(): Set<Int>? {
        if (context.checkSelfPermission(android.Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return null
        val sm = context.getSystemService(SubscriptionManager::class.java)
        return sm.activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }.toSet()
    }

    /** Metodi applicabili a una SIM. */
    fun methodsFor(sub: SubscriptionSnapshot): List<ControlMethod> =
        if (sub.isEmbedded) listOf(ControlMethod.AUTO, ControlMethod.UICC_APPS, ControlMethod.ESIM_SWITCH, ControlMethod.SIM_POWER)
        else listOf(ControlMethod.AUTO, ControlMethod.UICC_APPS, ControlMethod.SIM_POWER)

    /**
     * Livelli da riattivare, nell'ordine: alimentazione → profilo eSIM → applicazioni UICC.
     * Una SIM può essere spenta su più livelli (es. UICC disabilitate da un primo tentativo e poi
     * alimentazione spenta dal metodo alternativo, oppure dal SIM Manager): riattivare solo il
     * metodo memorizzato la lascerebbe spenta per sempre.
     */
    fun enableLayers(sub: SubscriptionSnapshot, method: ControlMethod): List<ControlMethod> = buildList {
        if (method == ControlMethod.SIM_POWER || (!sub.isEmbedded && sub.slotIndex < 0)) add(ControlMethod.SIM_POWER)
        if (method == ControlMethod.ESIM_SWITCH || (sub.isEmbedded && sub.slotIndex < 0)) add(ControlMethod.ESIM_SWITCH)
        if (method == ControlMethod.UICC_APPS || sub.uiccAppsEnabled == false) add(ControlMethod.UICC_APPS)
    }

    suspend fun setEnabled(sub: SubscriptionSnapshot, enabled: Boolean, requested: ControlMethod): OpResult {
        val method = resolve(sub, requested)
        if (!enabled) return apply(sub, false, method, requested)
        var primary: OpResult? = null
        for (m in enableLayers(sub, method)) {
            val r = apply(sub, true, m, if (m == method) requested else m)
            if (m == method) {
                primary = r
                if (!r.ok) return r // il metodo richiesto è fallito: nessun altro livello
            } else if (!r.ok) EventLog.log("action", "Riattivazione livello aggiuntivo ${m.label} non riuscita: ${r.error}")
        }
        return primary ?: OpResult(false, null, "metodo ${method.label} non applicabile", "")
    }

    private suspend fun apply(sub: SubscriptionSnapshot, enabled: Boolean, method: ControlMethod, requested: ControlMethod): OpResult =
        withContext(io) {
            val s = svc()
            EventLog.log("action", "${if (enabled) "Attivazione" else "Disattivazione"} ${sub.label} via ${method.label}" +
                if (requested == ControlMethod.AUTO) " (automatico)" else "",
                JSONObject().put("key", sub.key).put("subId", sub.subId).put("method", method.name))
            if (method == ControlMethod.UICC_APPS && !sub.isEmbedded && canDisablePhysical == false) {
                EventLog.log("action", "Attenzione: il modem dichiara di NON supportare lo spegnimento dinamico " +
                    "delle SIM fisiche (canDisablePhysicalSubscription=false): probabile nessun effetto reale")
            }
            val result = when (method) {
                ControlMethod.AUTO -> error("metodo AUTO non risolto")
                ControlMethod.UICC_APPS -> SimJson.parseOp(s.setUiccApplicationsEnabled(sub.subId, enabled))

                ControlMethod.SIM_POWER -> {
                    val slot = sub.slotIndex.takeIf { it >= 0 } ?: prefs.lastSlot(sub.key)
                        ?: return@withContext OpResult(false, null, "Slot della SIM sconosciuto", "")
                    SimJson.parseOp(s.setSimPowerState(slot, if (enabled) 1 else 0))
                }

                ControlMethod.ESIM_SWITCH -> {
                    if (!sub.isEmbedded) return@withContext OpResult(false, null, "Metodo valido solo per eSIM", "")
                    val cardId = sub.cardId ?: return@withContext OpResult(false, null, "cardId eSIM sconosciuto", "")
                    val port = choosePort(sub, enabled)
                    val (req, pi, deferred) = EuiccResultReceiver.newRequest(context)
                    val op = SimJson.parseOp(s.switchEsimProfile(cardId, if (enabled) sub.subId else -1, port, pi))
                    if (!op.ok) { EuiccResultReceiver.cancel(req); op } else {
                        val r = withTimeoutOrNull(90_000) { deferred.await() }
                        if (r == null) EuiccResultReceiver.cancel(req)
                        when {
                            r == null -> OpResult(false, op.method, "Nessun esito dall'eUICC entro 90 s", op.raw)
                            !r.ok -> OpResult(false, op.method, "eUICC: ${r.label()}", op.raw)
                            else -> op
                        }
                    }
                }
            }
            EventLog.log("action", "Esito chiamata: ${if (result.ok) "ok (da verificare)" else "errore: ${result.error}"}",
                JSONObject().put("key", sub.key).put("method", result.method))
            result
        }

    /** Porta eUICC: quella attuale se nota, altrimenti la prima porta inattiva dell'eUICC (MEP). */
    private suspend fun choosePort(sub: SubscriptionSnapshot, enabling: Boolean): Int {
        sub.portIndex?.takeIf { it >= 0 }?.let { return it }
        if (!enabling) return 0
        return runCatching {
            val o = JSONObject(svc().uiccInfo)
            val slots = o.getJSONArray("slots")
            for (i in 0 until slots.length()) {
                val slot = slots.getJSONObject(i)
                if (slot.optBoolean("isEuicc")) {
                    val ports = slot.getJSONArray("ports")
                    for (p in 0 until ports.length()) {
                        val port = ports.getJSONObject(p)
                        if (!port.optBoolean("active")) return@runCatching port.optInt("portIndex", 0)
                    }
                }
            }
            0
        }.getOrDefault(0)
    }

    /**
     * Stato reale di una SIM. Distingue "stato di rete non disponibile" (legittimo: Android 11-14
     * senza subscription attiva nello slot) da "lettura fallita" ([Observation.readError]).
     * Uno slot -1 (SIM spenta) non sostituisce lo slot memorizzato.
     */
    suspend fun observe(key: String, slotHint: Int?): Observation = withContext(io) {
        val subs = SimJson.parseSubscriptions(svc().subscriptions) // eccezione = lettura fallita
        subs.subscriptions.forEach { prefs.rememberSlot(it.key, it.slotIndex) }
        canDisablePhysical = subs.canDisablePhysicalSubscription
        val sub = pick(subs.subscriptions, key)
        val slot = sub?.slotIndex?.takeIf { it >= 0 } ?: slotHint?.takeIf { it >= 0 } ?: prefs.lastSlot(key)
        if (slot == null) return@withContext Observation(sub, null)
        val json = JSONObject(svc().getServiceState(slot))
        if (!json.optBoolean("ok")) {
            return@withContext Observation(sub, null, readError = "stato di rete: ${json.optString("error")}")
        }
        val ss = if (json.isNull("serviceState")) null else SimJson.parseServiceState(json.toString())
        Observation(sub, ss)
    }

    /**
     * Attende che lo stato reale raggiunga [target] entro [timeoutMs], con polling limitato
     * alla durata dell'attesa (nessun polling permanente).
     */
    suspend fun waitFor(
        target: Target,
        key: String,
        method: ControlMethod,
        timeoutMs: Long,
        slotHint: Int? = null,
        pollMs: Long = 2_000,
        onTick: (Verdict) -> Unit = {},
    ): Verdict {
        val deadline = AppClock.now() + timeoutMs
        var last: Verdict
        while (true) {
            val obs = try {
                observe(key, slotHint)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Observation(null, null, readError = "${e.javaClass.simpleName}: ${e.message}")
            }
            // In AUTO si valuta con il metodo effettivo (es. controllo del flag UICC se usato)
            val effective = if (method == ControlMethod.AUTO && obs.sub != null) resolve(obs.sub, method) else method
            last = StateVerifier.evaluate(target, obs, effective)
            onTick(last)
            if (last.verified || AppClock.now() >= deadline) break
            delay(pollMs)
        }
        EventLog.log("verify", last.summary(), JSONObject().put("key", key).put("verified", last.verified))
        return last
    }

    suspend fun setAirplaneMode(enabled: Boolean): OpResult = withContext(io) {
        EventLog.log("action", "Modalità aereo → ${if (enabled) "ON" else "OFF"}")
        SimJson.parseOp(svc().setAirplaneMode(enabled))
    }

    suspend fun airplaneMode(): Boolean? = withContext(io) {
        runCatching { JSONObject(svc().airplaneMode).takeIf { it.optBoolean("ok") }?.optBoolean("enabled") }.getOrNull()
    }

    suspend fun raw(block: suspend (IPrivilegedService) -> String): String =
        withContext(io) { block(svc()) }
}
