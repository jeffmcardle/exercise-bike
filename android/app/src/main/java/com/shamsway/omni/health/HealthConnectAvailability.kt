package com.shamsway.omni.health

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.health.connect.client.HealthConnectClient

/**
 * Whether Health Connect can be used on this device at all.
 *
 * Three states rather than the SDK's raw int, because only two of them are
 * actionable and the SDK's naming actively misleads on one of them.
 */
enum class HealthConnectAvailability {
    /** Provider present and bindable. */
    AVAILABLE,

    /**
     * Installable. Covers *both* "the Health Connect app is not installed" and
     * "it is installed but too old" — the SDK returns
     * `SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED` for both cases despite the
     * name (`HealthConnectClient.getSdkStatus` returns it whenever
     * `isPackageInstalled` is false on API 28-33). One Play Store trip fixes
     * either, so they do not need separating.
     */
    PROVIDER_MISSING,

    /**
     * No path forward: API 26-27, which predate Health Connect entirely, or a
     * work profile / secondary user where the service is not exposed. The sync
     * feature disables itself rather than offering an install that cannot help.
     */
    UNSUPPORTED,
    ;

    val usable: Boolean get() = this == AVAILABLE

    companion object {
        fun of(context: Context): HealthConnectAvailability =
            when (HealthConnectClient.getSdkStatus(context)) {
                HealthConnectClient.SDK_AVAILABLE -> AVAILABLE
                HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> PROVIDER_MISSING
                else -> UNSUPPORTED
            }
    }
}

/**
 * Play Store intent for installing or updating the provider.
 *
 * The `url` parameter is Health Connect's documented onboarding deep link: it
 * drops the user into the setup flow after install rather than at a bare app
 * listing. Caller must handle [android.content.ActivityNotFoundException] —
 * a device with no Play Store is exactly the kind that reports
 * [HealthConnectAvailability.PROVIDER_MISSING] and can do nothing about it.
 */
fun healthConnectInstallIntent(): Intent = Intent(Intent.ACTION_VIEW).apply {
    setPackage("com.android.vending")
    data = ("market://details" +
        "?id=com.google.android.apps.healthdata" +
        "&url=healthconnect%3A%2F%2Fonboarding").toUri()
    putExtra("overlay", true)
    putExtra("callerId", "com.shamsway.omni")
}
