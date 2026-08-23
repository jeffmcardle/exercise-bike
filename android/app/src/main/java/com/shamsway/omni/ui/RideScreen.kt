
package com.shamsway.omni.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.shamsway.omni.LiveDecoder
import com.shamsway.omni.kcalFromWork
import com.shamsway.omni.ui.theme.AppTheme
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

// ---------------------------------------------------------------------------
// Screen state
//
// The BLE layer exposes three unrelated signals — connection state, console
// state (event 0x09), and the decoded live sample — and the screen wants one
// thing to switch on. MainActivity folds them into a RidePhase; nothing in
// OmniBle or OmniProtocol changes.
// ---------------------------------------------------------------------------

/** A console seen while scanning. Deliberately not a BluetoothDevice, so this
 *  screen stays previewable, and the permission-guarded getters stay in the
 *  BLE layer. [address] is the key to hand back to `onConnect`. */
data class DiscoveredBike(
    val address: String,
    val name: String,
    val label: String?,
    val rssi: Int,
)

/** Totals at the moment the console reported the workout ended. These come from
 *  the LiveDecoder's own accumulators, not from a stored record: the console
 *  commits record 0 only on "End Workout", so a synced record is not readable
 *  at the instant we want to draw this. */
data class RideSummary(
    val elapsedSec: Double,
    val avgCadenceRpm: Double,
    val avgPowerWatts: Double,
    val energyJoules: Double,
    val peakCadenceRpm: Double,
    val droppedFrames: Int,
)

sealed interface RidePhase {
    /** Not connected: idle, or scanning with a growing device list. */
    data class Waiting(
        val scanning: Boolean,
        val devices: List<DiscoveredBike>,
        val message: String,
    ) : RidePhase

    data class Connecting(val message: String) : RidePhase

    /** Linked up, but the console has sent nothing. An idle console is silent —
     *  this is the normal resting state, not an error. */
    data class Ready(val message: String) : RidePhase

    data class Riding(val sample: LiveDecoder.Sample) : RidePhase

    data class Summary(val stats: RideSummary) : RidePhase
}

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideScreen(
    phase: RidePhase,
    /** Every sample behind the live chart. Hoisted out of [RidePhase]
     *  deliberately: it changes on every frame, and folding it into the phase
     *  would make the phase value itself churn. Required rather than defaulted
     *  to empty — a silently blank chart is not a good failure mode, and it
     *  keeps `modifier` as the first optional parameter. */
    trace: RideTrace,
    modifier: Modifier = Modifier,
    /** Ring target, in seconds. */
    goalSeconds: Int = 30 * 60,
    /** Top of the console's resistance scale. Every capture to date is level 4,
     *  so the ceiling is unverified — 20 is the R618's published range. */
    maxResistance: Int = 20,
    /** Live heart rate from the paired BLE broadcast; null = no reading. Like
     *  [trace], hoisted rather than folded into [RidePhase] — it updates about
     *  once a second and would churn the phase value. */
    bpm: Int? = null,
    /** A heart-rate device is paired (whether or not it is in range). Gates
     *  the zone bar: an unpaired user should not see a dead HR readout. */
    hrPaired: Boolean = false,
    hrZones: HrZoneConfig = HrZoneConfig(),
    /** Outcome of the Health Connect save for the ride being summarised. Shown
     *  on the summary card only, and only once there is something to say —
     *  auto-sync happens without a tap, so it needs somewhere to report. */
    healthSyncNote: String? = null,
    onScan: () -> Unit = {},
    onConnect: (String) -> Unit = {},
    onDisconnect: () -> Unit = {},
    onDismissSummary: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
) {
    val connected = phase is RidePhase.Ready || phase is RidePhase.Riding
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        // safeDrawing rather than the systemBars default: in landscape the
        // camera cutout is on a *side* edge, so bars-only insets let the hero
        // readout slide under it.
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { PhaseStatus(phase) },
                actions = {
                    // Disconnect lives up here rather than as a full-width
                    // button: landscape has ~340dp of content height, and the
                    // dashboard needs all of it.
                    AnimatedVisibility(connected, enter = fadeIn(), exit = fadeOut()) {
                        TextButton(onClick = onDisconnect) { Text("Disconnect") }
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Filled.Settings,
                            contentDescription = "Settings",
                            tint = AppTheme.metrics.muted,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
                windowInsets = WindowInsets.safeDrawing
                    .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            )
        },
    ) { insets ->
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .padding(insets)
        ) {
            // Branching on the actual content box rather than Configuration
            // orientation, so split-screen and foldables land in the right
            // layout too.
            val wide = maxWidth > maxHeight

            AnimatedContent(
                targetState = phase,
                contentKey = { it.key() },
                transitionSpec = {
                    (fadeIn(tween(280, delayMillis = 90)) +
                        slideInVertically(tween(320, delayMillis = 90)) { it / 12 })
                        .togetherWith(
                            fadeOut(tween(140)) + slideOutVertically(tween(220)) { -it / 12 }
                        )
                },
                label = "ride-phase",
            ) { target ->
                when (target) {
                    is RidePhase.Waiting -> WaitingContent(target, wide, onScan, onConnect)
                    is RidePhase.Connecting -> CenteredMessage(target.message, spinner = true)
                    is RidePhase.Ready -> ReadyContent(target, wide)
                    is RidePhase.Riding -> RidingContent(
                        sample = target.sample,
                        trace = trace,
                        goalSeconds = goalSeconds,
                        maxResistance = maxResistance,
                        bpm = bpm,
                        hrPaired = hrPaired,
                        hrZones = hrZones,
                        wide = wide,
                    )
                    is RidePhase.Summary ->
                        SummaryContent(target.stats, wide, healthSyncNote, onDismissSummary)
                }
            }
        }
    }
}

