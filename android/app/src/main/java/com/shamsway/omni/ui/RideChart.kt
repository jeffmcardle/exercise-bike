package com.shamsway.omni.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.patrykandpatrick.vico.compose.cartesian.CartesianChartHost
import com.patrykandpatrick.vico.compose.cartesian.axis.Axis
import com.patrykandpatrick.vico.compose.cartesian.axis.HorizontalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.VerticalAxis
import com.patrykandpatrick.vico.compose.cartesian.axis.rememberAxisLabelComponent
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianChartModelProducer
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianLayerRangeProvider
import com.patrykandpatrick.vico.compose.cartesian.data.CartesianValueFormatter
import com.patrykandpatrick.vico.compose.cartesian.data.LineCartesianLayerDrawingModel
import com.patrykandpatrick.vico.compose.cartesian.data.lineModel
import com.patrykandpatrick.vico.compose.common.data.CartesianLayerDrawingModelInterpolator
import com.patrykandpatrick.vico.compose.common.data.ExtraStore
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
// rememberLine is a top-level extension on LineCartesianLayer.Companion, so
// importing the class alone does not bring it into scope.
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.Insets
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.shamsway.omni.ui.theme.AppTheme
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The heart-rate axis is fixed rather than auto-scaled, so the same climb
 * looks the same on every ride and a steady effort reads as a flat line, not
 * as noise stretched to fill the plot. 80–150 spans Light through Vigorous;
 * samples outside it are clamped so a Peak spike pins to the top edge instead
 * of drawing over the legend. Guidelines land every 10 bpm (20 if the plot
 * is too short for eight rows).
 */
private const val HR_AXIS_MIN = 80f
private const val HR_AXIS_MAX = 150f
private const val HR_AXIS_STEP = 10.0

/**
 * Heart rate (or cadence) over the whole ride, as one line on an x-axis that
 * spans the ride goal.
 *
 * The x-range is pinned to `0..goalSeconds` rather than to the data, so the
 * plot fills in from the left as the ride goes on: half the goal done, half
 * the chart drawn. The elapsed ring says the same thing as a fraction; this
 * says it as a shape. Past the goal the axis stretches to fit — the line
 * compresses rather than running off the edge.
 *
 * The series is heart rate whenever the trace holds real BPM samples — a
 * paired watch broadcasting over the standard HR profile — and falls back to
 * cadence when it does not, so a ride without the watch keeps its graph.
 *
 * Power was a second line on its own axis until v0.8. It went for the same
 * reason MPH left the readouts: the work accumulator has no stable scale
 * across rides (see CLAUDE.md), so the watts trace was shape without a
 * number. Heart rate is an actual measurement off an actual sensor.
 *
 * The caller sets the size — this fills whatever it is given.
 */
