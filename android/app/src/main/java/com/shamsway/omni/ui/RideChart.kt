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
import com.patrykandpatrick.vico.compose.cartesian.layer.LineCartesianLayer
// rememberLine is a top-level extension on LineCartesianLayer.Companion, so
// importing the class alone does not bring it into scope.
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLine
import com.patrykandpatrick.vico.compose.cartesian.layer.rememberLineCartesianLayer
import com.patrykandpatrick.vico.compose.cartesian.rememberCartesianChart
import com.patrykandpatrick.vico.compose.cartesian.rememberVicoScrollState
import com.patrykandpatrick.vico.compose.common.Fill
import com.patrykandpatrick.vico.compose.common.ProvideVicoTheme
import com.patrykandpatrick.vico.compose.m3.common.rememberM3VicoTheme
import com.shamsway.omni.ui.theme.AppTheme
import java.util.Locale
import kotlin.math.roundToInt

/** One x-axis label per minute. The window is [RideTrace.WINDOW_SECONDS] wide,
 *  so this settles at five labels once the ride is long enough to fill it. */
private const val LABEL_INTERVAL_SECONDS = 60

/**
 * Heart rate (or cadence) and power over the rolling window, as two lines on
 * independent y-axes.
 *
 * The first series is heart rate whenever the trace holds real BPM samples —
 * a paired watch broadcasting over the standard HR profile — and falls back to
 * cadence when it does not, so a ride without the watch keeps its graph.
 * Independent axes are not a style choice: both HR (40-190 bpm) and cadence
 * (40-90 rpm) would flatten against a 0-300 W power range.
 *
 * This plotted speed until v0.6. It was a flat line at ~10.9 on every ride,
 * because accumulator A turned out not to measure the rider at all; cadence,
 * recovered from the frame arrival rate, replaced it, and heart rate — an
 * actual measurement off an actual sensor — now outranks cadence when present.
 *
 * The caller sets the height — this fills whatever it is given.
 */
