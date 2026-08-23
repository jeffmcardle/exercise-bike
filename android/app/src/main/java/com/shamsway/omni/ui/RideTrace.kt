package com.shamsway.omni.ui

import androidx.compose.runtime.Immutable
import com.shamsway.omni.LiveDecoder
import kotlin.math.roundToInt

/**
 * The rolling window the live chart plots.
 *
 * Deliberately three parallel primitive lists rather than a list of points:
 * Vico's `series(x, y)` wants two collections, so this is the shape it is
 * consumed in, and building it here avoids allocating a throwaway pair of lists
 * on every frame.
 *
 * Immutable and copy-on-append. Frames land roughly every 1.5 s and the window
 * caps at a few hundred points, so rebuilding the lists costs nothing, and it
 * means Compose sees a genuinely new value each time rather than having to be
 * told a mutable buffer changed underneath it.
 */
@Immutable
data class RideTrace(
    /**
     * Whole seconds since the ride started.
     *
     * Whole, not fractional, and that is not cosmetic. Vico derives its x-step
     * from the **GCD of the x deltas** and throws
     * "The x-values are too precise" once that needs more than four decimal
     * places (`CartesianChart.getDefaultXStep`). Raw `elapsedSec` is a
     * free-running double off notification arrival times, which is exactly the
     * input that blows that up. [RideChart] also pins `getXStep` to 1.0 so the
     * axis never depends on the sample cadence at all, but keeping x integral
     * is what makes the pinned step honest.
     */
    val seconds: List<Int> = emptyList(),
    val cadenceRpm: List<Float> = emptyList(),
    val powerWatts: List<Float> = emptyList(),
    /**
     * Heart rate from the paired BLE broadcast, sampled at each bike frame.
     * [Float.NaN] where there was no reading — watch absent, or it joined
     * mid-ride. Parallel to [seconds] as long as it is only built through
     * [plus], which is the only way the app builds it.
     */
    val heartRateBpm: List<Float> = emptyList(),
) {
    val size: Int get() = seconds.size

    /** A single point is not a line, and Vico's range maths dislikes a
     *  zero-width x range. */
    val plottable: Boolean get() = size >= 2

    /** Enough real heart-rate samples to draw a line — the chart swaps its
     *  cadence series for heart rate when this turns true. */
    val hasHeartRate: Boolean get() = heartRateBpm.count { !it.isNaN() } >= 2

    /** Appends [sample] and drops anything that has aged out of the window. */
    fun plus(sample: LiveDecoder.Sample, bpm: Int? = null): RideTrace {
        // Two samples that round to the same second would put a zero-width
        // segment in the series; nudge forward instead. Needs sub-second frame
        // spacing to ever trigger, which the console does not do.
        val x = maxOf(sample.elapsedSec.roundToInt(), (seconds.lastOrNull() ?: -1) + 1)

        val cutoff = x - WINDOW_SECONDS
        var from = 0
        while (from < seconds.size && seconds[from] < cutoff) from++
        // Backstop against a pathologically fast stream: the time window alone
        // would let an unbounded number of points in.
        if (seconds.size - from >= MAX_POINTS) from = seconds.size - MAX_POINTS + 1

        return RideTrace(
            seconds = seconds.subList(from, seconds.size) + x,
            cadenceRpm = cadenceRpm.subList(from, cadenceRpm.size) + sample.cadenceRpm.toFloat(),
            powerWatts = powerWatts.subList(from, powerWatts.size) + sample.powerWatts.toFloat(),
            heartRateBpm = heartRateBpm.subList(from, heartRateBpm.size) +
                (bpm?.toFloat() ?: Float.NaN),
        )
    }

    companion object {
        /** Five minutes of history. Long enough to show an interval or a climb,
         *  short enough that the trace still moves visibly at a glance. */
        const val WINDOW_SECONDS = 300
        private const val MAX_POINTS = 600

        val EMPTY = RideTrace()
    }
}
