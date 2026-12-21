package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.TreadmillSpeedSource
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkMode
import kotlin.math.max
import kotlin.math.sqrt

private const val NS = 1_000_000_000L

/**
 * v5 Part 4 (5): ACSM metabolic equations for treadmill walking and running with incline.
 *
 * - Speed S in m/min (`speedMps * 60.0`), grade G as a fraction (`inclinePct / 100.0`).
 * - Walking (up to 6.5 km/h): `VO2 = 0.1 * S + 1.8 * S * G + 3.5`
 * - Running (above 6.5 km/h): `VO2 = 0.2 * S + 0.9 * S * G + 3.5`
 * - `kcal/min = VO2 * weightKg / 1000.0 * 5.0`
 * - Resting VO2 = 3.5 mL/kg/min -> subtracted for active kcal.
 */
object TreadmillAcsmCalories {
    const val RUNNING_THRESHOLD_KMH = 6.5
    const val RESTING_VO2 = 3.5

    data class KcalPerMinute(val totalKcalPerMin: Double, val activeKcalPerMin: Double)

    fun vo2MlKgMin(speedMps: Double, inclinePct: Float): Double {
        if (speedMps <= 0.0) return RESTING_VO2
        val speedKmh = speedMps * 3.6
        val sMetersPerMin = speedMps * 60.0
        val grade = (inclinePct.toDouble() / 100.0).coerceIn(0.0, 0.30)
        return if (speedKmh <= RUNNING_THRESHOLD_KMH) {
            0.1 * sMetersPerMin + 1.8 * sMetersPerMin * grade + RESTING_VO2
        } else {
            0.2 * sMetersPerMin + 0.9 * sMetersPerMin * grade + RESTING_VO2
        }
    }

    fun kcalPerMinute(speedMps: Double, inclinePct: Float, weightKg: Double): KcalPerMinute {
        val w = weightKg.coerceIn(20.0, 300.0)
        val vo2 = vo2MlKgMin(speedMps, inclinePct)
        val total = vo2 * w / 1000.0 * 5.0
        val resting = RESTING_VO2 * w / 1000.0 * 5.0
        val active = (total - resting).coerceAtLeast(0.0)
        return KcalPerMinute(total, active)
    }
}

class TreadmillCalorieTracker(var weightKg: Double = 70.0) {
    var totalKcal: Double = 0.0
        private set
    var activeKcal: Double = 0.0
        private set

    fun addInterval(dtSeconds: Double, speedMps: Double, inclinePct: Float, isPaused: Boolean) {
        if (dtSeconds <= 0.0 || isPaused || speedMps < 0.2) return
        val rate = TreadmillAcsmCalories.kcalPerMinute(speedMps, inclinePct, weightKg)
        val minutes = dtSeconds / 60.0
        totalKcal += rate.totalKcalPerMin * minutes
        activeKcal += rate.activeKcalPerMin * minutes
    }

    fun seed(total: Double, active: Double) {
        totalKcal = total.coerceAtLeast(0.0)
        activeKcal = active.coerceAtLeast(0.0)
    }
}

/**
 * v5 Part 4 (4): Separate calibrated treadmill stride with fallback to outdoor stride, then 0.70 m.
 */
object TreadmillStrideCalibrator {
    const val FALLBACK_STRIDE_M = 0.70
    const val MIN_STRIDE_M = 0.35
    const val MAX_STRIDE_M = 1.60
    const val DEFAULT_EMA_ALPHA = 0.30

    fun resolveStrideM(treadmillStrideM: Double, outdoorStrideM: Double?): Double = when {
        treadmillStrideM > 0.0 -> treadmillStrideM.coerceIn(MIN_STRIDE_M, MAX_STRIDE_M)
        outdoorStrideM != null && outdoorStrideM > 0.0 -> outdoorStrideM.coerceIn(MIN_STRIDE_M, MAX_STRIDE_M)
        else -> FALLBACK_STRIDE_M
    }

