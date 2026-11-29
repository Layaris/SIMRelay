package com.simrelay.poc.sim

import com.simrelay.privileged.ServiceStateSnapshot
import com.simrelay.privileged.SubscriptionSnapshot

/** Metodo con cui la SIM viene accesa/spenta. Ogni metodo va validato sul dispositivo reale. */
enum class ControlMethod(val label: String, val description: String) {
    AUTO(
        "Automatico",
        "eSIM → profilo eSIM; SIM fisica → applicazioni UICC se il modem supporta lo spegnimento dinamico, altrimenti alimentazione SIM.",
    ),
    UICC_APPS(
        "Applicazioni UICC",
        "ISub.setUiccApplicationsEnabled: equivalente AOSP del toggle \"Usa SIM\". Persistente ai riavvii.",
    ),
    ESIM_SWITCH(
        "Profilo eSIM",
        "IEuiccController.switchToSubscription: abilita/disabilita il profilo eSIM sulla porta. Solo eSIM.",
    ),
    SIM_POWER(
        "Alimentazione SIM",
        "ITelephony.setSimPowerStateForSlot: spegne la card nello slot (su eUICC spegne TUTTI i profili).",
    ),
}

enum class Target(val label: String) {
    ACTIVE("attiva"),
    REGISTERED("registrata sulla rete"),
    DISABLED("disattivata"),
}

/**
 * Osservazione dello stato reale in un istante.
 * [readError] non nullo = lettura fallita (servizio privilegiato non raggiungibile, binder morto,
 * risposta di errore): in quel caso non si può dedurre nulla.
 */
data class Observation(
    val sub: SubscriptionSnapshot?,
    val serviceState: ServiceStateSnapshot?,
    val time: Long = com.simrelay.poc.core.AppClock.now(),
    val readError: String? = null,
)

/**
 * @param required se false il controllo è informativo (avviso) e non determina il verdetto.
 */
data class Check(val name: String, val passed: Boolean?, val detail: String, val required: Boolean = true)

data class Verdict(val target: Target, val verified: Boolean, val checks: List<Check>) {
    fun summary(): String = buildString {
        append(if (verified) "VERIFICATO" else "NON VERIFICATO")
        append(" (${target.label}): ")
        append(checks.joinToString("; ") { c ->
            val mark = when (c.passed) { true -> "✓"; false -> if (c.required) "✗" else "⚠"; null -> "?" }
            "$mark ${c.name}"
        })
    }
}

/**
 * Valutazione pura (testabile) dello stato osservato rispetto al risultato atteso.
 * Un'operazione è considerata riuscita SOLO se tutti i controlli obbligatori passano;
 * un controllo obbligatorio non determinabile (?) rende il verdetto "non verificato".
 */
object StateVerifier {

    fun evaluate(target: Target, obs: Observation, method: ControlMethod): Verdict {
        // Una lettura fallita non è mai una prova: in precedenza Observation(null, null)
        // soddisfaceva tutti i controlli di "spenta" e cancellava il watchdog.
        if (obs.readError != null) {
            return Verdict(target, false, listOf(Check("lettura dello stato", false, obs.readError)))
        }
        val sub = obs.sub
        val ss = obs.serviceState
        val checks = mutableListOf<Check>()
        when (target) {
            Target.ACTIVE, Target.REGISTERED -> {
                checks += Check("subscription attiva", sub?.inActive == true,
                    if (sub == null) "subscription non trovata" else "inActive=${sub.inActive}")
                if (method == ControlMethod.UICC_APPS) {
                    checks += Check("applicazioni UICC abilitate", sub?.uiccAppsEnabled,
                        "uiccAppsEnabled=${sub?.uiccAppsEnabled}")
                }
                if (target == Target.REGISTERED) {
                    checks += Check("registrata su rete cellulare", ss?.registeredCellular,
                        ss?.let { "voce=${ServiceStateSnapshot.voiceStateLabel(it.voiceState)}, dati=${ServiceStateSnapshot.voiceStateLabel(it.dataState)}" }
                            ?: "stato rete non disponibile")
                }
            }

            Target.DISABLED -> {
                checks += Check("subscription non attiva", sub?.inActive?.not() ?: true,
                    if (sub == null) "subscription non più elencata" else "inActive=${sub.inActive}")
                if (method == ControlMethod.UICC_APPS) {
                    checks += Check("applicazioni UICC disabilitate", sub?.uiccAppsEnabled?.not(),
                        "uiccAppsEnabled=${sub?.uiccAppsEnabled}")
                }
                checks += when {
                    ss != null -> Check("non registrata sulla rete", !ss.registeredCellular,
                        "voce=${ServiceStateSnapshot.voiceStateLabel(ss.voiceState)}")
                    // Stato per slot non leggibile (Android 11-14 senza subscription attiva nello slot,
                    // oppure slot sconosciuto): senza subscription attiva il modem non ha credenziali
                    // per registrarsi con questa SIM → dedotto dallo stato della subscription.
                    sub == null || !sub.inActive -> Check("non registrata sulla rete", true,
                        "dedotto: nessuna subscription attiva (stato di rete per slot non disponibile)")
                    else -> Check("non registrata sulla rete", null, "slot non determinabile")
                }
                // Informativo: senza SIM il modem può comunque agganciarsi a una cella per le sole
                // chiamate di emergenza; comportamento del modem non controllabile dall'app.
                checks += Check("non in ricerca rete", ss?.searchingCellular?.not(),
                    ss?.let { "searching=${it.searchingCellular}" } ?: "slot non determinabile", required = false)
            }
        }
        return Verdict(target, checks.filter { it.required }.all { it.passed == true }, checks)
    }
}
