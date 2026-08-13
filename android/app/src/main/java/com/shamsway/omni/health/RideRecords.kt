package com.shamsway.omni.health

import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.metadata.Device
import androidx.health.connect.client.records.metadata.Metadata
import androidx.health.connect.client.units.Energy
import androidx.health.connect.client.units.Length

/**
 * [CompletedRide] -> Health Connect records.
 *
 * Pure: no client, no context, no coroutines. Everything here is a shape change,
 * so it can be eyeballed and unit-tested without a phone or a provider.
 *
 * ## Summary records only
 *
 * Three records per ride, all of them whole-workout aggregates:
 *
 * | Health Connect type | Source | Trust |
 * |---|---|---|
 * | `ExerciseSessionRecord` | ride start/end | `EXERCISE_TYPE_BIKING_STATIONARY` |
 * | `DistanceRecord` | live frame `[8:10]` accumulator | exact — no timing involved |
 * | `TotalCaloriesBurnedRecord` | work accumulator / 22% efficiency | an estimate |
 *
 * No `SpeedRecord` or `PowerRecord` time series. A reader can recover average
 * speed from distance over duration; average power survives only as prose in
 * [notes], since Health Connect has no scalar power field on a session.
 *
 * Three things the console cannot contribute at all, series or otherwise:
 *
 * - **Heart rate.** The live frame has no HR field. The stored workout record
 *   has `avg_hr`, but only if a strap was paired to the console. The app does
 *   not request `WRITE_HEART_RATE` — an unused permission is just an extra
 *   scary line on the consent screen.
 * - **Cadence.** No live field, and the stored record's `avg_rpm` is
 *   intermittently 0 (0, 0, 39, 35 across four captured records).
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
    fun build(ride: CompletedRide): List<Record> = listOf<Record>(
        session(ride),
        distance(ride),
        calories(ride),
    )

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
        append("Avg %.1f mph".format(ride.avgSpeedMph))
        append(", peak %.1f mph".format(ride.peakSpeedMph))
        append(", avg %.0f W".format(ride.avgPowerWatts))
        append(". Calories estimated from work output at ~22% efficiency.")
    }

    /** The accumulator total, which is a pure count difference involving no
     *  timing — the most trustworthy number the console produces. */
    private fun distance(ride: CompletedRide) = DistanceRecord(
        startTime = ride.startTime,
        startZoneOffset = ride.zoneOffset,
        endTime = ride.endTime,
        endZoneOffset = ride.zoneOffset,
        distance = Length.miles(ride.distanceMiles.coerceAtLeast(0.0)),
        metadata = metadata(ride, "distance"),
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