    fun updateStrideEma(
        currentStrideM: Double,
        sampleCount: Int,
        displayDistanceM: Double,
        steps: Int,
        alpha: Double = DEFAULT_EMA_ALPHA,
    ): Double? {
        if (steps < 20 || displayDistanceM < 20.0) return null
        val measured = (displayDistanceM / steps.toDouble()).coerceIn(MIN_STRIDE_M, MAX_STRIDE_M)
        return if (currentStrideM <= 0.0 || sampleCount <= 0) {
            measured
        } else {
            (currentStrideM + alpha * (measured - currentStrideM)).coerceIn(MIN_STRIDE_M, MAX_STRIDE_M)
        }
    }
}

/**
 * v5 Part 4 (2): Automatic treadmill detection from the step stream.
 *
 * Triggers everywhere (inside dormant zones, inside other saved places, and outside any place)
 * when no walk is recording, EXCEPT inside any place with `treadmillExcluded = true`:
 * - Continuous steps with no gap > 5 s
 * - Sustained for >= 120 s and >= 200 steps
 * - Cadence in 100..170 spm with low variation (stdev < 12 spm across 10 s buckets)
 * - No GPS displacement > 15 m during the run (or GPS unavailable)
 */
class TreadmillDetector(
    private val minDurationNs: Long = 120 * NS,
    private val minSteps: Int = 200,
    private val maxStepGapNs: Long = 5 * NS,
    private val minCadenceSpm: Double = 100.0,
    /** v5 Part 5 (5): Accepts cadence 100–200 spm for treadmill walking and running. */
    private val maxCadenceSpm: Double = 200.0,
    private val maxCadenceStdevSpm: Double = 12.0,
    private val maxGpsDisplacementM: Double = 15.0,
    private val suppressDurationNs: Long = 30 * 60 * NS,
) {
    data class DetectionEvent(
        val startedAtNs: Long,
        val startedAtWallMs: Long,
        val backfilledSteps: Int,
        val avgCadenceSpm: Double,
        val durationS: Long,
    )

    private val stepTimesNs = ArrayList<Long>()
    private var runStartWallMs: Long = 0L
    private var anchorLat: Double? = null
    private var anchorLon: Double? = null
    private var maxDisplacementM: Double = 0.0
    private var suppressedUntilNs: Long = Long.MIN_VALUE

    fun isSuppressed(nowNs: Long): Boolean = nowNs < suppressedUntilNs

    /** Suppresses automatic treadmill detection for 30 minutes (e.g. user tapped "Not treadmill"). */
    fun suppressFor30Min(nowNs: Long) {
        suppressedUntilNs = nowNs + suppressDurationNs
        resetRun()
    }

    fun resetRun() {
        stepTimesNs.clear()
        runStartWallMs = 0L
        anchorLat = null
        anchorLon = null
        maxDisplacementM = 0.0
    }

    fun onLocation(lat: Double, lon: Double, accuracyM: Float) {
        if (accuracyM > 25f) return
        val aLat = anchorLat
        val aLon = anchorLon
        if (aLat == null || aLon == null) {
            anchorLat = lat
            anchorLon = lon
            maxDisplacementM = 0.0
        } else {
            val d = Geo.distanceM(aLat, aLon, lat, lon)
            if (d > maxDisplacementM) maxDisplacementM = d
        }
    }

    /**
     * Records a step event and evaluates whether a steady treadmill session should start.
     * Returns a [DetectionEvent] once all criteria are satisfied, or `null` otherwise.
     */
    fun onStep(
        timeNs: Long,
        wallMs: Long,
        enabled: Boolean,
        currentLat: Double?,
        currentLon: Double?,
        places: List<Place>,
    ): DetectionEvent? {
        if (!enabled) {
            resetRun()
            return null
        }
        if (isSuppressed(timeNs)) {
            resetRun()
            return null
        }
        if (isInsideExcludedPlace(currentLat, currentLon, places)) {
            resetRun()
            return null
        }

        if (stepTimesNs.isNotEmpty()) {
            val prev = stepTimesNs.last()
            if (timeNs < prev) return null
            if (timeNs - prev > maxStepGapNs) {
                resetRun()
            }
        }

        if (stepTimesNs.isEmpty()) {
            runStartWallMs = wallMs
            if (currentLat != null && currentLon != null) {
                anchorLat = currentLat
                anchorLon = currentLon
                maxDisplacementM = 0.0
            }
        }
        stepTimesNs.add(timeNs)

        val startNs = stepTimesNs.first()
        val durationNs = timeNs - startNs
        if (durationNs < minDurationNs || stepTimesNs.size < minSteps) return null
        if (maxDisplacementM > maxGpsDisplacementM) {
            resetRun()
            return null
        }

        // Compute cadence across 10-second buckets to verify steady rhythm (stdev < 12 spm)
        val bucketNs = 10 * NS
        val bucketCount = (durationNs / bucketNs).toInt()
        if (bucketCount < 6) return null
        val bucketSpms = DoubleArray(bucketCount)
        var stepIdx = 0
        for (b in 0 until bucketCount) {
            val bStart = startNs + b * bucketNs
            val bEnd = bStart + bucketNs
            var count = 0
            while (stepIdx < stepTimesNs.size && stepTimesNs[stepIdx] < bStart) stepIdx++
            var j = stepIdx
            while (j < stepTimesNs.size && stepTimesNs[j] < bEnd) {
                count++
                j++
            }
            stepIdx = j
            bucketSpms[b] = count * 6.0 // steps per 10s * 6 = spm
        }

        val meanSpm = bucketSpms.average()
        if (meanSpm < minCadenceSpm || meanSpm > maxCadenceSpm) return null
        val variance = bucketSpms.sumOf { (it - meanSpm) * (it - meanSpm) } / bucketSpms.size
        val stdev = sqrt(variance)
        if (stdev >= maxCadenceStdevSpm) return null

        val event = DetectionEvent(
            startedAtNs = startNs,
            startedAtWallMs = runStartWallMs,
            backfilledSteps = stepTimesNs.size,
            avgCadenceSpm = meanSpm,
            durationS = durationNs / NS,
        )
        resetRun()
        return event
    }

    companion object {
        fun isInsideExcludedPlace(lat: Double?, lon: Double?, places: List<Place>): Boolean {
            if (lat == null || lon == null) return false
            return places.any { p ->
                if (!p.treadmillExcluded) return@any false
                val effectiveRadius = maxOf(p.radiusM, p.dormantRadiusM).toDouble()
                Geo.distanceM(p.lat, p.lon, lat, lon) <= effectiveRadius
            }
        }
    }
}

