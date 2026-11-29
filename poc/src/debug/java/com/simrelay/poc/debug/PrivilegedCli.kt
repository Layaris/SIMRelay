package com.simrelay.poc.debug

import com.simrelay.privileged.PrivilegedService
import org.json.JSONObject

/**
 * Esecuzione diretta del servizio privilegiato da shell ADB, SENZA Shizuku (solo build di test).
 * Stessa identità (uid 2000) e stessi permessi del servizio avviato da Shizuku.
 *
 *   adb shell CLASSPATH=<percorso base.apk> app_process /system/bin com.simrelay.poc.debug.PrivilegedCli <comando> [arg]
 *
 * Comandi:
 *   snapshot                         identità, dispositivo, subscription, UICC, stato rete slot 0-1, aereo
 *   toggle <subId> <uicc|power> [s]  spegne, segue lo stato per s secondi, riaccende, segue fino alla registrazione
 *   airplane                         ON → verifica → OFF → verifica
 *   diag <id>                        diagnostica di sola lettura
 *
 * Output: righe "CLI|etichetta|json" per l'analisi automatica.
 */
object PrivilegedCli {

    private val svc = PrivilegedService()
    private val t0 = System.currentTimeMillis()

    private fun out(label: String, value: String) = println("CLI|$label|$value")
    private fun elapsed() = (System.currentTimeMillis() - t0) / 1000

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            when (args.getOrNull(0)) {
                "snapshot" -> snapshot()
                "toggle" -> toggle(args[1].toInt(), args.getOrElse(2) { "uicc" }, args.getOrElse(3) { "90" }.toInt())
                "airplane" -> airplane()
                "diag" -> out("diag", svc.runDiagnostic(args.getOrElse(1) { "services" }))
                "probe" -> repeat(args.getOrElse(1) { "5" }.toInt()) { i ->
                    out("probe$i", svc.getServiceState(args.getOrElse(2) { "0" }.toInt()))
                    Thread.sleep(1000)
                }
                else -> out("error", "comando sconosciuto")
            }
        } catch (t: Throwable) {
            out("error", "${t.javaClass.name}: ${t.message}")
        }
        System.exit(0)
    }

    private fun snapshot() {
        out("identity", svc.identity)
        // opt() restituisce null se il campo manca (o la lettura è fallita): niente toString() su null
        out("canDisablePhysical", JSONObject(svc.subscriptions).opt("canDisablePhysicalSubscription")?.toString() ?: "null")
        out("device", svc.deviceInfo)
        out("subs", svc.subscriptions)
        out("uicc", svc.uiccInfo)
        for (slot in 0..1) out("ss$slot", svc.getServiceState(slot))
        out("airplane", svc.airplaneMode)
    }

    /** Stato compatto di una subscription e del suo slot. */
    private fun state(subId: Int, slot: Int): JSONObject {
        val subs = JSONObject(svc.subscriptions).optJSONArray("subscriptions")
        var sub: JSONObject? = null
        for (i in 0 until (subs?.length() ?: 0)) if (subs!!.getJSONObject(i).optInt("subId") == subId) sub = subs.getJSONObject(i)
        val ss = JSONObject(svc.getServiceState(slot))
        val st = ss.optJSONObject("serviceState")
        var registered = false
        var searching = false
        st?.optJSONArray("nri")?.let { arr ->
            for (i in 0 until arr.length()) {
                val n = arr.getJSONObject(i)
                if (n.optInt("transport") == 1) {
                    registered = registered || n.optBoolean("registered")
                    searching = searching || n.optBoolean("searching")
                }
            }
        }
        return JSONObject()
            .put("t", elapsed())
            .put("active", sub?.optBoolean("inActive"))
            .put("uicc", sub?.opt("uiccAppsEnabled"))
            .put("slotIndex", sub?.opt("slotIndex"))
            .put("simState", ss.opt("simState"))
            .put("voice", st?.opt("voiceState"))
            .put("data", st?.opt("dataState"))
            .put("registered", registered)
            .put("searching", searching)
            .put("operator", st?.opt("operator"))
            .put("ssError", ss.opt("error"))
            .put("source", ss.opt("serviceStateSource"))
    }

    private fun follow(label: String, subId: Int, slot: Int, seconds: Int, done: (JSONObject) -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000L
        var last = ""
        while (true) {
            val s = state(subId, slot)
            val compact = s.toString().replace(Regex("\"t\":\\d+,"), "")
            if (compact != last) { out(label, s.toString()); last = compact }
            if (done(s)) { out("$label-ok", s.toString()); return }
            if (System.currentTimeMillis() > end) { out("$label-timeout", s.toString()); return }
            Thread.sleep(3000)
        }
    }

    private fun toggle(subId: Int, method: String, seconds: Int) {
        val subs = JSONObject(svc.subscriptions).getJSONArray("subscriptions")
        var slot = 0
        for (i in 0 until subs.length()) if (subs.getJSONObject(i).optInt("subId") == subId) slot = subs.getJSONObject(i).optInt("slotIndex", 0)
        out("before", state(subId, slot).toString())

        out("disable-call", if (method == "power") svc.setSimPowerState(slot, 0) else svc.setUiccApplicationsEnabled(subId, false))
        follow("off", subId, slot, seconds) { it.optBoolean("active") == false && !it.optBoolean("registered") }

        out("enable-call", if (method == "power") svc.setSimPowerState(slot, 1) else svc.setUiccApplicationsEnabled(subId, true))
        follow("on", subId, slot, seconds * 2) { it.optBoolean("active") && it.optBoolean("registered") }
    }

    private fun airplane() {
        val subs = JSONObject(svc.subscriptions).getJSONArray("subscriptions")
        val subId = if (subs.length() > 0) subs.getJSONObject(0).optInt("subId") else -1
        out("before", state(subId, 0).toString())
        out("airplane-on-call", svc.setAirplaneMode(true))
        follow("airplane-on", subId, 0, 90) { !it.optBoolean("registered") && it.optInt("voice", -1) == 3 }
        out("airplane-on-state", svc.airplaneMode)
        out("airplane-off-call", svc.setAirplaneMode(false))
        follow("airplane-off", subId, 0, 240) { it.optBoolean("registered") }
        out("airplane-off-state", svc.airplaneMode)
    }
}