/** AnimatedContent keys on phase identity, not on the sample inside it —
 *  otherwise every incoming frame would re-run the enter transition. */
private fun RidePhase.key(): Int = when (this) {
    is RidePhase.Waiting -> 0
    is RidePhase.Connecting -> 1
    is RidePhase.Ready -> 2
    is RidePhase.Riding -> 3
    is RidePhase.Summary -> 4
}

// ---------------------------------------------------------------------------
// Riding
// ---------------------------------------------------------------------------

@Composable
private fun RidingContent(
    sample: LiveDecoder.Sample,
    trace: RideTrace,
    goalSeconds: Int,
    maxResistance: Int,
    bpm: Int?,
    hrPaired: Boolean,
    hrZones: HrZoneConfig,
    wide: Boolean,
) {
    val s = AppTheme.spacing
    // Three full-width bands, same in both orientations: the heart-rate meter
    // along the top edge, the elapsed-time wave along the bottom edge, and the
    // chart taking everything in between. Cadence and resistance are demoted
    // to a small readout on the wave's label row — the console's stored
    // record is the source of truth for those, and mid-ride they are noise
    // next to heart rate.
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = s.lg, vertical = s.sm),
    ) {
        if (hrPaired) {
            HrZoneBar(
                bpm = bpm,
                zones = hrZones,
                compact = wide,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        DroppedFrameNotice(sample.droppedFrames, s.xs)
        Spacer(Modifier.height(if (wide) s.sm else s.md))
        // The only weighted child, and `fill = true` (the default): the chart
        // is forced to the full free height, and while it is still hidden
        // (first two frames) that height is reserved, so the wave sits on the
        // bottom edge from the first frame. Splitting the weight with a spacer
        // was tried and is wrong — a Column puts a weighted child's *unfilled*
        // share at the end of the column, not where the spacer is, so the wave
        // floated up with dead space beneath it.
        LiveChart(
            trace = trace,
            goalSeconds = goalSeconds,
            // A tall portrait plot wants more guidelines than a landscape one.
            yLabelCount = if (wide) 3 else 5,
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        )
        Spacer(Modifier.height(if (wide) s.sm else s.md))
        TimeBand(
            elapsedSec = sample.elapsedSec.toFloat(),
            goalSeconds = goalSeconds,
            cadenceRpm = sample.cadenceRpm.toFloat(),
            resistance = sample.resistance,
            maxResistance = maxResistance,
            wide = wide,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * The live chart, once there is enough of a ride to draw one.
 *
 * Gating on [RideTrace.plottable] rather than always composing it is load
 * bearing in two ways: a one-point "line" is nothing to look at, and leaving
 * composition on reset discards the chart's model producer, so the next ride
 * starts from an empty plot instead of flashing the previous ride's trace.
 *
 * The modifier goes on the [AnimatedVisibility] rather than the chart so a
 * `weight` from the enclosing Column lands on a direct child, where it works.
 */
@Composable
private fun LiveChart(
    trace: RideTrace,
    goalSeconds: Int,
    yLabelCount: Int,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = trace.plottable,
        modifier = modifier,
        enter = fadeIn(tween(400)) + expandVertically(tween(400)),
        exit = fadeOut() + shrinkVertically(),
    ) {
        RideChart(
            trace = trace,
            goalSeconds = goalSeconds,
            yLabelCount = yLabelCount,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/** Frames only go missing when the link is struggling, so this stays out of the
 *  way until it has something to say. */
@Composable
private fun DroppedFrameNotice(dropped: Int, topPad: Dp) {
    AnimatedVisibility(
        visible = dropped > 0,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Text(
            "$dropped dropped frames",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(top = topPad),
        )
    }
}

// ---------------------------------------------------------------------------
// Numeric readouts
// ---------------------------------------------------------------------------

/**
 * Interpolates toward each new value instead of snapping to it.
 *
 * 700ms against a ~1.5s frame interval: long enough to read as motion, short
 * enough that the readout settles well before the next frame, so the display
 * never lags behind the console by more than one update.
 */
@Composable
private fun animatedMetric(target: Float, label: String): Float {
    val v by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
        label = label,
    )
    return v
}

@Composable
private fun HeroMetric(value: Float, decimals: Int, unit: String, color: Color) {
    val shown = animatedMetric(value, "hero-$unit")
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            fmt(shown, decimals),
            style = AppTheme.metricType.hero,
            color = color,
            textAlign = TextAlign.Center,
        )
        Text(unit, style = AppTheme.metricType.unit, color = color.copy(alpha = 0.7f))
    }
}

@Composable
private fun StatTile(
    label: String,
    value: Float,
    decimals: Int,
    color: Color,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val shown = animatedMetric(value, "tile-$label")
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(AppTheme.shapeTokens.chip),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(vertical = if (compact) AppTheme.spacing.sm else AppTheme.spacing.md),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(fmt(shown, decimals), style = AppTheme.metricType.secondary, color = color)
            Spacer(Modifier.height(AppTheme.spacing.xs))
            Text(label, style = AppTheme.metricType.unit, color = AppTheme.metrics.muted)
        }
    }
}

/** Geometry of the elapsed-time wave. Sized to read from the bike, not to
 *  M3's 14dp default. */
private val WAVE_HEIGHT = 18.dp
private val WAVE_STROKE = 3.dp
private val WAVELENGTH = 26.dp
private val WAVE_GAP = 4.dp
private val WAVE_STOP_DOT = 4.dp
/** The undone part of the track, and the same dimming the heart-rate meter
 *  uses past its marker, so the two edges of the screen speak one language. */
private const val WAVE_TRACK_ALPHA = 0.22f

/**
 * The bottom band: elapsed time as a wave that fills the width as the ride
 * goes on, with the clocks and the two minor readouts — cadence and
 * resistance — above it.
 *
 * Landscape has the width for one line: elapsed on the left edge, remaining
 * on the right edge (caption inboard, number outboard, mirroring elapsed),
 * cadence and resistance centred between them. Portrait does not — the three
 * groups are ~520dp against a 379dp row — so the minor readouts take a line
 * of their own above the two clocks.
 */
@Composable
private fun TimeBand(
    elapsedSec: Float,
    goalSeconds: Int,
    cadenceRpm: Float,
    resistance: Int,
    maxResistance: Int,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    val minor = @Composable {
        Row(verticalAlignment = Alignment.CenterVertically) {
            MinorStat(cadenceRpm, "RPM", AppTheme.metrics.cadence)
            Text(
                " · ",
                style = MaterialTheme.typography.labelSmall,
                color = AppTheme.metrics.muted,
                modifier = Modifier.alignByBaseline(),
            )
            // Read-only on purpose: the console has no write path (see
            // CLAUDE.md, "No write/control path exists"), so this is a number,
            // not a control. Shown against its ceiling so 4 reads as 4 of 20.
            MinorStat(resistance.toFloat(), "/ $maxResistance RESISTANCE", AppTheme.metrics.resistance)
        }
    }
    Column(modifier) {
        if (wide) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    ElapsedClock(elapsedSec)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { minor() }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    RemainingClock(elapsedSec, goalSeconds)
                }
            }
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { minor() }
            Spacer(Modifier.height(AppTheme.spacing.xs))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ElapsedClock(elapsedSec)
                Spacer(Modifier.weight(1f))
                RemainingClock(elapsedSec, goalSeconds)
            }
        }
        Spacer(Modifier.height(AppTheme.spacing.xs))
        TimeWave(
            elapsedSec = elapsedSec,
            goalSeconds = goalSeconds,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ElapsedClock(elapsedSec: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs)) {
        Text(
            clock(elapsedSec.toDouble()),
            style = AppTheme.metricType.secondary,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.alignByBaseline(),
        )
        Text(
            "ELAPSED",
            style = AppTheme.metricType.unit,
            color = AppTheme.metrics.muted,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

/** Time to the goal, or time past it once the ride runs over — "OVER" rather
 *  than a remaining clock pinned at 0:00, which would look stuck. */
@Composable
private fun RemainingClock(elapsedSec: Float, goalSeconds: Int) {
    val remaining = goalSeconds - elapsedSec
    val over = remaining < 0f
    Row(horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs)) {
        Text(
            if (over) "OVER" else "REMAINING",
            style = AppTheme.metricType.unit,
            color = AppTheme.metrics.muted,
            modifier = Modifier.alignByBaseline(),
        )
        Text(
            (if (over) "+" else "") + clock(kotlin.math.abs(remaining).toDouble()),
            style = AppTheme.metricType.secondary,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.alignByBaseline(),
        )
    }
}

/** A small inline value with its unit — the size for stats that are on
 *  screen for completeness, not for staring at. */
@Composable
private fun RowScope.MinorStat(value: Float, unit: String, color: Color) {
    val shown = animatedMetric(value, "minor-$unit")
    Text(
        fmt(shown, 0),
        style = AppTheme.metricType.inline,
        color = color,
        modifier = Modifier.alignByBaseline(),
    )
    Spacer(Modifier.width(AppTheme.spacing.xs))
    Text(
        unit,
        style = AppTheme.metricType.unit,
        color = AppTheme.metrics.muted,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier.alignByBaseline(),
    )
}

/**
 * Elapsed time against the goal, drawn the way Material 3 Expressive draws
 * its wavy linear progress indicator: the done part is a travelling sine
 * wave, the rest is a flat dimmed track with a gap before it and a stop dot
 * at the end.
 *
 * Hand-drawn rather than `LinearWavyProgressIndicator` because that
 * composable only exists in material3 1.5.0-alpha; the stable 1.4.0 the
 * compose BOM pins has the flat `LinearProgressIndicator` and nothing wavy.
 * Swap this for the real one when 1.5 is stable — the shape is the same.
 *
 * Both animated values are read inside the draw lambda, so the wave motion
 * and the sweep invalidate drawing only, never composition.
 */
@Composable
private fun TimeWave(elapsedSec: Float, goalSeconds: Int, modifier: Modifier = Modifier) {
    val fraction = (elapsedSec / goalSeconds.toFloat()).coerceIn(0f, 1f)
    // Linear, and slower than the numeric readouts: elapsed time is monotonic,
    // so easing it in and out makes a steadily-advancing bar look like it is
    // stuttering.
    val sweep by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 900, easing = LinearEasing),
        label = "time-wave",
    )
    // The wave travels toward the unfilled end, one wavelength per cycle.
    val phase by rememberInfiniteTransition(label = "time-wave-phase").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "time-wave-phase",
    )
    val color = AppTheme.metrics.speed

    Canvas(modifier.height(WAVE_HEIGHT)) {
        val stroke = WAVE_STROKE.toPx()
        val amplitude = (size.height - stroke) / 2f
        val midY = size.height / 2f
        val wavelength = WAVELENGTH.toPx()
        val gap = WAVE_GAP.toPx()
        val dot = WAVE_STOP_DOT.toPx()
        val fillX = size.width * sweep

        // Track and stop dot first, so the wave's round cap sits over the gap.
        val trackStart = fillX + stroke / 2f + gap
        val trackEnd = size.width - dot - gap
        if (trackEnd > trackStart) {
            drawLine(
                color = color.copy(alpha = WAVE_TRACK_ALPHA),
                start = Offset(trackStart, midY),
                end = Offset(trackEnd, midY),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
        drawCircle(color, radius = dot / 2f, center = Offset(size.width - dot / 2f, midY))

        if (fillX > stroke) {
            val shift = phase * wavelength
            fun y(x: Float) = midY - amplitude * sin(2f * PI.toFloat() * (x - shift) / wavelength)
            val step = 1.dp.toPx()
            val path = Path().apply {
                moveTo(0f, y(0f))
                var x = step
                while (x < fillX) {
                    lineTo(x, y(x))
                    x += step
                }
                lineTo(fillX, y(fillX))
            }
            drawPath(
                path,
                color = color,
                style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Non-riding phases
// ---------------------------------------------------------------------------

@Composable
private fun PhaseStatus(phase: RidePhase) {
    val text = when (phase) {
        is RidePhase.Waiting -> if (phase.scanning) "Scanning" else "Not connected"
        is RidePhase.Connecting -> "Connecting"
        is RidePhase.Ready -> "Connected"
        is RidePhase.Riding -> "Riding"
        is RidePhase.Summary -> "Workout complete"
    }
    val live = phase is RidePhase.Riding
    Row(verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(visible = live, enter = fadeIn(), exit = fadeOut()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PulsingDot(AppTheme.metrics.live)
                Spacer(Modifier.width(AppTheme.spacing.sm))
            }
        }
        Text(
            text,
            style = MaterialTheme.typography.titleMedium,
            color = if (live) AppTheme.metrics.live else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun PulsingDot(color: Color) {
    val transition = rememberInfiniteTransition(label = "live-dot")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "live-dot-alpha",
    )
    Box(
        Modifier
            .size(9.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha)),
    )
}

@Composable
private fun WaitingContent(
    phase: RidePhase.Waiting,
    wide: Boolean,
    onScan: () -> Unit,
    onConnect: (String) -> Unit,
) {
    val s = AppTheme.spacing
    val prompt = @Composable {
        Column {
            Text(
                phase.message,
                style = MaterialTheme.typography.bodyMedium,
                color = AppTheme.metrics.muted,
            )
            Spacer(Modifier.height(s.md))
            Button(onClick = onScan, modifier = Modifier.fillMaxWidth()) {
                Text(if (phase.scanning) "Scanning…" else "Find my bike")
            }
            AnimatedVisibility(
                visible = phase.scanning && phase.devices.isEmpty(),
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Text(
                    "Make sure the console is awake — press a button on it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = AppTheme.metrics.muted,
                    modifier = Modifier.padding(top = s.md),
                )
            }
        }
    }
    val list = @Composable {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            phase.devices.forEach { bike ->
                Card(
                    onClick = { onConnect(bike.address) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = s.sm),
                    shape = RoundedCornerShape(AppTheme.shapeTokens.chip),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                ) {
                    Column(Modifier.padding(s.md)) {
                        Text(bike.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${bike.label ?: "Omni console"} · ${bike.address} · ${bike.rssi} dBm",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.metrics.muted,
                        )
                    }
                }
            }
        }
    }

    if (wide) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = s.lg),
            horizontalArrangement = Arrangement.spacedBy(s.lg),
        ) {
            Box(Modifier.weight(1f)) { prompt() }
            Box(Modifier.weight(1f)) { list() }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .padding(horizontal = s.lg),
        ) {
            prompt()
            Spacer(Modifier.height(s.md))
            list()
        }
    }
}

@Composable
private fun ReadyContent(phase: RidePhase.Ready, wide: Boolean) {
    val s = AppTheme.spacing
    val ringSize = if (wide) 96.dp else 120.dp
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = s.lg),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BreathingRing(ringSize)
        Spacer(Modifier.height(s.md))
        Text(
            "Ready",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(s.sm))
        Text(
            phase.message,
            style = MaterialTheme.typography.bodyMedium,
            color = AppTheme.metrics.muted,
            textAlign = TextAlign.Center,
        )
    }
}

