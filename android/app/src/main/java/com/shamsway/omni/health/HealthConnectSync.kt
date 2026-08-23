package com.shamsway.omni.health

import android.content.Context
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val TAG = "shamsway.health"

/** What a sync attempt did. Every failure mode the caller can do something
 *  different about gets its own case; the rest collapse into [Failed]. */
sealed interface SyncResult {
    data class Success(val recordCount: Int) : SyncResult

    /** This ride is already filed. Not an error — the expected answer when
     *  auto-sync got there first and "Sync now" is tapped afterwards. */
    data object AlreadySynced : SyncResult

    /** Provider missing or device unsupported. */
    data object Unavailable : SyncResult

    /** Never granted, or revoked out from under us in Health Connect's own
     *  settings — which happens silently and is indistinguishable from never
     *  having asked, so both land here. */
    data object PermissionsMissing : SyncResult

    /** Not enough ride to file. Not an error; the UI should stay quiet. */
    data object NothingToSync : SyncResult

    data class Failed(val message: String, val cause: Throwable) : SyncResult
}

/** One short line for the settings sheet or the summary card. */
fun SyncResult.userMessage(): String = when (this) {
    is SyncResult.Success -> "Saved to Health Connect."
    SyncResult.AlreadySynced -> "Already in Health Connect."
    SyncResult.Unavailable -> "Health Connect isn't available on this device."
    SyncResult.PermissionsMissing -> "Health Connect access hasn't been granted."
    SyncResult.NothingToSync -> "That ride was too short to save."
    is SyncResult.Failed -> "Couldn't save to Health Connect: $message"
}

/**
 * Writes finished rides to Health Connect.
 *
 * Write-only by design: this app is the source of the data, and asking for read
 * permissions it would never use would be both rude and a harder consent screen
 * to say yes to.
 *
 * ## Nothing gets filed twice
 *
 * Three independent layers, because the failure is silent and the cleanup is
 * manual — duplicate workouts inflate every weekly total downstream and have to
 * be picked out of the Health Connect UI one at a time.
 *
 * 1. **Stable ids.** Every record carries a `clientRecordId` derived from the
 *    ride's start instant, so a resubmission overwrites rather than adds. This
 *    is the only layer that survives a process restart, and it is the one that
 *    actually guarantees the invariant. See [RideRecords].
 * 2. **A synced-ride memo**, below. Turns a repeat into a no-op that never
 *    reaches IPC, so "Sync now" after a successful auto-sync costs nothing and
 *    can say so.
 * 3. **A mutex.** Auto-sync fires from a console-state edge while "Sync now"
 *    fires from a tap; without serialising them, two concurrent inserts of the
 *    same ride would both pass the memo check before either recorded itself.
 */
class HealthConnectSync(private val context: Context) {

    val availability: HealthConnectAvailability = HealthConnectAvailability.of(context)

    /**
     * Null whenever the provider is not usable. `getOrCreate` throws rather than
     * returning null in that case, so the check is not optional — and the app
     * has to keep running with the sync feature simply switched off.
     */
    private val client: HealthConnectClient? =
        if (availability.usable) {
            runCatching { HealthConnectClient.getOrCreate(context) }
                .onFailure { Log.w(TAG, "Health Connect present but not bindable", it) }
                .getOrNull()
        } else {
            null
        }

    val usable: Boolean get() = client != null

    private val mutex = Mutex()

    /**
     * Rides already filed in this process.
     *
     * In-memory only, and that is sufficient rather than sloppy: [RideRecorder]
     * is cleared by the same process death, so after a restart there is no ride
     * left in hand to resubmit. If one ever were, the `clientRecordId` on every
     * record makes the resubmission an overwrite anyway. This layer exists to
     * make the common case cheap and honest, not to be the guarantee.
     */
    private val syncedRideIds = mutableSetOf<String>()

    suspend fun grantedPermissions(): Set<String> {
        val c = client ?: return emptySet()
        return runCatching { c.permissionController.getGrantedPermissions() }
            .onFailure { Log.w(TAG, "could not read granted permissions", it) }
            .getOrDefault(emptySet())
    }

    suspend fun hasAllPermissions(): Boolean = grantedPermissions().containsAll(WRITE_PERMISSIONS)

    /**
     * Build and file the records for [ride]. Safe to call more than once with
     * the same ride; the second call is a no-op.
     *
     * [force] skips only the in-process memo, never the `clientRecordId`
     * dedupe — so a forced repeat still overwrites rather than duplicates. It
     * exists for the debug insert, where the point is to watch layer 1 do its
     * job rather than to have layer 2 hide it.
     */
    suspend fun sync(ride: CompletedRide, force: Boolean = false): SyncResult = mutex.withLock {
        if (!force && ride.id in syncedRideIds) {
            Log.i(TAG, "ride ${ride.id} already synced; skipping")
            return@withLock SyncResult.AlreadySynced
        }

        val c = client ?: return@withLock SyncResult.Unavailable
        if (!hasAllPermissions()) return@withLock SyncResult.PermissionsMissing

        val records = try {
            RideRecords.build(ride)
        } catch (e: IllegalArgumentException) {
            // Record constructors validate ranges in their init blocks, so a bad
            // value throws here rather than at insert time.
            Log.e(TAG, "ride did not map to valid records", e)
            return@withLock SyncResult.Failed("Ride data was out of range for Health Connect", e)
        }
        if (records.isEmpty()) return@withLock SyncResult.NothingToSync

        withContext(Dispatchers.IO) {
            try {
                c.insertRecords(records)
                // Only after the insert actually returned. A failed sync must
                // stay retryable.
                syncedRideIds += ride.id
                Log.i(TAG, "synced ${records.size} records as ${ride.id}")
                SyncResult.Success(records.size)
            } catch (e: SecurityException) {
                // Also what you get for a missing or malformed permissions
                // rationale declaration in the manifest (provider error 10004),
                // not only for a revoked grant.
                Log.w(TAG, "insert rejected", e)
                SyncResult.PermissionsMissing
            } catch (e: Exception) {
                Log.e(TAG, "insert failed", e)
                SyncResult.Failed(e.message ?: e.javaClass.simpleName, e)
            }
        }
    }

    companion object {
        /**
         * Exactly what gets written, and nothing else.
         *
         * No `WRITE_SPEED` or `WRITE_POWER`: both derive from accumulators
         * with no stable calibration. No `WRITE_DISTANCE` either — it was
         * dropped in v0.6 once the distance accumulator turned out to be a
         * fixed-rate counter, and re-adding it would put fabricated mileage
         * into a store other apps sum. No `WRITE_HEART_RATE`: the console has
         * no heart-rate field. Cadence is the one series that earns its place.
         * See [RideRecords] for what the hardware does and does not expose.
         *
         * Every string here must also be declared as a `<uses-permission>` in
         * the manifest — Health Connect will not grant one that is only
         * requested at runtime.
         */
        val WRITE_PERMISSIONS: Set<String> = setOf(
            HealthPermission.getWritePermission(ExerciseSessionRecord::class),
            HealthPermission.getWritePermission(CyclingPedalingCadenceRecord::class),
            HealthPermission.getWritePermission(TotalCaloriesBurnedRecord::class),
        )
    }
}
