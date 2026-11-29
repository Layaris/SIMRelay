package com.simrelay.privileged.internal

import android.app.PendingIntent
import com.simrelay.privileged.internal.Hidden.SHELL_PACKAGE

/**
 * Catalogo di TUTTE le chiamate binder di sistema usate dal servizio privilegiato, con le
 * varianti di firma note per le diverse versioni di Android (provate nell'ordine).
 *
 * Il catalogo è unico per produzione e test: i test di compatibilità verificano, sulle classi
 * reali del framework di ogni livello API, che ogni chiamata trovi un overload compatibile.
 */
internal object SystemCalls {

    const val ISUB = "com.android.internal.telephony.ISub"
    const val ITELEPHONY = "com.android.internal.telephony.ITelephony"
    const val IEUICC = "com.android.internal.telephony.euicc.IEuiccController"

    /**
     * @param minSdk primo livello API in cui la chiamata deve esistere.
     * @param optional se true l'assenza è tollerata (dato accessorio).
     */
    data class Spec(
        val iface: String,
        val method: String,
        val candidates: List<Array<Any?>>,
        val minSdk: Int = 30,
        val maxSdk: Int = Int.MAX_VALUE,
        val optional: Boolean = false,
    )

    // ---------------------------------------------------------------- ISub
    fun subList(method: String) = Spec(
        ISUB, method,
        listOf(
            arrayOf(SHELL_PACKAGE, null, true),   // Android 14+: (pkg, featureId, isForAllProfiles)
            arrayOf(SHELL_PACKAGE, null),         // Android 11-13
            arrayOf(SHELL_PACKAGE),               // Android 10
        ),
    )

    fun setUiccAppsEnabled(enabled: Boolean, subId: Int) =
        Spec(ISUB, "setUiccApplicationsEnabled", listOf(arrayOf(enabled, subId)))

    fun defaultSubId(method: String) = Spec(ISUB, method, listOf(arrayOf()))

    /**
     * true se il modem supporta lo spegnimento dinamico delle applicazioni UICC di una SIM
     * fisica (radio HAL >= 1.5). Con false, setUiccApplicationsEnabled aggiorna solo il
     * database e il modem non esegue l'operazione (verificato sull'emulatore).
     */
    fun canDisablePhysical() = Spec(ISUB, "canDisablePhysicalSubscription", listOf(arrayOf()))

    /** int getSubId(int) da Android 14, int[] getSubId(int) prima. */
    fun subIdForSlot(slot: Int) = Spec(ISUB, "getSubId", listOf(arrayOf(slot)))

    // ---------------------------------------------------------------- ITelephony
    fun setSimPower(slot: Int, state: Int) =
        Spec(ITELEPHONY, "setSimPowerStateForSlot", listOf(arrayOf(slot, state)))

    /** Android 15+ (verificato sui framework AOSP 35-37). */
    fun serviceStateForSlot(slot: Int) = Spec(
        ITELEPHONY, "getServiceStateForSlot",
        listOf(arrayOf(slot, true, true, SHELL_PACKAGE, null)),
        minSdk = 35,
    )

    /** Android 11-14: solo per subscription attiva. */
    fun serviceStateForSubscriber(subId: Int) = Spec(
        ITELEPHONY, "getServiceStateForSubscriber",
        listOf(
            arrayOf(subId, true, true, SHELL_PACKAGE, null), // Android 12-14
            arrayOf(subId, SHELL_PACKAGE, null),             // Android 11
        ),
        maxSdk = 34,
    )

    /** Android 14+: ITelephony. */
    fun simStateForSlot(slot: Int) =
        Spec(ITELEPHONY, "getSimStateForSlotIndex", listOf(arrayOf(slot)), minSdk = 34)

    /** Android 11-13: ISub. */
    fun simStateForSlotLegacy(slot: Int) =
        Spec(ISUB, "getSimStateForSlotIndex", listOf(arrayOf(slot)), maxSdk = 33)

    fun signalStrength(subId: Int) = Spec(ITELEPHONY, "getSignalStrength", listOf(arrayOf(subId)), optional = true)

    fun uiccSlotsInfo() = Spec(ITELEPHONY, "getUiccSlotsInfo", listOf(arrayOf(SHELL_PACKAGE), arrayOf()))

    fun uiccCardsInfo() = Spec(ITELEPHONY, "getUiccCardsInfo", listOf(arrayOf(SHELL_PACKAGE)))

    // ---------------------------------------------------------------- IEuiccController
    fun switchWithPort(cardId: Int, subId: Int, port: Int, pi: PendingIntent?) = Spec(
        IEUICC, "switchToSubscriptionWithPort",
        listOf(arrayOf(cardId, subId, port, SHELL_PACKAGE, pi)),
        minSdk = 33,
    )

    fun switchLegacy(cardId: Int, subId: Int, pi: PendingIntent?) = Spec(
        IEUICC, "switchToSubscription",
        listOf(arrayOf(cardId, subId, SHELL_PACKAGE, pi)),
    )

