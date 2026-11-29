package com.simrelay.privileged

import android.app.PendingIntent
import android.os.Build
import android.os.Process
import com.simrelay.privileged.internal.Hidden
import com.simrelay.privileged.internal.Hidden.SHELL_PACKAGE
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * Componente privilegiato avviato da Shizuku (UserService) in un processo app_process con
 * l'identità dell'utente shell (uid 2000) — oppure root se Shizuku è avviato con root.
 *
 * Usa le interfacce binder interne di telefonia (ISub, ITelephony, IEuiccController) che
 * richiedono MODIFY_PHONE_STATE / READ_PRIVILEGED_PHONE_STATE / WRITE_EMBEDDED_SUBSCRIPTIONS,
 * permessi concessi all'utente shell in AOSP (frameworks/base/packages/Shell/AndroidManifest.xml).
 *
 * Ogni metodo restituisce JSON con "ok" = la chiamata non ha generato eccezioni.
 * "ok" NON significa che lo stato del dispositivo sia cambiato: la verifica dello stato
 * effettivo è responsabilità del chiamante (vedi StateVerifier nell'app).
 */
class PrivilegedService : IPrivilegedService.Stub() {

    init {
        // Nel processo app_process le restrizioni hidden-API normalmente non si applicano;
        // l'esenzione esplicita è una protezione aggiuntiva per build OEM diverse.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("L") }
        }
    }

    private val isub by lazy { Hidden.asInterface("com.android.internal.telephony.ISub", "isub") }
    private val telephony by lazy { Hidden.asInterface("com.android.internal.telephony.ITelephony", "phone") }
    private val euicc by lazy {
        Hidden.asInterface("com.android.internal.telephony.euicc.IEuiccController", "econtroller")
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun getIdentity(): String = JSONObject()
        .put("uid", Process.myUid())
        .put("pid", Process.myPid())
        .put("sdk", Build.VERSION.SDK_INT)
        .put("serviceVersion", SERVICE_VERSION)
        .toString()

    // ------------------------------------------------------------------ Subscription

    override fun getSubscriptions(): String = guard {
        val all = subList("getAllSubInfoList")
        val available = subList("getAvailableSubscriptionInfoList")
        val active = subList("getActiveSubscriptionInfoList")

        val activeIds = active.map { subId(it) }.toSet()
        val availableIds = available.map { subId(it) }.toSet()

        val arr = JSONArray()
        for (info in all) {
            val id = subId(info)
            arr.put(subToJson(info, inAvailable = id in availableIds, inActive = id in activeIds))
        }
        // Subscription attive non presenti in "all" (non dovrebbe accadere, ma One UI può differire)
        for (info in active) if (all.none { subId(it) == subId(info) }) {
            arr.put(subToJson(info, inAvailable = true, inActive = true))
        }

        JSONObject()
            .put("ok", true)
            .put("subscriptions", arr)
            .put("defaultDataSubId", intOrNull { Hidden.call(isub, "getDefaultDataSubId", arrayOf()) })
            .put("defaultVoiceSubId", intOrNull { Hidden.call(isub, "getDefaultVoiceSubId", arrayOf()) })
            .put("defaultSmsSubId", intOrNull { Hidden.call(isub, "getDefaultSmsSubId", arrayOf()) })
            .put("counts", JSONObject()
                .put("all", all.size).put("available", available.size).put("active", active.size))
    }

    @Suppress("UNCHECKED_CAST")
    private fun subList(method: String): List<Any> {
        val res = Hidden.call(
            isub, method,
            arrayOf(SHELL_PACKAGE, null, true),   // Android 14+: (pkg, featureId, isForAllProfiles)
            arrayOf(SHELL_PACKAGE, null),         // Android 11-13
            arrayOf(SHELL_PACKAGE),               // Android 10
        )
        return (res as? List<Any>).orEmpty()
    }

    private fun subId(info: Any): Int = Hidden.getter(info, "getSubscriptionId") as? Int ?: -1

    private fun subToJson(info: Any, inAvailable: Boolean, inActive: Boolean): JSONObject {
        val iccid = Hidden.getter(info, "getIccId") as? String
        val id = subId(info)
        val o = JSONObject()
        o.put("subId", id)
        o.put("key", Sanitizer.stableKey(iccid, "sub:$id"))
        o.put("hasIccid", !iccid.isNullOrBlank())
        o.put("slotIndex", Hidden.getter(info, "getSimSlotIndex"))
        o.put("displayName", Hidden.getter(info, "getDisplayName")?.toString())
        o.put("carrierName", Hidden.getter(info, "getCarrierName")?.toString())
        o.put("countryIso", Hidden.getter(info, "getCountryIso"))
        o.put("mcc", Hidden.getter(info, "getMccString"))
        o.put("mnc", Hidden.getter(info, "getMncString"))
        o.put("carrierId", Hidden.getter(info, "getCarrierId"))
        o.put("isEmbedded", Hidden.getter(info, "isEmbedded"))
        o.put("cardId", Hidden.getter(info, "getCardId"))
        o.put("portIndex", Hidden.getter(info, "getPortIndex"))
        o.put("uiccAppsEnabled", Hidden.getter(info, "areUiccApplicationsEnabled"))
        o.put("isOpportunistic", Hidden.getter(info, "isOpportunistic"))
        o.put("subscriptionType", Hidden.getter(info, "getSubscriptionType"))
        o.put("profileClass", Hidden.getter(info, "getProfileClass"))
        o.put("numberMasked", Sanitizer.maskPhone(Hidden.getter(info, "getNumber") as? String))
        o.put("inAvailable", inAvailable)
        o.put("inActive", inActive)
        return o
    }

    // ------------------------------------------------------------------ Azioni SIM

    override fun setUiccApplicationsEnabled(subId: Int, enabled: Boolean): String = guard {
        Hidden.call(isub, "setUiccApplicationsEnabled", arrayOf(enabled, subId))
        JSONObject().put("ok", true).put("method", "ISub.setUiccApplicationsEnabled")
    }

    override fun setSimPowerState(slotIndex: Int, state: Int): String = guard {
        require(state in 0..2) { "Stato alimentazione non valido: $state" }
        Hidden.call(telephony, "setSimPowerStateForSlot", arrayOf(slotIndex, state))
        JSONObject().put("ok", true).put("method", "ITelephony.setSimPowerStateForSlot")
    }

    override fun switchEsimProfile(cardId: Int, subId: Int, portIndex: Int, callback: PendingIntent?): String = guard {
        requireNotNull(callback) { "PendingIntent di callback obbligatorio" }
        // Solo attivazione/disattivazione. Nessuna chiamata a deleteSubscription/eraseSubscriptions.
        val method = if (Build.VERSION.SDK_INT >= 33) {
            Hidden.call(euicc, "switchToSubscriptionWithPort",
                arrayOf(cardId, subId, portIndex, SHELL_PACKAGE, callback))
            "IEuiccController.switchToSubscriptionWithPort"
        } else {
            Hidden.call(euicc, "switchToSubscription", arrayOf(cardId, subId, SHELL_PACKAGE, callback))
            "IEuiccController.switchToSubscription"
        }
        JSONObject().put("ok", true).put("method", method).put("async", true)
    }

    // ------------------------------------------------------------------ Stato rete

    override fun getServiceState(slotIndex: Int): String = guard {
        val o = JSONObject().put("ok", true).put("slotIndex", slotIndex)
        o.put("simState", intOrNull { Hidden.call(telephony, "getSimStateForSlotIndex", arrayOf(slotIndex)) })

        val ss = Hidden.call(
            telephony, "getServiceStateForSlot",
            arrayOf(slotIndex, true, true, SHELL_PACKAGE, null),
            arrayOf(slotIndex, SHELL_PACKAGE, null),
        )
        if (ss == null) {
            o.put("serviceState", JSONObject.NULL)
        } else {
            val s = JSONObject()
            s.put("voiceState", Hidden.getter(ss, "getState"))
            s.put("dataState", Hidden.getter(ss, "getDataRegistrationState") ?: Hidden.getter(ss, "getDataRegState"))
            s.put("roaming", Hidden.getter(ss, "getRoaming"))
            s.put("emergencyOnly", Hidden.getter(ss, "isEmergencyOnly"))
            s.put("operator", Hidden.getter(ss, "getOperatorAlphaLong"))
            s.put("operatorNumeric", Hidden.getter(ss, "getOperatorNumeric"))
            val nris = JSONArray()
            (Hidden.getter(ss, "getNetworkRegistrationInfoList") as? List<*>)?.forEach { nri ->
                if (nri == null) return@forEach
                nris.put(JSONObject()
                    .put("domain", Hidden.getter(nri, "getDomain"))
                    .put("transport", Hidden.getter(nri, "getTransportType"))
                    .put("regState", Hidden.getter(nri, "getNetworkRegistrationState")
                        ?: Hidden.getter(nri, "getRegistrationState"))
                    .put("registered", Hidden.getter(nri, "isRegistered"))
                    .put("searching", Hidden.getter(nri, "isSearching"))
                    .put("rat", Hidden.getter(nri, "getAccessNetworkTechnology")))
            }
            s.put("nri", nris)
            o.put("serviceState", s)
        }

        val subForSlot = intOrNull {
            when (val r = Hidden.call(isub, "getSubId", arrayOf(slotIndex))) {
                is Int -> r
                is IntArray -> r.firstOrNull()
                else -> null
            }
        }
        o.put("subIdForSlot", subForSlot)
        if (subForSlot != null && subForSlot >= 0) {
            val sig = runCatching { Hidden.call(telephony, "getSignalStrength", arrayOf(subForSlot)) }.getOrNull()
            o.put("signalLevel", sig?.let { Hidden.getter(it, "getLevel") })
        }
        o
    }

    override fun getUiccInfo(): String = guard {
        val o = JSONObject().put("ok", true)
        val slots = JSONArray()
        (Hidden.call(telephony, "getUiccSlotsInfo", arrayOf(SHELL_PACKAGE), arrayOf()) as? Array<*>)
            ?.forEachIndexed { idx, slot ->
                if (slot == null) return@forEachIndexed
                val ports = JSONArray()
                (Hidden.getter(slot, "getPorts") as? Collection<*>)?.forEach { p ->
                    if (p == null) return@forEach
                    ports.put(JSONObject()
                        .put("portIndex", Hidden.getter(p, "getPortIndex"))
                        .put("logicalSlotIndex", Hidden.getter(p, "getLogicalSlotIndex"))
                        .put("active", Hidden.getter(p, "isActive")))
                }
                slots.put(JSONObject()
                    .put("physicalSlot", idx)
                    .put("isEuicc", Hidden.getter(slot, "getIsEuicc"))
                    .put("cardState", Hidden.getter(slot, "getCardStateInfo"))
                    .put("isRemovable", Hidden.getter(slot, "isRemovable"))
                    .put("ports", ports))
            }
        o.put("slots", slots)

        val cards = JSONArray()
        (Hidden.call(telephony, "getUiccCardsInfo", arrayOf(SHELL_PACKAGE)) as? List<*>)?.forEach { c ->
            if (c == null) return@forEach
            val cardId = Hidden.getter(c, "getCardId") as? Int
            val card = JSONObject()
                .put("cardId", cardId)
                .put("isEuicc", Hidden.getter(c, "isEuicc"))
                .put("physicalSlot", Hidden.getter(c, "getPhysicalSlotIndex"))
                .put("isRemovable", Hidden.getter(c, "isRemovable"))
                .put("mepSupported", Hidden.getter(c, "isMultipleEnabledProfilesSupported"))
            if (Hidden.getter(c, "isEuicc") == true && cardId != null) {
                val eid = runCatching { Hidden.call(euicc, "getEid", arrayOf(cardId, SHELL_PACKAGE)) as? String }
                    .getOrNull()
                card.put("eidMasked", eid?.let { Sanitizer.maskDigits(it) })
                card.put("availableMemoryBytes", runCatching {
                    Hidden.call(euicc, "getAvailableMemoryInBytes", arrayOf(cardId, SHELL_PACKAGE))
                }.getOrNull())
            }
            cards.put(card)
        }
        o.put("cards", cards)
    }

    // ------------------------------------------------------------------ Modalità aereo

    override fun setAirplaneMode(enabled: Boolean): String = guard {
        val r = exec("cmd connectivity airplane-mode ${if (enabled) "enable" else "disable"}")
        JSONObject().put("ok", r.exitCode == 0).put("exitCode", r.exitCode).put("output", r.output.take(500))
    }

    override fun getAirplaneMode(): String = guard {
        val r = exec("settings get global airplane_mode_on")
        JSONObject().put("ok", r.exitCode == 0).put("enabled", r.output.trim() == "1")
    }

    // ------------------------------------------------------------------ Dispositivo / diagnostica

    override fun getDeviceInfo(): String = guard {
        val o = JSONObject().put("ok", true)
        for (key in DEVICE_PROPS) o.put(key, Sanitizer.sanitize(prop(key)))
        o.put("sdk", Build.VERSION.SDK_INT)
        o.put("shellUid", Process.myUid())
    }

    override fun runDiagnostic(id: String): String = guard {
        val text: String = when {
            id == "services" -> Hidden.listServices()
                .filter { SERVICE_FILTER.containsMatchIn(it) }.sorted().joinToString("\n")

            id == "signatures" -> buildString {
                appendLine("== ISub"); Hidden.dumpSignatures("com.android.internal.telephony.ISub", listOf("")).forEach(::appendLine)
                appendLine("== ITelephony (filtrato)")
                Hidden.dumpSignatures("com.android.internal.telephony.ITelephony",
                    listOf("SimPower", "Uicc", "Euicc", "RadioPower", "ServiceState", "SimState", "Slot", "Airplane"))
                    .forEach(::appendLine)
                appendLine("== IEuiccController")
                Hidden.dumpSignatures("com.android.internal.telephony.euicc.IEuiccController", listOf("")).forEach(::appendLine)
            }

            id == "oem_services" -> buildString {
                // Scopre interfacce proprietarie (es. Samsung) legate a SIM/telefonia:
                // descrittore binder -> classe -> metodi pertinenti. Sola lettura (nessuna invocazione).
                for (name in Hidden.listServices().filter { OEM_FILTER.containsMatchIn(it) }.sorted()) {
                    val descriptor = runCatching { Hidden.getService(name)?.interfaceDescriptor }.getOrNull()
                    appendLine("== $name -> $descriptor")
                    if (descriptor.isNullOrBlank()) continue
                    runCatching {
                        Hidden.dumpSignatures(descriptor, listOf("sim", "uicc", "slot", "power", "enable", "activ", "esim", "profile"))
                    }.onSuccess { it.forEach { s -> appendLine("  $s") } }
                        .onFailure { appendLine("  (classe non caricabile: ${it.javaClass.simpleName})") }
                }
            }

            id == "settings_sim" -> buildString {
                for (ns in listOf("global", "system", "secure")) {
                    appendLine("== settings $ns")
                    exec("settings list $ns").output.lineSequence()
                        .filter { SETTINGS_FILTER.containsMatchIn(it) }
                        .forEach { appendLine(it) }
                }
            }

            id == "props_telephony" -> exec("getprop").output.lineSequence()
                .filter { PROP_FILTER.containsMatchIn(it) }.joinToString("\n")

            id == "dumpsys_isub" -> exec("dumpsys isub").output
            id == "dumpsys_registry" -> exec("dumpsys telephony.registry").output
            id == "dumpsys_euicc" -> exec("dumpsys econtroller").output
            id == "cmd_phone_help" -> exec("cmd phone help").output
            id == "deviceidle" -> exec("dumpsys deviceidle whitelist").output

            id.startsWith("app_state:") -> {
                val pkg = id.removePrefix("app_state:")
                require(PKG_REGEX.matches(pkg)) { "Nome pacchetto non valido" }
                buildString {
                    appendLine("standby bucket: " + exec("am get-standby-bucket $pkg").output.trim())
                    appendLine("== appops"); appendLine(exec("cmd appops get $pkg").output)
                    appendLine("== deviceidle whitelist")
                    exec("dumpsys deviceidle whitelist").output.lineSequence()
                        .filter { it.contains(pkg) }.forEach { appendLine(it) }
                }
            }

            else -> throw IllegalArgumentException("Diagnostica non in whitelist: $id")
        }
        JSONObject().put("ok", true).put("id", id).put("text", Sanitizer.sanitize(text).take(MAX_OUTPUT))
    }

    // ------------------------------------------------------------------ helper

    private fun prop(key: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
            .invoke(null, key) as String
    }.getOrDefault("")

    private data class ExecResult(val exitCode: Int, val output: String)

    /** Solo comandi costanti definiti in questo file (nessun input arbitrario dal chiamante). */
    private fun exec(command: String): ExecResult {
        val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread {
            p.inputStream.bufferedReader().use { r ->
                val buf = CharArray(8192)
                while (true) {
                    val n = r.read(buf); if (n < 0) break
                    if (out.length < MAX_OUTPUT) out.append(buf, 0, n)
                }
            }
        }.apply { start() }
        val finished = p.waitFor(20, TimeUnit.SECONDS)
        if (!finished) p.destroyForcibly()
        reader.join(2000)
        return ExecResult(if (finished) p.exitValue() else -1, out.toString())
    }

    private inline fun guard(block: () -> JSONObject): String = try {
        block().toString()
    } catch (t: Throwable) {
        JSONObject().put("ok", false)
            .put("error", "${t.javaClass.simpleName}: ${t.message?.let(Sanitizer::sanitize)}")
            .toString()
    }

    private inline fun intOrNull(block: () -> Any?): Int? = runCatching { block() as? Int }.getOrNull()

    companion object {
        const val SERVICE_VERSION = 1
        private const val MAX_OUTPUT = 200_000
        private val PKG_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        private val SERVICE_FILTER = Regex("phone|isub|euicc|econtroller|sim|telephony|carrier|ims|sem|samsung|sec", RegexOption.IGNORE_CASE)
        private val OEM_FILTER = Regex("(sem|samsung|sec).*(phone|tele|sim|ril|net)|(phone|tele|sim).*(sem|samsung|sec)|isemtelephony|semtelephony", RegexOption.IGNORE_CASE)
        private val SETTINGS_FILTER = Regex("sim|phone\\d|uicc|multi_?sim|airplane|roaming|mobile_data|esim|euicc|subscription|dual|slot", RegexOption.IGNORE_CASE)
        private val PROP_FILTER = Regex("gsm\\.|ril\\.|radio|telephony|multisim|dualsim|dsds|\\.sim|esim|euicc|csc|oneui", RegexOption.IGNORE_CASE)
        private val DEVICE_PROPS = listOf(
            "ro.product.model", "ro.product.device", "ro.product.manufacturer",
            "ro.build.version.release", "ro.build.version.sdk", "ro.build.version.security_patch",
            "ro.build.version.oneui", "ro.build.display.id", "ro.build.PDA", "ro.csc.sales_code",
            "ro.boot.hardware", "gsm.version.baseband", "persist.radio.multisim.config",
            "ro.telephony.default_network", "telephony.active_modems.max_count",
        )
    }
}
