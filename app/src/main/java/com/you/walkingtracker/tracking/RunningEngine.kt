package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.SegmentType
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkSegment
import kotlin.math.max
import kotlin.math.min

enum class ActivityOverride(val label: String) {
    AUTO("Auto"),
    FORCE_WALK("Walk"),
    FORCE_RUN("Run"),
}

/**
 * v5 Part 5 (2): Pure-Kotlin Running Detector with 2-signal confirmation, 20 s / 30 s hysteresis,
 * and manual override.
 *
 * RUN signals (require >= 2):
 * 1. Step cadence >= [cadenceThresholdSpm] (default 155 spm)
 * 2. Accelerometer vertical peak impact clearly above walking baseline (`accelPeakMps2 >= 16.5`, > ~1.7g)
 * 3. Short flight gaps between steps (`hasFlightPhase == true` or step interval < 400 ms)
 * 4. Outdoors GPS speed >= 2.2 m/s
 * 5. Activity Recognition RUNNING (`arRunning == true`)
 *
 * Hysteresis:
 * - WALK -> RUN after 20 s of sustained RUN signals
 * - RUN -> WALK after 30 s of sustained walking signals (prevents flicker)
 */
class RunDetector(
    var enabled: Boolean = true,
    var cadenceThresholdSpm: Double = 155.0,
    private val walkToRunConfirmS: Double = 20.0,
    private val runToWalkConfirmS: Double = 30.0,
    private val impactPeakThresholdMps2: Double = 16.5,
    private val gpsRunSpeedMps: Double = 2.2,
) {
    var override: ActivityOverride = ActivityOverride.AUTO
        private set

    var detectedActivity: SegmentType = SegmentType.WALK
        private set

    val currentActivity: SegmentType
        get() = when (override) {
            ActivityOverride.FORCE_WALK -> SegmentType.WALK
            ActivityOverride.FORCE_RUN -> SegmentType.RUN
            ActivityOverride.AUTO -> detectedActivity
        }

    /** v5 Part 5 Audit (2, 4, 6): Telemetry & backdating state updated on every [update] call. */
    var lastSignalCount: Int = 0
        private set
    var lastImpactPeakMps2: Double = 0.0
        private set
    var lastCadenceSpm: Double = 0.0
        private set
    var lastFlightGap: Boolean = false
        private set
    var sawImpactSignal: Boolean = false
        private set

    /** True as soon as at least 1 RUN signal is active (used to lift walking stride cap before 20 s switch). */
    val hasAnyRunSignal: Boolean
        get() = lastSignalCount >= 1

    /**
     * Non-zero ONLY on the tick when an automatic `WALK->RUN` (20 s) or `RUN->WALK` (30 s) switch occurs,
     * indicating how far back (seconds) the new segment boundary should be backdated.
     */
    var lastTransitionBackdateS: Double = 0.0
        private set

    private var sustainedRunS: Double = 0.0
    private var sustainedWalkS: Double = 0.0

    fun setOverride(newOverride: ActivityOverride) {
        override = newOverride
        lastTransitionBackdateS = 0.0
        if (newOverride == ActivityOverride.FORCE_RUN) {
            detectedActivity = SegmentType.RUN
            sustainedRunS = walkToRunConfirmS
            sustainedWalkS = 0.0
        } else if (newOverride == ActivityOverride.FORCE_WALK) {
            detectedActivity = SegmentType.WALK
            sustainedWalkS = runToWalkConfirmS
            sustainedRunS = 0.0
        }
    }

    fun reset() {
        override = ActivityOverride.AUTO
        detectedActivity = SegmentType.WALK
        sustainedRunS = 0.0
        sustainedWalkS = 0.0
        lastSignalCount = 0
        lastImpactPeakMps2 = 0.0
        lastCadenceSpm = 0.0
        lastFlightGap = false
        sawImpactSignal = false
        lastTransitionBackdateS = 0.0
    }

    fun update(
        dtS: Double,
        cadenceSpm: Double,
        accelPeakMps2: Double,
        hasFlightPhase: Boolean = false,
        gpsSpeedMps: Double? = null,
        isOutdoor: Boolean = true,
        arRunning: Boolean = false,
    ): SegmentType {
        lastTransitionBackdateS = 0.0
        lastCadenceSpm = cadenceSpm
        lastImpactPeakMps2 = accelPeakMps2
        val flight = hasFlightPhase || (cadenceSpm >= 150.0 && accelPeakMps2 >= 14.5)
        lastFlightGap = flight
        if (accelPeakMps2 >= impactPeakThresholdMps2) sawImpactSignal = true

        var signals = 0
        if (cadenceSpm >= cadenceThresholdSpm) signals++
        if (accelPeakMps2 >= impactPeakThresholdMps2) signals++
        if (flight) signals++
        if (isOutdoor && gpsSpeedMps != null && gpsSpeedMps >= gpsRunSpeedMps) signals++
        if (arRunning) signals++
        lastSignalCount = signals

        if (override != ActivityOverride.AUTO) return currentActivity
        if (!enabled) {
            detectedActivity = SegmentType.WALK
            sustainedRunS = 0.0
            sustainedWalkS = 0.0
            return SegmentType.WALK
        }
        if (dtS <= 0.0) return currentActivity

        val isRunTick = signals >= 2

        if (detectedActivity == SegmentType.WALK) {
            if (isRunTick) {
                sustainedRunS += dtS
                if (sustainedRunS >= walkToRunConfirmS) {
                    detectedActivity = SegmentType.RUN
                    lastTransitionBackdateS = sustainedRunS
                    sustainedWalkS = 0.0
                }
            } else {
                sustainedRunS = 0.0
            }
        } else {
            if (!isRunTick) {
                sustainedWalkS += dtS
                if (sustainedWalkS >= runToWalkConfirmS) {
                    detectedActivity = SegmentType.WALK
                    lastTransitionBackdateS = sustainedWalkS
                    sustainedRunS = 0.0
                }
            } else {
                sustainedWalkS = 0.0
            }
        }
        return currentActivity
    }
}

