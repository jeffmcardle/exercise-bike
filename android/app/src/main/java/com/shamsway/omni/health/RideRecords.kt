package com.shamsway.omni.health

import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy

/**
 * [CompletedRide] -> Health Connect records.
 *
 * Pure: no client, no context, no coroutines. Everything here is a shape change,
 * so it can be eyeballed and unit-tested without a phone or a provider.
 *
 * ## What gets filed
 *
 * | Health Connect type | Source | Trust |
 * |---|---|---|
 * | `ExerciseSessionRecord` | ride start/end | `EXERCISE_TYPE_BIKING_STATIONARY` |
 * | `CyclingPedalingCadenceRecord` | one sample per live frame | measured, validated against the console |
 * | `TotalCaloriesBurnedRecord` | work accumulator / 22% efficiency | an estimate |
 *
 * **There is deliberately no `DistanceRecord`, and adding one back would be a
 * regression.** It was written until v0.6 from the live frame's `[8:10]`
 * accumulator, which hardware testing showed to be a fixed-rate counter that
 * does not respond to how the bike is ridden — so every ride filed a distance
 * of roughly 10.9 mph x duration. That is fabricated data in a store other apps
 * read and sum. It costs nothing in Google Fit terms either: Move Minutes and
 * Heart Points both derive from the session's type and duration, not distance.
 *
 * Cadence is the exception to the old summary-only rule because it is the one
 * quantity with genuine per-sample timestamps — the console emits one frame per
 * crank revolution, so the arrival times *are* the measurement rather than an
 * interpolation over a scalar average. It also validates: 41.0 rpm measured
 * against the console's own `avg_cadence` of 40 on a steady 5-minute ride.
 *
 * Still absent, and not fixable:
 *
 * - **Heart rate.** The live frame has no HR field. The stored workout record
 *   has `avg_hr`, but only if a strap was paired to the console. The app does
 *   not request `WRITE_HEART_RATE` — an unused permission is just an extra
 *   scary line on the consent screen.
 * - **Speed and power series.** Both derive from accumulators with no stable
 *   calibration across sessions; average power survives only as prose in
 *   [notes], since Health Connect has no scalar power field on a session.
 * - **Resistance.** Health Connect has no record type for it. It goes in the
 *   session notes, which are at least searchable.
 */
object RideRecords {

    /** The bike, as Health Connect describes hardware. There is no
     *  `TYPE_EXERCISE_MACHINE`; the enum tops out at smart displays and chest
     *  straps, so an honest UNKNOWN with the real manufacturer and model beats
     *  pretending this is a fitness band. */
    private val BIKE = Device(
        type = Device.TYPE_UNKNOWN,
        manufacturer = "Nautilus",
        model = "R618",
    )

    /**
     * Metadata that makes a re-sync overwrite rather than duplicate.
     *
     * Health Connect deduplicates on `clientRecordId` within a package: a second
     * insert carrying an id it has already seen replaces that record instead of
     * adding one. The id is seeded from [CompletedRide.id], which is a pure
     * function of the ride's start instant — so the same ride always computes
     * the same id, however many times it is submitted.
     *
     * `clientRecordVersion` is set rather than left at its 0 default, because
     * the documented rule is that the *higher* version wins. Leaving every
     * insert at 0 makes a repeat a version tie, and tie-break behaviour is not
     * something to bet a user's workout history on. The ride's end instant is
     * monotonic and identical across re-syncs of the same ride, so a repeat
     * lands as an idempotent overwrite and a genuinely extended ride would win
     * on merit.
     */
    private fun metadata(ride: CompletedRide, suffix: String) = Metadata.activelyRecorded(
        device = BIKE,
        clientRecordId = "${ride.id}-$suffix",
        clientRecordVersion = ride.endTime.toEpochMilli(),
    )

    // Explicit <Record>: left to infer, these three collapse to their nearest
    // common supertype IntervalRecord, which is not public API, and Kotlin warns
    // that leaking it will become an error.
    fun build(ride: CompletedRide): List<Record> = buildList {
        add(session(ride))
        add(calories(ride))
        // A series record with no samples is rejected by the provider, and a
        // ride short enough to have none is not worth a cadence trace anyway.
        if (ride.cadence.isNotEmpty()) add(cadence(ride))
    }

    private fun session(ride: CompletedRide) = ExerciseSessionRecord(
        startTime = ride.startTime,
        startZoneOffset = ride.zoneOffset,
        endTime = ride.endTime,
        endZoneOffset = ride.zoneOffset,
        // Note the parameter order: metadata comes *before* exerciseType in this
        // constructor, which is the opposite of every other record type here.
        metadata = metadata(ride, "session"),
        // The prompt suggested EXERCISE_TYPE_EXERCISE_CLASS as a fallback; it is
        // not needed. BIKING_STATIONARY exists and is exactly this machine.
        exerciseType = ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY,
        title = "Nautilus R618 ride",
        notes = notes(ride),
    )

    /** Where the numbers with no home in the schema end up: average power has no
     *  field on a session, resistance has no record type at all, and the calorie
     *  caveat is worth carrying into the health record rather than only showing
     *  it in this app. */
    private fun notes(ride: CompletedRide): String = buildString {
        append("Avg %.0f rpm".format(ride.avgCadenceRpm))
        append(", peak %.0f rpm".format(ride.peakCadenceRpm))
        append(", avg %.0f W".format(ride.avgPowerWatts))
        append(". Calories estimated from work output at ~22% efficiency.")
        append(" Power is uncalibrated; distance and speed are not recorded ")
        append("because the console does not report them measurably.")
    }

    /**
     * One sample per crank revolution, straight off frame arrival times.
     *
     * Note the constructor: `metadata` is the *last* parameter here, unlike
     * [ExerciseSessionRecord] where it sits before `exerciseType`. Verified
     * against connect-client-1.1.0-sources.jar rather than from memory.
     */
    private fun cadence(ride: CompletedRide) = CyclingPedalingCadenceRecord(
        startTime = ride.startTime,
        startZoneOffset = ride.zoneOffset,
        endTime = ride.endTime,
        endZoneOffset = ride.zoneOffset,
        samples = ride.cadence.map {
            CyclingPedalingCadenceRecord.Sample(
                time = it.at,
                // The field is @FloatRange(0..10_000); a decode glitch must not
                // become a provider-side rejection of the whole insert.
                revolutionsPerMinute = it.rpm.coerceIn(0.0, 10_000.0),
            )
        },
        metadata = metadata(ride, "cadence"),
    )

    /**
     * Strictly, `TotalCaloriesBurnedRecord` means total expenditure including
     * BMR, and what we have is the activity's own cost — closer in meaning to
     * `ActiveCaloriesBurnedRecord`. Using the total type as requested, since
     * that is what most fitness apps read for a workout; be aware it can
     * overlap with whatever a watch or phone already logs for the same window.
     */
    private fun calories(ride: CompletedRide) = TotalCaloriesBurnedRecord(
        startTime = ride.startTime,
        startZoneOffset = ride.zoneOffset,
        endTime = ride.endTime,
        endZoneOffset = ride.zoneOffset,
        energy = Energy.kilocalories(ride.kilocalories.coerceAtLeast(0.0)),
        metadata = metadata(ride, "calories"),
    )
}
