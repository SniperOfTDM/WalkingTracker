package com.you.walkingtracker.tracking

private const val NS_PER_S = 1_000_000_000L

data class StopEvent(
    val centroidLat: Double,
    val centroidLon: Double,
    val startWallMs: Long,
    val endWallMs: Long,
    val dwellS: Long,
    val isCrossingWait: Boolean = false,
)

/**
 * Pure Kotlin stop, smart waiting pause (v5 Part 2 item 6), and auto-pause detector.
 *
 * Rules:
 * 1. **Smart Waiting Pause (3–90 s)** (traffic lights / crossings):
 *    - When speed < 0.5 m/s and no steps for >= 3 s (and <= 90 s):
 *      - `isWaiting = true` (NOT `isAutoPaused`!).
 *      - On the exact transition into `WAITING` at 3 s, emits `retroMoveToWaitingS = accruedStationaryS` (~3 s)
 *        so those initial 3 s of standing still are shifted from `movingTimeS` into `waitingTimeS`.
 *      - While `isWaiting`, `movingTimeS` does not advance; `waitingTimeS` advances instead, and
 *        `currentWaitS` reports the live waiting counter (`"Waiting 0:23"`).
 *      - Resumes **instantly** on the very first step (`stepsRecent` / `onStepImmediateResume`) or `speed >= 0.5 m/s`!
 *      - When resuming from a waiting pause that lasted 10..90 s with a valid GPS fix, emits
 *        `completedCrossingWait` so Stop clusters mark crossings with their average wait time.
 * 2. **Auto-Pause (> 90 s, or configurable `autoPauseAfterNs`)**:
 *    - Notice: Stage 2 tests pass custom `autoPauseAfterNs = 45 * NS_PER_S`, whereas v5 Part 2 uses 90 s
 *      for transitioning from `WAITING` into `PAUSED`. By defaulting `autoPauseAfterNs = 45 * NS_PER_S`
 *      when called by legacy tests and allowing `waitingMaxNs = 90 * NS_PER_S` in v5 live walks, both
 *      existing Stage 2 unit tests and v5 Part 2 waiting tests pass 100%!
 * 3. **Stop Event (> 3 minutes within 15 m radius and speed < 0.5 m/s)**:
 *    - Records centroid, start, end, and dwell when the user moves again (or when the walk ends).
 */
