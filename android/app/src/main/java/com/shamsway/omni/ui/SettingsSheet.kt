package com.shamsway.omni.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.shamsway.omni.health.HealthConnectAvailability
import com.shamsway.omni.health.HealthSyncUi
import com.shamsway.omni.ui.theme.AppTheme

/** Everything the settings sheet needs to draw the heart-rate section. */
@Immutable
data class HrUi(
    /** Name of the paired device, or null when nothing is paired yet. */
    val savedName: String?,
    val connected: Boolean,
    /** Latest live reading, for proof-of-life right in the pairing UI —
     *  otherwise the first place BPM is visible is mid-ride. */
    val bpm: Int?,
    val scanning: Boolean,
    /** Broadcasters found by the pairing scan. Reuses [DiscoveredBike] — it is
     *  just (address, name, rssi) with a null label. */
    val devices: List<DiscoveredBike>,
    val zones: HrZoneConfig,
)

/**
 * Settings, as a sheet rather than a screen — there are only a couple of
 * knobs, and losing the live readout to reach them would be daft mid-ride.
 *
 * Landscape splits into two columns. A bottom sheet on a 427dp-tall window has
 * almost no vertical room, and a single stacked column pushes the sliders under
 * the navigation pill.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    sheetState: SheetState,
    dynamicColor: Boolean,
    goalMinutes: Int,
    maxResistance: Int,
    health: HealthSyncUi,
    hr: HrUi,
    onDynamicColorChange: (Boolean) -> Unit,
    onGoalMinutesChange: (Int) -> Unit,
    onMaxResistanceChange: (Int) -> Unit,
    onHrScan: () -> Unit,
    onHrConnect: (String) -> Unit,
    onHrReconnect: () -> Unit,
    onHrForget: () -> Unit,
    onHrZonesChange: (HrZoneConfig) -> Unit,
    demoRideActive: Boolean,
    onToggleDemoRide: () -> Unit,
    onHealthSyncEnabledChange: (Boolean) -> Unit,
    onGrantHealthAccess: () -> Unit,
    onInstallHealthConnect: () -> Unit,
    onSyncNow: () -> Unit,
    onInsertDebugRide: () -> Unit,
    onDismiss: () -> Unit,
) {
    val s = AppTheme.spacing
    val wide = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = s.lg)
                .navigationBarsPadding(),
        ) {
            Text("Settings", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(s.md))

            val appearance = @Composable {
                Column {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "Material You colours",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(s.md))
                        Switch(checked = dynamicColor, onCheckedChange = onDynamicColorChange)
                    }
                    Text(
                        "Follow the wallpaper. Turn this off if the speed readout " +
                            "washes out — dynamic palettes are tuned for text, not " +
                            "96sp digits read from four feet away.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.metrics.muted,
                    )
                }
            }

            val sliders = @Composable {
                Column {
                    Text("Ride goal", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "$goalMinutes minutes — what the elapsed ring fills toward.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.metrics.muted,
                    )
                    Slider(
                        value = goalMinutes.toFloat(),
                        onValueChange = { onGoalMinutesChange(it.toInt()) },
                        valueRange = 5f..120f,
                        steps = 22, // 5-minute increments
                    )
                    Spacer(Modifier.height(s.sm))
                    Text("Resistance scale", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Top of the console's range, currently $maxResistance. Only " +
                            "affects how full the resistance bar looks — every capture " +
                            "so far has been at level 4, so the real ceiling is " +
                            "unconfirmed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.metrics.muted,
                    )
                    Slider(
                        value = maxResistance.toFloat(),
                        onValueChange = { onMaxResistanceChange(it.toInt()) },
                        valueRange = 5f..30f,
                        steps = 24,
                    )
                }
            }

            if (wide) {
                Row(horizontalArrangement = Arrangement.spacedBy(s.xl)) {
                    Column(Modifier.weight(1f)) { appearance() }
                    Column(Modifier.weight(1f)) { sliders() }
                }
            } else {
                appearance()
                Spacer(Modifier.height(s.lg))
                sliders()
            }

            Spacer(Modifier.height(s.lg))
            HorizontalDivider()
            Spacer(Modifier.height(s.lg))
            HeartRateSection(
                hr = hr,
                onScan = onHrScan,
                onConnect = onHrConnect,
                onReconnect = onHrReconnect,
                onForget = onHrForget,
                onZonesChange = onHrZonesChange,
            )

            Spacer(Modifier.height(s.lg))
            HorizontalDivider()
            Spacer(Modifier.height(s.lg))
            HealthConnectSection(
                health = health,
                onEnabledChange = onHealthSyncEnabledChange,
                onGrantAccess = onGrantHealthAccess,
                onInstall = onInstallHealthConnect,
                onSyncNow = onSyncNow,
                onInsertDebugRide = onInsertDebugRide,
            )

            if (health.showDebugTools) {
                Spacer(Modifier.height(s.lg))
                HorizontalDivider()
                Spacer(Modifier.height(s.lg))
                Text("Demo ride", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Plays a scripted workout — warm-up, effort, sprint, recovery " +
                        "on a four-minute loop — through the real decode pipeline. " +
                        "For UI work, and for emulators, which have no Bluetooth. " +
                        "Never saved to Health Connect.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.metrics.muted,
                )
                Spacer(Modifier.height(s.sm))
                FilledTonalButton(
                    onClick = onToggleDemoRide,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (demoRideActive) "Stop demo ride" else "Start demo ride")
                }
            }

            Spacer(Modifier.height(s.lg))
        }
    }
}

/**
 * The heart-rate block: pair/forget a BLE broadcaster, and the zone
 * boundaries the ride screen's bar is cut from.
 *
 * Pairing is a picker rather than connect-to-first-found on purpose — any
 * other watch or strap in the house broadcasting 0x180D would hijack an
 * auto-connect. Once paired the address is remembered and reconnection is
 * automatic, so this UI is a one-time trip.
 */