/**
 * v5 Part 4 (3): Monitors an active OUTDOOR walk for >= 150 steps with < 15 m displacement over 3 min
 * so the UI can prompt "Treadmill?" and convert on Yes.
 */
class OutdoorToTreadmillSwitchMonitor(
    private val windowNs: Long = 180 * NS,
    private val minSteps: Int = 150,
    private val maxDisplacementM: Double = 15.0,
) {
    private val stepTimesNs = ArrayDeque<Long>()
    private val fixes = ArrayDeque<Triple<Long, Double, Double>>()
    private var promptedOrDismissed = false

    fun onStep(timeNs: Long) {
        stepTimesNs.addLast(timeNs)
        prune(timeNs)
    }

    fun onLocation(timeNs: Long, lat: Double, lon: Double, accuracyM: Float) {
        if (accuracyM > 25f) return
        fixes.addLast(Triple(timeNs, lat, lon))
        prune(timeNs)
    }

    fun shouldPromptTreadmill(
        nowNs: Long,
        currentLat: Double?,
        currentLon: Double?,
        places: List<Place>,
    ): Boolean {
        if (promptedOrDismissed) return false
        if (TreadmillDetector.isInsideExcludedPlace(currentLat, currentLon, places)) return false
        prune(nowNs)
        if (stepTimesNs.size < minSteps) return false
        val spanNs = (stepTimesNs.lastOrNull() ?: 0L) - (stepTimesNs.firstOrNull() ?: 0L)
        if (spanNs < windowNs - 15 * NS) return false

        if (fixes.size >= 2) {
            val first = fixes.first()
            var maxDisp = 0.0
            for (f in fixes) {
                val d = Geo.distanceM(first.second, first.third, f.second, f.third)
                if (d > maxDisp) maxDisp = d
            }
            if (maxDisp >= maxDisplacementM) return false
        }
        promptedOrDismissed = true
        return true
    }

    fun dismiss() {
        promptedOrDismissed = true
    }

    fun reset() {
        stepTimesNs.clear()
        fixes.clear()
        promptedOrDismissed = false
    }

    private fun prune(nowNs: Long) {
        val cutoff = nowNs - windowNs
        while (stepTimesNs.isNotEmpty() && stepTimesNs.first() < cutoff) stepTimesNs.removeFirst()
        while (fixes.isNotEmpty() && fixes.first().first < cutoff) fixes.removeFirst()
    }
}