/**
 * v5 Part 5 (3): Separate linear Run Stride Model (`stride = a + b * cadence`, EMA, clamped 0.8..2.0 m).
 * Fallback before calibration: 1.0 m.
 * Updates ONLY on verified segments (>= 20 steps, >= 30 m, accuracy < 15 m).
 */
class RunStrideModel(initial: StrideModelState = StrideModelState()) {
    var state: StrideModelState = initial
        private set

    val validSamples: Int get() = state.samples

    val calibration: Double get() = min(state.samples / FULL_CALIBRATION_SAMPLES, 1.0)

    fun strideFor(cadenceHz: Double): Double {
        val s = state
        if (s.samples < MIN_SAMPLES_FOR_MODEL) return FALLBACK_RUN_STRIDE_M
        val variance = s.meanCadenceSq - s.meanCadence * s.meanCadence
        val raw = if (s.samples >= MIN_SAMPLES_FOR_SLOPE && variance > 0.01) {
            val b = ((s.meanCadenceStride - s.meanCadence * s.meanStride) / variance).coerceIn(0.0, 0.8)
            val a = s.meanStride - b * s.meanCadence
            a + b * cadenceHz
        } else {
            s.meanStride
        }
        return raw.coerceIn(MIN_RUN_STRIDE, MAX_RUN_STRIDE)
    }

    fun calibrateFromVerifiedSegment(
        segmentSteps: Int,
        segmentDistanceM: Double,
        segmentDurationS: Double,
        maxAccuracyM: Float,
    ): Double? {
        if (segmentSteps < 20 || segmentDistanceM < 30.0 || maxAccuracyM >= 15f || segmentDurationS <= 1.0) {
            return null
        }
        val measured = segmentDistanceM / segmentSteps.toDouble()
        if (measured !in 0.6..2.4) return null
        val cadHz = segmentSteps / segmentDurationS
        if (cadHz !in 1.5..4.2) return null
        val clamped = measured.coerceIn(MIN_RUN_STRIDE, MAX_RUN_STRIDE)
        addSample(cadHz, clamped)
        return clamped
    }

