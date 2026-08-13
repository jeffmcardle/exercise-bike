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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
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
    onDynamicColorChange: (Boolean) -> Unit,
    onGoalMinutesChange: (Int) -> Unit,
    onMaxResistanceChange: (Int) -> Unit,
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
        }
    }
}
