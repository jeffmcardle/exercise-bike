package com.shamsway.omni.health

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import com.shamsway.omni.ui.theme.AppTheme

/**
 * Health Connect's required privacy-policy screen.
 *
 * **Not optional, and its absence fails in a confusing way.** Health Connect
 * refuses permission grants from an app that does not declare a rationale
 * target, and the provider reports that as
 * `INVALID_PERMISSION_RATIONALE_DECLARATION` — which the client library
 * converts into a plain [SecurityException], indistinguishable at the call site
 * from a revoked grant. Two manifest entries point here: an intent filter on
 * `androidx.health.connect.action.SHOW_PERMISSIONS_RATIONALE` for API < 34,
 * and an `<activity-alias>` on `VIEW_PERMISSION_USAGE` for the platform
 * provider on API 34+. Both are needed; neither covers the other's range.
 */
class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(
                        Modifier
                            .verticalScroll(rememberScrollState())
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .padding(AppTheme.spacing.lg),
                    ) {
                        Text("How Omni Bike uses health data", style = MaterialTheme.typography.headlineSmall)
                        Spacer(Modifier.height(AppTheme.spacing.md))
                        Text(
                            "This app reads live telemetry from a Nautilus R618 exercise bike " +
                                "over Bluetooth and, when you finish a ride, writes a summary of " +
                                "that ride to Health Connect: a stationary-biking session with " +
                                "its total distance and estimated calories. No second-by-second " +
                                "data is written.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(AppTheme.spacing.md))
                        Text(
                            "It only ever writes. It does not request permission to read " +
                                "anything from Health Connect, and it does not send your rides " +
                                "anywhere else — there is no account, no server and no analytics. " +
                                "Ride data stays on this phone and in Health Connect, where you " +
                                "can delete it at any time.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(AppTheme.spacing.md))
                        Text(
                            "Calories are an estimate derived from the bike's work output at " +
                                "roughly 22% mechanical efficiency — the console reports no live " +
                                "calorie figure. Heart rate and cadence are never written, " +
                                "because the console does not report them.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AppTheme.metrics.muted,
                        )
                    }
                }
            }
        }
    }
}