/**
 * v5 Part 4 (3, 4, 5, 7): Pure-Kotlin Treadmill Session engine.
 *
 * - Default distance = `steps * strideM`, speed = `cadence * strideM` smoothed over 10 s.
 * - Optional entered speed (`0.1 km/h` stepper): distance = `enteredSpeed * movingTime`, `speedSource = ENTERED`.
 * - ACSM calories with incline (`0..15%`) and user weight.
 * - Short stops pause the session; cadence < 20 spm for 60 s triggers auto-finish.
 * - Tracks GPS displacement > 60 m while steps continue to trigger "Outdoors?" switch prompt.
 */
class TreadmillSession(
    startNs: Long,
    var strideM: Double = TreadmillStrideCalibrator.FALLBACK_STRIDE_M,
    weightKg: Double = 70.0,
    initialSteps: Int = 0,
    initialMovingTimeS: Double = 0.0,
    initialInclinePct: Float = 0f,
    var runStrideM: Double = RunStrideModel.FALLBACK_RUN_STRIDE_M,
    startWallMs: Long = System.currentTimeMillis(),
    private val autoPauseAfterLowCadenceS: Double = 10.0,
    private val autoFinishAfterLowCadenceS: Double = 60.0,
    private val switchToOutdoorDispM: Double = 60.0,
) {
    data class TickOutcome(
        val autoPausedChanged: Boolean = false,
        val isAutoPaused: Boolean = false,
        val shouldAutoFinish: Boolean = false,
    )

    val calories = TreadmillCalorieTracker(weightKg = weightKg)
    val runDetector = RunDetector()
    val segmentTracker = SessionSegmentTracker(startWallMs)
    var latestAccelPeakMps2: Double = 9.81
    val currentActivity: com.you.walkingtracker.data.db.SegmentType get() = runDetector.currentActivity

    var steps: Int = initialSteps
        private set
    var movingTimeS: Double = initialMovingTimeS
        private set
    var pausedTimeS: Double = 0.0
        private set
    var distanceM: Double = initialSteps * strideM
        private set
    var speedMps: Double = if (initialMovingTimeS > 1.0) (initialSteps * strideM) / initialMovingTimeS else 0.0
        private set
    var maxSpeedMps: Double = speedMps
        private set
    var inclinePct: Float = initialInclinePct.coerceIn(0f, 15f)
        private set
    var enteredSpeedKmh: Double? = null
        private set
    var speedSource: TreadmillSpeedSource = TreadmillSpeedSource.STEPS
        private set
    var manualPaused: Boolean = false
        private set
    var isAutoPaused: Boolean = false
        private set

    val paused: Boolean get() = manualPaused || isAutoPaused
    val avgSpeedMps: Double get() = if (movingTimeS > 1.0) distanceM / movingTimeS else 0.0
    val avgInclinePct: Float get() = if (inclineWeightS > 0.0) (inclineWeightedSum / inclineWeightS).toFloat() else inclinePct

    private val stepTimestamps10s = ArrayDeque<Long>()
    private var stepsSinceLastTick = 0
    private var lastTickNs = startNs
    private var lowCadenceDurationS = 0.0
    private var inclineWeightedSum = initialInclinePct.toDouble() * initialMovingTimeS
    private var inclineWeightS = initialMovingTimeS

    // For "Outdoors?" conversion check (GPS displacement > 60 m while steps continue)
    private var outdoorAnchorLat: Double? = null
    private var outdoorAnchorLon: Double? = null
    private var outdoorSwitchPrompted = false

    init {
        if (initialMovingTimeS > 0.0 && speedMps >= 0.2) {
            calories.addInterval(initialMovingTimeS, speedMps, inclinePct, isPaused = false)
        }
    }

    fun setIncline(pct: Float) {
        inclinePct = pct.coerceIn(0f, 15f)
    }

    /** Sets optional treadmill console speed in km/h (null returns to step-derived speed). */
    fun setEnteredSpeedKmh(kmh: Double?) {
        if (kmh == null || kmh <= 0.0) {
            enteredSpeedKmh = null
            speedSource = TreadmillSpeedSource.STEPS
        } else {
            enteredSpeedKmh = kmh.coerceIn(0.5, 25.0)
            speedSource = TreadmillSpeedSource.ENTERED
        }
    }

    fun pause() {
        manualPaused = true
    }

    fun resume() {
        manualPaused = false
        isAutoPaused = false
        lowCadenceDurationS = 0.0
    }

    fun onStep(timestampNs: Long) {
        if (manualPaused) return
        steps++
        stepsSinceLastTick++
        stepTimestamps10s.addLast(timestampNs)
        prune10s(timestampNs)
        if (isAutoPaused) {
            isAutoPaused = false
            lowCadenceDurationS = 0.0
        }
    }

    fun cadenceHz10s(nowNs: Long): Double {
        prune10s(nowNs)
        if (stepTimestamps10s.size < 2) return 0.0
        val spanS = ((nowNs - stepTimestamps10s.first()).coerceAtLeast(NS)).toDouble() / NS
        return (stepTimestamps10s.size.toDouble() / spanS.coerceIn(1.0, 10.0)).coerceAtMost(4.0)
    }

    fun cadenceSpm10s(nowNs: Long): Double = cadenceHz10s(nowNs) * 60.0

    /**
     * Checks if GPS displacement > 60 m occurred while steps continue -> prompt "Outdoors?".
     */
    fun onOptionalLocationCheck(lat: Double, lon: Double, accuracyM: Float, nowNs: Long): Boolean {
        if (outdoorSwitchPrompted || accuracyM > 25f) return false
        val aLat = outdoorAnchorLat
        val aLon = outdoorAnchorLon
        if (aLat == null || aLon == null) {
            outdoorAnchorLat = lat
            outdoorAnchorLon = lon
            return false
        }
        val disp = Geo.distanceM(aLat, aLon, lat, lon)
        if (disp > switchToOutdoorDispM && cadenceSpm10s(nowNs) >= 40.0) {
            outdoorSwitchPrompted = true
            return true
        }
        return false
    }

    fun dismissOutdoorSwitchPrompt() {
        outdoorSwitchPrompted = true
    }

    fun tick(nowNs: Long): TickOutcome {
        val dt = max(0L, nowNs - lastTickNs).toDouble() / NS
        lastTickNs = nowNs
        val stepDelta = stepsSinceLastTick
        stepsSinceLastTick = 0

        if (manualPaused) {
            pausedTimeS += dt
            speedMps = 0.0
            return TickOutcome()
        }

        val cadHz = cadenceHz10s(nowNs)
        val cadSpm = cadHz * 60.0

        // Check low cadence (< 20 spm) for short-stop pause & 60 s auto-finish
        var autoPausedChanged = false
        var shouldAutoFinish = false
        if (cadSpm < 20.0 && stepDelta == 0) {
            lowCadenceDurationS += dt
            if (!isAutoPaused && lowCadenceDurationS >= autoPauseAfterLowCadenceS) {
                isAutoPaused = true
                autoPausedChanged = true
            }
            if (lowCadenceDurationS >= autoFinishAfterLowCadenceS) {
                shouldAutoFinish = true
            }
        } else {
            lowCadenceDurationS = 0.0
            if (isAutoPaused) {
                isAutoPaused = false
                autoPausedChanged = true
            }
        }

        if (isAutoPaused) {
            pausedTimeS += dt
            speedMps = 0.0
            return TickOutcome(
                autoPausedChanged = autoPausedChanged,
                isAutoPaused = true,
                shouldAutoFinish = shouldAutoFinish,
            )
        }

        movingTimeS += dt
        inclineWeightedSum += inclinePct.toDouble() * dt
        inclineWeightS += dt

        val activity = runDetector.update(
            dtS = dt,
            cadenceSpm = cadSpm,
            accelPeakMps2 = latestAccelPeakMps2,
            isOutdoor = false,
        )
        val activeStride = if (activity == com.you.walkingtracker.data.db.SegmentType.RUN) runStrideM else strideM

        val entered = enteredSpeedKmh
        val distDelta: Double
        if (entered != null && speedSource == TreadmillSpeedSource.ENTERED) {
            speedMps = entered / 3.6
            distDelta = speedMps * dt
            distanceM += distDelta
        } else {
            val rawStepSpeed = cadHz * activeStride
            // Smooth over ~10 s window (EMA tau = 10 s when dt ~ 1 s)
            val alpha = (dt / 10.0).coerceIn(0.05, 1.0)
            speedMps = if (speedMps <= 0.01) rawStepSpeed else speedMps + alpha * (rawStepSpeed - speedMps)
            distDelta = stepDelta * activeStride
            distanceM += distDelta
        }

        if (speedMps > maxSpeedMps) maxSpeedMps = speedMps
        val rate = ActivityAcsmCalories.kcalPerMinute(
            speedMps = speedMps,
            gradeFraction = inclinePct.toDouble() / 100.0,
            weightKg = calories.weightKg,
            activity = activity,
        )
        calories.seed(
            total = calories.totalKcal + rate.totalKcalPerMin * (dt / 60.0),
            active = calories.activeKcal + rate.activeKcalPerMin * (dt / 60.0),
        )
        segmentTracker.onInterval(
            wallMs = System.currentTimeMillis(),
            type = activity,
            dtS = dt,
            distanceDeltaM = distDelta,
            stepsDelta = stepDelta,
            isMoving = true,
            isManualOverride = runDetector.override != ActivityOverride.AUTO,
            backdateS = runDetector.lastTransitionBackdateS,
        )

        return TickOutcome(
            autoPausedChanged = autoPausedChanged,
            isAutoPaused = false,
            shouldAutoFinish = shouldAutoFinish,
        )
    }

    private fun prune10s(nowNs: Long) {
        val cutoff = nowNs - 10 * NS
        while (stepTimestamps10s.isNotEmpty() && stepTimestamps10s.first() < cutoff) {
            stepTimestamps10s.removeFirst()
        }
    }
}

