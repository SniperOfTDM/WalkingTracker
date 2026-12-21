package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.util.Formatters
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val NS_PER_S = 1_000_000_000L
private const val METERS_PER_DEG_LAT = 111_320.0

/**
 * v5 Part 1 (5, 6, 9): Display & formatting rules for Stride, Cadence, Average Speed, and Place Labels.
 *
 * - Item 5: Walk detail shows `"--"` for stride and cadence when `steps < 20`. Caps displayed cadence at `220 spm`.
 * - Item 6: `avgSpeed` is `null` (`"--"`) if `movingTimeS < 10 s` or `distanceM < 20 m`.
 * - Item 9: If `origin == destination` and net displacement `< 100 m`, never label `"X -> X"`. Use `"Around <place>"`.
 */
object WalkDisplayRules {
    const val MIN_STEPS_FOR_GAIT = 20
    const val MAX_DISPLAY_CADENCE_SPM = 220
    const val MIN_MOVING_TIME_FOR_AVG_SPEED_S = 10L
    const val MIN_DISTANCE_FOR_AVG_SPEED_M = 20.0

    /** Returns null when movingTime < 10 s or distance < 20 m. */
    fun validAvgSpeedMps(distanceM: Double, movingTimeS: Long, storedAvgSpeed: Double = 0.0): Double? {
        if (movingTimeS < MIN_MOVING_TIME_FOR_AVG_SPEED_S || distanceM < MIN_DISTANCE_FOR_AVG_SPEED_M) {
            return null
        }
        return if (movingTimeS > 0L) distanceM / movingTimeS.toDouble() else storedAvgSpeed
    }

    fun validAvgSpeedMps(walk: Walk): Double? = validAvgSpeedMps(walk.distanceM, walk.movingTimeS, walk.avgSpeed)

    fun formatDistanceWithApproximatePrefix(formattedDistance: String, isApproximate: Boolean): String =
        if (isApproximate && !formattedDistance.startsWith("~")) "~$formattedDistance" else formattedDistance

    fun formatAvgSpeedOrDash(
        walk: Walk,
        units: Units,
        opt: SpeedUnitOption = SpeedUnitOption.FOLLOW_UNITS,
    ): String {
        val spd = validAvgSpeedMps(walk) ?: return "--"
        return Formatters.speed(spd, units, opt)
    }

    fun formatDistanceWithApprox(
        distanceM: Double,
        units: Units,
        isApproximate: Boolean = false,
    ): String {
        val base = Formatters.distance(distanceM, units)
        return if (isApproximate) "~$base" else base
    }

    /** Returns "--" when steps < 20, else formatted stride (e.g. "0.74 m"). */
    fun formatStrideOrDash(steps: Int, distanceM: Double): String {
        if (steps < MIN_STEPS_FOR_GAIT || distanceM <= 0.0) return "--"
        val stride = distanceM / steps.toDouble()
        return String.format(Locale.US, "%.2f m", stride)
    }

    /**
     * Returns "--" when steps < 20; otherwise computes cadence from the 5 s window samples
     * (or walk average fallback) and caps displayed cadence at 220 spm.
     */
    fun formatCadenceSpmOrDash(
        steps: Int,
        movingTimeS: Long,
        points: List<TrackPoint> = emptyList(),
    ): String {
        val spm = computeCappedCadenceSpm(steps, movingTimeS, points) ?: return "--"
        return "$spm spm"
    }

    fun computeCappedCadenceSpm(
        steps: Int,
        movingTimeS: Long,
        points: List<TrackPoint> = emptyList(),
    ): Int? {
        if (steps < MIN_STEPS_FOR_GAIT) return null
        val fromPoints = points.filter { !it.isVehicle && it.cadence > 0.2f }.map { it.cadence * 60.0 }
        val rawSpm = when {
            fromPoints.isNotEmpty() -> fromPoints.average().roundToInt()
            movingTimeS > 0 -> ((steps * 60.0) / movingTimeS).roundToInt()
            else -> return null
        }
        if (rawSpm <= 0) return null
        return rawSpm.coerceAtMost(MAX_DISPLAY_CADENCE_SPM)
    }

