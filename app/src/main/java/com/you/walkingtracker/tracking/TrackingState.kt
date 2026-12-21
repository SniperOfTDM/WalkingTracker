package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.SegmentType
import com.you.walkingtracker.data.db.TreadmillSpeedSource
import com.you.walkingtracker.data.db.WalkMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class TrackingState { IDLE, ARMED, RECORDING, PAUSED, FINISHING }

/** Green / yellow / red dot next to the speed. */
enum class AccuracyLevel { GOOD, FAIR, POOR }

data class RoutePoint(val lat: Double, val lon: Double)

data class LiveSnapshot(
    val state: TrackingState = TrackingState.IDLE,
    val walkId: Long? = null,
    val startWallMs: Long? = null,
    val distanceM: Double = 0.0,
    val movingTimeS: Long = 0,
    val avgSpeed: Double = 0.0,
    val speedMps: Double = 0.0,
    val gpsSpeedMps: Double? = null,
    val cadenceHz: Double = 0.0,
    val steps: Int = 0,
    val accuracy: AccuracyLevel = AccuracyLevel.POOR,
    val accuracyM: Float? = null,
    val position: RoutePoint? = null,
    val bearingDeg: Float = 0f,
    val route: List<RoutePoint> = emptyList(),
    val inVehicle: Boolean = false,
    val vehicleTestMode: Boolean = false,
    val isAutoPaused: Boolean = false,
    /** v5 Part 2 (6): Smart Waiting Pause (3-90 s standing still at crossings, not paused). */
    val isWaiting: Boolean = false,
    val currentWaitS: Long = 0L,
    val totalWaitingTimeS: Long = 0L,
    val caloriesTotal: Double = 0.0,
    val caloriesActive: Double = 0.0,
    val elevationGainM: Double = 0.0,
    val floors: Int = 0,
    val gpsIntervalMs: Long = 1000L,
    val strideCalibration: Double = 0.0,
    val batteryPct: Int? = null,
    val lastFixElapsedNs: Long? = null,
    val ghostBanner: String? = null,
    /** v5 Part 2 (8): Ghost Stickman live position, gap in meters, delta seconds, and route counter summary. */
    val ghostPosition: RoutePoint? = null,
    val ghostGapDistanceM: Double = 0.0,
    val ghostDeltaS: Long? = null,
    val ghostRouteCounterSummary: String? = null,
    /** v5 Part 2 (4 & 7): Live km splits & flash celebration banners (km split / new record / arrival). */
    val completedSplits: List<LiveSplitEvent> = emptyList(),
    val activeFlashBanner: String? = null,
    val activeFlashIsGold: Boolean = false,
    val activeFlashIsArrival: Boolean = false,
    val paceTargetEnabled: Boolean = false,
    val paceTargetMps: Float = 1.25f,
    val isBelowPaceTarget: Boolean = false,
    /** v5 Part 2 (2): Set true on the first walk when overlay permission hasn't been offered yet. */
    val offerOverlayPermissionPrompt: Boolean = false,
    /** v5 Part 4: Treadmill mode live state & bidirectional conversion prompts. */
    val walkMode: WalkMode = WalkMode.OUTDOOR,
    val treadmillInclinePct: Float = 0f,
    val treadmillEnteredSpeedKmh: Double? = null,
    val treadmillSpeedSource: TreadmillSpeedSource = TreadmillSpeedSource.STEPS,
    val promptSwitchToTreadmill: Boolean = false,
    val promptSwitchToOutdoor: Boolean = false,
    /** v5 Part 5: Running Mode live activity & manual override. */
    val currentActivity: SegmentType = SegmentType.WALK,
    val activityOverride: ActivityOverride = ActivityOverride.AUTO,
    val runPaceTargetMps: Float = 2.78f,
    val lastCompletedWalkId: Long? = null,
    val lastDiscardedMessage: String? = null,
) {
    val isActive: Boolean get() = state != TrackingState.IDLE
    val isTreadmill: Boolean get() = walkMode == WalkMode.TREADMILL
    val isRunning: Boolean get() = currentActivity == SegmentType.RUN
}

/** In-process bridge from the service to the UI and Floating Overlay (StateFlow). */
object TrackingStateHolder {
    private val _snapshot = MutableStateFlow(LiveSnapshot())
    val snapshot: StateFlow<LiveSnapshot> = _snapshot.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    val current: LiveSnapshot get() = _snapshot.value

    fun update(transform: (LiveSnapshot) -> LiveSnapshot) = _snapshot.update(transform)

    fun setAppInForeground(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
    }

    fun dismissOverlayPermissionPrompt() {
        _snapshot.update { it.copy(offerOverlayPermissionPrompt = false) }
    }

    fun dismissSwitchPrompts() {
        _snapshot.update { it.copy(promptSwitchToTreadmill = false, promptSwitchToOutdoor = false) }
    }

    fun consumeLastCompletedWalkId(): Long? {
        val id = _snapshot.value.lastCompletedWalkId ?: return null
        _snapshot.update { it.copy(lastCompletedWalkId = null) }
        return id
    }

    fun consumeLastDiscardedMessage(): String? {
        val msg = _snapshot.value.lastDiscardedMessage ?: return null
        _snapshot.update { it.copy(lastDiscardedMessage = null) }
        return msg
    }
}