/**
 * v5 Part 4 (8): Mode filters and separate Treadmill personal best records.
 */
enum class WalkModeFilter(val label: String) {
    ALL("All"),
    OUTDOOR("Outdoor"),
    TREADMILL("Treadmill"),
}

data class TreadmillRecords(
    val longestTimeWalk: Walk?,
    val mostStepsWalk: Walk?,
    val bestAvgSpeedWalk: Walk?,
)

object TreadmillStatsRules {
    fun filterWalks(walks: List<Walk>, modeFilter: WalkModeFilter): List<Walk> = when (modeFilter) {
        WalkModeFilter.ALL -> walks
        WalkModeFilter.OUTDOOR -> walks.filter { !it.isTreadmill }
        WalkModeFilter.TREADMILL -> walks.filter { it.isTreadmill }
    }

    fun outdoorOnlyForRecordsAndTrends(walks: List<Walk>): List<Walk> =
        walks.filter { !it.isSuspect && !it.isTreadmill }

    fun treadmillRecords(walks: List<Walk>): TreadmillRecords {
        val tm = walks.filter { it.isTreadmill && !it.isSuspect && it.movingTimeS > 0L }
        return TreadmillRecords(
            longestTimeWalk = tm.maxByOrNull { it.movingTimeS },
            mostStepsWalk = tm.maxByOrNull { it.steps },
            bestAvgSpeedWalk = tm.filter { it.distanceM >= 50.0 && it.movingTimeS >= 10L }.maxByOrNull { it.avgSpeed },
        )
    }
}
