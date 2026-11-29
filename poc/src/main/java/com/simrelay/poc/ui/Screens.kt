@file:OptIn(ExperimentalLayoutApi::class)

package com.simrelay.poc.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.simrelay.poc.cycle.AlarmScheduler
import com.simrelay.poc.diag.Diagnostics
import com.simrelay.poc.sim.ControlMethod
import com.simrelay.privileged.EngineStatus
import com.simrelay.privileged.ServiceStateSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ============================================================ componenti

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun KV(k: String, v: String?) {
    Row(Modifier.fillMaxWidth()) {
        Text(k, Modifier.weight(0.42f), style = MaterialTheme.typography.bodySmall)
        Text(v ?: "—", Modifier.weight(0.58f), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun Mono(text: String) {
    SelectionContainer {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
    }
}

@Composable
private fun Badge(text: String, on: Boolean?) {
    val mark = when (on) { true -> "✓"; false -> "✗"; null -> "?" }
    AssistChip(onClick = {}, label = { Text("$mark $text", fontSize = 12.sp) })
}

@Composable
private fun Stepper(label: String, value: Int, step: Int, min: Int, max: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(onClick = { onChange((value - step).coerceAtLeast(min)) }) { Text("−") }
        Text("$value", Modifier.padding(horizontal = 12.dp), fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = { onChange((value + step).coerceAtMost(max)) }) { Text("+") }
    }
}

@Composable
private fun ConfirmDialog(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text("Conferma") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

private fun fmt(t: Long) = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ITALY).format(Date(t))

private fun oneUi(raw: String?): String? {
    val v = raw?.toIntOrNull() ?: return raw?.takeIf { it.isNotBlank() }
    return "${v / 10000}.${(v % 10000) / 100} ($raw)"
}

// ============================================================ Dispositivo

@Composable
fun DeviceScreen(state: UiState, vm: MainViewModel, actions: ActivityActions, padding: PaddingValues) {
    LazyColumn(contentPadding = padding) {
        item {
            Section("Motore privilegiato: Shizuku") {
                KV("Stato", when (state.engine) {
                    EngineStatus.READY -> "pronto"
                    EngineStatus.NOT_INSTALLED -> "Shizuku non installato"
                    EngineStatus.NOT_RUNNING -> "Shizuku installato ma non avviato"
                    EngineStatus.PERMISSION_REQUIRED -> "permesso da concedere"
                    EngineStatus.PERMISSION_DENIED -> "permesso negato"
                })
                KV("Versione Shizuku", state.shizukuVersion)
                KV("Identità server", when (state.serverUid) { 0 -> "root"; 2000 -> "shell (ADB)"; null -> null; else -> "uid ${state.serverUid}" })
                Text(
                    when (state.engine) {
                        EngineStatus.NOT_INSTALLED -> "Installa Shizuku (gratuito, open source) dalla pagina ufficiale o dal Play Store."
                        EngineStatus.NOT_RUNNING -> "Avvia Shizuku: Opzioni sviluppatore → Debug wireless attivo (Wi-Fi connesso), poi in Shizuku \"Avvia\" (abbinamento solo la prima volta). In alternativa da PC: scripts/adb/setup.sh."
                        EngineStatus.PERMISSION_REQUIRED, EngineStatus.PERMISSION_DENIED -> "Concedi a SIM Relay PoC il permesso Shizuku (se negato in modo permanente: app Shizuku → Applicazioni autorizzate)."
                        EngineStatus.READY -> "Le operazioni SIM vengono eseguite con l'identità shell tramite Shizuku."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = actions.openShizuku) { Text(if (state.shizukuVersion == null) "Installa Shizuku" else "Apri Shizuku") }
                    if (state.engine == EngineStatus.PERMISSION_REQUIRED || state.engine == EngineStatus.PERMISSION_DENIED)
                        Button(onClick = vm::requestShizukuPermission) { Text("Concedi permesso") }
                    OutlinedButton(onClick = actions.openDeveloperOptions) { Text("Opzioni sviluppatore") }
                    OutlinedButton(onClick = vm::refreshAll) { Text("Aggiorna") }
                }
            }
        }
        item {
            Section("Permessi") {
                state.permissions.forEach { (k, v) -> KV(k, if (v) "✓ concesso" else "✗ mancante") }
                Text("Se il permesso SMS risulta bloccato (app installata da file, Android 15+): Dettagli app → ⋮ → \"Consenti impostazioni con restrizioni\".",
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = actions.requestRuntimePermissions) { Text("Richiedi permessi") }
                    OutlinedButton(onClick = actions.requestExactAlarm) { Text("Allarmi esatti") }
                    OutlinedButton(onClick = actions.requestBatteryExemption) { Text("Batteria: senza restrizioni") }
                    OutlinedButton(onClick = actions.openAppDetails) { Text("Dettagli app") }
                }
            }
        }
        item {
            Section("Dispositivo (letto dal servizio privilegiato)") {
                if (state.deviceInfo.isEmpty()) Text("Disponibile quando Shizuku è pronto.", style = MaterialTheme.typography.bodySmall)
                val d = state.deviceInfo
                KV("Modello", d["ro.product.model"])
                KV("Android", d["ro.build.version.release"]?.let { "$it (SDK ${d["ro.build.version.sdk"]})" })
                KV("One UI", oneUi(d["ro.build.version.oneui"]))
                KV("Build", d["ro.build.display.id"])
                KV("Patch sicurezza", d["ro.build.version.security_patch"])
                KV("CSC", d["ro.csc.sales_code"])
                KV("Baseband", d["gsm.version.baseband"])
                KV("Config multi-SIM", d["persist.radio.multisim.config"])
                KV("Modem attivi max", d["telephony.active_modems.max_count"])
            }
        }
        state.uiccInfo?.let { info ->
            item { Section("UICC / eUICC (slot, porte, MEP)") { Mono(info) } }
        }
    }
}

// ============================================================ SIM

@Composable
fun SimScreen(state: UiState, vm: MainViewModel, padding: PaddingValues) {
    var pendingDisable by remember { mutableStateOf<Pair<SimRow, ControlMethod>?>(null) }
    var airplaneConfirm by remember { mutableStateOf<Boolean?>(null) }

    pendingDisable?.let { (row, method) ->
        ConfirmDialog(
            "Interrompere una linea in uso?",
            "${row.sub.label} è attualmente attiva" +
                (if (row.isDefaultData || row.isDefaultVoice) " ed è la SIM predefinita per dati/chiamate" else "") +
                ". Disattivandola non riceverà chiamate né SMS finché non verrà riattivata.",
            onConfirm = { vm.setSim(row, false, method) },
            onDismiss = { pendingDisable = null },
        )
    }
    airplaneConfirm?.let { enable ->
        ConfirmDialog("Modalità aereo", if (enable) "Attivare la modalità aereo? Tutte le linee si disconnettono." else "Disattivare la modalità aereo?",
            onConfirm = { vm.setAirplane(enable) }, onDismiss = { airplaneConfirm = null })
    }

    val available = state.sims.filter { it.sub.inAvailable }
    val historic = state.sims.filter { !it.sub.inAvailable }

    LazyColumn(contentPadding = padding) {
        item {
            Section("Riepilogo") {
                if (state.engine != EngineStatus.READY) Text("Shizuku non pronto: stato SIM non leggibile.", color = MaterialTheme.colorScheme.error)
                KV("Subscription note al sistema", "${state.sims.size}")
                KV("Disponibili (SIM presenti / profili eSIM)", "${available.size}")
                KV("Attive", "${available.count { it.sub.inActive }}")
                KV("Registrate sulla rete", "${available.count { it.serviceState?.registeredCellular == true }}")
                KV("Spegnimento dinamico SIM fisiche (modem)", when (state.canDisablePhysical) {
                    true -> "supportato"; false -> "NON supportato: usare Alimentazione SIM"; null -> "sconosciuto"
                })
                KV("Visibili senza privilegi", state.sims.count { it.visibleUnprivileged == true }.toString() +
                    if (state.sims.any { it.visibleUnprivileged == null }) " (permesso telefono mancante)" else "")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Modalità aereo: ${when (state.airplane) { true -> "ON"; false -> "OFF"; null -> "?" }}", Modifier.weight(1f))
                    OutlinedButton(onClick = { airplaneConfirm = state.airplane != true }) {
                        Text(if (state.airplane == true) "Disattiva" else "Attiva")
                    }
                }
                OutlinedButton(onClick = vm::refreshSims) { Text("Aggiorna stato") }
            }
        }
        items(available, key = { it.sub.key + it.sub.subId }) { row ->
            SimCard(row, state, vm, inCycle = row.sub.key in state.config.simKeys) { method ->
                val inUse = row.sub.inActive && (row.serviceState?.registeredCellular == true || row.isDefaultData || row.isDefaultVoice)
                if (inUse) pendingDisable = row to method else vm.setSim(row, false, method)
            }
        }
        if (historic.isNotEmpty()) item {
            Section("Subscription storiche (non presenti ora)") {
                historic.forEach { r ->
                    Text("• ${r.sub.label} — ${r.sub.typeLabel}, subId ${r.sub.subId}, chiave ${r.sub.key}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SimCard(row: SimRow, state: UiState, vm: MainViewModel, inCycle: Boolean, onDisable: (ControlMethod) -> Unit) {
    val s = row.sub
    val ss = row.serviceState
    val methods = if (s.isEmbedded) ControlMethod.entries.toList()
    else listOf(ControlMethod.AUTO, ControlMethod.UICC_APPS, ControlMethod.SIM_POWER)
    var method by remember(s.key) { mutableStateOf(ControlMethod.AUTO) }

    Section("${s.label} · ${s.typeLabel}") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Badge("attiva", s.inActive)
            Badge("UICC abilitata", s.uiccAppsEnabled)
            Badge("registrata", ss?.registeredCellular)
            Badge("in ricerca", ss?.searchingCellular)
            Badge("visibile senza privilegi", row.visibleUnprivileged)
            if (row.isDefaultData) Badge("dati predefiniti", true)
        }
        KV("Operatore", s.carrierName)
        KV("Paese / MCC-MNC", "${s.countryIso ?: "?"} · ${s.mcc ?: "?"}-${s.mnc ?: "?"}")
        KV("Numero", s.numberMasked ?: "non disponibile")
        KV("Slot / subId", "${s.slotIndex} / ${s.subId}")
        if (s.isEmbedded) KV("cardId / porta", "${s.cardId} / ${s.portIndex}")
        KV("Chiave stabile", s.key + if (!s.hasIccid) " (senza ICCID)" else "")
        KV("Stato SIM", ServiceStateSnapshot.simStateLabel(ss?.simState))
        KV("Voce / Dati", "${ServiceStateSnapshot.voiceStateLabel(ss?.voiceState)} / ${ServiceStateSnapshot.voiceStateLabel(ss?.dataState)}")
        KV("Rete", ss?.operator?.let { it + if (ss.roaming == true) " (roaming)" else "" })
        KV("Segnale (0-4)", ss?.signalLevel?.toString())
        HorizontalDivider()
        Text("Metodo di controllo", style = MaterialTheme.typography.labelMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            methods.forEach { m -> FilterChip(selected = method == m, onClick = { method = m }, label = { Text(m.label, fontSize = 12.sp) }) }
        }
        Text(method.description, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = state.busy == null, onClick = { vm.setSim(row, true, method) }) { Text("Attiva e verifica") }
            OutlinedButton(enabled = state.busy == null, onClick = { onDisable(method) }) { Text("Disattiva e verifica") }
        }
        state.verdicts[s.key]?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = inCycle, onCheckedChange = { vm.toggleSimInCycle(s.key) })
            Text("Includi nel ciclo di test")
        }
    }
}