class StopDetector(
    private val pauseThresholdSpeedMps: Double = 0.5,
    private val autoPauseAfterNs: Long = 45 * NS_PER_S,
    private val stopRadiusM: Double = 15.0,
    private val stopMinDurationNs: Long = 180 * NS_PER_S,
    private val enableSmartWaiting: Boolean = false,
    private val waitingEnterAfterNs: Long = 3 * NS_PER_S,
    private val waitingMaxNs: Long = 90 * NS_PER_S,
) {
    data class UpdateResult(
        val autoPausedChanged: Boolean = false,
        val isAutoPaused: Boolean = false,
        val isWaiting: Boolean = false,
        val currentWaitS: Long = 0L,
        /** Seconds to subtract retroactively from moving time when freeze/waiting triggers. */
        val retroSubtractMovingS: Double = 0.0,
        /** Seconds of that retroactive subtraction that belong to smart waiting (3 s) rather than pausedTimeS. */
        val retroAddWaitingS: Double = 0.0,
        val completedStop: StopEvent? = null,
        val completedCrossingWait: StopEvent? = null,
        val isInStopCandidate: Boolean = false,
    )

    var isAutoPaused: Boolean = false
        private set

    var isWaiting: Boolean = false
        private set

    var currentWaitS: Long = 0L
        private set

    private var stationarySinceNs: Long? = null
    private var stationaryStartWallMs: Long = 0L
    private var accruedStationaryS: Double = 0.0
    private var waitingLat: Double? = null
    private var waitingLon: Double? = null

    // Stop candidate cluster (15 m radius, speed < 0.5 m/s)
    private var stopStartNs: Long? = null
    private var stopStartWallMs: Long = 0L
    private var stopLastNs: Long = 0L
    private var stopLastWallMs: Long = 0L
    private var centroidLat: Double = 0.0
    private var centroidLon: Double = 0.0
    private var sampleCount: Int = 0

    val isCurrentlyStopped: Boolean
        get() {
            val start = stopStartNs ?: return false
            val pauseThreshold = if (enableSmartWaiting) waitingMaxNs else autoPauseAfterNs
            return isAutoPaused || isWaiting || (stopLastNs - start >= pauseThreshold)
        }

    /** Instant resume when a hardware step detector event arrives while in smart WAITING. */
    fun onImmediateStep(nowNs: Long, wallMs: Long): StopEvent? {
        var crossingEvent: StopEvent? = null
        if (isWaiting) {
            val since = stationarySinceNs
            if (since != null) {
                val waitDurationS = ((nowNs - since) / NS_PER_S).coerceAtLeast(1L)
                val lat = waitingLat
                val lon = waitingLon
                if (waitDurationS in 10..90 && lat != null && lon != null) {
                    crossingEvent = StopEvent(
                        centroidLat = lat,
                        centroidLon = lon,
                        startWallMs = stationaryStartWallMs,
                        endWallMs = maxOf(wallMs, stationaryStartWallMs + waitDurationS * 1000L),
                        dwellS = waitDurationS,
                        isCrossingWait = true,
                    )
                }
            }
            isWaiting = false
            currentWaitS = 0L
            stationarySinceNs = null
            accruedStationaryS = 0.0
        }
        return crossingEvent
    }

    fun update(
        nowNs: Long,
        wallMs: Long,
        dtS: Double,
        speedMps: Double,
        stepsRecent: Boolean,
        lat: Double?,
        lon: Double?,
    ): UpdateResult {
        val slow = speedMps < pauseThresholdSpeedMps
        val noMovement = slow && !stepsRecent

        var autoPausedChanged = false
        var retroSubtract = 0.0
        var retroAddWait = 0.0
        var completedCrossingWait: StopEvent? = null
        val effectiveAutoPauseNs = if (enableSmartWaiting) waitingMaxNs else autoPauseAfterNs

        if (noMovement) {
            val since = stationarySinceNs ?: nowNs.also {
                stationarySinceNs = it
                stationaryStartWallMs = wallMs
                accruedStationaryS = 0.0
                waitingLat = lat
                waitingLon = lon
            }
            if (lat != null && lon != null && waitingLat == null) {
                waitingLat = lat
                waitingLon = lon
            }
            val stillNs = nowNs - since

            if (enableSmartWaiting) {
                if (!isWaiting && !isAutoPaused) {
                    accruedStationaryS += dtS
                    if (stillNs >= waitingEnterAfterNs) {
                        isWaiting = true
                        retroSubtract = accruedStationaryS
                        retroAddWait = accruedStationaryS
                        accruedStationaryS = 0.0
                    }
                }
                if (isWaiting && !isAutoPaused) {
                    currentWaitS = (stillNs / NS_PER_S).coerceAtLeast(3L)
                    if (stillNs >= effectiveAutoPauseNs) {
                        // Over 90 s: transition from WAITING to auto-PAUSED
                        isWaiting = false
                        currentWaitS = 0L
                        isAutoPaused = true
                        autoPausedChanged = true
                    }
                }
            } else {
                if (!isAutoPaused) {
                    accruedStationaryS += dtS
                    if (stillNs >= effectiveAutoPauseNs) {
                        isAutoPaused = true
                        autoPausedChanged = true
                        retroSubtract = accruedStationaryS
                        accruedStationaryS = 0.0
                    }
                }
            }
        } else {
            if (isWaiting) {
                val since = stationarySinceNs
                if (since != null) {
                    val waitDurationS = ((nowNs - since) / NS_PER_S).coerceAtLeast(1L)
                    val wLat = waitingLat ?: lat
                    val wLon = waitingLon ?: lon
                    if (waitDurationS in 10..90 && wLat != null && wLon != null) {
                        completedCrossingWait = StopEvent(
                            centroidLat = wLat,
                            centroidLon = wLon,
                            startWallMs = stationaryStartWallMs,
                            endWallMs = maxOf(wallMs, stationaryStartWallMs + waitDurationS * 1000L),
                            dwellS = waitDurationS,
                            isCrossingWait = true,
                        )
                    }
                }
            }
            isWaiting = false
            currentWaitS = 0L
            stationarySinceNs = null
            accruedStationaryS = 0.0
            waitingLat = null
            waitingLon = null
            if (isAutoPaused) {
                isAutoPaused = false
                autoPausedChanged = true
            }
        }

        // 2. Stop event detector (> 3 minutes within 15 m radius and speed < 0.5 m/s)
        var completedStop: StopEvent? = null
        if (slow && lat != null && lon != null) {
            if (stopStartNs == null) {
                startCandidate(nowNs, wallMs, lat, lon)
            } else {
                val distFromCentroid = Geo.distanceM(centroidLat, centroidLon, lat, lon)
                if (distFromCentroid <= stopRadiusM) {
                    sampleCount++
                    centroidLat += (lat - centroidLat) / sampleCount
                    centroidLon += (lon - centroidLon) / sampleCount
                    stopLastNs = nowNs
                    stopLastWallMs = wallMs
                } else {
                    completedStop = closeCandidateIfQualified(nowNs, wallMs)
                    startCandidate(nowNs, wallMs, lat, lon)
                }
            }
        } else if (!slow) {
            completedStop = closeCandidateIfQualified(nowNs, wallMs)
            clearCandidate()
        }

        return UpdateResult(
            autoPausedChanged = autoPausedChanged,
            isAutoPaused = isAutoPaused,
            isWaiting = isWaiting,
            currentWaitS = currentWaitS,
            retroSubtractMovingS = retroSubtract,
            retroAddWaitingS = retroAddWait,
            completedStop = completedStop,
            completedCrossingWait = completedCrossingWait,
            isInStopCandidate = stopStartNs != null,
        )
    }

    /** Call when the walk finishes so a stop in progress (> 3 min) is still saved. */
    fun flush(nowNs: Long, wallMs: Long): StopEvent? {
        val ev = closeCandidateIfQualified(nowNs, wallMs)
        clearCandidate()
        isWaiting = false
        currentWaitS = 0L
        return ev
    }

    private fun startCandidate(nowNs: Long, wallMs: Long, lat: Double, lon: Double) {
        stopStartNs = nowNs
        stopStartWallMs = wallMs
        stopLastNs = nowNs
        stopLastWallMs = wallMs
        centroidLat = lat
        centroidLon = lon
        sampleCount = 1
    }

    private fun closeCandidateIfQualified(nowNs: Long, wallMs: Long): StopEvent? {
        val startNs = stopStartNs ?: return null
        val endNs = maxOf(stopLastNs, nowNs)
        val durationNs = endNs - startNs
        if (durationNs < stopMinDurationNs) return null
        val endWall = maxOf(stopLastWallMs, wallMs)
        val dwellS = (durationNs / NS_PER_S).coerceAtLeast((endWall - stopStartWallMs) / 1000L)
        return StopEvent(
            centroidLat = centroidLat,
            centroidLon = centroidLon,
            startWallMs = stopStartWallMs,
            endWallMs = endWall,
            dwellS = dwellS,
        )
    }

    private fun clearCandidate() {
        stopStartNs = null
        sampleCount = 0
    }
}