    /**
     * Item 9 Label Rule:
     * - If `origin == destination` (or net displacement < 100 m back to origin), never label `"X -> X"`.
     *   Always use `"Around <place>"`.
     * - Also normalizes any existing `"X -> X"` label string into `"Around X"`.
     */
    fun normalizeWalkLabel(
        rawLabel: String?,
        origin: Place? = null,
        destination: Place? = null,
        netDisplacementM: Double = 0.0,
    ): String? {
        if (origin != null && destination != null) {
            if (origin.id == destination.id || origin.name.equals(destination.name, ignoreCase = true)) {
                return "Around ${origin.name}"
            }
        }
        if (origin != null && destination == null && netDisplacementM < 100.0 && rawLabel != null) {
            val trimmed = rawLabel.trim()
            if (trimmed == "${origin.name} -> ${origin.name}" || trimmed == "${origin.name} -> Walk") {
                return "Around ${origin.name}"
            }
        }
        if (!rawLabel.isNullOrBlank()) {
            val trimmed = rawLabel.trim()
            if (trimmed.contains("->")) {
                val parts = trimmed.split("->").map { it.trim() }
                if (parts.size == 2 && parts[0].isNotEmpty() && parts[0].equals(parts[1], ignoreCase = true)) {
                    return "Around ${parts[0]}"
                }
            }
        }
        return rawLabel
    }

    fun normalizePlaceLabel(
        originName: String?,
        destinationName: String?,
        existingLabel: String?,
        netDisplacementM: Double = 0.0,
    ): String? {
        if (!originName.isNullOrBlank() && !destinationName.isNullOrBlank()) {
            if (originName.equals(destinationName, ignoreCase = true) && netDisplacementM < 100.0) {
                return "Around $originName"
            }
        }
        if (!existingLabel.isNullOrBlank()) {
            val trimmed = existingLabel.trim()
            if (trimmed.contains("->")) {
                val parts = trimmed.split("->").map { it.trim() }
                if (parts.size == 2 && parts[0].isNotEmpty() && parts[0].equals(parts[1], ignoreCase = true) && netDisplacementM < 100.0) {
                    return "Around ${parts[0]}"
                }
            }
        }
        return existingLabel
    }
}

/**
 * v5 Part 1 (6): Walk Integrity Validator for finished and stored walks.
 *
 * Flags a walk as suspect (or discardable on finish) in walk mode when ANY of these hold:
 * 1. `movingTimeS < 15`
 * 2. `steps < 10 && distanceM > 30.0`
 * 3. `steps > 0 && (distanceM / steps) > 2.0` (distance per step > 2.0 m)
 * 4. `avgSpeed > 2.5 m/s` (> 9.0 km/h)
 * 5. Track bounding box diagonal `< 15.0 m` while summed `distanceM > 50.0 m`.
 */
object WalkIntegrityValidator {
    const val MAX_WALK_AVG_SPEED_MPS = 2.5 // 9.0 km/h
    const val MAX_RUN_AVG_SPEED_MPS = 22.0 / 3.6 // 22.0 km/h (~6.11 m/s)
    const val MIN_MOVING_TIME_S = 15L
    const val MIN_STEPS_FOR_30M = 10
    const val MAX_DISTANCE_PER_STEP_M = 2.0
    const val MAX_RUN_DISTANCE_PER_STEP_M = 2.4
    const val MIN_BBOX_SPAN_FOR_50M = 15.0

    data class ValidationOutcome(
        val isSuspect: Boolean,
        val shouldDiscardOnFinish: Boolean,
        val reasons: List<String>,
        val normalizedLabel: String?,
        /** v5 Part 5 Audit (3): Non-null when a fast WALK with run cadence/impact (or run detection OFF) is relabeled as RUN. */
        val relabeledActivity: com.you.walkingtracker.data.db.WalkActivity? = null,
    )

