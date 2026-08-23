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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import com.shamsway.omni.health.HealthConnectAvailability
import com.shamsway.omni.health.HealthSyncUi
import com.shamsway.omni.ui.theme.AppTheme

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
    onDynamicColorChange: (Boolean) -> Unit,
    onGoalMinutesChange: (Int) -> Unit,
    onMaxResistanceChange: (Int) -> Unit,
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
            HealthConnectSection(
                health = health,
                onEnabledChange = onHealthSyncEnabledChange,
                onGrantAccess = onGrantHealthAccess,
                onInstall = onInstallHealthConnect,
                onSyncNow = onSyncNow,
                onInsertDebugRide = onInsertDebugRide,
            )

            Spacer(Modifier.height(s.lg))
        }
    }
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