/** Idle affordance: something is alive even though the console is silent. */
@Composable
private fun BreathingRing(size: Dp) {
    val transition = rememberInfiniteTransition(label = "breathe")
    val scale by transition.animateFloat(
        initialValue = 0.86f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breathe-scale",
    )
    val color = AppTheme.metrics.live
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val d = this.size.minDimension * scale
            drawArc(
                color = color.copy(alpha = 0.55f),
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset((this.size.width - d) / 2f, (this.size.height - d) / 2f),
                size = Size(d - stroke, d - stroke),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}

@Composable
private fun CenteredMessage(message: String, spinner: Boolean) {
    Column(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (spinner) {
            CircularProgressIndicator(color = AppTheme.metrics.speed)
            Spacer(Modifier.height(AppTheme.spacing.md))
        }
        Text(message, style = MaterialTheme.typography.bodyLarge, color = AppTheme.metrics.muted)
    }
}

@Composable
private fun SummaryContent(
    stats: RideSummary,
    wide: Boolean,
    healthSyncNote: String?,
    onDismiss: () -> Unit,
) {
    val s = AppTheme.spacing
    val hero = @Composable {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            HeroMetric(
                value = stats.avgCadenceRpm.toFloat(),
                decimals = 0,
                unit = "AVG RPM",
                color = AppTheme.metrics.cadence,
            )
            Spacer(Modifier.height(s.sm))
            Text(
                clock(stats.elapsedSec) + " elapsed",
                style = AppTheme.metricType.inline,
                color = AppTheme.metrics.muted,
            )
        }
    }
    val tiles = @Composable {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(s.sm)) {
                StatTile("PEAK RPM", stats.peakCadenceRpm.toFloat(), 0, AppTheme.metrics.cadence, wide, Modifier.weight(1f))
                StatTile("AVG W", stats.avgPowerWatts.toFloat(), 0, AppTheme.metrics.power, wide, Modifier.weight(1f))
            }
            Spacer(Modifier.height(s.sm))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(s.sm)) {
                StatTile(
                    "KCAL*",
                    kcalFromWork(stats.energyJoules).toFloat(),
                    0,
                    AppTheme.metrics.energy,
                    wide,
                    Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(s.sm))
            Text(
                "* estimated from work output. These totals are this app's own — " +
                    "the console's stored record is read separately.",
                style = MaterialTheme.typography.labelSmall,
                color = AppTheme.metrics.muted,
            )
            AnimatedVisibility(
                visible = healthSyncNote != null,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Text(
                    healthSyncNote.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = AppTheme.metrics.muted,
                    modifier = Modifier.padding(top = s.xs),
                )
            }
            Spacer(Modifier.height(s.md))
            FilledTonalButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Done")
            }
        }
    }

    if (wide) {
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = s.lg),
            horizontalArrangement = Arrangement.spacedBy(s.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { hero() }
            Box(Modifier.weight(1.1f)) { tiles() }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = s.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(s.md))
            hero()
            Spacer(Modifier.height(s.lg))
            tiles()
            Spacer(Modifier.height(s.lg))
        }
    }
}

