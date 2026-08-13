package com.shamsway.omni.health

import android.content.ActivityNotFoundException
import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

private const val TAG = "shamsway.health"

/** Health Connect permission state, as the settings UI needs to see it. */
class HealthPermissionState(
    val availability: HealthConnectAvailability,
    val granted: Boolean,
    /** Opens Health Connect's consent screen. No-op when unavailable. */
    val request: () -> Unit,
    /** Sends the user to the Play Store to install or update the provider. */
    val installProvider: () -> Unit,
)

/**
 * Drives the Health Connect consent flow.
 *
 * Two things this deliberately does *not* do:
 *
 * - **It does not request anything on its own.** `request` is only ever called
 *   from a tap. Health Connect's consent sheet is a full-screen system UI, and
 *   throwing it at someone who just opened a bike dashboard is how you get a
 *   permanent "deny".
 * - **It does not cache the grant.** Permissions can be revoked from inside the
 *   Health Connect app while this one is in the background, which produces no
 *   callback of any kind. The only reliable way to know is to re-read on every
 *   return to the foreground, which is what the `repeatOnLifecycle` below is
 *   for.
 */
@Composable
fun rememberHealthPermissionState(sync: HealthConnectSync): HealthPermissionState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(false) }

    // Set<String> in, Set<String> out — the result is the permissions actually
    // granted, which may be a subset of what was asked for. Partial grants count
    // as not granted: a session with no speed series is not what was asked for.
    val launcher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract(),
    ) { result ->
        granted = result.containsAll(HealthConnectSync.WRITE_PERMISSIONS)
        if (!granted) {
            Log.i(TAG, "consent incomplete; granted ${result.size} of " +
                "${HealthConnectSync.WRITE_PERMISSIONS.size}")
        }
    }

    LaunchedEffect(sync) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            granted = sync.hasAllPermissions()
        }
    }

    return HealthPermissionState(
        availability = sync.availability,
        granted = granted,
        request = {
            // Launching the contract with no provider installed throws; the UI
            // should be offering installProvider instead in that state, so this
            // is a backstop rather than the main path.
            if (sync.usable) {
                launcher.launch(HealthConnectSync.WRITE_PERMISSIONS)
            } else {
                Log.w(TAG, "permission request ignored: provider unusable")
            }
        },
        installProvider = { launchProviderInstall(context) },
    )
}

private fun launchProviderInstall(context: Context) {
    try {
        context.startActivity(healthConnectInstallIntent())
    } catch (e: ActivityNotFoundException) {
        // No Play Store. Nothing useful to offer — the sync toggle stays off.
        Log.w(TAG, "no Play Store to install Health Connect from", e)
    }
}
