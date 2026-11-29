package com.simrelay.poc.fake

import android.app.PendingIntent
import com.simrelay.poc.core.AppClock
import com.simrelay.poc.esim.EuiccResultReceiver
import com.simrelay.privileged.IPrivilegedService
import com.simrelay.privileged.Sanitizer
import org.json.JSONArray
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf

/** SIM simulata: stato UICC/profilo e tempi di registrazione controllabili dal test. */
class FakeSim(
    val subId: Int,
    val iccid: String,
    val label: String,
    val carrier: String = "Operatore $subId",
    val embedded: Boolean = false,
    val cardId: Int = if (embedded) 2 else 1,
    /** Slot logico quando attiva. */
    val homeSlot: Int,
    /** Porta eUICC quando attiva (eSIM). */
    var port: Int = 0,
    var uiccEnabled: Boolean = false,
    /** Solo eSIM: profilo abilitato sull'eUICC. */
    var profileEnabled: Boolean = true,
    var registrationDelayMs: Long = 15_000,
    var neverRegisters: Boolean = false,
    /** Ogni comando di spegnimento (UICC, alimentazione, profilo) risponde "ok" ma lo stato non cambia. */
    var ignoreDisable: Boolean = false,
    /** Il modem ignora solo il flag UICC (come l'emulatore): conta solo l'alimentazione. */
    var uiccIgnored: Boolean = false,
    /** Il comando di accensione genera un'eccezione (es. binder morto). */
    var throwOnEnable: Boolean = false,
) {
    var activeSince: Long? = null
    /** Il modem ignora il flag UICC (vedi canDisablePhysical): la SIM resta attiva. */
    var ignoreUiccFlag: Boolean = false
    /** Solo SIM fisica: card spenta con setSimPowerState (la SIM risulta assente). */
    var poweredDown: Boolean = false
    val key: String get() = Sanitizer.stableKey(iccid, "sub:$subId")
    val active: Boolean get() = (uiccEnabled || ignoreUiccFlag) && profileEnabled && !poweredDown
    val currentSlot: Int get() = if ((embedded && !profileEnabled) || poweredDown) -1 else homeSlot
    fun registered(now: Long) = active && !neverRegisters && (activeSince?.let { now - it >= registrationDelayMs } ?: false)

    fun updateActivity(wasActive: Boolean) {
        if (active && !wasActive) activeSince = AppClock.now()
        if (!active) activeSince = null
    }
}

/**
 * Implementazione finta del servizio privilegiato: produce lo stesso formato JSON del servizio
 * reale, così nei test viene esercitato tutto il percorso dell'app (parsing, verifica, ciclo).
 */
class FakePrivilegedService(val sims: MutableList<FakeSim>) : IPrivilegedService.Stub() {

    /** Registro delle operazioni ricevute, per le asserzioni. */
    val calls = mutableListOf<String>()

    /** Numero massimo di SIM attive contemporaneamente osservato. */
    var maxSimultaneousActive = sims.count { it.active }
        private set

    private fun track() {
        maxSimultaneousActive = maxOf(maxSimultaneousActive, sims.count { it.active })
    }

    /** Emula Android 11-14: stato di rete leggibile solo con una subscription attiva nello slot. */
    var legacyServiceState = false

    /** Esito restituito dall'eUICC simulato (0 = OK, 2 = errore). null = nessuna risposta. */
    var euiccResultCode: Int? = 0

    var defaultDataSubId: Int = -1

    /** Supporto del modem allo spegnimento dinamico delle SIM fisiche. */
    var canDisablePhysical: Boolean = true

