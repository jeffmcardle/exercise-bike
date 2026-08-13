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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.shamsway.omni.health.CompletedRide
import com.shamsway.omni.health.DebugRide
import com.shamsway.omni.health.HealthConnectSync
import com.shamsway.omni.health.HealthSyncSettings
import com.shamsway.omni.health.HealthSyncUi
import com.shamsway.omni.health.RideRecorder
import com.shamsway.omni.health.rememberHealthPermissionState
import com.shamsway.omni.health.userMessage
import com.shamsway.omni.ui.DiscoveredBike
import com.shamsway.omni.ui.RidePhase
import com.shamsway.omni.ui.RideScreen
import com.shamsway.omni.ui.RideSummary
import com.shamsway.omni.ui.RideTrace
import com.shamsway.omni.ui.SettingsSheet
import com.shamsway.omni.ui.theme.AppTheme
import kotlinx.coroutines.launch

/**
 * Host for the ride screen.
 *
 * All this does is fold the three BLE signals — connection state, console state
 * and the decoded sample — into the single [RidePhase] the UI switches on. The
 * transport and protocol layers are untouched.
 */
class MainActivity : ComponentActivity() {

    private lateinit var ble: OmniBle
    private val decoder = LiveDecoder()

    /** Second consumer of the decoded stream, alongside the chart's RideTrace.
     *  Keeps only the scalars a Health Connect summary needs. */
    private val recorder = RideRecorder()

    /** Lazy so it is built once for the activity rather than per composition.
     *  It does initialise at first composition — the availability check is
     *  meant to run at startup — but that is only a PackageManager lookup and
     *  a client handle; no IPC happens until a record is actually written. */
    private val healthSync by lazy { HealthConnectSync(this) }

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("MissingPermission")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // You are on a bike looking at this; do not let it sleep.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        ble = OmniBle(this)

