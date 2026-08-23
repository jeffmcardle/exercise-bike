package com.shamsway.omni

import android.content.Context
import androidx.core.content.edit

/**
 * The paired heart-rate device and the max-HR the zones are cut from.
 *
 * SharedPreferences rather than `rememberSaveable`, same reasoning as
 * [com.shamsway.omni.health.HealthSyncSettings]: the pairing has to survive a
 * cold start or the watch silently stops appearing, and max HR resetting to a
 * default would quietly move every zone boundary — neither is a cosmetic reset.
 */
object HrSettings {
    private const val FILE = "heart_rate"
    private const val KEY_ADDRESS = "device_address"
    private const val KEY_NAME = "device_name"
    private const val KEY_ZONE_MODERATE = "zone_moderate"
    private const val KEY_ZONE_VIGOROUS = "zone_vigorous"
    private const val KEY_ZONE_PEAK = "zone_peak"

    // The user's own Fitbit zone boundaries: Light up to 117, Moderate
    // 118-135, Vigorous 136-158, Peak from 159. Fitbit derives these from the
    // profile, so they are the numbers the watch itself will judge a ride by —
    // matching them keeps this bar and the Fitbit app telling the same story.
    const val DEFAULT_ZONE_MODERATE = 118
    const val DEFAULT_ZONE_VIGOROUS = 136
    const val DEFAULT_ZONE_PEAK = 159

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun savedAddress(context: Context): String? = prefs(context).getString(KEY_ADDRESS, null)

    fun savedName(context: Context): String? = prefs(context).getString(KEY_NAME, null)

    fun save(context: Context, address: String, name: String) {
        prefs(context).edit {
            putString(KEY_ADDRESS, address)
            putString(KEY_NAME, name)
        }
    }

    fun forget(context: Context) {
        prefs(context).edit {
            remove(KEY_ADDRESS)
            remove(KEY_NAME)
        }
    }

    fun zoneModerate(context: Context): Int =
        prefs(context).getInt(KEY_ZONE_MODERATE, DEFAULT_ZONE_MODERATE)

    fun zoneVigorous(context: Context): Int =
        prefs(context).getInt(KEY_ZONE_VIGOROUS, DEFAULT_ZONE_VIGOROUS)

    fun zonePeak(context: Context): Int =
        prefs(context).getInt(KEY_ZONE_PEAK, DEFAULT_ZONE_PEAK)

    fun setZones(context: Context, moderate: Int, vigorous: Int, peak: Int) {
        prefs(context).edit {
            putInt(KEY_ZONE_MODERATE, moderate)
            putInt(KEY_ZONE_VIGOROUS, vigorous)
            putInt(KEY_ZONE_PEAK, peak)
        }
    }
}
