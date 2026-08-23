package com.shamsway.omni.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shamsway.omni.HrSettings
import com.shamsway.omni.ui.theme.AppTheme
import kotlin.math.floor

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
     * Marker position, 0..1 along the bar. The four zones are drawn at equal
     * widths even though their bpm spans differ wildly (Light covers ~90 bpm,
     * Moderate ~18), so the mapping is piecewise-linear: which zone, then how
     * far through it.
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

/** Width of one raster cell and the gap after it. ~150 cells across a
 *  landscape phone, ~60 in portrait. */
private val CELL_WIDTH = 4.dp
private val CELL_GAP = 2.dp
private val MARKER_WIDTH = 3.dp

/** Cells past the marker keep their hue but drop to this — the unlit part of
 *  the meter still reads as the scale the marker is climbing. */
private const val DIM_ALPHA = 0.22f

/**
 * Live heart rate as a full-width meter: a cool-to-hot gradient rasterised
 * into narrow cells, lit from the left edge up to the current BPM and dimmed
 * beyond it, with a marker line at the reading. The readout, zone name and
 * zone range sit on one line underneath.
 *
 * The gradient's colour stops are at the *centres* of the four equal-width
 * zones, so a zone's middle is its own Fitbit colour and each boundary is a
 * 50/50 blend. One cell is left dark at each boundary as a tick mark.
 *
 * A null [bpm] draws the whole bar dimmed with no marker and an em-dash — a
 * paired watch with no signal should read as "no signal", not vanish and
 * look like a bug. The marker and fill edge animate with the same 700 ms
 * curve as the numeric readouts.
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
    val markerColor = MaterialTheme.colorScheme.onSurface
    val zone = bpm?.let { zones.zone(it) }

    // Animated even when there is no reading — it just is not drawn — so a
    // watch that comes back sweeps in from wherever it was, not from zero.
    val pos by animateFloatAsState(
        targetValue = bpm?.let { zones.position(it) } ?: 0f,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = "hr-marker",
    )
    val hasReading = bpm != null

    val barHeight = if (compact) 10.dp else 14.dp
    val markerHeight = if (compact) 18.dp else 24.dp

    Column(modifier) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(markerHeight)
        ) {
            // `pos` is read here, inside the draw lambda, so the sweep only
            // invalidates drawing — the Column above never recomposes for it.
            drawRasterMeter(
                zoneColors = zoneColors,
                fillFraction = if (hasReading) pos else null,
                barHeight = barHeight,
                markerColor = markerColor,
            )
        }
        Spacer(Modifier.height(AppTheme.spacing.xs))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs)) {
                Text(
                    bpm?.toString() ?: "—",
                    style = if (compact) AppTheme.metricType.readout else AppTheme.metricType.primary,
                    color = if (hasReading) hrColor else muted,
                    modifier = Modifier.alignByBaseline(),
                )
                // On the value's baseline, not centred against a 56sp glyph.
                Text(
                    "BPM",
                    style = AppTheme.metricType.unit,
                    color = muted,
                    modifier = Modifier.alignByBaseline(),
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                zone?.let { HrZoneConfig.ZONE_NAMES[it] } ?: "NO SIGNAL",
                style = MaterialTheme.typography.labelSmall,
                color = zone?.let { zoneColors[it] } ?: muted,
            )
            if (zone != null) {
                Text(
                    " · " + zones.rangeLabel(zone),
                    style = MaterialTheme.typography.labelSmall,
                    color = muted,
                )
            }
        }
    }
}

/**
 * The meter itself. [fillFraction] is where the marker sits, 0..1, or null
 * for no reading (everything dimmed, no marker).
 */
private fun DrawScope.drawRasterMeter(
    zoneColors: List<Color>,
    fillFraction: Float?,
    barHeight: Dp,
    markerColor: Color,
) {
    val cellW = CELL_WIDTH.toPx()
    val pitch = cellW + CELL_GAP.toPx()
    val barH = barHeight.toPx()
    val top = (size.height - barH) / 2f
    val radius = CornerRadius(1.dp.toPx())
    val count = floor((size.width + CELL_GAP.toPx()) / pitch).toInt()
    val fillX = fillFraction?.let { it * size.width }

    // One dark cell per interior zone boundary, as a tick.
    val ticks = IntArray(HrZoneConfig.ZONE_COUNT - 1) { k ->
        floor(size.width * (k + 1) / HrZoneConfig.ZONE_COUNT / pitch).toInt()
    }

    for (i in 0 until count) {
        if (i in ticks) continue
        val x = i * pitch
        val color = rampColor(zoneColors, (x + cellW / 2f) / size.width)
        when {
            fillX == null || x >= fillX -> drawRoundRect(
                color = color.copy(alpha = DIM_ALPHA),
                topLeft = Offset(x, top),
                size = Size(cellW, barH),
                cornerRadius = radius,
            )
            x + cellW <= fillX -> drawRoundRect(
                color = color,
                topLeft = Offset(x, top),
                size = Size(cellW, barH),
                cornerRadius = radius,
            )
            else -> {
                // The cell under the marker: lit up to the line, dim after,
                // so the fill edge is exactly where the marker is.
                drawRect(
                    color = color,
                    topLeft = Offset(x, top),
                    size = Size(fillX - x, barH),
                )
                drawRect(
                    color = color.copy(alpha = DIM_ALPHA),
                    topLeft = Offset(fillX, top),
                    size = Size(x + cellW - fillX, barH),
                )
            }
        }
    }

    if (fillX != null) {
        val w = MARKER_WIDTH.toPx()
        drawRoundRect(
            color = markerColor,
            topLeft = Offset((fillX - w / 2f).coerceIn(0f, size.width - w), 0f),
            size = Size(w, size.height),
            cornerRadius = CornerRadius(w / 2f),
        )
    }
}

/**
 * Colour at [t] (0..1) along the zone ramp, with a stop at the centre of each
 * equal-width zone. Before the first centre and after the last it is flat.
 */
private fun rampColor(zoneColors: List<Color>, t: Float): Color {
    val n = zoneColors.size
    val u = (t * n - 0.5f).coerceIn(0f, (n - 1).toFloat())
    val i = u.toInt().coerceAtMost(n - 2)
    return lerp(zoneColors[i], zoneColors[i + 1], u - i)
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

@Preview(widthDp = 420, showBackground = true, backgroundColor = 0xFFF7F9FB)
@Composable
private fun HrZoneBarLightPreview() {
    AppTheme(darkTheme = false, dynamicColor = false) {
        Column {
            HrZoneBar(bpm = 165, zones = HrZoneConfig(), compact = false)
            Spacer(Modifier.height(16.dp))
            HrZoneBar(bpm = 120, zones = HrZoneConfig(), compact = true)
        }
    }
}