    fun addSample(cadenceHz: Double, strideM: Double) {
        val x = cadenceHz
        val y = strideM.coerceIn(MIN_RUN_STRIDE, MAX_RUN_STRIDE)
        val s = state
        val alpha = max(1.0 / (s.samples + 1), EMA_ALPHA)
        fun ema(old: Double, new: Double) = old + alpha * (new - old)
        state = StrideModelState(
            samples = s.samples + 1,
            meanCadence = ema(s.meanCadence, x),
            meanStride = ema(s.meanStride, y),
            meanCadenceSq = ema(s.meanCadenceSq, x * x),
            meanCadenceStride = ema(s.meanCadenceStride, x * y),
        )
    }

    companion object {
        const val MIN_RUN_STRIDE = 0.80
        const val MAX_RUN_STRIDE = 2.00
        const val FALLBACK_RUN_STRIDE_M = 1.00
        const val EMA_ALPHA = 0.10
        const val FULL_CALIBRATION_SAMPLES = 20.0
        const val MIN_SAMPLES_FOR_MODEL = 3
        const val MIN_SAMPLES_FOR_SLOPE = 8
    }
}

/**
 * v5 Part 5 (4): Activity-aware ACSM metabolic calorie calculator for both outdoor and treadmill.
 *
 * - Walking (`activity == WALK` and `speedKmh <= 6.5`): `VO2 = 0.1 * S + 1.8 * S * G + 3.5`
 * - Running (`activity == RUN` or `speedKmh > 6.5`): `VO2 = 0.2 * S + 0.9 * S * G + 3.5`
 * - `kcal/min = VO2 * weightKg / 1000 * 5`, minus resting (`3.5 * weightKg / 1000 * 5`) for active kcal.
 */
object ActivityAcsmCalories {
    const val RESTING_VO2 = 3.5

    /**
     * v5 Part 5 Audit (5): Strictly chooses the ACSM equation by [activity] (`WALK` vs `RUN`),
     * never by a 6.5 km/h speed cutoff, so a fast 7.5 km/h treadmill walk stays on the walking equation.
     */
    fun vo2MlKgMin(speedMps: Double, gradeFraction: Double, activity: SegmentType): Double {
        if (speedMps <= 0.0) return RESTING_VO2
        val sMetersPerMin = speedMps * 60.0
        val g = gradeFraction.coerceIn(-0.15, 0.30)
        return if (activity == SegmentType.RUN) {
            (0.2 * sMetersPerMin + 0.9 * sMetersPerMin * g + RESTING_VO2).coerceAtLeast(RESTING_VO2)
        } else {
            (0.1 * sMetersPerMin + 1.8 * sMetersPerMin * g + RESTING_VO2).coerceAtLeast(RESTING_VO2)
        }
    }

    fun kcalPerMinute(
        speedMps: Double,
        gradeFraction: Double,
        weightKg: Double,
        activity: SegmentType,
    ): TreadmillAcsmCalories.KcalPerMinute {
        val w = weightKg.coerceIn(20.0, 300.0)
        val vo2 = vo2MlKgMin(speedMps, gradeFraction, activity)
        val total = vo2 * w / 1000.0 * 5.0
        val resting = RESTING_VO2 * w / 1000.0 * 5.0
        return TreadmillAcsmCalories.KcalPerMinute(total, (total - resting).coerceAtLeast(0.0))
    }
}

/**
 * v5 Part 5 (1 & 7) + Addon (1 & 2): Tracks contiguous WALK and RUN segments within a single session,
 * merges segments shorter than [minSegmentDurationS] (20 s) into their neighbour, and keeps recovery
 * walks (<= [recoveryWalkLimitS]) inside the surrounding/latest RUN segment with `recoveryTimeS`.
 */
