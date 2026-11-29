package com.simrelay.poc.cycle

import com.simrelay.poc.sim.ControlMethod
import org.json.JSONArray
import org.json.JSONObject

data class CycleConfig(
    /** Chiavi stabili delle SIM, nell'ordine di esecuzione. */
    val simKeys: List<String>,
    val method: ControlMethod = ControlMethod.AUTO,
    /** Minuti di permanenza dopo la registrazione (default progetto: 10). */
    val holdMinutes: Int = 10,
    /** Timeout massimo per la registrazione sulla rete. */
    val registrationTimeoutSec: Int = 180,
    /** Tentativi aggiuntivi se la registrazione fallisce. */
    val retries: Int = 1,
    /** Ripetizione automatica (minuti, 0 = nessuna). Intervallo trascorso, non orario locale. */
    val repeatMinutes: Int = 0,
    /** true = setAlarmClock (massima affidabilità, icona sveglia); false = setExactAndAllowWhileIdle. */
    val useAlarmClock: Boolean = false,
    /**
     * Mantiene spente le SIM gestite fuori dai cicli: dopo un riavvio vengono rispente se
     * risultano accese (l'alimentazione SIM, per esempio, non sopravvive al riavvio).
     */
    val keepManagedOff: Boolean = true,
) {
    fun toJson(): String = JSONObject()
        .put("simKeys", JSONArray(simKeys))
        .put("method", method.name)
        .put("holdMinutes", holdMinutes)
        .put("registrationTimeoutSec", registrationTimeoutSec)
        .put("retries", retries)
        .put("repeatMinutes", repeatMinutes)
        .put("useAlarmClock", useAlarmClock)
        .put("keepManagedOff", keepManagedOff)
        .toString()

    /** Durata massima teorica di una singola SIM (usata dal watchdog). */
    fun maxPerSimMs(): Long =
        ((registrationTimeoutSec.toLong() * (retries + 1)) + holdMinutes * 60L + 180L) * 1000L

    companion object {
        fun fromJson(json: String?): CycleConfig? = json?.let {
            runCatching {
                val o = JSONObject(it)
                val arr = o.getJSONArray("simKeys")
                CycleConfig(
                    simKeys = (0 until arr.length()).map { i -> arr.getString(i) },
                    method = runCatching { ControlMethod.valueOf(o.optString("method", ControlMethod.AUTO.name)) }
                        .getOrDefault(ControlMethod.AUTO),
                    holdMinutes = o.optInt("holdMinutes", 10),
                    registrationTimeoutSec = o.optInt("registrationTimeoutSec", 180),
                    retries = o.optInt("retries", 1),
                    repeatMinutes = o.optInt("repeatMinutes", 0),
                    useAlarmClock = o.optBoolean("useAlarmClock", false),
                    keepManagedOff = o.optBoolean("keepManagedOff", true),
                )
            }.getOrNull()
        }
    }
}

data class SimCycleResult(
    val key: String,
    val label: String,
    val activated: Boolean = false,
    val registered: Boolean = false,
    val registrationSeconds: Long? = null,
    val smsReceived: Int = 0,
    val disabledVerified: Boolean = false,
    val attempts: Int = 0,
    val error: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("key", key).put("label", label).put("activated", activated).put("registered", registered)
        .put("registrationSeconds", registrationSeconds).put("smsReceived", smsReceived)
        .put("disabledVerified", disabledVerified).put("attempts", attempts).put("error", error)

    companion object {
        fun fromJson(o: JSONObject) = SimCycleResult(
            key = o.optString("key"), label = o.optString("label"),
            activated = o.optBoolean("activated"), registered = o.optBoolean("registered"),
            registrationSeconds = if (o.isNull("registrationSeconds")) null else o.optLong("registrationSeconds"),
            smsReceived = o.optInt("smsReceived"), disabledVerified = o.optBoolean("disabledVerified"),
            attempts = o.optInt("attempts"), error = if (o.isNull("error")) null else o.optString("error"),
        )
    }
}

/**
 * Stato persistente del ciclo. Viene scritto PRIMA di ogni azione sulla SIM, così un
 * riavvio o la terminazione del processo lasciano sempre traccia delle SIM accese da noi.
 */
data class CycleState(
    val id: Long,
    val trigger: String,
    val startedAt: Long,
    val config: CycleConfig,
    val currentIndex: Int = 0,
    val phase: String = "avvio",
    /**
     * SIM accese dal ciclo e NON ancora verificate come spente. Una chiave viene rimossa solo
     * dopo la verifica del proprio spegnimento; il watchdog resta armato finché l'insieme non è
     * vuoto. (In precedenza si tracciava una sola SIM: lo spegnimento verificato di una seconda
     * SIM cancellava traccia e watchdog della prima.)
     */
    val leftOnKeys: List<String> = emptyList(),
    val enabledAt: Long? = null,
    val results: List<SimCycleResult> = emptyList(),
    val finishedAt: Long? = null,
    val outcome: String? = null,
    /** Tentativi di recupero (spegnimento) non riusciti, per la cadenza del watchdog. */
    val safetyAttempts: Int = 0,
) {
    val finished get() = finishedAt != null

    /** Ciclo interrotto oppure terminato lasciando accese SIM attivate dal ciclo. */
    val needsRecovery get() = !finished || leftOnKeys.isNotEmpty()

    fun toJson(): String = JSONObject()
        .put("id", id).put("trigger", trigger).put("startedAt", startedAt)
        .put("config", JSONObject(config.toJson()))
        .put("currentIndex", currentIndex).put("phase", phase)
        .put("leftOnKeys", JSONArray(leftOnKeys)).put("enabledAt", enabledAt)
        .put("results", JSONArray(results.map { it.toJson() }))
        .put("finishedAt", finishedAt).put("outcome", outcome)
        .put("safetyAttempts", safetyAttempts)
        .toString()

    companion object {
        fun fromJson(json: String?): CycleState? = json?.let {
            runCatching {
                val o = JSONObject(it)
                val res = o.optJSONArray("results") ?: JSONArray()
                val keys = mutableListOf<String>()
                o.optJSONArray("leftOnKeys")?.let { arr -> for (i in 0 until arr.length()) keys += arr.getString(i) }
                // Compatibilità con il formato precedente (una sola chiave)
                if (o.has("enabledByUsKey") && !o.isNull("enabledByUsKey")) keys += o.getString("enabledByUsKey")
                CycleState(
                    id = o.getLong("id"), trigger = o.optString("trigger"), startedAt = o.getLong("startedAt"),
                    config = CycleConfig.fromJson(o.getJSONObject("config").toString())!!,
                    currentIndex = o.optInt("currentIndex"), phase = o.optString("phase"),
                    leftOnKeys = keys.distinct(),
                    enabledAt = if (o.isNull("enabledAt")) null else o.optLong("enabledAt"),
                    results = (0 until res.length()).map { i -> SimCycleResult.fromJson(res.getJSONObject(i)) },
                    finishedAt = if (o.isNull("finishedAt")) null else o.optLong("finishedAt"),
                    outcome = if (o.isNull("outcome")) null else o.optString("outcome"),
                    safetyAttempts = o.optInt("safetyAttempts", 0),
                )
            }.getOrNull()
        }
    }
}
