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

    /** Risolve il metodo AUTO in base al tipo di SIM e alle capacità del modem. */
    fun resolve(sub: SubscriptionSnapshot, method: ControlMethod): ControlMethod = when {
        method != ControlMethod.AUTO -> method
        sub.isEmbedded -> ControlMethod.ESIM_SWITCH
        canDisablePhysical == false -> ControlMethod.SIM_POWER
        else -> ControlMethod.UICC_APPS
    }

    suspend fun subscriptions(): SubscriptionsResult = withContext(io) {
        val res = SimJson.parseSubscriptions(svc().subscriptions)
        res.subscriptions.forEach { prefs.rememberSlot(it.key, it.slotIndex) }
        canDisablePhysical = res.canDisablePhysicalSubscription
        res
    }

    suspend fun serviceState(slot: Int): ServiceStateSnapshot? = withContext(io) {
        if (slot < 0) null else runCatching { SimJson.parseServiceState(svc().getServiceState(slot)) }.getOrNull()
    }

    suspend fun findByKey(key: String): SubscriptionSnapshot? =
        subscriptions().subscriptions.firstOrNull { it.key == key }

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

    suspend fun setEnabled(sub: SubscriptionSnapshot, enabled: Boolean, requested: ControlMethod): OpResult =
        withContext(io) {
            val s = svc()
            val method = resolve(sub, requested)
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
                    val (pi, deferred) = EuiccResultReceiver.newRequest(context)
                    val op = SimJson.parseOp(s.switchEsimProfile(cardId, if (enabled) sub.subId else -1, port, pi))
                    if (!op.ok) op else {
                        val r = withTimeoutOrNull(90_000) { deferred.await() }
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

    suspend fun observe(key: String, slotHint: Int?): Observation {
        val sub = findByKey(key)
        val slot = sub?.slotIndex?.takeIf { it >= 0 } ?: slotHint ?: prefs.lastSlot(key)
        return Observation(sub, slot?.let { serviceState(it) })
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
            val obs = runCatching { observe(key, slotHint) }.getOrElse { Observation(null, null) }
            last = StateVerifier.evaluate(target, obs, method)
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
