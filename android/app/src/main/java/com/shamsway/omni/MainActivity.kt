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
import com.shamsway.omni.ui.HrUi
import com.shamsway.omni.ui.HrZoneConfig
import com.shamsway.omni.ui.RidePhase
import com.shamsway.omni.ui.RideScreen
import com.shamsway.omni.ui.RideSummary
import com.shamsway.omni.ui.RideTrace
import com.shamsway.omni.ui.SettingsSheet
import com.shamsway.omni.ui.theme.AppTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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

    /** Second, independent GATT connection — the standard heart-rate profile
     *  from a paired watch or strap. The console's one-central-at-a-time limit
     *  is its own; the phone holds both links happily. */
    private lateinit var hrBle: HrBle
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
        hrBle = HrBle(this)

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
            var peakRpm by remember { mutableStateOf(0.0) }
            var summary by remember { mutableStateOf<RideSummary?>(null) }
            var prevConsole by remember { mutableStateOf<Int?>(null) }
            var showSettings by remember { mutableStateOf(false) }

            var dynamicColor by rememberSaveable { mutableStateOf(true) }
            var goalMinutes by rememberSaveable { mutableStateOf(30) }
            var maxResistance by rememberSaveable { mutableStateOf(20) }

            // Heart rate. Pairing and zone boundaries live in SharedPreferences
            // (HrSettings) — losing the pairing on a cold start would silently
            // drop HR from every ride, and resetting the boundaries would move
            // every zone. Neither is a cosmetic reset.
            var hrSavedName by remember { mutableStateOf(HrSettings.savedName(this)) }
            var hrSavedAddress by remember { mutableStateOf(HrSettings.savedAddress(this)) }
            var hrZones by remember {
                mutableStateOf(
                    HrZoneConfig(
                        moderate = HrSettings.zoneModerate(this),
                        vigorous = HrSettings.zoneVigorous(this),
                        peak = HrSettings.zonePeak(this),
                    )
                )
            }
            var hrDevices by remember { mutableStateOf<List<DiscoveredBike>>(emptyList()) }
            val hrHandles = remember { mutableMapOf<String, BluetoothDevice>() }
            val hrState by hrBle.state.collectAsState()
            val hrBpm by hrBle.bpm.collectAsState()

            // Debug-only demo ride: synthetic frames through the real decoder,
            // because an emulator has no Bluetooth and a UI tweak should not
            // cost a real workout to look at. See DemoScript.
            var demoActive by remember { mutableStateOf(false) }
            var demoBpm by remember { mutableStateOf<Int?>(null) }
            var demoJob by remember { mutableStateOf<Job?>(null) }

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

            // One handler for live frames from either source — the console's
            // notifications or the demo script — so the demo exercises exactly
            // the production path. bpmNow is the heart rate stamped on the
            // trace point.
            val handleLive = remember {
                { ev: Omni.Event.Live, bpmNow: Int? ->
                    decoder.update(ev)?.let {
                        sample = it
                        trace = trace.plus(it, bpmNow)
                        recorder.append(it)
                        if (it.cadenceRpm > peakRpm) peakRpm = it.cadenceRpm
                    }
                    Unit
                }
            }

            LaunchedEffect(Unit) {
                ble.onLive = { ev ->
                    // Reading the flow directly rather than the composable's
                    // collected state — this callback runs on a binder thread,
                    // outside composition.
                    handleLive(ev, hrBle.bpm.value)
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
                hrBle.onDeviceFound = { dev, rssi ->
                    if (hrDevices.none { it.address == dev.address }) {
                        val name = try { dev.name } catch (e: SecurityException) { null }
                        hrHandles[dev.address] = dev
                        hrDevices = hrDevices + DiscoveredBike(
                            address = dev.address,
                            name = name ?: "(unnamed)",
                            label = null,
                            rssi = rssi,
                        )
                    }
                }
                permLauncher.launch(requiredPermissions())
            }

            // A paired watch reconnects by address, no scan — but only once
            // BLUETOOTH_CONNECT is actually granted, hence keying on that
            // rather than running at startup.
            LaunchedEffect(granted) {
                val address = hrSavedAddress
                if (granted && address != null && hrState == HrBle.State.IDLE) {
                    hrBle.reconnect(address)
                }
            }

            // The console commits its stored record only on "End Workout", so
            // the record for the ride that just finished is not readable at the
            // moment we want to draw a summary. Snapshot the decoder's own
            // accumulators on the 1 -> 0 console-state edge instead.
            LaunchedEffect(consoleState) {
                val s = sample
                if (prevConsole == 1 && consoleState == 0 && s != null && s.elapsedSec > 0) {
                    summary = RideSummary(
                        elapsedSec = s.elapsedSec,
                        avgCadenceRpm = s.avgCadenceRpm,
                        avgPowerWatts = s.energyJoules / s.elapsedSec,
                        energyJoules = s.energyJoules,
                        peakCadenceRpm = peakRpm,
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

                // The HR link follows the ride, not the app. A subscribed HR
                // client keeps the watch's optical sensor at continuous
                // workout-grade sampling — the documented battery cost of
                // heart-rate sharing — so drop the link the moment the ride
                // ends (the phone left in the cradle with the app open must
                // not keep the watch's LEDs burning), and bring it back on
                // the next workout-start edge for back-to-back rides. The
                // launch-time connect still covers the pre-ride readout.
                if (prevConsole == 1 && consoleState == 0) {
                    hrBle.disconnect()
                } else if (prevConsole != 1 && consoleState == 1) {
                    hrSavedAddress?.let { addr ->
                        val st = hrBle.state.value
                        if (st != HrBle.State.CONNECTED && st != HrBle.State.CONNECTING) {
                            hrBle.reconnect(addr)
                        }
                    }
                }
                prevConsole = consoleState
            }

            fun stopDemoRide(showSummary: Boolean) {
                demoJob?.cancel()
                demoJob = null
                demoActive = false
                demoBpm = null
                // A demo ride must never reach Health Connect: the recorder is
                // emptied, never completed, so there is nothing to sync.
                recorder.clear()
                val s = sample
                if (showSummary && s != null && s.elapsedSec > 0) {
                    summary = RideSummary(
                        elapsedSec = s.elapsedSec,
                        avgCadenceRpm = s.avgCadenceRpm,
                        avgPowerWatts = s.energyJoules / s.elapsedSec,
                        energyJoules = s.energyJoules,
                        peakCadenceRpm = peakRpm,
                        droppedFrames = s.droppedFrames,
                    )
                }
            }

            fun startDemoRide() {
                if (demoActive) return
                // The demo replaces any real session outright.
                ble.disconnect()
                decoder.reset()
                recorder.clear()
                sample = null
                trace = RideTrace.EMPTY
                peakRpm = 0.0
                summary = null
                demoActive = true
                demoJob = scope.launch {
                    var seq = 0L
                    var dist = 0L
                    var work = 0L
                    var t = 0.0
                    while (isActive) {
                        val target = DemoScript.at(t)
                        // One frame per revolution, like the console — the
                        // emission interval IS the cadence, and the decoder
                        // times arrivals, so delay() is the whole simulation.
                        val dt = 60.0 / target.rpm
                        seq += 32
                        dist += (1023.0 * dt).toLong() // A: the ~1023 Hz clock
                        work += (target.watts * dt / Omni.JOULES_PER_COUNT).toLong()
                        demoBpm = target.bpm
                        handleLive(
                            Omni.Event.Live(
                                seq = seq,
                                distAcc = (dist and 0xFFFF).toInt(),
                                workAcc = work,
                                resistance = target.resistance,
                            ),
                            target.bpm,
                        )
                        t += dt
                        delay((dt * 1000).toLong())
                    }
                }
            }

            val phase: RidePhase = when {
                summary != null -> RidePhase.Summary(summary!!)
                demoActive && sample != null -> RidePhase.Riding(sample!!)
                // The decoder needs two frames to produce its first sample —
                // a couple of seconds at warm-up cadence.
                demoActive -> RidePhase.Connecting("Starting demo ride…")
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
                    bpm = demoBpm ?: hrBpm,
                    hrPaired = hrSavedAddress != null || demoActive,
                    hrZones = hrZones,
                    healthSyncNote = syncNote,
                    onScan = {
                        devices = emptyList()
                        if (granted) ble.startScan() else permLauncher.launch(requiredPermissions())
                    },
                    onConnect = { address ->
                        stopDemoRide(showSummary = false)
                        scope.launch {
                            decoder.reset()
                            recorder.clear()
                            peakRpm = 0.0
                            sample = null
                            trace = RideTrace.EMPTY
                            handles[address]?.let { dev -> ble.connect(dev) }
                        }
                    },
                    onDisconnect = {
                        stopDemoRide(showSummary = false)
                        ble.disconnect()
                        decoder.reset()
                        recorder.clear()
                        sample = null
                        trace = RideTrace.EMPTY
                        peakRpm = 0.0
                    },
                    onDismissSummary = {
                        summary = null
                        sample = null
                        trace = RideTrace.EMPTY
                        peakRpm = 0.0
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
                        demoRideActive = demoActive,
                        onToggleDemoRide = {
                            if (demoActive) stopDemoRide(showSummary = true)
                            else startDemoRide()
                        },
                        hr = HrUi(
                            savedName = hrSavedName,
                            connected = hrState == HrBle.State.CONNECTED,
                            bpm = hrBpm,
                            scanning = hrState == HrBle.State.SCANNING,
                            devices = hrDevices,
                            zones = hrZones,
                        ),
                        onDynamicColorChange = { dynamicColor = it },
                        onGoalMinutesChange = { goalMinutes = it },
                        onMaxResistanceChange = { maxResistance = it },
                        onHrScan = {
                            hrDevices = emptyList()
                            if (granted) hrBle.startScan()
                            else permLauncher.launch(requiredPermissions())
                        },
                        onHrConnect = { address ->
                            hrHandles[address]?.let { dev ->
                                // Saved on tap rather than on CONNECTED: if the
                                // connect fizzles the name still shows with
                                // "not connected" and Forget recovers — better
                                // than a pairing that silently didn't take.
                                val name = hrDevices
                                    .firstOrNull { it.address == address }?.name
                                    ?: "(unnamed)"
                                HrSettings.save(this@MainActivity, address, name)
                                hrSavedAddress = address
                                hrSavedName = name
                                hrBle.connect(dev)
                            }
                        },
                        onHrReconnect = {
                            hrSavedAddress?.let { hrBle.reconnect(it) }
                        },
                        onHrForget = {
                            hrBle.disconnect()
                            HrSettings.forget(this@MainActivity)
                            hrSavedAddress = null
                            hrSavedName = null
                            hrDevices = emptyList()
                        },
                        onHrZonesChange = { z ->
                            hrZones = z
                            HrSettings.setZones(this@MainActivity, z.moderate, z.vigorous, z.peak)
                        },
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
        hrBle.disconnect()
    }
}