    fun evaluate(
        walk: Walk,
        points: List<TrackPoint> = emptyList(),
        bboxDiagonalM: Double? = null,
        vehicleTestMode: Boolean = false,
        avgCadenceSpm: Double? = null,
        hasImpactSignals: Boolean = false,
        runDetectionEnabled: Boolean = true,
    ): ValidationOutcome {
        val normalizedLabel = WalkDisplayRules.normalizeWalkLabel(walk.label)
        if (vehicleTestMode) {
            return ValidationOutcome(
                isSuspect = false,
                shouldDiscardOnFinish = false,
                reasons = emptyList(),
                normalizedLabel = normalizedLabel,
            )
        }

        val reasons = ArrayList<String>()
        val distM = walk.distanceM
        val moveS = walk.movingTimeS
        val steps = walk.steps
        val effectiveSpeed = if (moveS > 0L) distM / moveS.toDouble() else walk.avgSpeed
        val computedCadenceSpm = avgCadenceSpm ?: if (moveS > 0L) (steps.toDouble() / moveS.toDouble()) * 60.0 else 0.0

        // v5 Part 5 Audit (3): If a WALK is > 9 km/h (and <= 22 km/h) with cadence >= 150 + impact signals
        // (or run detection was disabled), relabel it RUN instead of marking it suspect.
        var relabeledActivity: com.you.walkingtracker.data.db.WalkActivity? = null
        var isRunOrMixed = walk.isRunOrMixed
        if (!isRunOrMixed &&
            effectiveSpeed > MAX_WALK_AVG_SPEED_MPS &&
            effectiveSpeed <= MAX_RUN_AVG_SPEED_MPS &&
            ((computedCadenceSpm >= 150.0 && hasImpactSignals) || !runDetectionEnabled)
        ) {
            isRunOrMixed = true
            relabeledActivity = com.you.walkingtracker.data.db.WalkActivity.RUN
        }

        val maxSpeedMps = if (isRunOrMixed) MAX_RUN_AVG_SPEED_MPS else MAX_WALK_AVG_SPEED_MPS
        val maxStepM = if (isRunOrMixed) MAX_RUN_DISTANCE_PER_STEP_M else MAX_DISTANCE_PER_STEP_M

        if (moveS < MIN_MOVING_TIME_S) {
            reasons.add("Moving time ${moveS}s < ${MIN_MOVING_TIME_S}s")
        }
        if (steps < MIN_STEPS_FOR_30M && distM > 30.0) {
            reasons.add("Only $steps steps for ${distM.roundToInt()} m (> 30 m with < 10 steps)")
        }
        if (steps > 0 && (distM / steps.toDouble()) > maxStepM) {
            reasons.add(String.format(Locale.US, "Stride %.2f m/step > %.1f m", distM / steps.toDouble(), maxStepM))
        } else if (steps == 0 && distM > 20.0) {
            reasons.add("0 steps for ${distM.roundToInt()} m")
        }
        if (effectiveSpeed > maxSpeedMps) {
            reasons.add(String.format(Locale.US, "Avg speed %.1f km/h > %.1f km/h", effectiveSpeed * 3.6, maxSpeedMps * 3.6))
        }

        val diagM = bboxDiagonalM ?: computeBoundingBoxDiagonalM(points)
        if (diagM != null && distM > 50.0 && diagM < MIN_BBOX_SPAN_FOR_50M) {
            reasons.add(String.format(Locale.US, "Bounding box %.1f m < 15 m with distance %.0f m", diagM, distM))
        }

        if (points.any { it.isVehicle }) {
            reasons.add("Contains vehicle-flagged track points")
        }

        val isSuspect = reasons.isNotEmpty()
        // Tiny / pure-jitter walks on finish can be discarded if not a long manual walk
        val shouldDiscard = isSuspect && (!walk.isManualStart || walk.totalDurationS < 120L)
        return ValidationOutcome(
            isSuspect = isSuspect,
            shouldDiscardOnFinish = shouldDiscard,
            reasons = reasons,
            normalizedLabel = normalizedLabel,
            relabeledActivity = relabeledActivity,
        )
    }

    fun evaluate(
        distanceM: Double,
        movingTimeS: Long,
        steps: Int,
        points: List<RoutePoint> = emptyList(),
        vehicleTestMode: Boolean = false,
    ): ValidationOutcome {
        val dummyWalk = Walk(
            startTime = 0L,
            endTime = movingTimeS * 1000L,
            distanceM = distanceM,
            movingTimeS = movingTimeS,
            steps = steps,
            avgSpeed = if (movingTimeS > 0L) distanceM / movingTimeS.toDouble() else 0.0,
            isManualStart = false,
        )
        return evaluate(
            walk = dummyWalk,
            points = emptyList(),
            bboxDiagonalM = computeRoutePointsBoundingBoxDiagonalM(points),
            vehicleTestMode = vehicleTestMode,
        )
    }

