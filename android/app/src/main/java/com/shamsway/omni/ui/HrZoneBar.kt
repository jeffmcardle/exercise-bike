package com.shamsway.omni.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.shamsway.omni.HrSettings
import com.shamsway.omni.ui.theme.AppTheme
import kotlin.math.roundToInt

/**
 * The four Fitbit zone boundaries the bar is cut from: Light below [moderate],
 * then Moderate, Vigorous from [vigorous], Peak from [peak]. Boundaries rather
 * than a max-HR percentage model because they come straight from the user's
 * Fitbit profile — matching them keeps this bar and the watch's own app
 * agreeing about what kind of minute the rider just had.
 */
@Immutable
data class HrZoneConfig(
    val moderate: Int = HrSettings.DEFAULT_ZONE_MODERATE,
    val vigorous: Int = HrSettings.DEFAULT_ZONE_VIGOROUS,
    val peak: Int = HrSettings.DEFAULT_ZONE_PEAK,
) {
    /** 0 = Light … 3 = Peak. */
    fun zone(bpm: Int): Int = when {
        bpm < moderate -> 0
        bpm < vigorous -> 1
        bpm < peak -> 2
        else -> 3
    }

    /**
     * Marker position, 0..1 along the bar. The four segments are drawn at
     * equal widths even though their bpm spans differ wildly (Light covers
     * ~90 bpm, Moderate ~18), so the mapping is piecewise-linear: which
     * segment, then how far through it.
     */
    fun position(bpm: Int): Float {
        val z = zone(bpm)
        val lo = when (z) { 0 -> FLOOR; 1 -> moderate; 2 -> vigorous; else -> peak }
        val hi = when (z) { 0 -> moderate; 1 -> vigorous; 2 -> peak; else -> CEILING }
        val within = ((bpm - lo).toFloat() / (hi - lo).coerceAtLeast(1)).coerceIn(0f, 1f)
        return (z + within) / ZONE_COUNT
    }

    fun rangeLabel(zoneIndex: Int): String = when (zoneIndex) {
        0 -> "under $moderate"
        1 -> "$moderate–${vigorous - 1}"
        2 -> "$vigorous–${peak - 1}"
        else -> "$peak+"
    }

    companion object {
        const val ZONE_COUNT = 4
        /** Fitbit's Light zone starts at 30 bpm; below that is sensor noise. */
        const val FLOOR = 30
        const val CEILING = 220
        val ZONE_NAMES = listOf("LIGHT", "MODERATE", "VIGOROUS", "PEAK")
    }
}

/**
 * Live heart rate against the zone bands: the current BPM, a four-segment
 * colour bar, and a marker sitting wherever the last reading fell.
 *
 * A null [bpm] draws the whole thing dimmed with an em-dash — a paired watch
 * with no signal should read as "no signal", not vanish and look like a bug.
 * The marker animates with the same 700 ms curve as the numeric readouts.
 */
@Composable
fun HrZoneBar(
    bpm: Int?,
    zones: HrZoneConfig,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val zoneColors = AppTheme.metrics.hrZones
    val hrColor = AppTheme.metrics.heartRate
    val muted = AppTheme.metrics.muted
    val zone = bpm?.let { zones.zone(it) }

    Row(
        modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.md),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                bpm?.toString() ?: "—",
                style = if (compact) AppTheme.metricType.secondary else AppTheme.metricType.primary,
                color = if (bpm != null) hrColor else muted,
            )
            Text("BPM", style = AppTheme.metricType.unit, color = muted)
        }
        Column(Modifier.weight(1f)) {
            ZoneTrack(
                bpm = bpm,
                zone = zone,
                zones = zones,
                zoneColors = zoneColors,
                barHeight = if (compact) 8.dp else 10.dp,
                markerHeight = if (compact) 16.dp else 20.dp,
            )
            Spacer(Modifier.height(AppTheme.spacing.xs))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    zone?.let { HrZoneConfig.ZONE_NAMES[it] } ?: "NO SIGNAL",
                    style = MaterialTheme.typography.labelSmall,
                    color = zone?.let { zoneColors[it] } ?: muted,
                )
                if (zone != null) {
                    Text(
                        zones.rangeLabel(zone),
                        style = MaterialTheme.typography.labelSmall,
                        color = muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun ZoneTrack(
    bpm: Int?,
    zone: Int?,
    zones: HrZoneConfig,
    zoneColors: List<Color>,
    barHeight: Dp,
    markerHeight: Dp,
) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(markerHeight),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(barHeight)
                .align(Alignment.CenterStart),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            zoneColors.forEachIndexed { i, c ->
                val alpha = when {
                    bpm == null -> 0.25f
                    i == zone -> 1f
                    else -> 0.35f
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(c.copy(alpha = alpha)),
                )
            }
        }
        if (bpm != null) {
            val pos by animateFloatAsState(
                targetValue = zones.position(bpm),
                animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                label = "hr-marker",
            )
            val markerWidth = 3.dp
            val travel = maxWidth - markerWidth
            Box(
                Modifier
                    // Lambda overload: the animated position is read at layout
                    // time, so the sweep does not recompose every frame.
                    .offset { IntOffset((travel.toPx() * pos).roundToInt(), 0) }
                    .width(markerWidth)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface),
            )
        }
    }
}

@Preview(widthDp = 420, showBackground = true, backgroundColor = 0xFF0B0F14)
@Composable
private fun HrZoneBarPreview() {
    AppTheme(darkTheme = true, dynamicColor = false) {
        Column {
            HrZoneBar(bpm = 142, zones = HrZoneConfig(), compact = false)
            Spacer(Modifier.height(16.dp))
            HrZoneBar(bpm = 96, zones = HrZoneConfig(), compact = true)
            Spacer(Modifier.height(16.dp))
            HrZoneBar(bpm = null, zones = HrZoneConfig(), compact = true)
        }
    }
}