    fun eid(cardId: Int) = Spec(IEUICC, "getEid", listOf(arrayOf(cardId, SHELL_PACKAGE)), optional = true)

    fun availableMemory(cardId: Int) =
        Spec(IEUICC, "getAvailableMemoryInBytes", listOf(arrayOf(cardId, SHELL_PACKAGE)), minSdk = 34, optional = true)

    /** Tutte le chiamate con argomenti campione (per i test di compatibilità). */
    fun all(): List<Spec> = listOf(
        subList("getAllSubInfoList"),
        subList("getAvailableSubscriptionInfoList"),
        subList("getActiveSubscriptionInfoList"),
        setUiccAppsEnabled(false, 1),
        canDisablePhysical(),
        defaultSubId("getDefaultDataSubId"),
        defaultSubId("getDefaultVoiceSubId"),
        defaultSubId("getDefaultSmsSubId"),
        subIdForSlot(0),
        setSimPower(0, 1),
        serviceStateForSlot(0),
        serviceStateForSubscriber(1),
        simStateForSlot(0),
        simStateForSlotLegacy(0),
        signalStrength(1),
        uiccSlotsInfo(),
        uiccCardsInfo(),
        switchWithPort(1, -1, 0, null),
        switchLegacy(1, -1, null),
        eid(1),
        availableMemory(1),
    )

    /**
     * Getter letti via reflection sugli oggetti restituiti dal sistema.
     * required = senza questo getter la funzionalità principale non è affidabile.
     */
    data class Getter(val className: String, val method: String, val minSdk: Int = 30, val required: Boolean = true)

    val GETTERS = listOf(
        Getter("android.telephony.SubscriptionInfo", "getSubscriptionId"),
        Getter("android.telephony.SubscriptionInfo", "getSimSlotIndex"),
        Getter("android.telephony.SubscriptionInfo", "getIccId"),
        Getter("android.telephony.SubscriptionInfo", "isEmbedded"),
        Getter("android.telephony.SubscriptionInfo", "getCardId"),
        Getter("android.telephony.SubscriptionInfo", "areUiccApplicationsEnabled"),
        Getter("android.telephony.SubscriptionInfo", "getDisplayName"),
        Getter("android.telephony.SubscriptionInfo", "getCarrierName"),
        Getter("android.telephony.SubscriptionInfo", "getMccString"),
        Getter("android.telephony.SubscriptionInfo", "getMncString"),
        Getter("android.telephony.SubscriptionInfo", "getCountryIso"),
        Getter("android.telephony.SubscriptionInfo", "getPortIndex", minSdk = 33),
        Getter("android.telephony.SubscriptionInfo", "getNumber", required = false),
        Getter("android.telephony.SubscriptionInfo", "getProfileClass", required = false),
        Getter("android.telephony.SubscriptionInfo", "isOpportunistic", required = false),
        Getter("android.telephony.ServiceState", "getState"),
        Getter("android.telephony.ServiceState", "getRoaming"),
        Getter("android.telephony.ServiceState", "getOperatorAlphaLong"),
        Getter("android.telephony.ServiceState", "getNetworkRegistrationInfoList"),
        Getter("android.telephony.ServiceState", "getDataRegistrationState", required = false),
        Getter("android.telephony.NetworkRegistrationInfo", "getDomain"),
        Getter("android.telephony.NetworkRegistrationInfo", "getTransportType"),
        Getter("android.telephony.NetworkRegistrationInfo", "isRegistered"),
        Getter("android.telephony.NetworkRegistrationInfo", "isSearching"),
        Getter("android.telephony.NetworkRegistrationInfo", "getAccessNetworkTechnology", required = false),
        Getter("android.telephony.SignalStrength", "getLevel", required = false),
        Getter("android.telephony.UiccSlotInfo", "getIsEuicc"),
        Getter("android.telephony.UiccSlotInfo", "getCardStateInfo"),
        Getter("android.telephony.UiccSlotInfo", "getPorts", minSdk = 33),
        Getter("android.telephony.UiccPortInfo", "getPortIndex", minSdk = 33),
        Getter("android.telephony.UiccPortInfo", "getLogicalSlotIndex", minSdk = 33),
        Getter("android.telephony.UiccPortInfo", "isActive", minSdk = 33),
        Getter("android.telephony.UiccCardInfo", "getCardId"),
        Getter("android.telephony.UiccCardInfo", "isEuicc"),
        Getter("android.telephony.UiccCardInfo", "getPhysicalSlotIndex", minSdk = 33),
        Getter("android.telephony.UiccCardInfo", "isMultipleEnabledProfilesSupported", minSdk = 33, required = false),
    )
}

internal fun Hidden.call(target: Any, spec: SystemCalls.Spec): Any? =
    call(target, spec.method, *spec.candidates.toTypedArray())

/** true se sul dispositivo esiste un overload compatibile (scelta per capacità, non per versione). */
internal fun Hidden.supports(target: Any, spec: SystemCalls.Spec): Boolean =
    resolve(target.javaClass, spec.method, spec.candidates) != null