    fun computeBoundingBoxDiagonalM(points: List<TrackPoint>): Double? {
        val clean = points.filter { !it.isVehicle }
        if (clean.size < 2) return null
        val minLat = clean.minOf { it.lat }
        val maxLat = clean.maxOf { it.lat }
        val minLon = clean.minOf { it.lon }
        val maxLon = clean.maxOf { it.lon }
        return Geo.distanceM(minLat, minLon, maxLat, maxLon)
    }

    fun computeRoutePointsBoundingBoxDiagonalM(points: List<RoutePoint>): Double? {
        if (points.size < 2) return null
        val minLat = points.minOf { it.lat }
        val maxLat = points.maxOf { it.lat }
        val minLon = points.minOf { it.lon }
        val maxLon = points.maxOf { it.lon }
        return Geo.distanceM(minLat, minLon, maxLat, maxLon)
    }
}

/**
 * v5 Part 1 (4): Dead Reckoning Estimator when GPS accuracy > 25 m for more than 20 s.
 *
 * - Distance = `steps * calibratedStride` (or `0.70 m` fallback if uncalibrated, flagging `usedLowQualityStride = true`).
 * - Position advances along the heading from the rotation-vector sensor (`headingDeg`).
 * - Marks the walk as approximate (`"~"`).
 */
class DeadReckoningEstimator(
    private val activationBadGpsNs: Long = 20 * NS_PER_S,
    private val maxGoodAccuracyM: Float = 25f,
    private val uncalibratedDefaultStrideM: Double = 0.70,
) {
    var lastGoodGpsNs: Long? = null
        private set
    var currentHeadingDeg: Double = 0.0
    var usedDeadReckoning: Boolean = false
        private set
    var usedLowQualityStride: Boolean = false
        private set
    var lastPosition: RoutePoint? = null
        private set

    fun onGpsFix(nowNs: Long, lat: Double, lon: Double, accuracyM: Float) {
        if (accuracyM <= maxGoodAccuracyM) {
            lastGoodGpsNs = nowNs
            lastPosition = RoutePoint(lat, lon)
        } else if (lastGoodGpsNs == null) {
            // Initialize clock if we started with bad GPS
            lastGoodGpsNs = nowNs - activationBadGpsNs - NS_PER_S
            if (lastPosition == null) lastPosition = RoutePoint(lat, lon)
        }
    }

    fun isDeadReckoningActive(nowNs: Long): Boolean {
        val lastGood = lastGoodGpsNs ?: return false
        return (nowNs - lastGood) > activationBadGpsNs
    }

    /**
     * Advances distance and dead-reckoned position by [deltaSteps] when GPS accuracy > 25 m for > 20 s.
     * Returns `(stepDistanceM, newEstimatedPosition)`.
     */
    fun advanceSteps(
        deltaSteps: Int,
        cadenceHz: Double,
        strideModel: StrideModel,
    ): Pair<Double, RoutePoint?> {
        if (deltaSteps <= 0) return 0.0 to lastPosition
        usedDeadReckoning = true
        val isCalibrated = strideModel.validSamples >= StrideModel.MIN_SAMPLES_FOR_MODEL
        val strideM = if (isCalibrated) {
            strideModel.strideFor(if (cadenceHz > 0.5) cadenceHz else 1.8)
        } else {
            usedLowQualityStride = true
            uncalibratedDefaultStrideM
        }
        val distM = deltaSteps * strideM
        val pos = lastPosition
        if (pos != null) {
            val rad = Math.toRadians(currentHeadingDeg)
            val dNorthM = distM * cos(rad)
            val dEastM = distM * sin(rad)
            val dLat = dNorthM / METERS_PER_DEG_LAT
            val cosLat = cos(Math.toRadians(pos.lat)).coerceAtLeast(1e-4)
            val dLon = dEastM / (METERS_PER_DEG_LAT * cosLat)
            val nextPos = RoutePoint(pos.lat + dLat, pos.lon + dLon)
            lastPosition = nextPos
            return distM to nextPos
        }
        return distM to null
    }
}