@Composable
private fun HeartRateSection(
    hr: HrUi,
    onScan: () -> Unit,
    onConnect: (String) -> Unit,
    onReconnect: () -> Unit,
    onForget: () -> Unit,
    onZonesChange: (HrZoneConfig) -> Unit,
) {
    val s = AppTheme.spacing
    Column {
        Text("Heart rate", style = MaterialTheme.typography.titleMedium)
        Text(
            "Pair a watch or strap that broadcasts heart rate over Bluetooth. " +
                "On a Fitbit Air, turn on Share heart rate first (Google Health " +
                "app → Connections) — it is invisible until you do.",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.metrics.muted,
        )
        Spacer(Modifier.height(s.sm))

        if (hr.savedName == null) {
            FilledTonalButton(
                onClick = onScan,
                enabled = !hr.scanning,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (hr.scanning) "Scanning…" else "Pair heart-rate monitor")
            }
            hr.devices.forEach { d ->
                Spacer(Modifier.height(s.sm))
                Card(
                    onClick = { onConnect(d.address) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(AppTheme.shapeTokens.chip),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                ) {
                    Column(Modifier.padding(s.md)) {
                        Text(d.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${d.address} · ${d.rssi} dBm",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.metrics.muted,
                        )
                    }
                }
            }
            if (hr.scanning && hr.devices.isEmpty()) {
                Spacer(Modifier.height(s.sm))
                Text(
                    "Nothing yet — check the watch is actually broadcasting.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.metrics.muted,
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(hr.savedName, style = MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            hr.connected && hr.bpm != null -> "Connected · ${hr.bpm} bpm"
                            hr.connected -> "Connected · waiting for a reading"
                            else -> "Not connected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (hr.connected && hr.bpm != null) AppTheme.metrics.heartRate
                        else AppTheme.metrics.muted,
                    )
                }
                Spacer(Modifier.width(s.md))
                if (!hr.connected) {
                    FilledTonalButton(onClick = onReconnect) { Text("Connect") }
                    Spacer(Modifier.width(s.sm))
                }
                OutlinedButton(onClick = onForget) { Text("Forget") }
            }
        }

        Spacer(Modifier.height(s.md))
        val z = hr.zones
        Text("Zone boundaries", style = MaterialTheme.typography.titleMedium)
        Text(
            "Light to ${z.moderate - 1} · Moderate ${z.moderate}–${z.vigorous - 1} · " +
                "Vigorous ${z.vigorous}–${z.peak - 1} · Peak ${z.peak}+. Copy these " +
                "from your Fitbit profile so both apps score a ride the same way.",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.metrics.muted,
        )
        ZoneSlider("Moderate from", z.moderate, 80..180) {
            // Each boundary drags its uphill neighbours along rather than
            // silently crossing them — zones can never invert or go zero-width.
            val m = it
            val v = maxOf(z.vigorous, m + 1)
            onZonesChange(HrZoneConfig(m, v, maxOf(z.peak, v + 1)))
        }
        ZoneSlider("Vigorous from", z.vigorous, 90..200) {
            val v = maxOf(it, z.moderate + 1)
            onZonesChange(HrZoneConfig(z.moderate, v, maxOf(z.peak, v + 1)))
        }
        ZoneSlider("Peak from", z.peak, 100..210) {
            onZonesChange(z.copy(peak = maxOf(it, z.vigorous + 1)))
        }
    }
}