// ---------------------------------------------------------------------------
// Formatting
// ---------------------------------------------------------------------------

private fun fmt(v: Float, decimals: Int): String =
    String.format(Locale.US, "%.${decimals}f", v)

private fun clock(seconds: Double): String {
    val t = seconds.toInt().coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", t / 60, t % 60)
}

// kcalFromWork moved to com.shamsway.omni.Energetics — the Health Connect
// export needs the same estimate, and the 22% efficiency figure must not exist
// in two places.

// ---------------------------------------------------------------------------
// Previews
// ---------------------------------------------------------------------------

private val sampleRiding = LiveDecoder.Sample(
    speedMph = 11.6,
    distanceMiles = 0.42,
    powerWatts = 44.7,
    energyJoules = 61_500.0,
    cadenceRpm = 47.0,
    avgCadenceRpm = 44.0,
    resistance = 4,
    elapsedSec = 724.0,
    droppedFrames = 0,
)

/** The whole ride so far, ending where [sampleRiding] picks up: twelve
 *  minutes of a thirty-minute goal, so the chart should be ~40% drawn. A
 *  warm-up ramp, then a steady effort. No heart rate — this trace is what
 *  proves the watchless chart fallback still draws RPM. */
private val sampleTraceNoHr = (0..724 step 3).toList().let { seconds ->
    RideTrace(
        seconds = seconds,
        cadenceRpm = seconds.map { 40f + minOf(it, 240) / 24f + (it % 7) * 0.5f },
        powerWatts = seconds.map { 28f + minOf(it, 240) / 14f + (it % 11) * 1.4f },
    )
}