/**
 * v5 Part 1 (7): Post-Walk Forward-Backward Rauch-Tung-Striebel (RTS) 2D Kalman Track Smoother.
 *
 * Smooths a sequence of 2D track fixes `(lat, lon, accuracyM, timeMs)` using a constant-velocity
 * state `[x, vx]` and `[y, vy]` in local East/North meters, weighted by each fix's horizontal
 * accuracy variance `R = max(3.0, accuracyM)^2`.
 */
object RtsTrackSmoother {
    data class SmoothedPoint(
        val timeMs: Long,
        val lat: Double,
        val lon: Double,
    )

    data class SmoothingResult(
        val points: List<SmoothedPoint>,
        val totalDistanceM: Double,
    ) {
        val smoothedPoints: List<RoutePoint> get() = points.map { RoutePoint(it.lat, it.lon) }
        val smoothedDistanceM: Double get() = totalDistanceM
    }

    fun smoothTrackPoints(points: List<TrackPoint>): SmoothingResult {
        val clean = points.filter { !it.isVehicle }
        if (clean.isEmpty()) return SmoothingResult(emptyList(), 0.0)
        if (clean.size == 1) {
            val p = clean.first()
            return SmoothingResult(listOf(SmoothedPoint(p.time, p.lat, p.lon)), 0.0)
        }

        val refLat = clean.first().lat
        val refLon = clean.first().lon
        val cosLat = cos(Math.toRadians(refLat)).coerceAtLeast(1e-4)
        val mPerDegLon = METERS_PER_DEG_LAT * cosLat

        val timesS = DoubleArray(clean.size) { i ->
            ((clean[i].time - clean[0].time).coerceAtLeast(0L)) / 1000.0
        }
        val obsX = DoubleArray(clean.size) { i -> (clean[i].lon - refLon) * mPerDegLon }
        val obsY = DoubleArray(clean.size) { i -> (clean[i].lat - refLat) * METERS_PER_DEG_LAT }
        val obsR = DoubleArray(clean.size) { i ->
            val sigma = max(3.0, clean[i].accuracy.toDouble())
            sigma * sigma
        }

        val smoothedX = rts1D(timesS, obsX, obsR)
        val smoothedY = rts1D(timesS, obsY, obsR)

        val outPoints = ArrayList<SmoothedPoint>(clean.size)
        var totalDistM = 0.0
        for (i in clean.indices) {
            val lat = refLat + smoothedY[i] / METERS_PER_DEG_LAT
            val lon = refLon + smoothedX[i] / mPerDegLon
            val sp = SmoothedPoint(clean[i].time, lat, lon)
            if (i > 0) {
                val prev = outPoints[i - 1]
                totalDistM += Geo.distanceM(prev.lat, prev.lon, sp.lat, sp.lon)
            }
            outPoints.add(sp)
        }
        return SmoothingResult(outPoints, totalDistM)
    }