class SessionSegmentTracker(
    startWallMs: Long,
    initialType: SegmentType = SegmentType.WALK,
    var recoveryWalksStayInRun: Boolean = true,
    var recoveryWalkLimitS: Long = DEFAULT_RECOVERY_WALK_LIMIT_S,
    var minSegmentDurationS: Long = DEFAULT_MIN_SEGMENT_DURATION_S,
) {
    companion object {
        const val DEFAULT_MIN_SEGMENT_DURATION_S = 20L
        const val DEFAULT_RECOVERY_WALK_LIMIT_S = 120L
    }

    private data class TickRecord(
        val wallMs: Long,
        val dtS: Double,
        val distanceM: Double,
        val steps: Int,
        val isMoving: Boolean,
    )

    private data class MutableSeg(
        val type: SegmentType,
        var startMs: Long,
        var endMs: Long,
        var distanceM: Double = 0.0,
        var steps: Int = 0,
        var movingTimeS: Double = 0.0,
        var recoveryTimeS: Double = 0.0,
        var recoveryDistanceM: Double = 0.0,
        var manualForced: Boolean = false,
        val recentTicks: ArrayDeque<TickRecord> = ArrayDeque(),
    ) {
        fun durationS(): Double = max((endMs - startMs) / 1000.0, movingTimeS)
    }

    data class SessionActivitySummary(
        val activity: WalkActivity,
        val walkDistanceM: Double,
        val runDistanceM: Double,
        val walkTimeS: Long,
        val runTimeS: Long,
        val segments: List<WalkSegment>,
        /** Run pace in sec/km computed from RUN segments only, excluding recovery time (0.0 if no run). */
        val runPaceSecPerKm: Double = 0.0,
        /** Total recovery walk time (seconds) kept inside RUN segments. */
        val totalRecoveryTimeS: Long = 0L,
    )

    private val list = ArrayList<MutableSeg>().apply {
        add(MutableSeg(type = initialType, startMs = startWallMs, endMs = startWallMs))
    }

    fun onInterval(
        wallMs: Long,
        type: SegmentType,
        dtS: Double,
        distanceDeltaM: Double,
        stepsDelta: Int,
        isMoving: Boolean,
        isManualOverride: Boolean = false,
        backdateS: Double = 0.0,
    ) {
        val cur = list.last()
        if (cur.type != type) {
            if (backdateS > 0.0 && !isManualOverride) {
                val boundaryMs = (wallMs - kotlin.math.round(backdateS * 1000.0).toLong()).coerceAtLeast(cur.startMs)
                val movedTicks = ArrayList<TickRecord>()
                while (cur.recentTicks.isNotEmpty() && cur.recentTicks.last().wallMs > boundaryMs) {
                    val tk = cur.recentTicks.removeLast()
                    movedTicks.add(tk)
                    if (tk.isMoving) {
                        cur.movingTimeS = (cur.movingTimeS - tk.dtS).coerceAtLeast(0.0)
                        cur.distanceM = (cur.distanceM - tk.distanceM).coerceAtLeast(0.0)
                    }
                    cur.steps = (cur.steps - tk.steps).coerceAtLeast(0)
                }
                cur.endMs = boundaryMs
                val newSeg = MutableSeg(
                    type = type,
                    startMs = boundaryMs,
                    endMs = wallMs,
                    manualForced = false,
                )
                for (i in movedTicks.lastIndex downTo 0) {
                    val tk = movedTicks[i]
                    if (tk.isMoving) {
                        newSeg.movingTimeS += tk.dtS
                        newSeg.distanceM += tk.distanceM
                    }
                    newSeg.steps += tk.steps
                    newSeg.recentTicks.addLast(tk)
                }
                list.add(newSeg)
            } else {
                cur.endMs = wallMs
                list.add(
                    MutableSeg(
                        type = type,
                        startMs = wallMs,
                        endMs = wallMs,
                        manualForced = isManualOverride,
                    ),
                )
            }
        } else if (isManualOverride) {
            cur.manualForced = true
        }
        val active = list.last()
        active.endMs = wallMs
        if (isMoving) {
            active.movingTimeS += dtS
            active.distanceM += distanceDeltaM
        }
        active.steps += stepsDelta
        active.recentTicks.addLast(TickRecord(wallMs, dtS, distanceDeltaM, stepsDelta, isMoving))
        // Keep last 45 s of ticks for boundary backdating (max 30 s needed)
        val pruneBeforeMs = wallMs - 45_000L
        while (active.recentTicks.size > 60 && active.recentTicks.first().wallMs < pruneBeforeMs) {
            active.recentTicks.removeFirst()
        }
    }

    private fun coalesceAdjacent(segs: MutableList<MutableSeg>) {
        var i = 0
        while (i < segs.size - 1) {
            val a = segs[i]
            val b = segs[i + 1]
            if (a.type == b.type) {
                a.endMs = max(a.endMs, b.endMs)
                a.distanceM += b.distanceM
                a.steps += b.steps
                a.movingTimeS += b.movingTimeS
                a.recoveryTimeS += b.recoveryTimeS
                a.recoveryDistanceM += b.recoveryDistanceM
                a.manualForced = a.manualForced || b.manualForced
                segs.removeAt(i + 1)
            } else {
                i++
            }
        }
    }

    fun buildSummary(walkId: Long, endWallMs: Long): SessionActivitySummary {
        if (list.isNotEmpty()) list.last().endMs = max(list.last().endMs, endWallMs)

        // Copy non-empty segments so buildSummary is idempotent
        val segs = list.filter { it.movingTimeS >= 1.0 || it.distanceM >= 1.0 || it.steps > 0 }
            .map { it.copy() }
            .toMutableList()
        coalesceAdjacent(segs)

        // Pass 1: Merge any segment shorter than minSegmentDurationS (20 s) into its neighbour
        // (previous if it exists, otherwise next), then re-check after coalescing.
        var mergedAny = true
        while (mergedAny && segs.size > 1) {
            mergedAny = false
            for (i in segs.indices) {
                if (segs[i].durationS() < minSegmentDurationS.toDouble()) {
                    val shortSeg = segs.removeAt(i)
                    val targetIdx = if (i > 0) i - 1 else 0
                    val target = segs[targetIdx]
                    if (i > 0) {
                        target.endMs = max(target.endMs, shortSeg.endMs)
                    } else {
                        target.startMs = minOf(target.startMs, shortSeg.startMs)
                    }
                    target.distanceM += shortSeg.distanceM
                    target.steps += shortSeg.steps
                    target.movingTimeS += shortSeg.movingTimeS
                    target.recoveryTimeS += shortSeg.recoveryTimeS
                    target.recoveryDistanceM += shortSeg.recoveryDistanceM
                    coalesceAdjacent(segs)
                    mergedAny = true
                    break
                }
            }
        }

        // Pass 2: Recovery walks stay part of the run (when enabled and not manually forced)
        if (recoveryWalksStayInRun && segs.size > 1) {
            var absorbed = true
            while (absorbed && segs.size > 1) {
                absorbed = false
                for (i in segs.indices) {
                    val seg = segs[i]
                    if (seg.type != SegmentType.WALK || seg.manualForced) continue
                    val prevIsRun = i > 0 && segs[i - 1].type == SegmentType.RUN
                    val nextIsRun = i + 1 < segs.size && segs[i + 1].type == SegmentType.RUN
                    val isTrailingAfterLatestRun = prevIsRun && i == segs.lastIndex
                    if (prevIsRun && (nextIsRun || isTrailingAfterLatestRun) && seg.durationS() <= recoveryWalkLimitS.toDouble()) {
                        val prevRun = segs[i - 1]
                        prevRun.endMs = max(prevRun.endMs, seg.endMs)
                        prevRun.distanceM += seg.distanceM
                        prevRun.steps += seg.steps
                        prevRun.movingTimeS += seg.movingTimeS
                        prevRun.recoveryTimeS += if (seg.movingTimeS > 0.0) seg.movingTimeS else seg.durationS()
                        prevRun.recoveryDistanceM += seg.distanceM
                        segs.removeAt(i)
                        coalesceAdjacent(segs)
                        absorbed = true
                        break
                    }
                }
            }
        }

        var walkDist = 0.0
        var runDist = 0.0
        var walkS = 0.0
        var runS = 0.0
        var totalPureRunTimeS = 0.0
        var totalPureRunDistM = 0.0
        var totalRecoveryS = 0L

        val finalized = segs.map { s ->
            val recS = kotlin.math.round(s.recoveryTimeS).toLong().coerceAtLeast(0L)
            if (s.type == SegmentType.RUN) {
                runDist += s.distanceM
                runS += s.movingTimeS
                totalRecoveryS += recS
                val pureTimeS = (s.movingTimeS - s.recoveryTimeS).coerceAtLeast(0.0)
                val pureDistM = (s.distanceM - s.recoveryDistanceM).coerceAtLeast(0.0)
                totalPureRunTimeS += pureTimeS
                totalPureRunDistM += pureDistM
                val paceSecPerKm = when {
                    pureDistM >= 10.0 && pureTimeS > 0.0 -> pureTimeS / (pureDistM / 1000.0)
                    s.distanceM >= 10.0 && s.movingTimeS > 0.0 -> s.movingTimeS / (s.distanceM / 1000.0)
                    else -> 0.0
                }
                WalkSegment(
                    walkId = walkId,
                    type = s.type.name,
                    startMs = s.startMs,
                    endMs = s.endMs,
                    distanceM = s.distanceM,
                    steps = s.steps,
                    avgPaceSecPerKm = paceSecPerKm,
                    recoveryTimeS = recS,
                    recoveryDistanceM = s.recoveryDistanceM,
                )
            } else {
                walkDist += s.distanceM
                walkS += s.movingTimeS
                val paceSecPerKm = if (s.distanceM >= 10.0 && s.movingTimeS > 0.0) {
                    s.movingTimeS / (s.distanceM / 1000.0)
                } else {
                    0.0
                }
                WalkSegment(
                    walkId = walkId,
                    type = s.type.name,
                    startMs = s.startMs,
                    endMs = s.endMs,
                    distanceM = s.distanceM,
                    steps = s.steps,
                    avgPaceSecPerKm = paceSecPerKm,
                    recoveryTimeS = 0L,
                )
            }
        }

        val overallRunPaceSecPerKm = if (totalPureRunDistM >= 10.0 && totalPureRunTimeS > 0.0) {
            totalPureRunTimeS / (totalPureRunDistM / 1000.0)
        } else if (runDist >= 10.0 && runS > 0.0) {
            runS / (runDist / 1000.0)
        } else {
            0.0
        }

        val totalDist = walkDist + runDist
        val totalTime = walkS + runS
        val hasWalk = walkS >= 10.0 || (totalDist > 0 && walkDist / totalDist >= 0.15)
        val hasRun = runS >= 10.0 || (totalDist > 0 && runDist / totalDist >= 0.15)
        val activity = when {
            hasRun && hasWalk -> WalkActivity.MIXED
            hasRun -> WalkActivity.RUN
            totalTime > 0 && runS > walkS -> WalkActivity.RUN
            else -> WalkActivity.WALK
        }

        return SessionActivitySummary(
            activity = activity,
            walkDistanceM = walkDist,
            runDistanceM = runDist,
            walkTimeS = walkS.toLong(),
            runTimeS = runS.toLong(),
            segments = finalized,
            runPaceSecPerKm = overallRunPaceSecPerKm,
            totalRecoveryTimeS = totalRecoveryS,
        )
    }
}

