package com.you.walkingtracker.tracking

import kotlin.math.max

private const val NS = 1_000_000_000L

/** A location fix in plain types (mapped from android.location.Location by the service). */
data class LocationFix(
    val elapsedNs: Long,
    val wallTimeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val hasSpeed: Boolean,
    val speedMps: Float,
    val hasSpeedAccuracy: Boolean,
    val speedAccuracyMps: Float,
    val hasAltitude: Boolean = false,
    val altitudeM: Double = 0.0,
    val verticalAccuracyM: Float = Float.MAX_VALUE,
) {
    fun toGpsSample() = GpsSample(elapsedNs, accuracyM, hasSpeed, speedMps, hasSpeedAccuracy, speedAccuracyMps)
}

/** A track point ready to persist. */
data class PointDraft(
    val wallTimeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val gpsSpeed: Float?,
    val fusedSpeed: Float,
    val cadenceHz: Float,
    val relAltitude: Float?,
    val isVehicle: Boolean,
)

/**
 * Vehicle rule: fused speed above ~3 m/s for 30 s => vehicle. Points since the candidate
 * started are retro-marked and excluded from walk stats.
 * Disabled when `vehicleTestMode = true` (Task 0c).
 */
class VehicleDetector(
    var disabled: Boolean = false,
    private val enterSpeed: Double = 3.0,
    private val enterAfterNs: Long = 30 * NS,
    private val exitAfterNs: Long = 20 * NS,
    private val forceExitAfterNs: Long = 120 * NS,
    val cadenceAware: Boolean = false,
) {
    enum class Mode { WALK, CANDIDATE, VEHICLE }

    sealed interface Transition {
        data object CandidateStarted : Transition
        data object CandidateDismissed : Transition
        data class VehicleConfirmed(val sinceWallMs: Long) : Transition
        data object VehicleEnded : Transition
    }

    var mode = Mode.WALK
        private set
    private var candidateSinceNs = 0L
    private var candidateSinceWallMs = 0L
    private var slowSinceNs: Long? = null

    fun update(
        speed: Double,
        nowNs: Long,
        wallMs: Long,
        stepsRecent: Boolean,
        cadenceSpm: Double = 0.0,
        arInVehicleOrBicycle: Boolean = false,
    ): Transition? {
        if (disabled) {
            mode = Mode.WALK
            return null
        }
        // v5 Part 5 (3): When cadenceAware, it is a vehicle ONLY if (speed > 3 m/s AND cadence < 60 spm) OR AR says vehicle/bicycle.
        // A runner at 3-4 m/s with cadence >= 140 spm is NOT a vehicle.
        val isVehicleSignal = if (cadenceAware) {
            arInVehicleOrBicycle || (speed > enterSpeed && cadenceSpm < 60.0)
        } else {
            speed > enterSpeed
        }
        return when (mode) {
            Mode.WALK -> if (isVehicleSignal) {
                mode = Mode.CANDIDATE
                candidateSinceNs = nowNs
                candidateSinceWallMs = wallMs
                Transition.CandidateStarted
            } else {
                null
            }

            Mode.CANDIDATE -> when {
                !isVehicleSignal -> {
                    mode = Mode.WALK
                    Transition.CandidateDismissed
                }
                nowNs - candidateSinceNs >= enterAfterNs -> {
                    mode = Mode.VEHICLE
                    slowSinceNs = null
                    Transition.VehicleConfirmed(candidateSinceWallMs)
                }
                else -> null
            }

            Mode.VEHICLE -> {
                if (isVehicleSignal) {
                    slowSinceNs = null
                    null
                } else {
                    val since = slowSinceNs ?: nowNs.also { slowSinceNs = it }
                    val slowFor = nowNs - since
                    if ((slowFor >= exitAfterNs && stepsRecent) || slowFor >= forceExitAfterNs) {
                        mode = Mode.WALK
                        Transition.VehicleEnded
                    } else {
                        null
                    }
                }
            }
        }
    }
}