/** Same ride with a watch along: HR climbing out of Moderate toward Vigorous. */
private val sampleTrace = sampleTraceNoHr.copy(
    heartRateBpm = sampleTraceNoHr.seconds.map { 96f + minOf(it, 600) / 14f + (it % 5) * 0.9f },
)

private val sampleSummary = RideSummary(
    elapsedSec = 1_284.0,
    avgCadenceRpm = 44.0,
    avgPowerWatts = 43.9,
    energyJoules = 122_800.0,
    peakCadenceRpm = 63.0,
    droppedFrames = 0,
)

// The device this is built for: Pixel 9 Pro, 952 x 427dp in landscape.
@Preview(name = "Riding – landscape", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewRidingLandscape() {
    AppThemePreview {
        RideScreen(
            RidePhase.Riding(sampleRiding),
            sampleTrace,
            bpm = 138,
            hrPaired = true,
        )
    }
}

@Preview(name = "Riding – landscape light", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewRidingLandscapeLight() {
    AppThemePreview(dark = false) {
        RideScreen(
            RidePhase.Riding(sampleRiding),
            sampleTrace,
            bpm = 138,
            hrPaired = true,
        )
    }
}

@Preview(name = "Riding – landscape, no watch", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewRidingLandscapeNoHr() {
    AppThemePreview { RideScreen(RidePhase.Riding(sampleRiding), sampleTraceNoHr) }
}

@Preview(name = "Summary – landscape", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewSummaryLandscape() {
    AppThemePreview { RideScreen(RidePhase.Summary(sampleSummary), RideTrace.EMPTY) }
}

@Preview(name = "Waiting – landscape", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewWaitingLandscape() {
    AppThemePreview {
        RideScreen(
            phase = RidePhase.Waiting(
                scanning = true,
                devices = listOf(
                    DiscoveredBike("80:4B:50:BD:E5:6D", "NAUTILUS B618", "MY17 618 Bike", -54)
                ),
                message = "Looking for a console.",
            ),
            trace = RideTrace.EMPTY,
        )
    }
}

@Preview(name = "Ready – landscape", widthDp = 952, heightDp = 427)
@Composable
private fun PreviewReadyLandscape() {
    AppThemePreview {
        RideScreen(
            phase = RidePhase.Ready(
                "Nothing is sent until a workout starts on the console. Start pedalling."
            ),
            trace = RideTrace.EMPTY,
        )
    }
}

@Preview(name = "Riding – portrait", widthDp = 427, heightDp = 952)
@Composable
private fun PreviewRidingPortrait() {
    AppThemePreview {
        RideScreen(
            RidePhase.Riding(sampleRiding),
            sampleTrace,
            bpm = 138,
            hrPaired = true,
        )
    }
}

@Composable
private fun AppThemePreview(dark: Boolean = true, content: @Composable () -> Unit) {
    // Dynamic color off in previews: Layoutlib has no wallpaper to derive from.
    AppTheme(darkTheme = dark, dynamicColor = false, content = content)
}
