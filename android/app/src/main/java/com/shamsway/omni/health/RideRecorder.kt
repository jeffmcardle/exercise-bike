package com.shamsway.omni.health

import com.shamsway.omni.LiveDecoder
import com.shamsway.omni.kcalFromWork
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * A finished ride, as Health Connect needs to see it.
 *
 * Summary only — no sample series. Everything here is either an absolute time or
 * a cumulative accumulator total, so it is exactly the set of numbers that
 * survive being averaged over a whole workout.
 *
 * Distinct from [com.shamsway.omni.ui.RideSummary], which is the same ride
 * shaped for a screen: that one has no absolute timestamps, and Health Connect
 * cannot file a workout without them.
 */
data class CompletedRide(
    val startTime: Instant,
    val endTime: Instant,
    /**
     * Local offset at [startTime]. Health Connect accepts null and infers the
     * device's current zone, which files a ride at the wrong local time if you
     * ever sync one after flying somewhere. Cheap to be explicit.
     */
    val zoneOffset: ZoneOffset,
    val energyJoules: Double,
    val peakCadenceRpm: Double,
    /** Time-weighted mean cadence over the ride. Not the mean of [cadence],
     *  which would be revolution-weighted: the console emits one frame per
     *  revolution, so frames bunch up exactly where the rider sped up. */
    val avgCadenceRpm: Double,
    /** One point per live frame, i.e. per crank revolution. The only genuine
     *  time series the console produces. */
    val cadence: List<CadenceSample>,
) {
    /**
     * Stable identity for this ride, derived only from when it started.
     *
     * This is what stops rides being filed twice: it is the seed for every
     * record's `clientRecordId`, and it is a pure function of the ride, so the
     * same ride computes the same id no matter how many times it is submitted.
     */
    val id: String get() = "omni-ride-${startTime.toEpochMilli()}"

    val durationSeconds: Long get() = endTime.epochSecond - startTime.epochSecond
    val kilocalories: Double get() = kcalFromWork(energyJoules)
    val avgPowerWatts: Double
        get() = if (durationSeconds > 0) energyJoules / durationSeconds else 0.0
}

/** A cadence reading and when it arrived. */
data class CadenceSample(val at: Instant, val rpm: Double)

/**
 * Watches the live stream and remembers just enough to file a workout.
 *
 * Holds six scalars, not a sample buffer. Since only summary records get
 * synced, there is nothing to accumulate per frame — which also means no
 * memory ceiling to enforce and no chunking on the way out.
 *
 * It exists at all because neither of the other two places this data lives can
 * supply an absolute start and end time: [com.shamsway.omni.ui.RideTrace] is a
 * rolling five-minute window keyed on seconds-since-start, and
 * [com.shamsway.omni.ui.RideSummary] carries an elapsed duration with no
 * anchor. Health Connect files workouts by wall clock.
 *
 * Timestamps come from frame arrival, consistent with [LiveDecoder] — the
 * frame's sequence field is a counter, not a clock (see CLAUDE.md).
 */
class RideRecorder {

    private var firstAt: Instant? = null
    private var lastAt: Instant? = null
    private var samples = 0
    private var baselineMiles = 0.0
    private var baselineJoules = 0.0
    private var energyJoules = 0.0
    private var peakRpm = 0.0
    private val cadence = mutableListOf<CadenceSample>()
    // Time-weighted, so a sprint does not count double just because it produced
    // more frames.
    private var rpmSecondsSum = 0.0
    private var weightedSeconds = 0.0

    fun append(sample: LiveDecoder.Sample, at: Instant = Instant.now()) {
        if (firstAt == null) {
            firstAt = at
            // Zero against the first frame of *this* ride rather than reading
            // the accumulator absolutely.
            //
            // LiveDecoder's totals run from the moment of connection, not from
            // the moment the workout started, and it is only reset on connect,
            // disconnect and summary-dismiss — not on the console's end-of-
            // workout event. So two back-to-back workouts on one connection
            // would file the second with both rides' distance and energy. That
            // is exactly the kind of silent inflation that is miserable to
            // notice later and manual to clean up.
            //
            // The cost is one frame of the ride (~1.5 s, order 0.005 mi), since
            // the first sample already carries a frame's worth of movement.
            // Under-reporting by a rounding error beats double-reporting by a
            // whole workout.
            baselineMiles = sample.distanceMiles
            baselineJoules = sample.energyJoules
        }
        val gap = lastAt?.let { (at.toEpochMilli() - it.toEpochMilli()) / 1000.0 } ?: 0.0
        if (gap > 0) {
            rpmSecondsSum += sample.cadenceRpm * gap
            weightedSeconds += gap
        }
        lastAt = at
        samples++
        // Cumulative accumulator readings, so the latest one wins rather than
        // being summed. These are pure count differences and carry no timing
        // error at all, unlike the instantaneous rates the chart draws.
        energyJoules = (sample.energyJoules - baselineJoules).coerceAtLeast(0.0)
        if (sample.cadenceRpm > peakRpm) peakRpm = sample.cadenceRpm
        // Bounded so a forgotten connection cannot grow this without limit, and
        // so the insert stays a sane size. 6000 revolutions is over two hours of
        // riding; past that the series simply stops extending.
        if (cadence.size < MAX_CADENCE_SAMPLES) cadence += CadenceSample(at, sample.cadenceRpm)
    }

    fun clear() {
        firstAt = null
        lastAt = null
        samples = 0
        baselineMiles = 0.0
        baselineJoules = 0.0
        energyJoules = 0.0
        peakRpm = 0.0
        cadence.clear()
        rpmSecondsSum = 0.0
        weightedSeconds = 0.0
    }

    /**
     * Snapshot the ride, or null if there is not enough of one to file.
     *
     * The floor is not fussiness. Connecting to a console that is mid-nudge can
     * leave a stray frame or two behind, and a session whose start and end land
     * in the same second is a degenerate Health Connect record. That is a ghost,
     * not a workout, and it should not turn up in a fitness history.
     */
    fun complete(): CompletedRide? {
        val start = firstAt ?: return null
        val end = lastAt ?: return null
        if (samples < MIN_SAMPLES) return null
        if (end.epochSecond - start.epochSecond < MIN_DURATION_SECONDS) return null

        return CompletedRide(
            startTime = start,
            endTime = end,
            zoneOffset = ZoneId.systemDefault().rules.getOffset(start),
            energyJoules = energyJoules,
            peakCadenceRpm = peakRpm,
            avgCadenceRpm = if (weightedSeconds > 0) rpmSecondsSum / weightedSeconds else 0.0,
            cadence = cadence.toList(),
        )
    }

    private companion object {
        const val MIN_SAMPLES = 2
        const val MIN_DURATION_SECONDS = 10
        const val MAX_CADENCE_SAMPLES = 6_000
    }
}