/**
 * v5 Part 5 (7): Sliding-window Best Efforts calculator inside RUN segments (1 km, 1 mile, 5 km, 10 km).
 */
object BestEffortCalculator {
    const val DIST_1K_M = 1000.0
    const val DIST_1MI_M = 1609.344
    const val DIST_5K_M = 5000.0
    const val DIST_10K_M = 10000.0

    data class BestEfforts(
        val best1kS: Long? = null,
        val best1MiS: Long? = null,
        val best5kS: Long? = null,
        val best10kS: Long? = null,
    ) {
        val anyReached: Boolean
            get() = best1kS != null || best1MiS != null || best5kS != null || best10kS != null
    }

    data class TimedDistSample(val timeMs: Long, val cumDistanceM: Double)

    /**
     * Computes best continuous 1 km, 1 mile, 5 km, and 10 km windows from smoothed points restricted to RUN segments.
     */
    fun computeFromSmoothedTrack(
        smoothedPoints: List<RtsTrackSmoother.SmoothedPoint>,
        segments: List<WalkSegment>,
    ): BestEfforts {
        if (smoothedPoints.size < 2) return BestEfforts()
        val runSegments = segments.filter { it.segmentType == SegmentType.RUN }
        if (runSegments.isEmpty()) return BestEfforts()

        var best1k: Long? = null
        var best1Mi: Long? = null
        var best5k: Long? = null
        var best10k: Long? = null

        for (seg in runSegments) {
            val segPts = smoothedPoints.filter { it.timeMs in seg.startMs..seg.endMs }
            if (segPts.size < 2) continue
            val samples = ArrayList<TimedDistSample>(segPts.size)
            var cumDist = 0.0
            samples.add(TimedDistSample(segPts.first().timeMs, 0.0))
            for (i in 1 until segPts.size) {
                cumDist += Geo.distanceM(segPts[i - 1].lat, segPts[i - 1].lon, segPts[i].lat, segPts[i].lon)
                samples.add(TimedDistSample(segPts[i].timeMs, cumDist))
            }
            best1k = minNullable(best1k, fastestWindowS(samples, DIST_1K_M))
            best1Mi = minNullable(best1Mi, fastestWindowS(samples, DIST_1MI_M))
            best5k = minNullable(best5k, fastestWindowS(samples, DIST_5K_M))
            best10k = minNullable(best10k, fastestWindowS(samples, DIST_10K_M))
        }

        return BestEfforts(best1k, best1Mi, best5k, best10k)
    }

