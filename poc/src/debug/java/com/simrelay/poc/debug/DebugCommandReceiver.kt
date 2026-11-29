package com.simrelay.poc.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.simrelay.poc.core.EventLog
import com.simrelay.poc.core.Prefs
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.cycle.CycleConfig
import com.simrelay.poc.cycle.CycleService
import com.simrelay.poc.cycle.CycleState
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.poc.sim.SimController
import com.simrelay.poc.sim.Target
import com.simrelay.privileged.PrivilegedClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Comandi di test (solo build debug), es.:
 *   adb shell am broadcast -a com.simrelay.poc.DEBUG -n com.simrelay.poc/.debug.DebugCommandReceiver --es cmd status
 *
 * Ogni comando scrive inizio ed esito nel registro eventi (tipo "debug") e in logcat
 * (tag SimRelayPoC), con il marcatore "E2E|<cmd>|<esito>" per gli script.
 */
class DebugCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: return
        val app = context.applicationContext
        val args = intent.extras?.keySet()?.associateWith { intent.extras?.get(it)?.toString() ?: "" } ?: emptyMap()
        EventLog.log("debug", "Comando debug: $cmd $args")
        scope.launch {
            val out = runCatching { execute(app, cmd, intent) }
                .getOrElse { "ERRORE ${it.javaClass.simpleName}: ${it.message}" }
            EventLog.log("debug", "E2E|$cmd|$out")
        }
    }

    private suspend fun execute(ctx: Context, cmd: String, i: Intent): String {
        val client = PrivilegedClient.get(ctx)
        val sim = SimController(ctx)
        return when (cmd) {
            "status" -> {
                val st = client.refreshStatus()
                if (st != com.simrelay.privileged.EngineStatus.READY) return "engine=$st"
                val identity = JSONObject(sim.raw { it.identity })
                val subs = sim.subscriptions()
                val parts = mutableListOf<String>()
                for (s in subs.subscriptions) {
                    val ss = sim.serviceState(s.slotIndex)
                    parts += "${s.key}:${s.typeLabel}:slot${s.slotIndex}:active=${s.inActive}:uicc=${s.uiccAppsEnabled}:" +
                        "available=${s.inAvailable}:registered=${ss?.registeredCellular}"
                }
                "engine=$st uid=${identity.optInt("uid")} canDisablePhysical=${subs.canDisablePhysicalSubscription} subs=" + parts.joinToString(";")
            }
            "perm" -> { client.requestPermission(); "richiesta inviata" }
            "toggle" -> {
                val enable = i.getStringExtra("enable") == "true"
                val method = ControlMethod.valueOf(i.getStringExtra("method") ?: "AUTO")
                val sub = pick(sim, i.getStringExtra("key")) ?: return "SIM non trovata"
                val op = sim.setEnabled(sub, enable, method)
                if (!op.ok) return "CALL_FAILED ${op.error}"
                val slot = sub.slotIndex.takeIf { it >= 0 }
                val timeout = (i.getStringExtra("timeout")?.toLongOrNull() ?: 180L) * 1000
                val v = if (enable) {
                    val a = sim.waitFor(Target.ACTIVE, sub.key, method, timeout, slot)
                    if (!a.verified) a else sim.waitFor(Target.REGISTERED, sub.key, method, timeout, slot)
                } else sim.waitFor(Target.DISABLED, sub.key, method, timeout, slot)
                (if (v.verified) "VERIFIED " else "NOT_VERIFIED ") + v.summary()
            }
            "set_cycle" -> {
                // Con chiavi esplicite non serve il servizio privilegiato (utile per i test di pianificazione)
                val keys = i.getStringExtra("keys")?.split(",")?.filter { it.isNotBlank() }
                    ?: sim.subscriptions().subscriptions.filter { it.inAvailable }.map { it.key }
                val cfg = CycleConfig(
                    simKeys = keys,
                    method = ControlMethod.valueOf(i.getStringExtra("method") ?: "AUTO"),
                    holdMinutes = i.getStringExtra("hold")?.toIntOrNull() ?: 1,
                    registrationTimeoutSec = i.getStringExtra("timeout")?.toIntOrNull() ?: 180,
                    retries = i.getStringExtra("retries")?.toIntOrNull() ?: 0,
                    useAlarmClock = i.getStringExtra("alarmclock") == "true",
                )
                Prefs(ctx).cycleConfigJson = cfg.toJson()
                "config=${cfg.toJson()}"
            }
            // Solo collaudo: azzera lo stato del ciclo (es. dopo prove su un modem che non spegne la SIM)
            "reset_state" -> { Prefs(ctx).cycleStateJson = null; "stato azzerato" }
            "run_cycle" -> { CycleService.start(ctx, CycleService.ACTION_RUN_NOW); "avviato" }
            "schedule" -> {
                val minutes = i.getStringExtra("minutes")?.toIntOrNull() ?: 2
                val cfg = CycleConfig.fromJson(Prefs(ctx).cycleConfigJson)
                AlarmScheduler.scheduleCycle(ctx, System.currentTimeMillis() + minutes * 60_000L, cfg?.useAlarmClock == true)
            }
            "cycle_state" -> CycleState.fromJson(Prefs(ctx).cycleStateJson)?.let {
                "finished=${it.finished} id=${it.id.toString(36)} trigger=${it.trigger} needsRecovery=${it.needsRecovery} leftOn=${it.leftOnKeys.size} outcome=${it.outcome} results=" +
                    it.results.joinToString(";") { r -> "${r.key}:act=${r.activated}:reg=${r.registered}:off=${r.disabledVerified}:sms=${r.smsReceived}:err=${r.error}" }
            } ?: "nessun ciclo"
            "airplane" -> {
                val enable = i.getStringExtra("enable") == "true"
                val op = sim.setAirplaneMode(enable)
                kotlinx.coroutines.delay(3_000)
                "ok=${op.ok} stato=${sim.airplaneMode()}"
            }
            "recover" -> { CycleService.start(ctx, CycleService.ACTION_RECOVER); "avviato" }
            "diag" -> JSONObject(sim.raw { it.runDiagnostic(i.getStringExtra("id") ?: "services") }).optString("text").take(3000)
            else -> "comando sconosciuto"
        }
    }

    private suspend fun pick(sim: SimController, key: String?) = sim.subscriptions().subscriptions.let { list ->
        if (key.isNullOrBlank() || key == "first") list.firstOrNull { it.inAvailable } else list.firstOrNull { it.key == key }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
