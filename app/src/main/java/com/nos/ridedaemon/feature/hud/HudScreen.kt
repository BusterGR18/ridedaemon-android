package com.nos.ridedaemon.feature.hud

import android.Manifest
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.nos.ridedaemon.core.hud.HudConnectionState
import com.nos.ridedaemon.core.hud.HudStreamController
import com.nos.ridedaemon.core.qr.QrContent
import com.nos.ridedaemon.core.runtime.HudRuntime
import com.nos.ridedaemon.core.runtime.HudStreamService
import com.nos.ridedaemon.feature.ap.WifiApController
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun rememberHudStreamController(): HudStreamController {
    val appContext = LocalContext.current.applicationContext
    return remember(appContext) { HudRuntime.controller(appContext) }
}

@Composable
fun rememberWifiApController(
    onHudConnected: () -> Unit,
    onHudDisconnected: (WifiApController) -> Unit = {}
): WifiApController {
    val context = LocalContext.current.applicationContext
    val currentOnConnected by rememberUpdatedState(onHudConnected)
    val currentOnDisconnected by rememberUpdatedState(onHudDisconnected)
    val controller = remember(context) {
        WifiApController(
            context = context,
            onHudConnected = { currentOnConnected() },
            onHudDisconnected = { currentOnDisconnected(it) }
        )
    }

    DisposableEffect(controller) {
        controller.startWatching()
        onDispose { controller.stopWatching() }
    }

    return controller
}

fun requiredWifiPermissions(): Array<String> = buildList {
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }
}.toTypedArray()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HudScreen(
    hudQrValue: QrContent?,
    hudStreamController: HudStreamController = rememberHudStreamController(),
    onShowQrScanner: () -> Unit = {},
    onShowDebug: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val permissions = remember { requiredWifiPermissions() }
    val diagnostics by hudStreamController.diagnostics.snapshot.collectAsState()
    val isStreaming = diagnostics.state == HudConnectionState.STREAMING
    val isBusy = diagnostics.state !in setOf(HudConnectionState.IDLE, HudConnectionState.ERROR)
    var showDeveloperMenu by remember { mutableStateOf(false) }

    fun streamSessionStart() {
        try {
            HudStreamService.start(ctx.applicationContext)
        } catch (e: Exception) {
            Log.e("HudStream", "start() failed", e)
            Toast.makeText(
                ctx,
                e.message ?: "Unable to start HUD stream",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun streamSessionStop() {
        try {
            HudStreamService.stop(ctx.applicationContext)
        } catch (e: Exception) {
            Log.e("HudStream", "stop() failed", e)
        }
    }

    val streamPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result.values.all { it }) {
            streamSessionStart()
        } else {
            Toast.makeText(
                ctx,
                "Location/Wi-Fi permissions are required to connect to the HUD Wi-Fi.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    fun startWithPermissions() {
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(ctx, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) streamSessionStart()
        else streamPermissionLauncher.launch(missing.toTypedArray())
    }

    val scope = rememberCoroutineScope()
    lateinit var wifiController: WifiApController
    wifiController = rememberWifiApController(
        onHudConnected = {
            scope.launch {
                delay(8_000)
                if (
                    wifiController.isHudConnected &&
                    hudStreamController.diagnostics.snapshot.value.state in setOf(
                        HudConnectionState.IDLE,
                        HudConnectionState.ERROR
                    )
                ) {
                    streamSessionStart()
                }
            }
        },
        onHudDisconnected = {
            streamSessionStop()
        }
    )

    var pendingHudQr by remember { mutableStateOf<QrContent.HudWifi?>(null) }
    val qrPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val qr = pendingHudQr
        pendingHudQr = null
        if (result.values.all { it } && qr != null) {
            val status = wifiController.suggestHudNetwork(qr)
            if (status != WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) {
                Toast.makeText(
                    ctx,
                    "Failed to suggest HUD AP (status=$status)",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            Toast.makeText(
                ctx,
                "Location/Wi-Fi permissions are required to connect to the HUD Wi-Fi.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    LaunchedEffect(hudQrValue) {
        when (hudQrValue) {
            is QrContent.HudWifi -> {
                val missing = permissions.filter {
                    ContextCompat.checkSelfPermission(ctx, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (missing.isNotEmpty()) {
                    pendingHudQr = hudQrValue
                    qrPermissionLauncher.launch(missing.toTypedArray())
                } else {
                    val status = wifiController.suggestHudNetwork(hudQrValue)
                    if (status != WifiManager.STATUS_NETWORK_SUGGESTIONS_SUCCESS) {
                        Toast.makeText(
                            ctx,
                            "Failed to suggest HUD AP (status=$status)",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            is QrContent.BadQr -> Toast.makeText(ctx, "Invalid HUD QR", Toast.LENGTH_LONG).show()
            QrContent.Unknown, null -> Unit
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("CFMOTO Dash") },
                actions = {
                    TextButton(onClick = onShowQrScanner) { Text("Scan QR") }
                    TextButton(onClick = { showDeveloperMenu = true }) { Text("⋮") }
                    DropdownMenu(
                        expanded = showDeveloperMenu,
                        onDismissRequest = { showDeveloperMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Developer tools") },
                            onClick = {
                                showDeveloperMenu = false
                                onShowDebug()
                            }
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Motorcycle display", style = MaterialTheme.typography.titleLarge)
                    Text("HUD Wi-Fi: ${if (wifiController.isHudConnected) "Connected" else "Not connected"}")
                    Text("Projection: ${userFacingState(diagnostics.state)}")
                    diagnostics.lastError?.takeIf { diagnostics.state == HudConnectionState.ERROR }?.let {
                        Text(it, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = ::startWithPermissions, enabled = !isBusy) {
                    Text(if (isStreaming) "Connected" else "Connect")
                }
                OutlinedButton(onClick = ::streamSessionStop, enabled = isBusy) {
                    Text("Disconnect")
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Navigation", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (isStreaming) {
                            "The motorcycle display is active. Streaming will continue when this app is in the background or the phone is locked."
                        } else {
                            "Connect to the motorcycle display to begin navigation projection."
                        }
                    )
                }
            }
        }
    }
}

private fun userFacingState(state: HudConnectionState): String = when (state) {
    HudConnectionState.IDLE -> "Disconnected"
    HudConnectionState.DISCOVERING -> "Finding display…"
    HudConnectionState.HOST_RESOLVED,
    HudConnectionState.STARTING_SESSION,
    HudConnectionState.WAITING_FOR_VIEW_AREA,
    HudConnectionState.STARTING_ENCODER -> "Connecting…"
    HudConnectionState.STREAMING -> "Connected"
    HudConnectionState.STOPPING -> "Disconnecting…"
    HudConnectionState.ERROR -> "Connection failed"
}