    fun fastestWindowS(samples: List<TimedDistSample>, targetDistM: Double): Long? {
        if (samples.size < 2 || samples.last().cumDistanceM < targetDistM) return null
        var left = 0
        var bestMs = Long.MAX_VALUE
        for (right in 1 until samples.size) {
            while (left < right && samples[right].cumDistanceM - samples[left].cumDistanceM >= targetDistM) {
                val distSpan = samples[right].cumDistanceM - samples[left].cumDistanceM
                val timeSpanMs = (samples[right].timeMs - samples[left].timeMs).coerceAtLeast(1L)
                // Linear interpolation to exact targetDistM for accuracy
                val exactMs = ((timeSpanMs.toDouble() * targetDistM) / distSpan).toLong()
                if (exactMs < bestMs) bestMs = exactMs
                left++
            }
        }
        return if (bestMs == Long.MAX_VALUE) null else (bestMs / 1000L).coerceAtLeast(1L)
    }

    private fun minNullable(a: Long?, b: Long?): Long? = when {
        a == null -> b
        b == null -> a
        else -> minOf(a, b)
    }
}

/**
 * v5 Part 5 (8): Combined History/Stats filter (`All / Walk / Run / Treadmill`) and separate Run Records.
 */
enum class ActivityModeFilter(val label: String) {
    ALL("All"),
    WALK("Walk"),
    RUN("Run"),
    TREADMILL("Treadmill"),
}