@Composable
fun RideChart(
    trace: RideTrace,
    goalSeconds: Int,
    modifier: Modifier = Modifier,
    /** Guidelines on the y-axis for the cadence fallback; a tall plot wants
     *  more than a short one. Heart rate ignores this and labels every 10 bpm. */
    yLabelCount: Int = 3,
) {
    val metrics = AppTheme.metrics
    // Both the layer styling below and the series fed to the producer key off
    // this one value, recomputed together on every new trace — they must not
    // disagree about which quantity the line is drawing.
    val showHr = trace.hasHeartRate
    val lineColor = if (showHr) metrics.heartRate else metrics.cadence

    val producer = remember { CartesianChartModelProducer() }

    // Keyed on the trace itself: RideTrace is an immutable copy-on-append value,
    // so a new instance is exactly the "a frame arrived" signal.
    LaunchedEffect(trace) {
        if (!trace.plottable) return@LaunchedEffect
        val xs: List<Int>
        val ys: List<Float>
        if (showHr) {
            // HR can join mid-ride, so its NaN gaps are filtered out — the
            // line simply starts wherever the first real reading landed.
            val hrX = ArrayList<Int>(trace.size)
            val hrY = ArrayList<Float>(trace.size)
            for (i in trace.seconds.indices) {
                val v = trace.heartRateBpm.getOrNull(i) ?: continue
                if (!v.isNaN()) {
                    hrX += trace.seconds[i]
                    hrY += v.coerceIn(HR_AXIS_MIN, HR_AXIS_MAX)
                }
            }
            xs = hrX
            ys = hrY
        } else {
            xs = trace.seconds
            ys = trace.cadenceRpm
        }
        producer.runTransaction { lineModel { series(xs, ys) } }
    }

    Column(modifier) {
        LegendKey(if (showHr) "BPM" else "RPM", lineColor)
        Spacer(Modifier.height(AppTheme.spacing.xs))

        // ProvideVicoTheme takes no modifier and its content lambda is not a
        // ColumnScope, so the weight has to be claimed out here.
        Box(Modifier.fillMaxWidth().weight(1f)) {
            ProvideVicoTheme(
                rememberM3VicoTheme(
                    lineColor = MaterialTheme.colorScheme.outlineVariant,
                    textColor = metrics.muted,
                )
            ) {
                CartesianChartHost(
                    chart = rememberCartesianChart(
                        rememberLineCartesianLayer(
                            lineProvider = LineCartesianLayer.LineProvider.series(
                                LineCartesianLayer.rememberLine(
                                    fill = LineCartesianLayer.LineFill.single(Fill(lineColor)),
                                    stroke = LineCartesianLayer.LineStroke.Continuous(
                                        thickness = 2.dp,
                                        cap = StrokeCap.Round,
                                    ),
                                    areaFill = LineCartesianLayer.AreaFill.single(
                                        Fill(
                                            Brush.verticalGradient(
                                                listOf(
                                                    lineColor.copy(alpha = 0.26f),
                                                    Color.Transparent,
                                                )
                                            )
                                        )
                                    ),
                                    interpolator = LineCartesianLayer.Interpolator.cubic(),
                                )
                            ),
                            // HR is a fixed 80–150 window (see HR_AXIS_*).
                            // Cadence anchors at zero with the ceiling left
                            // to the data, so a steady effort is not
                            // auto-scaled into looking like wild swings.
                            rangeProvider = remember(showHr, goalSeconds) {
                                RideRange(
                                    goalSeconds = goalSeconds,
                                    floorY = if (showHr) HR_AXIS_MIN.toDouble() else 0.0,
                                    ceilY = if (showHr) HR_AXIS_MAX.toDouble() else null,
                                )
                            },
                            verticalAxisPosition = Axis.Position.Vertical.Start,
                            drawingModelInterpolator = remember {
                                AppendedPointSnapInterpolator()
                            },
                        ),
                        startAxis = VerticalAxis.rememberStart(
                            line = null,
                            label = rememberAxisLabelComponent(
                                style = AppTheme.metricType.axis.copy(color = lineColor),
                                // No vertical padding: the placer trims labels
                                // to what fits the plot height, and the default
                                // padding costs the landscape plot two of its
                                // eight heart-rate rows.
                                padding = Insets(4.dp, 0.dp),
                            ),
                            valueFormatter = WholeNumber,
                            // Heart rate: a fixed 10 bpm step, which the placer
                            // widens to a clean multiple (20) if the plot is
                            // too short — never the 94/108/122 that `count`
                            // produces. Cadence keeps the caller's count.
                            itemPlacer = remember(showHr, yLabelCount) {
                                if (showHr) {
                                    VerticalAxis.ItemPlacer.step(step = { HR_AXIS_STEP })
                                } else {
                                    VerticalAxis.ItemPlacer.count(count = { yLabelCount })
                                }
                            },
                        ),
                        bottomAxis = HorizontalAxis.rememberBottom(
                            line = null,
                            label = rememberAxisLabelComponent(
                                style = AppTheme.metricType.axis.copy(color = metrics.muted),
                            ),
                            valueFormatter = ElapsedClock,
                            guideline = null,
                            // Spacing is in x-step units, and the step is
                            // pinned to 1 s below, so this is seconds.
                            itemPlacer = remember(goalSeconds) {
                                HorizontalAxis.ItemPlacer.aligned(
                                    spacing = { labelIntervalSeconds(goalSeconds) }
                                )
                            },
                        ),
                        // Pinned rather than inferred. Left alone Vico takes the
                        // GCD of the x deltas, which makes label spacing depend
                        // on the console's frame cadence and on whether any
                        // frames dropped. x is whole seconds, so a step is 1s.
                        getXStep = { _, _, _ -> 1.0 },
                    ),
                    modelProducer = producer,
                    modifier = Modifier.fillMaxSize(),
                    // No scrolling, so the chart fits the goal to the viewport
                    // rather than running off the edge. Nobody pans a chart
                    // while pedalling.
                    scrollState = rememberVicoScrollState(scrollEnabled = false),
                    // 700ms matches the numeric readouts (see animatedMetric):
                    // long enough to read as motion, settled well before the
                    // next frame lands ~1.5s later.
                    animationSpec = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                )
            }
        }
    }
}

/**
 * x from 0 to the ride goal, or further once the ride runs past it; y floored
 * at [floorY], with the ceiling fixed at [ceilY] or, when null, left to the
 * data (the interface default).
 */
private class RideRange(
    private val goalSeconds: Int,
    private val floorY: Double,
    private val ceilY: Double?,
) : CartesianLayerRangeProvider {
    override fun getMinX(minX: Double, maxX: Double, extraStore: ExtraStore) = 0.0
    override fun getMaxX(minX: Double, maxX: Double, extraStore: ExtraStore) =
        max(goalSeconds.toDouble(), maxX)
    override fun getMinY(minY: Double, maxY: Double, extraStore: ExtraStore) = floorY
    override fun getMaxY(minY: Double, maxY: Double, extraStore: ExtraStore) =
        ceilY ?: super.getMaxY(minY, maxY, extraStore)
}

/** Candidate x-label intervals, seconds. */
private val LABEL_INTERVALS = intArrayOf(60, 120, 300, 600, 900, 1200, 1800)