/**
 * Walk statistics for one recording. Pure Kotlin: filtering, distance, moving time (with
 * retroactive 45 s freeze subtraction or v5 Part 2 3-90 s Smart Waiting Pause), stop detection,
 * MET calories, relative elevation, point decimation and vehicle exclusion.
 */
class WalkSession(
    val fusion: SpeedFusion,
    startNs: Long,
    weightKg: Double = 70.0,
    val vehicleTestMode: Boolean = fusion.config.vehicleTestMode,
    val enableSmartWaiting: Boolean = false,
    val v5StrictIntegrity: Boolean = false,
    preRollDistanceM: Double = 0.0,
    preRollSteps: Int = 0,
    private val maxAccuracyM: Float = 25f,
    private val saveEveryMs: Long = 5_000,
    private val saveEveryM: Double = 5.0,
) {
    data class LocationOutcome(val accepted: Boolean, val point: PointDraft?)
    data class TickOutcome(
        val vehicleSinceWallMs: Long?,
        val calibrations: List<CalibrationSample>,
        val autoPausedChanged: Boolean = false,
        val isAutoPaused: Boolean = false,
        val isWaiting: Boolean = false,
        val currentWaitS: Long = 0L,
        val completedStop: StopEvent? = null,
        val completedCrossingWait: StopEvent? = null,
    )

    val vehicle = VehicleDetector(disabled = vehicleTestMode, cadenceAware = v5StrictIntegrity)
    val stopDetector = StopDetector(enableSmartWaiting = enableSmartWaiting)
    val calories = CalorieCalculator(weightKg = weightKg)
    val elevation = ElevationTracker()
    val deadReckoning = DeadReckoningEstimator()
    val runDetector = RunDetector()
    val segmentTracker = SessionSegmentTracker(System.currentTimeMillis())
    var latestAccelPeakMps2: Double = 9.81
    var arRunningHint: Boolean = false
    val currentActivity: com.you.walkingtracker.data.db.SegmentType get() = runDetector.currentActivity

    var distanceM = preRollDistanceM; private set
    var movingTimeS = 0.0; private set
    var pausedTimeS = 0.0; private set
    var waitingTimeS = 0.0; private set
    var maxSpeed = 0.0; private set
    var steps = preRollSteps; private set
    var manualPaused = false; private set
    var isApproximateDistance: Boolean = preRollDistanceM > 0.0; private set
    val isLowQualityStride: Boolean get() = deadReckoning.usedLowQualityStride

    val paused: Boolean get() = manualPaused || stopDetector.isAutoPaused
    val isWaiting: Boolean get() = !manualPaused && stopDetector.isWaiting
    val currentWaitS: Long get() = if (manualPaused) 0L else stopDetector.currentWaitS

    private var pendingDistance = 0.0
    private var pendingMoving = 0.0
    private var pendingMax = 0.0
    private var pendingSteps = 0
    private var pendingCrossingWait: StopEvent? = null
    private var stepsSinceLastTick = 0

    // Segment calibration tracking for v5 Part 1 item 5 (>=20 steps, >=15m, acc <15m)
    private var calibSegmentAnchor: LocationFix? = null
    private var calibSegmentSteps = 0
    private var calibSegmentDistanceM = 0.0
    private var calibSegmentMaxAccM = 0f

    private var lastTickNs = startNs
    private var anchor: LocationFix? = null
    private var lastSaved: LocationFix? = null
    var lastFix: LocationFix? = null; private set

    val avgSpeed: Double get() = if (movingTimeS > 1) distanceM / movingTimeS else 0.0

    fun pause() {
        manualPaused = true
        anchor = null
    }

    fun resume() {
        manualPaused = false
        anchor = null
    }

    fun onPressure(pressureHpa: Float, timeNs: Long) {
        elevation.onPressure(pressureHpa, timeNs, isStationary = fusion.isStationary(timeNs) || paused || isWaiting)
    }

    fun onStep(timestampNs: Long, wallMs: Long = System.currentTimeMillis()) {
        fusion.onStep(timestampNs)
        if (manualPaused) return
        // v5 Part 2 (6): Instant resume from Smart Waiting on the very first step
        stopDetector.onImmediateStep(timestampNs, wallMs)?.let { cw ->
            pendingCrossingWait = cw
        }
        stepsSinceLastTick++
        calibSegmentSteps++
        when (vehicle.mode) {
            VehicleDetector.Mode.WALK -> steps++
            VehicleDetector.Mode.CANDIDATE -> pendingSteps++
            VehicleDetector.Mode.VEHICLE -> Unit
        }
    }

    private var pendingVehicleSinceWallMs: Long? = null

    fun onLocation(fix: LocationFix): LocationOutcome {
        deadReckoning.onGpsFix(fix.elapsedNs, fix.lat, fix.lon, fix.accuracyM)
        if (fix.accuracyM > maxAccuracyM) {
            resetCalibSegment()
            return LocationOutcome(false, null)
        }
        val measResult = fusion.onGps(fix.toGpsSample())
        if (v5StrictIntegrity && !vehicleTestMode &&
            (measResult == MeasurementResult.REJECTED_OUTLIER ||
                measResult == MeasurementResult.REJECTED_STEP_CORROBORATION)
        ) {
            resetCalibSegment()
            return LocationOutcome(false, null)
        }
        if (!manualPaused) {
            val cadSpm = fusion.currentCadenceHz(fix.elapsedNs) * 60.0
            when (val tr = vehicle.update(fusion.speedMps, fix.elapsedNs, fix.wallTimeMs, fusion.stepsRecent(fix.elapsedNs), cadenceSpm = cadSpm)) {
                VehicleDetector.Transition.CandidateDismissed -> commitPending()
                is VehicleDetector.Transition.VehicleConfirmed -> {
                    discardPending()
                    pendingVehicleSinceWallMs = tr.sinceWallMs
                }
                else -> Unit
            }
        }
        if (fix.hasAltitude) {
            elevation.onGpsAltitude(
                altitudeM = fix.altitudeM,
                accuracyM = if (fix.verticalAccuracyM < Float.MAX_VALUE) fix.verticalAccuracyM else fix.accuracyM,
                timeNs = fix.elapsedNs,
                isStationary = fusion.isStationary(fix.elapsedNs) || paused || isWaiting,
            )
        }
        lastFix = fix
        if (manualPaused) return LocationOutcome(true, null)

        val a = anchor
        if (a == null) {
            anchor = fix
            if (fix.accuracyM < 15f) {
                calibSegmentAnchor = fix
                calibSegmentSteps = 0
                calibSegmentDistanceM = 0.0
                calibSegmentMaxAccM = fix.accuracyM
            }
        } else {
            val d = Geo.distanceM(a.lat, a.lon, fix.lat, fix.lon)
            if (v5StrictIntegrity && !vehicleTestMode) {
                val stepsLast5s = fusion.stepsInLast5s(fix.elapsedNs)
                val minDisp = maxOf(2.0 * fix.accuracyM, 5.0)
                // v5 Part 1 item 3: Reject a fix for distance if displacement < max(2*accuracy, 5 m) while steps ~ 0
                if (stepsLast5s <= 1 && d < minDisp) {
                    return LocationOutcome(false, null)
                }
                anchor = fix
                // Protected StrideModel calibration (item 5)
                if (fix.accuracyM < 15f && fusion.isMovingAt(fix.elapsedNs)) {
                    if (calibSegmentAnchor == null) {
                        calibSegmentAnchor = fix
                        calibSegmentSteps = 0
                        calibSegmentDistanceM = 0.0
                        calibSegmentMaxAccM = fix.accuracyM
                    } else {
                        calibSegmentDistanceM += d
                        calibSegmentMaxAccM = maxOf(calibSegmentMaxAccM, fix.accuracyM)
                        if (calibSegmentSteps >= 20 && calibSegmentDistanceM >= (if (fusion.isRunning) 30.0 else 15.0)) {
                            val segAnchor = calibSegmentAnchor
                            val segDurS = if (segAnchor != null) ((fix.elapsedNs - segAnchor.elapsedNs).coerceAtLeast(1_000_000_000L)) / 1_000_000_000.0 else 15.0
                            if (fusion.isRunning) {
                                fusion.runStrideModel.calibrateFromVerifiedSegment(
                                    segmentSteps = calibSegmentSteps,
                                    segmentDistanceM = calibSegmentDistanceM,
                                    segmentDurationS = segDurS,
                                    maxAccuracyM = calibSegmentMaxAccM,
                                )
                            } else {
                                fusion.calibrateFromVerifiedSegment(
                                    timeNs = fix.elapsedNs,
                                    segmentSteps = calibSegmentSteps,
                                    segmentDistanceM = calibSegmentDistanceM,
                                    segmentDurationS = segDurS,
                                    maxAccuracyM = calibSegmentMaxAccM,
                                )
                            }
                            calibSegmentAnchor = fix
                            calibSegmentSteps = 0
                            calibSegmentDistanceM = 0.0
                            calibSegmentMaxAccM = fix.accuracyM
                        }
                    }
                } else {
                    resetCalibSegment()
                }
            } else {
                val stationary = !vehicleTestMode && (fusion.isStationary(fix.elapsedNs) || stopDetector.isAutoPaused || stopDetector.isWaiting)
                // Standing still: ignore GPS jitter unless we clearly moved.
                if (!stationary || d > maxAccuracyM) {
                    addDistance(d)
                    anchor = fix
                }
            }
        }

        val s = lastSaved
        val save = s == null ||
            fix.wallTimeMs - s.wallTimeMs >= saveEveryMs ||
            Geo.distanceM(s.lat, s.lon, fix.lat, fix.lon) >= saveEveryM
        if (!save) return LocationOutcome(true, null)
        lastSaved = fix
        return LocationOutcome(
            true,
            PointDraft(
                wallTimeMs = fix.wallTimeMs,
                lat = fix.lat,
                lon = fix.lon,
                accuracyM = fix.accuracyM,
                gpsSpeed = if (fix.hasSpeed) fix.speedMps else null,
                fusedSpeed = fusion.speedMps.toFloat(),
                cadenceHz = fusion.currentCadenceHz(fix.elapsedNs).toFloat(),
                relAltitude = elevation.relativeAltitudeM,
                isVehicle = vehicle.mode == VehicleDetector.Mode.VEHICLE,
            ),
        )
    }

    private fun resetCalibSegment() {
        calibSegmentAnchor = null
        calibSegmentSteps = 0
        calibSegmentDistanceM = 0.0
        calibSegmentMaxAccM = 0f
    }

    fun tick(nowNs: Long, wallMs: Long): TickOutcome {
        val dt = max(0L, nowNs - lastTickNs).toDouble() / NS
        lastTickNs = nowNs
        val stepsThisTick = stepsSinceLastTick
        stepsSinceLastTick = 0
        val t = fusion.tick(nowNs)
        val speed = fusion.speedMps
        val stepsRecent = fusion.stepsRecent(nowNs)
        val cadSpm = fusion.currentCadenceHz(nowNs) * 60.0

        if (v5StrictIntegrity && !vehicleTestMode && !manualPaused) {
            val act = runDetector.update(
                dtS = dt,
                cadenceSpm = cadSpm,
                accelPeakMps2 = latestAccelPeakMps2,
                gpsSpeedMps = fusion.lastGpsDopplerSpeedMps,
                isOutdoor = true,
                arRunning = arRunningHint,
            )
            // v5 Part 5 Audit (4): Lift GPS speed cap & stride model as soon as ANY run signal is active (before 20 s switch)
            fusion.isRunning = (act == com.you.walkingtracker.data.db.SegmentType.RUN) || runDetector.hasAnyRunSignal
        }

        var vehicleSince: Long? = pendingVehicleSinceWallMs
        pendingVehicleSinceWallMs = null
        when (val tr = vehicle.update(speed, nowNs, wallMs, stepsRecent, cadenceSpm = cadSpm)) {
            VehicleDetector.Transition.CandidateDismissed -> commitPending()
            is VehicleDetector.Transition.VehicleConfirmed -> {
                discardPending()
                vehicleSince = tr.sinceWallMs
            }
            else -> Unit
        }

        if (manualPaused) {
            pausedTimeS += dt
            return TickOutcome(vehicleSince, t.calibrations)
        }

        val fix = lastFix
        val stopRes = stopDetector.update(
            nowNs = nowNs,
            wallMs = wallMs,
            dtS = dt,
            speedMps = speed,
            stepsRecent = stepsRecent,
            lat = fix?.lat,
            lon = fix?.lon,
        )

        if (v5StrictIntegrity && !vehicleTestMode) {
            // v5 Part 1 item 3: MOVING = fusedSpeed >= 0.5 m/s AND >= 3 steps in last 5 s.
            // Distance and moving time use this SAME flag in one code path (no retroactive subtraction for only one of them).
            val isMovingNow = (fusion.isMovingAt(nowNs) || (stepsThisTick >= 1 && speed >= 0.35)) &&
                !stopRes.isAutoPaused && !stopRes.isWaiting
            if (isMovingNow) {
                val cadHz = fusion.currentCadenceHz(nowNs).coerceAtLeast(1.5)
                val isRun = fusion.isRunning
                // v5 Part 5 Audit (4): Use RUN distance-per-step bounds (0.6-2.4 m) as soon as ANY run signal is active
                val useRunStrideBounds = isRun || runDetector.hasAnyRunSignal
                val minStrideBound = if (useRunStrideBounds) 0.6 else 0.3
                val maxStrideBound = if (useRunStrideBounds) 2.4 else 1.6
                val stepStrideM = (if (useRunStrideBounds) fusion.runStrideModel.strideFor(cadHz) else fusion.strideModel.strideFor(cadHz))
                    .coerceIn(minStrideBound, maxStrideBound)
                val rawIncrementM = if (deadReckoning.isDeadReckoningActive(nowNs)) {
                    isApproximateDistance = true
                    deadReckoning.advanceSteps(stepsThisTick, cadHz, fusion.strideModel).first
                } else {
                    speed * dt
                }
                val currentTotalDist = distanceM + pendingDistance
                val currentTotalSteps = steps + pendingSteps
                val candidateDist = currentTotalDist + rawIncrementM
                val verifiedIncrementM = if (currentTotalSteps >= 10) {
                    val ratio = candidateDist / currentTotalSteps.toDouble()
                    if (ratio < minStrideBound || ratio > maxStrideBound) {
                        val fallbackInc = stepsThisTick * stepStrideM
                        val newTotal = currentTotalDist + fallbackInc
                        val newRatio = newTotal / currentTotalSteps.toDouble()
                        when {
                            newRatio > maxStrideBound -> (currentTotalSteps * maxStrideBound - currentTotalDist).coerceAtLeast(0.0)
                            newRatio < minStrideBound -> (currentTotalSteps * minStrideBound - currentTotalDist).coerceAtLeast(0.0)
                            else -> fallbackInc
                        }
                    } else {
                        rawIncrementM
                    }
                } else {
                    rawIncrementM
                }

                when (vehicle.mode) {
                    VehicleDetector.Mode.WALK -> {
                        movingTimeS += dt
                        distanceM += verifiedIncrementM
                        maxSpeed = max(maxSpeed, speed)
                        segmentTracker.onInterval(
                            wallMs = wallMs,
                            type = currentActivity,
                            dtS = dt,
                            distanceDeltaM = verifiedIncrementM,
                            stepsDelta = stepsThisTick,
                            isMoving = true,
                            isManualOverride = runDetector.override != ActivityOverride.AUTO,
                            backdateS = runDetector.lastTransitionBackdateS,
                        )
                    }
                    VehicleDetector.Mode.CANDIDATE -> {
                        pendingMoving += dt
                        pendingDistance += verifiedIncrementM
                        pendingMax = max(pendingMax, speed)
                    }
                    VehicleDetector.Mode.VEHICLE -> Unit
                }
            } else {
                if (stopRes.isWaiting) {
                    waitingTimeS += dt
                } else {
                    pausedTimeS += dt
                }
            }
        } else {
            if (stopRes.retroSubtractMovingS > 0.0) {
                val sub = stopRes.retroSubtractMovingS
                val fromPending = minOf(pendingMoving, sub)
                pendingMoving -= fromPending
                val rem = sub - fromPending
                val deducted = minOf(movingTimeS, rem)
                movingTimeS = (movingTimeS - deducted).coerceAtLeast(0.0)
                val totalDeducted = fromPending + deducted
                if (stopRes.retroAddWaitingS > 0.0) {
                    waitingTimeS += totalDeducted
                } else {
                    pausedTimeS += totalDeducted
                }
            }

            when {
                stopRes.isAutoPaused -> pausedTimeS += dt
                stopRes.isWaiting -> waitingTimeS += dt
                else -> {
                    when (vehicle.mode) {
                        VehicleDetector.Mode.WALK -> {
                            movingTimeS += dt
                            maxSpeed = max(maxSpeed, speed)
                        }
                        VehicleDetector.Mode.CANDIDATE -> {
                            pendingMoving += dt
                            pendingMax = max(pendingMax, speed)
                        }
                        VehicleDetector.Mode.VEHICLE -> Unit
                    }
                }
            }
        }

        val isVehicleOrCandidate = vehicle.mode != VehicleDetector.Mode.WALK
        val isStopped = stopRes.isAutoPaused || stopRes.isWaiting || (stopRes.isInStopCandidate && speed < 0.5)
        if (v5StrictIntegrity) {
            calories.addAcsmInterval(
                dtSeconds = dt,
                speedMps = speed,
                gradeFraction = 0.0,
                activity = currentActivity,
                isStoppedOrPaused = isStopped,
                isVehicle = isVehicleOrCandidate,
            )
        } else {
            calories.addInterval(
                dtSeconds = dt,
                speedMps = speed,
                isStoppedOrPaused = isStopped,
                isVehicle = isVehicleOrCandidate,
            )
        }

        val crossingEv = stopRes.completedCrossingWait ?: pendingCrossingWait
        pendingCrossingWait = null

        return TickOutcome(
            vehicleSinceWallMs = vehicleSince,
            calibrations = t.calibrations,
            autoPausedChanged = stopRes.autoPausedChanged,
            isAutoPaused = stopRes.isAutoPaused,
            isWaiting = stopRes.isWaiting,
            currentWaitS = stopRes.currentWaitS,
            completedStop = stopRes.completedStop,
            completedCrossingWait = crossingEv,
        )
    }

    /** On stop: an unresolved candidate counts as walking (it never reached 30 s). */
    fun finish(nowNs: Long = lastTickNs, wallMs: Long = System.currentTimeMillis()): StopEvent? {
        if (vehicle.mode == VehicleDetector.Mode.CANDIDATE) commitPending()
        return stopDetector.flush(nowNs, wallMs)
    }

    private fun addDistance(d: Double) {
        when (vehicle.mode) {
            VehicleDetector.Mode.WALK -> distanceM += d
            VehicleDetector.Mode.CANDIDATE -> pendingDistance += d
            VehicleDetector.Mode.VEHICLE -> Unit
        }
    }

    private fun commitPending() {
        distanceM += pendingDistance
        movingTimeS += pendingMoving
        maxSpeed = max(maxSpeed, pendingMax)
        steps += pendingSteps
        discardPending()
    }

    private fun discardPending() {
        pendingDistance = 0.0
        pendingMoving = 0.0
        pendingMax = 0.0
        pendingSteps = 0
    }
}