data class RunRecords(
    val best1kS: Long?,
    val best1MiS: Long?,
    val best5kS: Long?,
    val best10kS: Long?,
    val longestRunWalk: Walk?,
    val fastestAvgRunWalk: Walk?,
)

object RunStatsRules {
    fun filterWalks(walks: List<Walk>, filter: ActivityModeFilter): List<Walk> = when (filter) {
        ActivityModeFilter.ALL -> walks
        ActivityModeFilter.WALK -> walks.filter { !it.isTreadmill && it.walkActivity == WalkActivity.WALK }
        ActivityModeFilter.RUN -> walks.filter { it.isRunOrMixed }
        ActivityModeFilter.TREADMILL -> walks.filter { it.isTreadmill }
    }

    /** Walk "fastest walk" excludes RUN and MIXED sessions (and treadmill / suspect). */
    fun walkOnlyForWalkRecords(walks: List<Walk>): List<Walk> =
        walks.filter { !it.isSuspect && !it.isTreadmill && it.walkActivity == WalkActivity.WALK }

    fun runRecords(walks: List<Walk>): RunRecords {
        val runs = walks.filter { !it.isSuspect && it.isRunOrMixed }
        return RunRecords(
            best1kS = runs.mapNotNull { it.best1kS }.minOrNull(),
            best1MiS = runs.mapNotNull { it.best1MiS }.minOrNull(),
            best5kS = runs.mapNotNull { it.best5kS }.minOrNull(),
            best10kS = runs.mapNotNull { it.best10kS }.minOrNull(),
            longestRunWalk = runs.maxByOrNull { if (it.runDistanceM > 0.0) it.runDistanceM else it.distanceM },
            fastestAvgRunWalk = runs.filter { it.distanceM >= 100.0 && it.movingTimeS >= 10L }.maxByOrNull { it.avgSpeed },
        )
    }
}
