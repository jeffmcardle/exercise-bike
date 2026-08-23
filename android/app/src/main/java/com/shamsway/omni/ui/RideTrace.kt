package com.shamsway.omni.ui

import androidx.compose.runtime.Immutable
import com.shamsway.omni.LiveDecoder
import kotlin.math.roundToInt

/**
 * Every sample of the current ride, for the live chart.
 *
 * Deliberately parallel primitive lists rather than a list of points: Vico's
 * `series(x, y)` wants two collections, so this is the shape it is consumed
 * in, and building it here avoids allocating a throwaway pair of lists on
 * every frame.
 *
 * Immutable and copy-on-append. At most one point per second, so even a
 * two-hour ride is a few thousand points and rebuilding the lists costs
 * nothing, and it means Compose sees a genuinely new value each time rather
 * than having to be told a mutable buffer changed underneath it.
 *
 * This was a rolling five-minute window until v0.8. The chart's x-axis now
 * spans the whole ride goal and fills in left to right as the ride progresses,
 * so nothing ages out — the trace *is* the ride.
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

    /** Appends [sample], or replaces the last point if it lands in the same
     *  second. */
    fun plus(sample: LiveDecoder.Sample, bpm: Int? = null): RideTrace {
        val x = sample.elapsedSec.roundToInt()

        // One frame per crank revolution means anything over 60 rpm delivers
        // more than one sample a second. This used to nudge the second one
        // forward to x+1, which was harmless on a rolling window and is a
        // visible bug on an absolute axis: at 84 rpm the line ran ~20 s ahead
        // of the elapsed ring inside a minute. The later sample now replaces
        // the earlier one, so x stays the clock.
        val end = if (seconds.isNotEmpty() && x <= seconds.last()) seconds.size - 1 else seconds.size

        // Backstop only: a forgotten connection or a pathologically fast stream
        // must not grow this without limit. At one point per second this is
        // over an hour and a half, past the longest settable goal, so a normal
        // ride never sheds a point.
        val from = if (end >= MAX_POINTS) end - MAX_POINTS + 1 else 0

        return RideTrace(
            seconds = seconds.subList(from, end) + x,
            cadenceRpm = cadenceRpm.subList(from, end) + sample.cadenceRpm.toFloat(),
            powerWatts = powerWatts.subList(from, end) + sample.powerWatts.toFloat(),
            heartRateBpm = heartRateBpm.subList(from, end) + (bpm?.toFloat() ?: Float.NaN),
        )
    }

    companion object {
        /** Same ceiling as RideRecorder's cadence buffer. */
        private const val MAX_POINTS = 6000

        val EMPTY = RideTrace()
    }
}
