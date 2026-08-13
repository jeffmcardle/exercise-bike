package com.shamsway.omni

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.util.Locale

private val Ink = Color(0xFF0B0F14)
private val Card = Color(0xFF141B23)
private val Cyan = Color(0xFF4DD0E1)
private val Amber = Color(0xFFFFCA28)
private val Green = Color(0xFF66BB6A)
private val Muted = Color(0xFF7A8896)

class MainActivity : ComponentActivity() {

    private lateinit var ble: OmniBle
    private val decoder = LiveDecoder()

    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // You are on a bike looking at this; do not let it sleep.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        ble = OmniBle(this)

        setContent {
            var sample by remember { mutableStateOf<LiveDecoder.Sample?>(null) }
            var devices by remember { mutableStateOf<List<Triple<BluetoothDevice, Int, String?>>>(emptyList()) }
            var granted by remember { mutableStateOf(false) }
            val state by ble.state.collectAsState()
            val status by ble.status.collectAsState()
            val consoleState by ble.consoleState.collectAsState()
            val scope = rememberCoroutineScope()

            val permLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result -> granted = result.values.all { it } }

            LaunchedEffect(Unit) {
                ble.onLive = { ev -> decoder.update(ev)?.let { sample = it } }
                ble.onDeviceFound = { dev, rssi, label ->
                    if (devices.none { it.first.address == dev.address }) {
                        devices = devices + Triple(dev, rssi, label)
                    }
                }
                permLauncher.launch(requiredPermissions())
            }

            MaterialTheme(colorScheme = darkColorScheme(background = Ink, surface = Card)) {
                Surface(color = Ink, modifier = Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            // Without this the status line renders under the
                            // system clock.
                            .windowInsetsPadding(WindowInsets.systemBars)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                    ) {
                        StatusBar(status, consoleState, sample?.droppedFrames ?: 0)
                        Spacer(Modifier.height(16.dp))

                        if (state == OmniBle.State.CONNECTED) {
                            LiveDisplay(sample)
                            Spacer(Modifier.height(20.dp))
                            OutlinedButton(
                                onClick = { ble.disconnect(); decoder.reset(); sample = null },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Disconnect") }
                        } else {
                            Button(
                                onClick = {
                                    devices = emptyList()
                                    if (granted) ble.startScan()
                                    else permLauncher.launch(requiredPermissions())
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(if (state == OmniBle.State.SCANNING) "Scanning…" else "Find my bike") }

                            Spacer(Modifier.height(12.dp))
                            devices.forEach { (dev, rssi, label) ->
                                DeviceRow(dev, rssi, label) {
                                    scope.launch {
                                        decoder.reset()
                                        ble.connect(dev)
                                    }
                                }
                            }
                            if (devices.isEmpty() && state == OmniBle.State.SCANNING) {
                                Text(
                                    "Make sure the console is awake — press a button on it.",
                                    color = Muted, fontSize = 14.sp
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

    override fun onDestroy() {
        super.onDestroy()
        ble.disconnect()
    }
}

@Composable
private fun StatusBar(status: String, consoleState: Int?, dropped: Int) {
    val label = when (consoleState) {
        1 -> "workout running"
        0 -> "console idle"
        else -> status
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label.uppercase(Locale.US),
            color = if (consoleState == 1) Green else Muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        if (dropped > 0) {
            Spacer(Modifier.width(8.dp))
            Text("· $dropped dropped", color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun LiveDisplay(s: LiveDecoder.Sample?) {
    Column(Modifier.fillMaxWidth()) {
        BigStat(
            value = s?.let { fmt(it.speedMph, 1) } ?: "—",
            unit = "MPH",
            color = Cyan,
            size = 96
        )
        Spacer(Modifier.height(4.dp))
        BigStat(
            value = s?.resistance?.toString() ?: "—",
            unit = "RESISTANCE",
            color = Amber,
            size = 68
        )
        Spacer(Modifier.height(20.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SmallStat("WATTS", s?.let { fmt(it.powerWatts, 0) } ?: "—", Modifier.weight(1f))
            SmallStat("MILES", s?.let { fmt(it.distanceMiles, 2) } ?: "—", Modifier.weight(1f))
            SmallStat("TIME", s?.let { clock(it.elapsedSec) } ?: "—", Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        if (s == null) {
            Text(
                "Waiting for the console. Nothing is sent until a workout is " +
                    "actually running — start pedalling.",
                color = Muted, fontSize = 14.sp
            )
        }
    }
}

@Composable
private fun BigStat(value: String, unit: String, color: Color, size: Int) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            value,
            color = color,
            fontSize = size.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            textAlign = TextAlign.Center
        )
        Text(unit, color = color.copy(alpha = 0.7f), fontSize = 13.sp, letterSpacing = 3.sp)
    }
}

@Composable
private fun SmallStat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .background(Card, RoundedCornerShape(12.dp))
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            value,
            color = Green,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
        Text(label, color = Muted, fontSize = 11.sp, letterSpacing = 1.5.sp)
    }
}

@Composable
private fun DeviceRow(
    device: BluetoothDevice,
    rssi: Int,
    label: String?,
    onClick: () -> Unit
) {
    @SuppressLint("MissingPermission")
    val name = try { device.name } catch (e: SecurityException) { null } ?: "(unnamed)"
    Surface(
        color = Card,
        shape = RoundedCornerShape(12.dp),
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Column(Modifier.padding(14.dp)) {
            Text(name, color = Color.White, fontWeight = FontWeight.Medium)
            Text(
                "${label ?: "Omni console"} · ${device.address} · $rssi dBm",
                color = Muted, fontSize = 12.sp
            )
        }
    }
}

private fun fmt(v: Double, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", v)

private fun clock(seconds: Double): String {
    val t = seconds.toInt()
    return String.format(Locale.US, "%d:%02d", t / 60, t % 60)
}
