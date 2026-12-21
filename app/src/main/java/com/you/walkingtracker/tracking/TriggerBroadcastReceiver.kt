package com.you.walkingtracker.tracking

import android.app.ForegroundServiceStartNotAllowedException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent

/**
 * Receives Geofence (ENTER / EXIT) and Activity Recognition (WALKING ENTER) broadcasts
 * and forwards them to [TrackingService] as idempotent trigger commands.
 */
class TriggerBroadcastReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "TriggerReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        when (action) {
            GeofenceManager.ACTION_GEOFENCE -> handleGeofence(context, intent)
            GeofenceManager.ACTION_ACTIVITY_TRANSITION -> handleActivityTransition(context, intent)
        }
    }

    private fun handleGeofence(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) return
        val transition = event.geofenceTransition
        val triggering = event.triggeringGeofences ?: return
        val placeIds = triggering.mapNotNull { GeofenceManager.parsePlaceId(it.requestId) }
        val placeId = placeIds.firstOrNull() ?: return

        when (transition) {
            Geofence.GEOFENCE_TRANSITION_EXIT -> safeDispatch(context, TrackingService.geofenceExitIntent(context, placeId), isStart = true)
            Geofence.GEOFENCE_TRANSITION_ENTER -> safeDispatch(context, TrackingService.geofenceEnterIntent(context, placeId), isStart = false)
        }
    }

    private fun handleActivityTransition(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val walked = result.transitionEvents.any {
            (it.activityType == DetectedActivity.WALKING || it.activityType == DetectedActivity.RUNNING) &&
                it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        }
        if (walked) {
            safeDispatch(context, Intent(context, TrackingService::class.java).setAction(TrackingService.ACTION_TRIGGER_WALKING), isStart = true)
        }
    }

    private fun safeDispatch(context: Context, serviceIntent: Intent, isStart: Boolean) {
        try {
            if (isStart) {
                androidx.core.content.ContextCompat.startForegroundService(context, serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && e is ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "FGS start not allowed from background trigger", e)
                TrackingNotifications(context).postTapToStartTracking()
            } else {
                Log.w(TAG, "Failed to dispatch trigger to service", e)
            }
        }
    }
}
