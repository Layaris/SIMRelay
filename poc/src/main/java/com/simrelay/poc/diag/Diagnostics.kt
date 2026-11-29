package com.simrelay.poc.diag

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.FileProvider
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.sim.SimController
import com.simrelay.privileged.PrivilegedClient
import com.simrelay.privileged.Sanitizer
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Diagnostics {

    /** Diagnostiche di sola lettura disponibili nel servizio privilegiato. */
    val PRIVILEGED_IDS = listOf(
        "services", "signatures", "oem_services", "settings_sim", "props_telephony",
        "dumpsys_isub", "dumpsys_registry", "dumpsys_euicc", "cmd_phone_help", "deviceidle",
    )

    fun permissionStatus(context: Context): Map<String, Boolean> {
        fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        val pm = context.getSystemService(PowerManager::class.java)
        return linkedMapOf(
            "READ_PHONE_STATE" to granted(android.Manifest.permission.READ_PHONE_STATE),
            "RECEIVE_SMS" to granted(android.Manifest.permission.RECEIVE_SMS),
            "POST_NOTIFICATIONS" to (Build.VERSION.SDK_INT < 33 ||
                context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()),
            "Allarmi esatti" to context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms(),
            "Esclusa da ottimizzazione batteria" to pm.isIgnoringBatteryOptimizations(context.packageName),
        )
    }

    suspend fun fullReport(context: Context, includeDumps: Boolean): String {
        val client = PrivilegedClient.get(context)
        val sim = SimController(context)
        val sb = StringBuilder()
        sb.appendLine("# SIM Relay PoC — report diagnostico")
        sb.appendLine("Generato: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date())}")
        sb.appendLine("App: ${context.packageName} ${context.packageManager.getPackageInfo(context.packageName, 0).versionName}")
        sb.appendLine("Dispositivo (lato app): ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        sb.appendLine()
        sb.appendLine("## Permessi app")
        permissionStatus(context).forEach { (k, v) -> sb.appendLine("- $k: ${if (v) "sì" else "NO"}") }
        sb.appendLine()
        sb.appendLine("## Shizuku")
        sb.appendLine("- stato: ${client.refreshStatus()}")
        sb.appendLine("- versione app Shizuku: ${client.shizukuVersionName() ?: "non installata"}")
        sb.appendLine("- uid server: ${client.serverUid() ?: "n/d"} (0=root, 2000=shell/ADB)")

        val ready = runCatching { client.await() }.isSuccess
        if (ready) {
            section(sb, "Identità servizio privilegiato") { sim.raw { it.identity } }
            section(sb, "Proprietà dispositivo") { sim.raw { it.deviceInfo } }
            section(sb, "Subscription") { sim.raw { it.subscriptions } }
            section(sb, "UICC / eUICC") { sim.raw { it.uiccInfo } }
            for (slot in 0..2) section(sb, "Service state slot $slot") { sim.raw { it.getServiceState(slot) } }
            section(sb, "Modalità aereo") { sim.raw { it.airplaneMode } }
            sb.appendLine("Subscription visibili senza privilegi (READ_PHONE_STATE): ${sim.subIdsVisibleWithoutPrivileges() ?: "permesso mancante"}")
            val ids = if (includeDumps) PRIVILEGED_IDS + "app_state:${context.packageName}"
            else listOf("services", "signatures", "settings_sim", "props_telephony", "app_state:${context.packageName}")
            for (id in ids) section(sb, "Diagnostica: $id") {
                JSONObject(sim.raw { it.runDiagnostic(id) }).let { o -> o.optString("text", o.optString("error")) }
            }
        } else {
            sb.appendLine("\n(servizio privilegiato non disponibile: sezioni privilegiate omesse)")
        }
        sb.appendLine()
        sb.appendLine("## Ultimi eventi")
        EventLog.read(300).forEach { e ->
            sb.appendLine("${SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date(e.time))} [${e.type}] ${e.message}")
        }
        return Sanitizer.sanitize(sb.toString())
    }

    private suspend fun section(sb: StringBuilder, title: String, block: suspend () -> String) {
        sb.appendLine()
        sb.appendLine("## $title")
        sb.appendLine(runCatching { pretty(block()) }.getOrElse { "errore: ${it.message}" })
    }

    private fun pretty(s: String): String = runCatching { JSONObject(s).toString(2) }.getOrDefault(s)

    fun share(context: Context, text: String, name: String = "simrelay-report") {
        val dir = File(context.cacheDir, "reports").apply { mkdirs() }
        val f = File(dir, "$name-${System.currentTimeMillis()}.txt")
        f.writeText(text)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Condividi report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * Snapshot confrontabile: impostazioni/proprietà legate alle SIM + subscription + stato rete.
     * Uso: snapshot A → toggle manuale nel SIM Manager Samsung → snapshot B → differenze.
     * Rivela quali valori modifica l'implementazione Samsung.
     */
    suspend fun snapshot(context: Context): List<String> {
        val sim = SimController(context)
        val lines = mutableListOf<String>()
        listOf("settings_sim", "props_telephony").forEach { id ->
            val text = JSONObject(sim.raw { it.runDiagnostic(id) }).optString("text")
            text.lineSequence().filter { it.isNotBlank() }.forEach { lines += "[$id] $it" }
        }
        val subs = sim.subscriptions()
        subs.subscriptions.forEach { s ->
            lines += "[sub ${s.key}] subId=${s.subId} slot=${s.slotIndex} active=${s.inActive} available=${s.inAvailable} " +
                "uiccApps=${s.uiccAppsEnabled} embedded=${s.isEmbedded} port=${s.portIndex} card=${s.cardId}"
        }
        lines += "[default] data=${subs.defaultDataSubId} voice=${subs.defaultVoiceSubId} sms=${subs.defaultSmsSubId}"
        for (slot in 0..1) sim.serviceState(slot)?.let { ss ->
            lines += "[slot $slot] simState=${ss.simState} voice=${ss.voiceState} data=${ss.dataState} " +
                "registered=${ss.registeredCellular} searching=${ss.searchingCellular} subId=${ss.subIdForSlot}"
        }
        return lines
    }

    fun diff(a: List<String>, b: List<String>): List<String> {
        val setA = a.toSet()
        val setB = b.toSet()
        return a.filter { it !in setB }.map { "− $it" } + b.filter { it !in setA }.map { "+ $it" }
    }
}
