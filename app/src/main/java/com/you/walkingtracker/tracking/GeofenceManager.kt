package com.you.walkingtracker.tracking

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingClient
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import com.you.walkingtracker.data.PlaceRepository
import com.you.walkingtracker.util.Permissions

/**
 * Registers saved Places with GeofencingClient (EXIT and ENTER) and registers Activity
 * Recognition WALKING transition as a backup trigger for lazy geofences.
 */
class GeofenceManager(
    private val context: Context,
    private val placeRepository: PlaceRepository,
) {
    companion object {
        private const val TAG = "GeofenceManager"
        const val ACTION_GEOFENCE = "com.you.walkingtracker.action.GEOFENCE_EVENT"
        const val ACTION_ACTIVITY_TRANSITION = "com.you.walkingtracker.action.ACTIVITY_TRANSITION"
        const val REQUEST_PREFIX = "place_"

        fun parsePlaceId(requestId: String): Long? =
            requestId.removePrefix(REQUEST_PREFIX).toLongOrNull()
    }

    private val geofencingClient: GeofencingClient = LocationServices.getGeofencingClient(context)
    private val activityClient = ActivityRecognition.getClient(context)

    var registeredGeofenceCount: Int = 0
        private set
    var activityRecognitionRegistered: Boolean = false
        private set

    private fun geofencePendingIntent(): PendingIntent {
        val intent = Intent(context, TriggerBroadcastReceiver::class.java).setAction(ACTION_GEOFENCE)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, 2001, intent, flags)
    }

    private fun activityPendingIntent(): PendingIntent {
        val intent = Intent(context, TriggerBroadcastReceiver::class.java).setAction(ACTION_ACTIVITY_TRANSITION)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, 2002, intent, flags)
    }

    @SuppressLint("MissingPermission")
    suspend fun syncGeofencesAndActivityTriggers() {
        registerActivityTransitions()
        if (!Permissions.hasFineLocation(context) || !Permissions.hasBackgroundLocation(context)) {
            registeredGeofenceCount = 0
            return
        }
        val places = placeRepository.getAll()
        val pi = geofencePendingIntent()
        geofencingClient.removeGeofences(pi)
        if (places.isEmpty()) {
            registeredGeofenceCount = 0
            return
        }

        val geofences = places.map { place ->
            val radius = if (place.dormant) {
                place.exitHysteresisRadiusM.coerceIn(50f, 1000f)
            } else {
                place.radiusM.coerceIn(50f, 1000f)
            }
            Geofence.Builder()
                .setRequestId("$REQUEST_PREFIX${place.id}")
                .setCircularRegion(place.lat, place.lon, radius)
                .setExpirationDuration(Geofence.NEVER_EXPIRE)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                .setNotificationResponsiveness(5_000)
                .build()
        }
        val request = GeofencingRequest.Builder()
            .setInitialTrigger(0) // Don't spam enter/exit immediately on registration
            .addGeofences(geofences)
            .build()

        runCatching {
            geofencingClient.addGeofences(request, pi)
            registeredGeofenceCount = geofences.size
        }.onFailure { e ->
            Log.w(TAG, "Failed to register geofences", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun registerActivityTransitions() {
        if (!Permissions.hasActivityRecognition(context)) {
            activityRecognitionRegistered = false
            return
        }
        val transitions = listOf(
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.WALKING)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                .build(),
            ActivityTransition.Builder()
                .setActivityType(DetectedActivity.RUNNING)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER)
                .build(),
        )
        val request = ActivityTransitionRequest(transitions)
        runCatching {
            activityClient.requestActivityTransitionUpdates(request, activityPendingIntent())
            activityRecognitionRegistered = true
        }.onFailure { e ->
            Log.w(TAG, "Failed to register activity transitions", e)
        }
    }
}
