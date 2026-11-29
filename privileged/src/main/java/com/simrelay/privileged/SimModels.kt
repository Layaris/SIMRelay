package com.simrelay.privileged

import org.json.JSONArray
import org.json.JSONObject

/** Una subscription come vista dal servizio privilegiato. */
data class SubscriptionSnapshot(
    val subId: Int,
    /** Chiave stabile (hash ICCID). Da preferire al subId che può cambiare. */
    val key: String,
    val hasIccid: Boolean,
    val slotIndex: Int,
    val displayName: String?,
    val carrierName: String?,
    val countryIso: String?,
    val mcc: String?,
    val mnc: String?,
    val isEmbedded: Boolean,
    val cardId: Int?,
    val portIndex: Int?,
    /** null = informazione non disponibile su questo dispositivo. */
    val uiccAppsEnabled: Boolean?,
    val isOpportunistic: Boolean,
    val numberMasked: String?,
    /** SIM fisica presente o profilo eSIM scaricato sull'eUICC. */
    val inAvailable: Boolean,
    /** Subscription attiva (in uso dal modem). */
    val inActive: Boolean,
) {
    val label: String get() = displayName?.takeIf { it.isNotBlank() } ?: carrierName ?: "SIM $subId"
    val typeLabel: String get() = if (isEmbedded) "eSIM" else "SIM fisica"
}

data class SubscriptionsResult(
    val subscriptions: List<SubscriptionSnapshot>,
    val defaultDataSubId: Int?,
    val defaultVoiceSubId: Int?,
    val defaultSmsSubId: Int?,
    /**
     * Il modem supporta lo spegnimento dinamico delle SIM fisiche (toggle "Usa SIM" AOSP).
     * false: setUiccApplicationsEnabled non ha effetto immediato sulle SIM fisiche.
     * null: informazione non disponibile.
     */
    val canDisablePhysicalSubscription: Boolean? = null,
)

data class NetworkReg(
    val domain: Int?,
    val transport: Int?,
    val regState: Int?,
    val registered: Boolean?,
    val searching: Boolean?,
    val rat: Int?,
)

data class ServiceStateSnapshot(
    val slotIndex: Int,
    val simState: Int?,
    val voiceState: Int?,
    val dataState: Int?,
    val roaming: Boolean?,
    val emergencyOnly: Boolean?,
    val operator: String?,
    val nri: List<NetworkReg>,
    val subIdForSlot: Int?,
    val signalLevel: Int?,
) {
    /**
     * Registrata su rete cellulare (trasporto WWAN, CS o PS). Si usano le informazioni di
     * registrazione per trasporto: dataState può risultare IN_SERVICE anche con la sola
     * registrazione IWLAN (chiamate Wi-Fi), che non è registrazione cellulare.
     */
    val registeredCellular: Boolean
        get() = if (nri.isNotEmpty()) nri.any { it.transport == TRANSPORT_WWAN && it.registered == true }
        else voiceState == STATE_IN_SERVICE

    /** Il modem sta cercando la rete per questo slot. */
    val searchingCellular: Boolean
        get() = nri.any { it.transport == TRANSPORT_WWAN && it.searching == true }

    companion object {
        const val TRANSPORT_WWAN = 1
        const val STATE_IN_SERVICE = 0
        const val STATE_OUT_OF_SERVICE = 1
        const val STATE_EMERGENCY_ONLY = 2
        const val STATE_POWER_OFF = 3

        fun voiceStateLabel(state: Int?): String = when (state) {
            STATE_IN_SERVICE -> "in servizio"
            STATE_OUT_OF_SERVICE -> "fuori servizio"
            STATE_EMERGENCY_ONLY -> "solo emergenza"
            STATE_POWER_OFF -> "radio spenta"
            null -> "sconosciuto"
            else -> "stato $state"
        }

        /** TelephonyManager.SIM_STATE_* */
        fun simStateLabel(state: Int?): String = when (state) {
            0 -> "sconosciuto"
            1 -> "assente"
            2 -> "PIN richiesto"
            3 -> "PUK richiesto"
            4 -> "bloccata (rete)"
            5 -> "pronta"
            6 -> "non pronta"
            7 -> "disabilitata permanentemente"
            8 -> "errore card"
            9 -> "restricted carrier"
            10 -> "caricata"
            11 -> "presente"
            null -> "n/d"
            else -> "stato $state"
        }
    }
}

