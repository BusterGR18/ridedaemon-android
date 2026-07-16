package com.nos.ridedaemon.feature.hud

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.wifi.WifiManager
import android.os.Build
import android.text.format.DateFormat
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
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
import androidx.core.graphics.toColorInt
import com.nos.ridedaemon.R
import com.nos.ridedaemon.core.hud.DoubleBufferedValue
import com.nos.ridedaemon.core.hud.HudConnectionState
import com.nos.ridedaemon.core.hud.HudElement
import com.nos.ridedaemon.core.hud.HudScaleMode
import com.nos.ridedaemon.core.hud.HudScene
import com.nos.ridedaemon.core.hud.HudStreamController
import com.nos.ridedaemon.core.qr.QrContent
import com.nos.ridedaemon.feature.ap.WifiApController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable
fun rememberHudStreamController(): HudStreamController {
    val appContext = LocalContext.current.applicationContext
    val controller = remember { HudStreamController(appContext) }

    DisposableEffect(controller) {
        onDispose { controller.stop() }
    }

    return controller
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

fun Context.getActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.getActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HudScreen(
    hudQrValue: QrContent?,
    hudStreamController: HudStreamController = rememberHudStreamController(),
    onShowQrScanner: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val permissions = remember { requiredWifiPermissions() }
    val diagnostics by hudStreamController.diagnostics.snapshot.collectAsState()
    val isStreaming = diagnostics.state == HudConnectionState.STREAMING
    val isBusy = diagnostics.state !in setOf(HudConnectionState.IDLE, HudConnectionState.ERROR)

    fun streamSessionStart() {
        try {
            hudStreamController.start()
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
            hudStreamController.stop()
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
            ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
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

    var selectedScene by remember { mutableStateOf("Diagnostics") }
    val timeBuffer = remember { DoubleBufferedValue("--:--:--") }
    val timeFormatter = remember {
        if (DateFormat.is24HourFormat(ctx)) {
            DateTimeFormatter.ofPattern("HH:mm:ss")
        } else {
            DateTimeFormatter.ofPattern("hh:mm:ss a")
        }
    }

    LaunchedEffect(hudQrValue) {
        when (hudQrValue) {
            is QrContent.HudWifi -> {
                val missing = permissions.filter {
                    ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED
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

    LaunchedEffect(isStreaming) {
        if (!isStreaming) return@LaunchedEffect
        while (isActive) {
            timeBuffer.publish(timeFormatter.format(LocalTime.now()))
            delay(1_000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Moto HUD Dev") },
                actions = {
                    TextButton(onClick = onShowQrScanner) { Text("Scan QR") }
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
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "HUD AP: ${if (wifiController.isHudConnected) "ONLINE" else "OFFLINE"}",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "State: ${diagnostics.state.name}",
                style = MaterialTheme.typography.titleMedium
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = ::startWithPermissions, enabled = !isBusy) { Text("Start") }
                OutlinedButton(onClick = ::streamSessionStop, enabled = isBusy) { Text("Stop") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        try {
                            hudStreamController.setDiagnosticScene()
                            selectedScene = "Diagnostics"
                        } catch (e: Exception) {
                            Toast.makeText(ctx, e.message, Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = isStreaming && selectedScene != "Diagnostics"
                ) {
                    Text("Diagnostics scene")
                }

                Button(
                    onClick = {
                        try {
                            hudStreamController.setRendererScene(buildTimeScene(timeBuffer))
                            selectedScene = "Time"
                        } catch (e: Exception) {
                            Toast.makeText(ctx, e.message, Toast.LENGTH_SHORT).show()
                        }
                    },
                    enabled = isStreaming && selectedScene != "Time"
                ) {
                    Text("Time scene")
                }
            }

            OutlinedButton(
                onClick = {
                    try {
                        val sendIntent = hudStreamController.createDiagnosticsShareIntent()
                        ctx.startActivity(Intent.createChooser(sendIntent, "Share diagnostics"))
                    } catch (e: Exception) {
                        Toast.makeText(ctx, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            ) {
                Text("Share diagnostics log")
            }

            DiagnosticsCard(diagnostics)
        }
    }
}

@Composable
private fun DiagnosticsCard(diagnostics: com.nos.ridedaemon.core.hud.HudDiagnosticsSnapshot) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text("Stream diagnostics", style = MaterialTheme.typography.titleMedium)
            Text("Video: 800×400 · H.264 · target 30 fps · 2.5 Mbps")
            Text("Render: ${"%.1f".format(diagnostics.renderFps)} fps · ${diagnostics.renderedFrames} frames")
            Text("Encoder: ${"%.1f".format(diagnostics.encoderFps)} fps · ${diagnostics.encodedFrames} frames")
            Text("Measured bitrate: ${"%.2f".format(diagnostics.encodedBitrateBps / 1_000_000.0)} Mbps")
            Text("Pushed: ${diagnostics.pushedFrames} · failures: ${diagnostics.pushFailures}")
            Text("Missed render deadlines: ${diagnostics.missedRenderDeadlines}")
            Text("Last HUD event: ${diagnostics.lastHudEvent}")
            diagnostics.lastError?.let {
                Text("Last error: $it", color = MaterialTheme.colorScheme.error)
            }

            if (diagnostics.recentLogs.isNotEmpty()) {
                Text(
                    "Recent events",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
                diagnostics.recentLogs.takeLast(5).forEach { entry ->
                    Text(entry.asText(), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private fun buildTimeScene(timeBuffer: DoubleBufferedValue<String>): HudScene = HudScene(
    clearColor = Color.LTGRAY,
    designWidth = 800f,
    designHeight = 400f,
    scaleMode = HudScaleMode.FILL,
    elements = listOf(
        HudElement.AnimatedImage(
            z = 0,
            frameResIds = listOf(R.drawable.home_f0, R.drawable.home_f1),
            frameDurationMs = 200,
            left = 0f,
            top = 0f,
            width = 800f,
            height = 400f
        ),
        HudElement.TextDynamic(
            z = 1,
            prefix = "",
            value = timeBuffer,
            x = 50f,
            y = 80f,
            color = "#FF7CFFB2".toColorInt(),
            sizePx = 32f
        ),
        HudElement.SineWave(
            z = 2,
            x = 235f,
            y = 370f,
            width = 360f,
            amplitude = 15f,
            wavelength = 140f,
            phaseSpeedRadPerSec = 3.0f,
            samples = 160,
            color = 0xFF7CFFB2.toInt(),
            strokeWidth = 1f
        )
    )
)
