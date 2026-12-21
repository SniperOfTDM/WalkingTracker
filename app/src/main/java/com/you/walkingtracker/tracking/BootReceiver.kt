package com.you.walkingtracker.tracking

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.you.walkingtracker.WalkingTrackerApp
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.launch

/**
 * BootReceiver (BOOT_COMPLETED / MY_PACKAGE_REPLACED):
 * - ONLY re-registers geofences (+ activity transitions) and starts TrackingService into ARMED state.
 * - Never waits for a location fix inside the receiver (10 s limit).
 * - Wraps foreground-service start in try/catch for ForegroundServiceStartNotAllowedException;
 *   on failure posts a "Tap to start tracking" notification.
 * - Records last run time and result for the Diagnostics screen (Task 0.4).
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        val app = context.applicationContext as? WalkingTrackerApp ?: return
        val nowMs = System.currentTimeMillis()
        var fgsStatus = "Skipped (no fine location permission)"

        if (Permissions.hasFineLocation(context)) {
            try {
                TrackingService.startBootArmed(context)
                fgsStatus = "Success (ARMED service started)"
            } catch (e: Exception) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                    Log.w(TAG, "FGS start not allowed on boot; posting notification", e)
                    TrackingNotifications(context).postTapToStartTracking()
                    fgsStatus = "Blocked by OS (posted Tap-to-start notification)"
                } else {
                    Log.w(TAG, "Failed to start TrackingService on boot", e)
                    TrackingNotifications(context).postTapToStartTracking()
                    fgsStatus = "Error: ${e.javaClass.simpleName}"
                }
            }
        }

        val pendingResult = goAsync()
        app.container.appScope.launch {
            try {
                app.container.geofenceManager.syncGeofencesAndActivityTriggers()
                app.container.settings.recordBootRun(nowMs, fgsStatus)
                app.container.triggerLogRepository.log(
                    source = TriggerStateMachine.SRC_BOOT,
                    decision = if (fgsStatus.startsWith("Success")) TriggerStateMachine.DEC_ARMED else TriggerStateMachine.DEC_IGNORED,
                    reason = "BootReceiver ($action): $fgsStatus",
                    timeMs = nowMs,
                )
            } finally {
                pendingResult.finish()
            }
        }
    }
}