/** Esito di una chiamata al servizio privilegiato. ok = nessuna eccezione, NON stato verificato. */
data class OpResult(val ok: Boolean, val method: String?, val error: String?, val raw: String)

object SimJson {

    fun parseOp(json: String): OpResult {
        val o = JSONObject(json)
        return OpResult(
            ok = o.optBoolean("ok", false),
            method = o.optStringOrNull("method"),
            error = o.optStringOrNull("error"),
            raw = json,
        )
    }

    fun parseSubscriptions(json: String): SubscriptionsResult {
        val o = JSONObject(json)
        if (!o.optBoolean("ok")) error(o.optString("error", "errore sconosciuto"))
        val arr = o.optJSONArray("subscriptions") ?: JSONArray()
        val list = (0 until arr.length()).map { i ->
            val s = arr.getJSONObject(i)
            SubscriptionSnapshot(
                subId = s.optInt("subId", -1),
                key = s.optString("key"),
                hasIccid = s.optBoolean("hasIccid"),
                slotIndex = s.optInt("slotIndex", -1),
                displayName = s.optStringOrNull("displayName"),
                carrierName = s.optStringOrNull("carrierName"),
                countryIso = s.optStringOrNull("countryIso"),
                mcc = s.optStringOrNull("mcc"),
                mnc = s.optStringOrNull("mnc"),
                isEmbedded = s.optBoolean("isEmbedded"),
                cardId = s.optIntOrNull("cardId"),
                portIndex = s.optIntOrNull("portIndex"),
                uiccAppsEnabled = s.optBooleanOrNull("uiccAppsEnabled"),
                isOpportunistic = s.optBoolean("isOpportunistic"),
                numberMasked = s.optStringOrNull("numberMasked"),
                inAvailable = s.optBoolean("inAvailable"),
                inActive = s.optBoolean("inActive"),
            )
        }
        return SubscriptionsResult(
            subscriptions = list,
            defaultDataSubId = o.optIntOrNull("defaultDataSubId"),
            defaultVoiceSubId = o.optIntOrNull("defaultVoiceSubId"),
            defaultSmsSubId = o.optIntOrNull("defaultSmsSubId"),
            canDisablePhysicalSubscription = o.optBooleanOrNull("canDisablePhysicalSubscription"),
        )
    }

    fun parseServiceState(json: String): ServiceStateSnapshot {
        val o = JSONObject(json)
        if (!o.optBoolean("ok")) error(o.optString("error", "errore sconosciuto"))
        val ss = o.optJSONObject("serviceState")
        val nriArr = ss?.optJSONArray("nri") ?: JSONArray()
        val nri = (0 until nriArr.length()).map { i ->
            val n = nriArr.getJSONObject(i)
            NetworkReg(
                domain = n.optIntOrNull("domain"),
                transport = n.optIntOrNull("transport"),
                regState = n.optIntOrNull("regState"),
                registered = n.optBooleanOrNull("registered"),
                searching = n.optBooleanOrNull("searching"),
                rat = n.optIntOrNull("rat"),
            )
        }
        return ServiceStateSnapshot(
            slotIndex = o.optInt("slotIndex", -1),
            simState = o.optIntOrNull("simState"),
            voiceState = ss?.optIntOrNull("voiceState"),
            dataState = ss?.optIntOrNull("dataState"),
            roaming = ss?.optBooleanOrNull("roaming"),
            emergencyOnly = ss?.optBooleanOrNull("emergencyOnly"),
            operator = ss?.optStringOrNull("operator"),
            nri = nri,
            subIdForSlot = o.optIntOrNull("subIdForSlot"),
            signalLevel = o.optIntOrNull("signalLevel"),
        )
    }

    private fun JSONObject.optStringOrNull(k: String): String? =
        if (has(k) && !isNull(k)) optString(k).takeIf { it.isNotEmpty() } else null

    private fun JSONObject.optIntOrNull(k: String): Int? =
        if (has(k) && !isNull(k)) (opt(k) as? Number)?.toInt() else null

    private fun JSONObject.optBooleanOrNull(k: String): Boolean? =
        if (has(k) && !isNull(k)) opt(k) as? Boolean else null
}