    private fun ok(method: String) = JSONObject().put("ok", true).put("method", method).toString()
    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg).toString()

    override fun destroy() {}

    override fun setKeySecret(secretHex: String?) {}

    /** Simula letture fallite (servizio privilegiato non raggiungibile / binder morto). */
    var failReads = false

    override fun getIdentity(): String = JSONObject().put("uid", 2000).put("pid", 1).put("sdk", 36).toString()

    override fun getSubscriptions(): String {
        if (failReads) return err("DeadObjectException: simulato")
        val arr = JSONArray()
        sims.forEach { s ->
            arr.put(JSONObject()
                .put("subId", s.subId).put("key", s.key).put("hasIccid", true)
                .put("slotIndex", s.currentSlot)
                .put("displayName", s.label).put("carrierName", s.carrier)
                .put("countryIso", "it").put("mcc", "222").put("mnc", "01")
                .put("isEmbedded", s.embedded).put("cardId", s.cardId)
                .put("portIndex", if (s.embedded && !s.profileEnabled) -1 else s.port)
                .put("uiccAppsEnabled", s.uiccEnabled)
                .put("isOpportunistic", false)
                .put("inAvailable", true).put("inActive", s.active))
        }
        return JSONObject().put("ok", true).put("subscriptions", arr)
            .put("defaultDataSubId", defaultDataSubId)
            .put("canDisablePhysicalSubscription", canDisablePhysical).toString()
    }

    override fun setUiccApplicationsEnabled(subId: Int, enabled: Boolean): String {
        calls += "uicc:$subId:$enabled"
        val sim = sims.firstOrNull { it.subId == subId } ?: return err("IllegalArgumentException: subId $subId")
        if (enabled && sim.throwOnEnable) throw IllegalStateException("binder simulato non disponibile")
        if (!enabled && sim.ignoreDisable) return ok("ISub.setUiccApplicationsEnabled")
        if (sim.uiccIgnored) {
            sim.uiccEnabled = enabled
            sim.ignoreUiccFlag = true
            return ok("ISub.setUiccApplicationsEnabled")
        }
        // Modem senza supporto (es. emulatore): il flag nel database cambia, il modem no.
        if (!sim.embedded && !canDisablePhysical) {
            sim.uiccEnabled = enabled
            sim.ignoreUiccFlag = true
            return ok("ISub.setUiccApplicationsEnabled")
        }
        val was = sim.active
        sim.uiccEnabled = enabled
        sim.updateActivity(was)
        track()
        return ok("ISub.setUiccApplicationsEnabled")
    }

    override fun setSimPowerState(slotIndex: Int, state: Int): String {
        calls += "power:$slotIndex:$state"
        sims.filter { it.homeSlot == slotIndex && !it.embedded }.forEach { s ->
            if (state == 0 && s.ignoreDisable) return@forEach
            val was = s.active
            s.poweredDown = state == 0
            s.updateActivity(was)
        }
        track()
        return ok("ITelephony.setSimPowerStateForSlot")
    }

    override fun switchEsimProfile(cardId: Int, subId: Int, portIndex: Int, callback: PendingIntent?): String {
        calls += "switch:$cardId:$subId:$portIndex"
        if (subId == -1) {
            sims.filter { it.embedded && it.cardId == cardId && it.port == portIndex && it.profileEnabled }.forEach { s ->
                if (s.ignoreDisable) return@forEach
                val was = s.active
                s.profileEnabled = false
                s.updateActivity(was)
            }
        } else {
            val s = sims.firstOrNull { it.subId == subId && it.embedded } ?: return err("subId sconosciuto")
            val was = s.active
            s.profileEnabled = true
            s.port = portIndex
            s.updateActivity(was)
        }
        track()
        val code = euiccResultCode
        if (callback != null && code != null) {
            val req = EuiccResultReceiver.requestIdOf(shadowOf(callback).savedIntent)
            EuiccResultReceiver.deliver(req, code, if (code == 0) 0 else 10003)
        }
        return JSONObject().put("ok", true).put("method", "IEuiccController.switchToSubscriptionWithPort")
            .put("async", true).toString()
    }

    override fun getServiceState(slotIndex: Int): String {
        if (failReads) return err("DeadObjectException: simulato")
        val now = AppClock.now()
        val sim = sims.firstOrNull { it.active && it.currentSlot == slotIndex }
        val o = JSONObject().put("ok", true).put("slotIndex", slotIndex)
            .put("simState", if (sim != null) 5 else 1)
            .put("subIdForSlot", sim?.subId ?: -1)
        if (legacyServiceState && sim == null) {
            return o.put("serviceState", JSONObject.NULL).put("serviceStateSource", "non disponibile").toString()
        }
        val reg = sim?.registered(now) == true
        val searching = sim != null && !reg
        o.put("serviceState", JSONObject()
            .put("voiceState", if (reg) 0 else 1).put("dataState", if (reg) 0 else 1)
            .put("roaming", false).put("emergencyOnly", false).put("operator", if (reg) sim?.carrier else null)
            .put("nri", JSONArray().put(JSONObject()
                .put("domain", 1).put("transport", 1).put("regState", if (reg) 1 else 2)
                .put("registered", reg).put("searching", searching).put("rat", 13))))
        o.put("signalLevel", if (reg) 3 else 0).put("serviceStateSource", "slot")
        return o.toString()
    }

    override fun setAirplaneMode(enabled: Boolean): String {
        calls += "airplane:$enabled"
        airplane = enabled
        return JSONObject().put("ok", true).put("exitCode", 0).toString()
    }

    var airplane = false

    override fun getAirplaneMode(): String = JSONObject().put("ok", true).put("enabled", airplane).toString()

    override fun getDeviceInfo(): String = JSONObject().put("ok", true)
        .put("ro.product.model", "Simulato").put("ro.build.version.release", "16").toString()

    override fun getUiccInfo(): String {
        val esimPorts = JSONArray()
        for (p in 0..1) {
            esimPorts.put(JSONObject().put("portIndex", p).put("logicalSlotIndex", if (p == 0) 1 else -1)
                .put("active", sims.any { it.embedded && it.profileEnabled && it.port == p }))
        }
        return JSONObject().put("ok", true)
            .put("slots", JSONArray()
                .put(JSONObject().put("physicalSlot", 0).put("isEuicc", false)
                    .put("ports", JSONArray().put(JSONObject().put("portIndex", 0).put("logicalSlotIndex", 0).put("active", true))))
                .put(JSONObject().put("physicalSlot", 1).put("isEuicc", true).put("ports", esimPorts)))
            .put("cards", JSONArray()).toString()
    }

    override fun runDiagnostic(id: String): String = JSONObject().put("ok", true).put("id", id).put("text", "simulato").toString()
}