        setContent {
            var sample by remember { mutableStateOf<LiveDecoder.Sample?>(null) }
            // Every sample the chart plots. Lives here rather than in the chart
            // so it survives recomposition of the ride layout, and so it is
            // cleared by the same three paths that reset the decoder.
            var trace by remember { mutableStateOf(RideTrace.EMPTY) }
            var devices by remember { mutableStateOf<List<DiscoveredBike>>(emptyList()) }
            // The screen deals in addresses so it stays previewable; the actual
            // BluetoothDevice handles stay here rather than being threaded
            // through the UI layer.
            val handles = remember { mutableMapOf<String, BluetoothDevice>() }
            var granted by remember { mutableStateOf(false) }
            var peakMph by remember { mutableStateOf(0.0) }
            var summary by remember { mutableStateOf<RideSummary?>(null) }
            var prevConsole by remember { mutableStateOf<Int?>(null) }
            var showSettings by remember { mutableStateOf(false) }

            var dynamicColor by rememberSaveable { mutableStateOf(true) }
            var goalMinutes by rememberSaveable { mutableStateOf(30) }
            var maxResistance by rememberSaveable { mutableStateOf(20) }

            // Health Connect. The toggle is read from SharedPreferences rather
            // than rememberSaveable — see HealthSyncSettings for why this one
            // has to outlive the process and the others do not.
            val healthPerms = rememberHealthPermissionState(healthSync)
            var syncEnabled by remember { mutableStateOf(HealthSyncSettings.isEnabled(this)) }
            // Survives dismissing the summary card, so "Sync now" still has a
            // target afterwards. Replaced by the next ride, never cleared.
            var lastRide by remember { mutableStateOf<CompletedRide?>(null) }
            var syncNote by remember { mutableStateOf<String?>(null) }
            var syncing by remember { mutableStateOf(false) }

            val state by ble.state.collectAsState()
            val status by ble.status.collectAsState()
            val consoleState by ble.consoleState.collectAsState()
            val scope = rememberCoroutineScope()
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

            val permLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { result -> granted = result.values.all { it } }

            LaunchedEffect(Unit) {
                ble.onLive = { ev ->
                    decoder.update(ev)?.let {
                        sample = it
                        trace = trace.plus(it)
                        recorder.append(it)
                        if (it.speedMph > peakMph) peakMph = it.speedMph
                    }
                }
                ble.onDeviceFound = { dev, rssi, label ->
                    if (devices.none { it.address == dev.address }) {
                        val name = try { dev.name } catch (e: SecurityException) { null }
                        handles[dev.address] = dev
                        devices = devices + DiscoveredBike(
                            address = dev.address,
                            name = name ?: "(unnamed)",
                            label = label,
                            rssi = rssi,
                        )
                    }
                }
                permLauncher.launch(requiredPermissions())
            }

            // The console commits its stored record only on "End Workout", so
            // the record for the ride that just finished is not readable at the
            // moment we want to draw a summary. Snapshot the decoder's own
            // accumulators on the 1 -> 0 console-state edge instead.
            LaunchedEffect(consoleState) {
                val s = sample
                if (prevConsole == 1 && consoleState == 0 && s != null && s.elapsedSec > 0) {
                    summary = RideSummary(
                        distanceMiles = s.distanceMiles,
                        elapsedSec = s.elapsedSec,
                        avgSpeedMph = s.distanceMiles / (s.elapsedSec / 3600.0),
                        avgPowerWatts = s.energyJoules / s.elapsedSec,
                        energyJoules = s.energyJoules,
                        peakSpeedMph = peakMph,
                        droppedFrames = s.droppedFrames,
                    )

                    // Same edge, second consumer. Snapshot before clearing, so
                    // a back-to-back workout on this connection starts from a
                    // fresh baseline rather than inheriting this ride's totals.
                    val ride = recorder.complete()
                    recorder.clear()
                    if (ride != null) {
                        lastRide = ride
                        syncNote = null
                        if (syncEnabled) {
                            // Deliberately launched in the screen's scope rather
                            // than awaited here. This effect is keyed on
                            // consoleState, so the next state change would
                            // cancel an in-flight insert and the ride would go
                            // unsaved with nothing to show for it.
                            scope.launch {
                                syncing = true
                                // Idempotent by construction: if "Sync now"
                                // also fires for this ride, one is a no-op.
                                syncNote = healthSync.sync(ride).userMessage()
                                syncing = false
                            }
                        }
                    }
                }
                prevConsole = consoleState
            }

            val phase: RidePhase = when {
                summary != null -> RidePhase.Summary(summary!!)
                state == OmniBle.State.CONNECTED && sample != null ->
                    RidePhase.Riding(sample!!)
                state == OmniBle.State.CONNECTED ->
                    RidePhase.Ready(
                        "Nothing is sent until a workout starts on the console. " +
                            "Start pedalling."
                    )
                state == OmniBle.State.CONNECTING -> RidePhase.Connecting(status)
                else -> RidePhase.Waiting(
                    scanning = state == OmniBle.State.SCANNING,
                    devices = devices,
                    message = status,
                )
            }

            AppTheme(dynamicColor = dynamicColor) {
                RideScreen(
                    phase = phase,
                    trace = trace,
                    modifier = Modifier,
                    goalSeconds = goalMinutes * 60,
                    maxResistance = maxResistance,
                    healthSyncNote = syncNote,
                    onScan = {
                        devices = emptyList()
                        if (granted) ble.startScan() else permLauncher.launch(requiredPermissions())
                    },
                    onConnect = { address ->
                        scope.launch {
                            decoder.reset()
                            recorder.clear()
                            peakMph = 0.0
                            sample = null
                            trace = RideTrace.EMPTY
                            handles[address]?.let { dev -> ble.connect(dev) }
                        }
                    },
                    onDisconnect = {
                        ble.disconnect()
                        decoder.reset()
                        recorder.clear()
                        sample = null
                        trace = RideTrace.EMPTY
                        peakMph = 0.0
                    },
                    onDismissSummary = {
                        summary = null
                        sample = null
                        trace = RideTrace.EMPTY
                        peakMph = 0.0
                        decoder.reset()
                        recorder.clear()
                        // syncNote is cleared with the card it was drawn on;
                        // lastRide deliberately is not, so "Sync now" still
                        // works after dismissing.
                        syncNote = null
                    },
                    onOpenSettings = { showSettings = true },
                )

                if (showSettings) {
                    SettingsSheet(
                        sheetState = sheetState,
                        dynamicColor = dynamicColor,
                        goalMinutes = goalMinutes,
                        maxResistance = maxResistance,
                        health = HealthSyncUi(
                            availability = healthPerms.availability,
                            granted = healthPerms.granted,
                            enabled = syncEnabled,
                            hasRide = lastRide != null,
                            busy = syncing,
                            note = syncNote,
                            showDebugTools = BuildConfig.DEBUG,
                        ),
                        onDynamicColorChange = { dynamicColor = it },
                        onGoalMinutesChange = { goalMinutes = it },
                        onMaxResistanceChange = { maxResistance = it },
                        onHealthSyncEnabledChange = { on ->
                            syncEnabled = on
                            HealthSyncSettings.setEnabled(this@MainActivity, on)
                            // Turning it on is the natural moment to ask, and
                            // it is a tap rather than app launch — which is the
                            // whole point of not asking at startup.
                            if (on && !healthPerms.granted) healthPerms.request()
                        },
                        onGrantHealthAccess = { healthPerms.request() },
                        onInstallHealthConnect = { healthPerms.installProvider() },
                        onSyncNow = {
                            val ride = lastRide
                            if (ride != null && !syncing) {
                                scope.launch {
                                    syncing = true
                                    syncNote = healthSync.sync(ride).userMessage()
                                    syncing = false
                                }
                            }
                        },
                        onInsertDebugRide = {
                            if (!syncing) {
                                scope.launch {
                                    syncing = true
                                    // force = true so a repeat tap actually
                                    // reaches the provider; the clientRecordId
                                    // is what keeps it to one record.
                                    syncNote = healthSync
                                        .sync(DebugRide.today(), force = true)
                                        .userMessage()
                                    syncing = false
                                }
                            }
                        },
                        onDismiss = { showSettings = false },
                    )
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