// ============================================================ Test

@Composable
fun TestScreen(state: UiState, running: Boolean, vm: MainViewModel, padding: PaddingValues) {
    val cfg = state.config
    var airplaneTestConfirm by remember { mutableStateOf(false) }
    var disableAllConfirm by remember { mutableStateOf(false) }

    if (airplaneTestConfirm) ConfirmDialog(
        "Test modalità aereo",
        "La modalità aereo verrà DISATTIVATA, si attenderà la registrazione delle SIM attive, poi verrà ATTIVATA e lasciata attiva. Lo stato Wi-Fi viene registrato prima e dopo.",
        onConfirm = { vm.airplaneCycleTest() }, onDismiss = { airplaneTestConfirm = false },
    )
    if (disableAllConfirm) ConfirmDialog(
        "Disattivare tutte le SIM gestite?",
        "Verranno disattivate le ${cfg.simKeys.size} SIM incluse nel ciclo, con il metodo ${cfg.method.label}.",
        onConfirm = { vm.disableAllManaged() }, onDismiss = { disableAllConfirm = false },
    )

    LazyColumn(contentPadding = padding) {
        item {
            Section("Configurazione ciclo") {
                Text("SIM nel ciclo (in ordine):", style = MaterialTheme.typography.labelMedium)
                if (cfg.simKeys.isEmpty()) Text("Nessuna: selezionale nella scheda SIM.", style = MaterialTheme.typography.bodySmall)
                cfg.simKeys.forEachIndexed { i, key ->
                    val label = state.sims.firstOrNull { it.sub.key == key }?.sub?.let { "${it.label} (${it.typeLabel})" } ?: "chiave $key (non presente)"
                    Text("${i + 1}. $label", style = MaterialTheme.typography.bodySmall)
                }
                Text("Metodo", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ControlMethod.entries.forEach { m ->
                        FilterChip(selected = cfg.method == m, onClick = { vm.updateConfig { it.copy(method = m) } }, label = { Text(m.label, fontSize = 12.sp) })
                    }
                }
                Stepper("Permanenza dopo registrazione (min)", cfg.holdMinutes, 1, 1, 60) { v -> vm.updateConfig { it.copy(holdMinutes = v) } }
                Stepper("Timeout registrazione (s)", cfg.registrationTimeoutSec, 30, 30, 900) { v -> vm.updateConfig { it.copy(registrationTimeoutSec = v) } }
                Stepper("Tentativi aggiuntivi", cfg.retries, 1, 0, 3) { v -> vm.updateConfig { it.copy(retries = v) } }
                Stepper("Ripeti ogni (min, 0 = no)", cfg.repeatMinutes, 30, 0, 2880) { v -> vm.updateConfig { it.copy(repeatMinutes = v) } }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Usa setAlarmClock (più affidabile in Doze)", Modifier.weight(1f))
                    Switch(checked = cfg.useAlarmClock, onCheckedChange = { v -> vm.updateConfig { it.copy(useAlarmClock = v) } })
                }
            }
        }
        item {
            Section("Esecuzione") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !running && cfg.simKeys.isNotEmpty(), onClick = vm::runCycleNow) { Text("Avvia ciclo ora") }
                    OutlinedButton(enabled = cfg.simKeys.isNotEmpty(), onClick = { vm.scheduleIn(2) }) { Text("Tra 2 min (schermo spento)") }
                    OutlinedButton(enabled = cfg.simKeys.isNotEmpty(), onClick = { vm.scheduleIn(15) }) { Text("Tra 15 min (Doze)") }
                    OutlinedButton(onClick = vm::cancelSchedule) { Text("Annulla pianificazione") }
                    OutlinedButton(enabled = cfg.simKeys.isNotEmpty(), onClick = { disableAllConfirm = true }) { Text("Disattiva tutte le SIM gestite") }
                    OutlinedButton(onClick = vm::recoverNow) { Text("Recupera ciclo interrotto") }
                }
                KV("Prossimo ciclo", if (state.nextAlarmAt > 0) AlarmScheduler.fmt(state.nextAlarmAt) else "non pianificato")
            }
        }
        state.lastCycle?.let { c ->
            item {
                Section("Ultimo ciclo") {
                    KV("Avvio", "${fmt(c.startedAt)} (${c.trigger})")
                    KV("Fase", c.phase)
                    KV("Esito", c.outcome ?: if (running) "in corso" else "NON terminato (usa Recupera)")
                    c.results.forEach { r ->
                        Text("• ${r.label}: attivata ${yn(r.activated)}, registrata ${yn(r.registered)}" +
                            (r.registrationSeconds?.let { " in ${it}s" } ?: "") +
                            ", SMS ${r.smsReceived}, spenta verificata ${yn(r.disabledVerified)}" +
                            (r.error?.let { "\n  errore: $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        item {
            Section("Fallback modalità aereo") {
                Text("Verifica se l'alternativa basata sulla modalità aereo è controllabile su questo dispositivo. Non è equivalente al controllo per singola SIM.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { airplaneTestConfirm = true }) { Text("Esegui test aereo (≈3 min)") }
            }
        }
        item {
            Section("Come eseguire i test 8–12") {
                Text(
                    "8 Schermo spento: \"Tra 2 min\", spegni lo schermo, attendi la notifica di report.\n" +
                        "9 Telefono bloccato: come sopra con blocco sicuro attivo.\n" +
                        "10 Senza computer: scollega il PC dopo aver avviato Shizuku e ripeti 8.\n" +
                        "11 Riavvio: riavvia con un ciclo pianificato o in corso; controlla gli eventi \"boot\" e \"recover\".\n" +
                        "12 Doze: \"Tra 15 min\", schermo spento e telefono fermo, oppure scripts/adb/doze-test.sh.\n" +
                        "Dettagli in docs/03-poc-piano-test.md.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

private fun yn(b: Boolean) = if (b) "sì" else "no"

// ============================================================ Diagnostica

@Composable
fun DiagnosticsScreen(state: UiState, vm: MainViewModel, padding: PaddingValues) {
    var toggles by remember { mutableStateOf(false) }
    var airplane by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    if (confirm) ConfirmDialog(
        "Avviare il collaudo?",
        (if (toggles) "Ogni SIM verrà spenta e riaccesa con ciascun metodo (alcuni minuti per SIM): durante il test le linee non ricevono chiamate né SMS. Lo stato iniziale viene sempre ripristinato. " else "") +
            (if (airplane) "La modalità aereo verrà attivata per circa un minuto. " else "") +
            "Tieni l'app aperta fino alla fine.",
        onConfirm = { vm.runSelfTest(toggles, airplane) }, onDismiss = { confirm = false },
    )
    LazyColumn(contentPadding = padding) {
        item {
            Section("Collaudo automatico (senza computer)") {
                Text("Raccoglie le informazioni del telefono e, se scegli, prova ogni metodo di spegnimento su ogni SIM verificando lo stato reale. Al termine condividi il report (Telegram, email…): non contiene numeri completi, ICCID né testi SMS.",
                    style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = toggles, onCheckedChange = { toggles = it }); Spacer(Modifier.width(8.dp))
                    Text("Test spegnimento/accensione SIM", style = MaterialTheme.typography.bodyMedium)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = airplane, onCheckedChange = { airplane = it }); Spacer(Modifier.width(8.dp))
                    Text("Test modalità aereo", style = MaterialTheme.typography.bodyMedium)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = state.busy == null, onClick = { confirm = true }) { Text("Avvia collaudo") }
                    OutlinedButton(enabled = state.selfTestReport != null, onClick = vm::shareSelfTest) { Text("Condividi report") }
                }
                state.selfTestReport?.let { Mono(it.lineSequence().takeWhile { l -> l.isNotBlank() || it.startsWith("=") }.take(40).joinToString("\n")) }
            }
        }
        item {
            Section("Report") {
                Text("Il report è sanitizzato (ICCID, IMSI, IMEI e numeri mascherati) e non contiene testi SMS.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.exportReport(false) }) { Text("Esporta report") }
                    OutlinedButton(onClick = { vm.exportReport(true) }) { Text("Report completo (dumpsys)") }
                }
            }
        }
        item {
            Section("Confronto con SIM Manager Samsung") {
                Text("1) Snapshot A  2) cambia lo stato di una SIM dal SIM Manager di Samsung  3) Snapshot B: vengono mostrate le differenze.",
                    style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = state.engine == EngineStatus.READY, onClick = vm::takeSnapshotA) { Text("Snapshot A") }
                    OutlinedButton(enabled = state.snapshotA != null, onClick = vm::takeSnapshotBAndDiff) { Text("Snapshot B + differenze") }
                }
                state.snapshotDiff?.let { d -> Mono(if (d.isEmpty()) "Nessuna differenza" else d.joinToString("\n")) }
            }
        }
        item {
            Section("Diagnostica privilegiata (sola lettura)") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Diagnostics.PRIVILEGED_IDS.forEach { id ->
                        OutlinedButton(enabled = state.engine == EngineStatus.READY, onClick = { vm.runDiagnostic(id) }) { Text(id, fontSize = 11.sp) }
                    }
                }
                if (state.diagOutput.isNotBlank()) Mono(state.diagOutput.take(30_000) +
                    if (state.diagOutput.length > 30_000) "\n… (troncato: usa Esporta report)" else "")
            }
        }
        item {
            Section("Eventi (${state.events.size})") {
                Row {
                    OutlinedButton(onClick = vm::refreshAll) { Text("Aggiorna") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = vm::clearLog) { Text("Svuota") }
                }
            }
        }
        items(state.events) { e ->
            Text("${fmt(e.time)} [${e.type}] ${e.message}", style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 2.dp))
        }
    }
}
