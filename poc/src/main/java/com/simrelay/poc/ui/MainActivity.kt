package com.simrelay.poc.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel by viewModels()

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PocTheme {
                PocRoot(vm, actions = ActivityActions(
                    requestRuntimePermissions = {
                        val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.RECEIVE_SMS)
                        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
                        permLauncher.launch(perms.toTypedArray())
                    },
                    requestExactAlarm = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                        }
                    },
                    requestBatteryExemption = {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    },
                    openAppDetails = {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                    },
                    openShizuku = {
                        val launch = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                        startActivity(launch ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                    },
                    openDeveloperOptions = {
                        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                    },
                ))
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.refreshAll()
    }
}

data class ActivityActions(
    val requestRuntimePermissions: () -> Unit,
    val requestExactAlarm: () -> Unit,
    val requestBatteryExemption: () -> Unit,
    val openAppDetails: () -> Unit,
    val openShizuku: () -> Unit,
    val openDeveloperOptions: () -> Unit,
)

@Composable
fun PocTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) darkColorScheme(primary = Color(0xFF8AB4F8))
        else lightColorScheme(primary = Color(0xFF1F5FA8)),
        content = content,
    )
}

@Composable
fun PocRoot(vm: MainViewModel, actions: ActivityActions) {
    val state by vm.state.collectAsStateWithLifecycle()
    val running by vm.cycleRunning.collectAsStateWithLifecycle()
    val progress by vm.cycleProgress.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val snackbar = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            vm.consumeMessage()
        }
    }

    val tabs = listOf(
        "Dispositivo" to Icons.Filled.Home,
        "SIM" to Icons.AutoMirrored.Filled.List,
        "Test" to Icons.Filled.PlayArrow,
        "Diagnostica" to Icons.Filled.Build,
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, (label, icon) ->
                    NavigationBarItem(
                        selected = tab == i, onClick = { tab = i },
                        icon = { Icon(icon, contentDescription = label) }, label = { Text(label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.busy != null || running) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    text = state.busy ?: progress.ifBlank { "Ciclo in corso" },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Box(Modifier.fillMaxSize()) {
                val content = PaddingValues(16.dp)
                when (tab) {
                    0 -> DeviceScreen(state, vm, actions, content)
                    1 -> SimScreen(state, vm, content)
                    2 -> TestScreen(state, running, vm, content)
                    3 -> DiagnosticsScreen(state, vm, content)
                }
            }
        }
    }
}
