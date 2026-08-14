package com.shamsway.omni.health

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.core.content.edit
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Whether auto-sync is on, across app launches.
 *
 * Deliberately not `rememberSaveable` like the other settings. Ride goal and
 * dynamic colour resetting on a cold start is a cosmetic annoyance; this one
 * resetting means rides silently stop being saved, which is the sort of thing
 * you notice a month later with a hole in your history. SharedPreferences adds
 * no dependency and is the whole fix.
 */
object HealthSyncSettings {
    private const val FILE = "health_sync"
    private const val KEY_ENABLED = "auto_sync_enabled"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Off until asked for. Health data is opt-in, and defaulting a write-to-
     *  your-health-record feature to on is not a decision to make for someone. */
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }
}

/** Everything the settings sheet needs to draw the Health Connect section. */
@Immutable
data class HealthSyncUi(
    val availability: HealthConnectAvailability,
    val granted: Boolean,
    val enabled: Boolean,
    /** A finished ride is in hand, so "Sync now" has a target. */
    val hasRide: Boolean,
    val busy: Boolean,
    val note: String?,
    /** Debug builds only: show the synthetic-ride insert. */
    val showDebugTools: Boolean,
) {
    /** The toggle and both actions are meaningless without a usable provider. */
    val actionable: Boolean get() = availability.usable
}

/**
 * A synthetic finished ride, for checking the Health Connect end of this
 * without getting on the bike.
 *
 * **Its start time is pinned to 07:00 today, not to `now()`.** That is the whole
 * point: [CompletedRide.id] is derived from the start instant, so every tap
 * within the same day computes the same id and *overwrites* the same record
 * instead of littering your history with test rides. Tomorrow it files a fresh
 * one. Pair it with `sync(force = true)` to watch the `clientRecordId` dedupe
 * actually do its job rather than have the in-process memo short-circuit it.
 *
 * Numbers are in the range a real R618 ride produces — ~44 rpm and ~45 W, per
 * the captures in the parent repo — so a wrong unit conversion looks wrong
 * rather than merely unfamiliar.
 */
object DebugRide {
    fun today(zone: ZoneId = ZoneId.systemDefault()): CompletedRide {
        val start = LocalDate.now(zone).atTime(LocalTime.of(7, 0)).atZone(zone).toInstant()
        val end = start.plusSeconds(20 * 60)
        return CompletedRide(
            startTime = start,
            endTime = end,
            zoneOffset = zone.rules.getOffset(start),
            // 45 W for 20 minutes. Lands near 140 kcal after the efficiency
            // divide, which is a plausible number for a 20-minute recumbent
            // ride and an obviously wrong one if the maths breaks.
            energyJoules = 45.0 * 20 * 60,
            peakCadenceRpm = 63.0,
            avgCadenceRpm = 44.0,
            cadence = (0 until 40).map {
                CadenceSample(start.plusSeconds(it * 30L), 40.0 + (it % 7))
            },
        )
    }
}