    /**
     * 1D position+velocity (`[pos, vel]`) forward Kalman filter + backward RTS smoother pass.
     */
    private fun rts1D(timesS: DoubleArray, z: DoubleArray, r: DoubleArray): DoubleArray {
        val n = z.size
        val xfPos = DoubleArray(n)
        val xfVel = DoubleArray(n)
        val p00 = DoubleArray(n)
        val p01 = DoubleArray(n)
        val p11 = DoubleArray(n)

        val xpPos = DoubleArray(n)
        val xpVel = DoubleArray(n)
        val pp00 = DoubleArray(n)
        val pp01 = DoubleArray(n)
        val pp11 = DoubleArray(n)
        val dts = DoubleArray(n)

        val qAccel = 0.35 // m/s^2 process noise spectral density

        // Initialize at k = 0
        xfPos[0] = z[0]
        xfVel[0] = 0.0
        p00[0] = r[0]
        p01[0] = 0.0
        p11[0] = 2.0

        // Forward pass
        for (k in 1 until n) {
            val dt = (timesS[k] - timesS[k - 1]).coerceIn(0.2, 30.0)
            dts[k] = dt
            // Predict: x_p = F * x_{k-1}
            val predPos = xfPos[k - 1] + dt * xfVel[k - 1]
            val predVel = xfVel[k - 1]

            // P_p = F * P_{k-1} * F^T + Q
            val dt2 = dt * dt
            val dt3 = dt2 * dt
            val dt4 = dt2 * dt2
            val q00 = 0.25 * dt4 * qAccel
            val q01 = 0.5 * dt3 * qAccel
            val q11 = dt2 * qAccel

            val m00 = p00[k - 1] + 2.0 * dt * p01[k - 1] + dt2 * p11[k - 1] + q00
            val m01 = p01[k - 1] + dt * p11[k - 1] + q01
            val m11 = p11[k - 1] + q11

            xpPos[k] = predPos
            xpVel[k] = predVel
            pp00[k] = m00
            pp01[k] = m01
            pp11[k] = m11

            // Update with measurement z[k]
            val s = (m00 + r[k]).coerceAtLeast(1e-6)
            val k0 = m00 / s
            val k1 = m01 / s
            val innov = z[k] - predPos

            xfPos[k] = predPos + k0 * innov
            xfVel[k] = predVel + k1 * innov
            p00[k] = (1.0 - k0) * m00
            p01[k] = (1.0 - k0) * m01
            p11[k] = m11 - k1 * m01
        }

        // Backward RTS smoothing pass
        val xsPos = DoubleArray(n)
        val xsVel = DoubleArray(n)
        xsPos[n - 1] = xfPos[n - 1]
        xsVel[n - 1] = xfVel[n - 1]

        for (k in n - 2 downTo 0) {
            val dt = dts[k + 1]
            // A = P_k * F^T = [ [p00 + dt*p01, p01], [p01 + dt*p11, p11] ]
            val a00 = p00[k] + dt * p01[k]
            val a01 = p01[k]
            val a10 = p01[k] + dt * p11[k]
            val a11 = p11[k]

            // Invert P_pred[k+1] = [ [pp00, pp01], [pp01, pp11] ]
            val det = pp00[k + 1] * pp11[k + 1] - pp01[k + 1] * pp01[k + 1]
            if (det <= 1e-9) {
                xsPos[k] = xfPos[k]
                xsVel[k] = xfVel[k]
                continue
            }
            val inv00 = pp11[k + 1] / det
            val inv01 = -pp01[k + 1] / det
            val inv11 = pp00[k + 1] / det

            // C = A * P_pred^{-1}
            val c00 = a00 * inv00 + a01 * inv01
            val c01 = a00 * inv01 + a01 * inv11
            val c10 = a10 * inv00 + a11 * inv01
            val c11 = a10 * inv01 + a11 * inv11

            val dPos = xsPos[k + 1] - xpPos[k + 1]
            val dVel = xsVel[k + 1] - xpVel[k + 1]

            xsPos[k] = xfPos[k] + c00 * dPos + c01 * dVel
            xsVel[k] = xfVel[k] + c10 * dPos + c11 * dVel
        }
        return xsPos
    }
}

/**
 * 1 Hz accelerometer variance tracker for Zero-Velocity Updates (ZUPT) and Flight Recorder logging.
 */
class AccelVarianceTracker {
    private val samples = DoubleArray(64)
    private var count = 0
    private var writeIdx = 0

    var latestVarianceMps2: Double = 0.0
        private set
    var latestPeakMagnitudeMps2: Double = 9.81
        private set

    fun onAccelSample(ax: Float, ay: Float, az: Float) {
        val mag = sqrt((ax * ax + ay * ay + az * az).toDouble())
        samples[writeIdx] = mag
        writeIdx = (writeIdx + 1) % samples.size
        if (count < samples.size) count++
        if (count >= 4) {
            var sum = 0.0
            var peak = 0.0
            for (i in 0 until count) {
                sum += samples[i]
                if (samples[i] > peak) peak = samples[i]
            }
            val mean = sum / count
            var varSum = 0.0
            for (i in 0 until count) {
                val d = samples[i] - mean
                varSum += d * d
            }
            latestVarianceMps2 = varSum / count
            latestPeakMagnitudeMps2 = peak
        }
    }

    private var lastEmitNs: Long = 0L

    fun onSample(timestampNs: Long, ax: Float, ay: Float, az: Float): Double? {
        onAccelSample(ax, ay, az)
        if (timestampNs - lastEmitNs >= NS_PER_S) {
            lastEmitNs = timestampNs
            return latestVarianceMps2
        }
        return null
    }

    fun reset() {
        count = 0
        writeIdx = 0
        lastEmitNs = 0L
        latestVarianceMps2 = 0.0
    }
}