@Composable
fun RideChart(trace: RideTrace, modifier: Modifier = Modifier) {
    val metrics = AppTheme.metrics
    // Both the layer styling below and the series fed to the producer key off
    // this one value, recomputed together on every new trace — they must not
    // disagree about which quantity the first layer is drawing.
    val showHr = trace.hasHeartRate
    val firstColor = if (showHr) metrics.heartRate else metrics.cadence
    val powerColor = metrics.power

    val producer = remember { CartesianChartModelProducer() }

    // Keyed on the trace itself: RideTrace is an immutable copy-on-append value,
    // so a new instance is exactly the "a frame arrived" signal.
    LaunchedEffect(trace) {
        if (!trace.plottable) return@LaunchedEffect
        // HR can join mid-ride, so its NaN gaps are filtered to a series with
        // its own x list — each lineModel carries its own xs, so the HR line
        // simply starts later than the power line.
        val hrX = ArrayList<Int>(trace.size)
        val hrY = ArrayList<Float>(trace.size)
        if (showHr) {
            for (i in trace.seconds.indices) {
                val v = trace.heartRateBpm.getOrNull(i) ?: continue
                if (!v.isNaN()) {
                    hrX += trace.seconds[i]
                    hrY += v
                }
            }
        }
        producer.runTransaction {
            // Partial order maps to layer order — the first lineModel feeds the
            // start-axis layer, the second feeds power. Swapping them silently
            // plots watts against the wrong axis.
            if (showHr) {
                lineModel { series(hrX, hrY) }
            } else {
                lineModel { series(trace.seconds, trace.cadenceRpm) }
            }
            lineModel { series(trace.seconds, trace.powerWatts) }
        }
    }

    Column(modifier) {
        ChartLegend(if (showHr) "BPM" else "RPM", firstColor, powerColor)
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
                                    fill = LineCartesianLayer.LineFill.single(Fill(firstColor)),
                                    stroke = LineCartesianLayer.LineStroke.Continuous(
                                        thickness = 2.dp,
                                        cap = StrokeCap.Round,
                                    ),
                                    // The headline series gets the filled area;
                                    // power is a bare line drawn over it.
                                    areaFill = LineCartesianLayer.AreaFill.single(
                                        Fill(
                                            Brush.verticalGradient(
                                                listOf(
                                                    firstColor.copy(alpha = 0.26f),
                                                    Color.Transparent,
                                                )
                                            )
                                        )
                                    ),
                                    interpolator = LineCartesianLayer.Interpolator.cubic(),
                                )
                            ),
                            // Cadence anchors at zero so a steady effort is not
                            // auto-scaled into looking like wild swings. HR
                            // anchors at 40 instead: a zero floor squeezes the
                            // whole human range into the top third of the plot.
                            rangeProvider = remember(showHr) {
                                CartesianLayerRangeProvider.fixed(
                                    minY = if (showHr) 40.0 else 0.0
                                )
                            },
                            verticalAxisPosition = Axis.Position.Vertical.Start,
                            drawingModelInterpolator = remember {
                                AppendedPointSnapInterpolator()
                            },
                        ),
                        rememberLineCartesianLayer(
                            lineProvider = LineCartesianLayer.LineProvider.series(
                                LineCartesianLayer.rememberLine(
                                    fill = LineCartesianLayer.LineFill.single(Fill(powerColor)),
                                    stroke = LineCartesianLayer.LineStroke.Continuous(
                                        thickness = 1.5.dp,
                                        cap = StrokeCap.Round,
                                    ),
                                    interpolator = LineCartesianLayer.Interpolator.cubic(),
                                )
                            ),
                            rangeProvider = remember {
                                CartesianLayerRangeProvider.fixed(minY = 0.0)
                            },
                            verticalAxisPosition = Axis.Position.Vertical.End,
                            // Its own instance — the interpolator holds the
                            // previous model for its layer.
                            drawingModelInterpolator = remember {
                                AppendedPointSnapInterpolator()
                            },
                        ),
                        startAxis = VerticalAxis.rememberStart(
                            line = null,
                            label = rememberAxisLabelComponent(
                                style = AppTheme.metricType.axis.copy(color = firstColor),
                            ),
                            valueFormatter = WholeNumber,
                            itemPlacer = remember { VerticalAxis.ItemPlacer.count(count = { 3 }) },
                        ),
                        endAxis = VerticalAxis.rememberEnd(
                            line = null,
                            label = rememberAxisLabelComponent(
                                style = AppTheme.metricType.axis.copy(color = powerColor),
                            ),
                            valueFormatter = WholeNumber,
                            itemPlacer = remember { VerticalAxis.ItemPlacer.count(count = { 3 }) },
                            // The start axis already draws guidelines; a second
                            // set on top of them just doubles the noise.
                            guideline = null,
                        ),
                        bottomAxis = HorizontalAxis.rememberBottom(
                            line = null,
                            label = rememberAxisLabelComponent(
                                style = AppTheme.metricType.axis.copy(color = metrics.muted),
                            ),
                            valueFormatter = ElapsedClock,
                            guideline = null,
                            itemPlacer = remember {
                                HorizontalAxis.ItemPlacer.aligned(
                                    spacing = { LABEL_INTERVAL_SECONDS }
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
                    // No scrolling, so the chart fits the window to the viewport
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

@Composable
private fun ChartLegend(firstLabel: String, firstColor: Color, powerColor: Color) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppTheme.spacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendKey(firstLabel, firstColor)
        LegendKey("WATTS", powerColor)
    }
}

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
        // Points that aged out of the window are absent from `entries` and so
        // simply stop being drawn, same as under the default interpolator.
        return target.transform(entries, previous, fraction) as LineCartesianLayerDrawingModel
    }
}

/** Axis values arrive as Doubles; rpm and watts both read as whole numbers at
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
@Preview(widthDp = 440, heightDp = 200, showBackground = true)
@Composable
private fun RideChartPreview() {
    // A plausible warm-up: cadence drifting up, power noisier than cadence.
    val seconds = (0..150 step 2).toList()
    val trace = RideTrace(
        seconds = seconds,
        cadenceRpm = seconds.map { 38f + it / 8f + (it % 7) * 0.6f },
        powerWatts = seconds.map { 30f + it / 3f + (it % 11) * 2.5f },
    )
    // Layoutlib has no wallpaper to derive a dynamic scheme from.
    AppTheme(dynamicColor = false) {
        RideChart(
            trace,
            Modifier
                .fillMaxWidth()
                .height(170.dp),
        )
    }
}

@Preview(widthDp = 440, heightDp = 200, showBackground = true)
@Composable
private fun RideChartHrPreview() {
    val seconds = (0..150 step 2).toList()
    val trace = RideTrace(
        seconds = seconds,
        cadenceRpm = seconds.map { 38f + it / 8f + (it % 7) * 0.6f },
        powerWatts = seconds.map { 30f + it / 3f + (it % 11) * 2.5f },
        // Watch joined ~40s in: NaN before, then a climb toward threshold —
        // the HR line should start mid-plot while power spans the whole width.
        heartRateBpm = seconds.map {
            if (it < 40) Float.NaN else 98f + (it - 40) / 3f + (it % 9) * 0.8f
        },
    )
    AppTheme(dynamicColor = false) {
        RideChart(
            trace,
            Modifier
                .fillMaxWidth()
                .height(170.dp),
        )
    }
}