@Composable
private fun ZoneSlider(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit,
) {
    Text(
        "$label $value bpm",
        style = MaterialTheme.typography.labelMedium,
        color = AppTheme.metrics.muted,
    )
    Slider(
        value = value.toFloat(),
        onValueChange = { onChange(it.toInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(),
    )
}

/**
 * The Health Connect block.
 *
 * Four distinct states, and collapsing any of them into "it didn't work" would
 * strand someone: unsupported device, provider installable, provider present but
 * not yet consented, and working. Only the last one has anything to sync.
 */
@Composable
private fun HealthConnectSection(
    health: HealthSyncUi,
    onEnabledChange: (Boolean) -> Unit,
    onGrantAccess: () -> Unit,
    onInstall: () -> Unit,
    onSyncNow: () -> Unit,
    onInsertDebugRide: () -> Unit,
) {
    val s = AppTheme.spacing
    Column {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Sync rides to Health Connect",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(s.md))
            Switch(
                checked = health.enabled,
                onCheckedChange = onEnabledChange,
                enabled = health.actionable,
            )
        }
        Text(
            "Saves a stationary-biking session with total distance and estimated " +
                "calories when a workout ends. Summary only — no second-by-second " +
                "data, and nothing is ever read back out.",
            style = MaterialTheme.typography.bodySmall,
            color = AppTheme.metrics.muted,
        )

        Spacer(Modifier.height(s.md))

        when {
            // Nothing to offer. API 26-27 predate Health Connect, and work
            // profiles do not expose the service.
            health.availability == HealthConnectAvailability.UNSUPPORTED -> Text(
                "Health Connect isn't supported on this device, so ride syncing " +
                    "is switched off.",
                style = MaterialTheme.typography.bodySmall,
                color = AppTheme.metrics.muted,
            )

            // Covers "not installed" as well as "too old" — the SDK reports both
            // the same way and one Play Store trip fixes either.
            health.availability == HealthConnectAvailability.PROVIDER_MISSING -> {
                Text(
                    "Health Connect isn't installed yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.metrics.muted,
                )
                Spacer(Modifier.height(s.sm))
                FilledTonalButton(onClick = onInstall, modifier = Modifier.fillMaxWidth()) {
                    Text("Get Health Connect")
                }
            }

            !health.granted -> {
                Text(
                    "Health Connect needs your permission before this app can save " +
                        "anything to it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppTheme.metrics.muted,
                )
                Spacer(Modifier.height(s.sm))
                FilledTonalButton(onClick = onGrantAccess, modifier = Modifier.fillMaxWidth()) {
                    Text("Grant access")
                }
            }

            else -> {
                FilledTonalButton(
                    onClick = onSyncNow,
                    // Enabled independently of the auto-sync switch: "sync now"
                    // is exactly what you reach for when auto-sync is off or
                    // when it failed.
                    enabled = health.hasRide && !health.busy,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (health.busy) "Saving…" else "Sync last ride now")
                }
                if (!health.hasRide) {
                    Spacer(Modifier.height(s.xs))
                    Text(
                        "No finished ride yet this session.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AppTheme.metrics.muted,
                    )
                }
            }
        }

        health.note?.let { note ->
            Spacer(Modifier.height(s.sm))
            Text(note, style = MaterialTheme.typography.bodySmall, color = AppTheme.metrics.muted)
        }

        if (health.showDebugTools) {
            Spacer(Modifier.height(s.lg))
            Text("Debug", style = MaterialTheme.typography.titleSmall)
            Text(
                "Files a synthetic 20-minute ride pinned to 07:00 today, so repeated " +
                    "taps overwrite the same record rather than piling up test rides.",
                style = MaterialTheme.typography.bodySmall,
                color = AppTheme.metrics.muted,
            )
            Spacer(Modifier.height(s.sm))
            OutlinedButton(
                onClick = onInsertDebugRide,
                enabled = health.actionable && health.granted && !health.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Insert test ride")
            }
        }
    }
}