/**
 * The finest interval from [LABEL_INTERVALS] that puts at most six labels
 * across the goal, plus the two ends
 * (observed on hardware: both ends are labelled, so a 5-minute goal reads
 * 0:00 … 5:00 and a 30-minute one 0:00, 5:00 … 30:00).
 */
private fun labelIntervalSeconds(goalSeconds: Int): Int =
    LABEL_INTERVALS.firstOrNull { goalSeconds / it <= 6 } ?: LABEL_INTERVALS.last()

@Composable
private fun LegendKey(label: String, color: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(AppTheme.spacing.sm)
                .clip(CircleShape)
                .background(color)
        )
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = AppTheme.metrics.muted,
        )
    }
}

/**
 * Animates points that were already on the chart; draws points that have just
 * arrived at their real value straight away.
 *
 * Vico's default interpolator lerps every entry from its counterpart in the
 * previous model, and `LineCartesianLayerDrawingModel.Entry.transform` reads
 * that counterpart as `(from as? Entry)?.y.orZero`. A freshly appended sample
 * has no counterpart — its x is new — so `from` is null, `orZero` supplies 0,
 * and the point climbs from the axis floor to its true value on every single
 * frame. On a live chart that is not a flourish, it is a lie about the data.
 *
 * Existing points still interpolate, which is what keeps the trace from
 * snapping when the y-axis rescales after a new maximum.
 *
 * Stateful — each layer needs its own instance.
 */
private class AppendedPointSnapInterpolator :
    CartesianLayerDrawingModelInterpolator<
        LineCartesianLayerDrawingModel.Entry,
        LineCartesianLayerDrawingModel,
        > {

    private var old: LineCartesianLayerDrawingModel? = null
    private var new: LineCartesianLayerDrawingModel? = null

    override fun setModels(
        old: LineCartesianLayerDrawingModel?,
        new: LineCartesianLayerDrawingModel?,
    ) {
        this.old = old
        this.new = new
    }

    override suspend fun transform(fraction: Float): LineCartesianLayerDrawingModel? {
        val target = new ?: return null
        // Nothing to interpolate from on the first model.
        val previous = old ?: return target

        // The drawing model is a List<Map<x, Entry>> by delegation, one map per
        // series, so pairing it with seriesKeys is how a series is matched
        // across the two models.
        val previousBySeries = previous.seriesKeys.zip(previous).toMap()

        val entries = target.seriesKeys.zip(target).map { (seriesKey, targetEntries) ->
            val previousEntries = previousBySeries[seriesKey]
            targetEntries.mapValues { (x, entry) ->
                val from = previousEntries?.get(x)
                if (from == null) {
                    entry
                } else {
                    entry.transform(from, fraction) as LineCartesianLayerDrawingModel.Entry
                }
            }
        }
        return target.transform(entries, previous, fraction) as LineCartesianLayerDrawingModel
    }
}

/** Axis values arrive as Doubles; bpm and rpm both read as whole numbers at
 *  this size. */
private val WholeNumber = CartesianValueFormatter { _, value, _ ->
    value.roundToInt().toString()
}

/** Elapsed seconds -> m:ss. */
private val ElapsedClock = CartesianValueFormatter { _, value, _ ->
    val total = value.roundToInt().coerceAtLeast(0)
    String.format(Locale.US, "%d:%02d", total / 60, total % 60)
}

// No heartRateBpm: this preview is the proof the cadence fallback still draws.
// Ten minutes of a thirty-minute goal, so the line should stop a third of the
// way across.
@Preview(widthDp = 440, heightDp = 200, showBackground = true)
@Composable
private fun RideChartPreview() {
    val seconds = (0..600 step 2).toList()
    val trace = RideTrace(
        seconds = seconds,
        cadenceRpm = seconds.map { 38f + it / 32f + (it % 7) * 0.6f },
        powerWatts = seconds.map { 30f + it / 12f + (it % 11) * 2.5f },
    )
    // Layoutlib has no wallpaper to derive a dynamic scheme from.
    AppTheme(dynamicColor = false) {
        RideChart(
            trace,
            goalSeconds = 30 * 60,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp),
        )
    }
}

@Preview(widthDp = 440, heightDp = 200, showBackground = true)
@Composable
private fun RideChartHrPreview() {
    val seconds = (0..600 step 2).toList()
    val trace = RideTrace(
        seconds = seconds,
        cadenceRpm = seconds.map { 38f + it / 32f + (it % 7) * 0.6f },
        powerWatts = seconds.map { 30f + it / 12f + (it % 11) * 2.5f },
        // Watch joined ~40s in: NaN before, then a climb toward threshold —
        // the line should start a little way in from the left edge.
        heartRateBpm = seconds.map {
            if (it < 40) Float.NaN else 98f + (it - 40) / 12f + (it % 9) * 0.8f
        },
    )
    AppTheme(dynamicColor = false) {
        RideChart(
            trace,
            goalSeconds = 30 * 60,
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp),
        )
    }
}
