package com.you.walkingtracker.tracking

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Pure Kotlin speed fusion. No Android dependencies so it can be unit-tested on the JVM.
 *
 * All timestamps are nanoseconds on the elapsed-realtime clock: Location.elapsedRealtimeNanos
 * and SensorEvent.timestamp share that time base.
 */

private const val NS_PER_S = 1_000_000_000L

/** One GPS/fused-provider fix as seen by the speed filter. */
data class GpsSample(
    val timeNs: Long,
    val accuracyM: Float,
    val hasSpeed: Boolean,
    val speedMps: Float,
    val hasSpeedAccuracy: Boolean,
    val speedAccuracyMps: Float,
)

enum class Source { GPS, STEP, ZERO }

enum class MeasurementResult {
    ACCEPTED,
    REJECTED_GATE,

    /** Fix had no Doppler speed (+accuracy), e.g. Wi-Fi/cell. Used for the route only. */
    IGNORED_NO_DOPPLER,

    /** Too many consecutive gate rejections: filter re-initialised on the measurement. */
    RESET,

    /** v5 Part 1 (3): Walk-mode speed > 4.5 m/s discarded as outlier (not clamped). */
    REJECTED_OUTLIER,

    /** v5 Part 1 (3): GPS speed > 2.5 m/s with cadence < 60 spm rejected as GPS jitter. */
    REJECTED_STEP_CORROBORATION,
}

/** 1D Kalman filter whose state is speed (m/s). */
class SpeedKalman(
    private val q: Double = 0.10,
    initialVariance: Double = 1.0,
    var sanityCapMps: Double = 6.0,
    private val gateSigmas: Double = 3.0,
) {
    var speed: Double = 0.0
        private set
    var variance: Double = initialVariance
        private set
    var lastTimeNs: Long? = null
        private set

    /** v unchanged, P += Q*dt. Out-of-order (older) timestamps don't move the clock back. */
    fun predict(timeNs: Long) {
        val last = lastTimeNs
        if (last == null) {
            lastTimeNs = timeNs
            return
        }
        if (timeNs > last) {
            variance += q * (timeNs - last).toDouble() / NS_PER_S
            lastTimeNs = timeNs
        }
    }

    /** Returns false if the innovation gate rejected the measurement. */
    fun update(z: Double, r: Double, timeNs: Long): Boolean {
        predict(timeNs)
        val zc = z.coerceIn(0.0, sanityCapMps)
        val innovation = zc - speed
        val s = variance + r
        if (innovation * innovation > gateSigmas * gateSigmas * s) return false
        val k = variance / s
        val speed = (speed + k * innovation).coerceIn(0.0, sanityCapMps)
        this.speed = speed
        variance = (1 - k) * variance
        return true
    }

    /** v5 Part 1 (3): Zero-Velocity Update (ZUPT) immediately zeroes speed when no steps for 3 s & low accel variance. */
    fun forceZeroVelocity(timeNs: Long) {
        speed = 0.0
        variance = 0.02
        lastTimeNs = max(lastTimeNs ?: timeNs, timeNs)
    }

    fun reset(z: Double, r: Double, timeNs: Long) {
        speed = z.coerceIn(0.0, sanityCapMps)
        variance = r
        lastTimeNs = max(lastTimeNs ?: timeNs, timeNs)
    }

    fun innovationSigma(r: Double): Double = sqrt(variance + r)
}

/**
 * Cadence from TYPE_STEP_DETECTOR event timestamps (never arrival time: some ROMs batch
 * events 5-15 s late with the screen off, but the timestamps are still correct).
 */
class CadenceTracker(
    private val windowNs: Long = 5 * NS_PER_S,
    private val historyNs: Long = 30 * NS_PER_S,
) {
    private val stamps = ArrayDeque<Long>()

    val lastStepNs: Long? get() = stamps.lastOrNull()

    fun onStep(timestampNs: Long) {
        if (stamps.isEmpty() || timestampNs > stamps.last()) {
            stamps.addLast(timestampNs)
        } else if (timestampNs !in stamps) {
            // Rare out-of-order delivery: insert sorted.
            val idx = stamps.indexOfFirst { it > timestampNs }
            stamps.add(if (idx < 0) stamps.size else idx, timestampNs)
        }
        val newest = stamps.last()
        while (stamps.isNotEmpty() && stamps.first() < newest - historyNs) stamps.removeFirst()
    }

    private fun window(endNs: Long): List<Long> = stamps.filter { it in (endNs - windowNs)..endNs }

    /** Number of step events inside the 5 s window ending at [atNs]. */
    fun stepsInWindow(atNs: Long): Int = window(atNs).size

    /** Number of step events inside a custom [spanNs] window ending at [atNs]. */
    fun stepsInCustomWindow(atNs: Long, spanNs: Long): Int =
        stamps.count { it in (atNs - spanNs)..atNs }

    /** Steps per second in the 5 s window ending at the newest step. */
    fun cadenceHz(): Double {
        val end = lastStepNs ?: return 0.0
        return cadenceOf(window(end))
    }

    /** Cadence in the 5 s window ending at [atNs]. */
    fun cadenceAt(atNs: Long): Double = cadenceOf(window(atNs))

    /** True if steps covered the 5 s before [atNs] with a regular rhythm. */
    fun isSteady(atNs: Long): Boolean {
        val w = window(atNs)
        if (w.size < 6) return false
        val span = w.last() - w.first()
        if (span < 3_500_000_000L) return false
        if (atNs - w.last() > NS_PER_S) return false
        val intervals = w.zipWithNext { a, b -> (b - a).toDouble() }
        val mean = intervals.average()
        if (mean <= 0) return false
        val sd = sqrt(intervals.sumOf { (it - mean) * (it - mean) } / intervals.size)
        return sd / mean < 0.20
    }

    fun clear() = stamps.clear()

    private fun cadenceOf(w: List<Long>): Double {
        if (w.size < 2) return 0.0
        val span = (w.last() - w.first()).toDouble() / NS_PER_S
        if (span <= 0.0) return 0.0
        if (w.size == 2 && span > 2.0) return 0.0
        return ((w.size - 1) / span).coerceAtMost(4.0)
    }
}

/** EMA moments of the linear stride model, persisted between runs. */
data class StrideModelState(
    val samples: Int = 0,
    val meanCadence: Double = 0.0,
    val meanStride: Double = 0.0,
    val meanCadenceSq: Double = 0.0,
    val meanCadenceStride: Double = 0.0,
)

/**
 * stride = a + b * cadence, fitted by exponentially-weighted least squares (bounded memory,
 * not an unbounded average). Stride is always clamped to 0.45..1.15 m.
 */
class StrideModel(initial: StrideModelState = StrideModelState()) {
    var state: StrideModelState = initial
        private set

    val validSamples: Int get() = state.samples

    /** 0 = uncalibrated, 1 = fully calibrated (~30 samples). */
    val calibration: Double get() = min(state.samples / FULL_CALIBRATION_SAMPLES, 1.0)

    val coefficients: Pair<Double, Double>
        get() {
            val s = state
            if (s.samples < MIN_SAMPLES_FOR_MODEL) return DEFAULT_A to DEFAULT_B
            val variance = s.meanCadenceSq - s.meanCadence * s.meanCadence
            if (s.samples >= MIN_SAMPLES_FOR_SLOPE && variance > 0.01) {
                val b = ((s.meanCadenceStride - s.meanCadence * s.meanStride) / variance).coerceIn(0.0, 0.6)
                return (s.meanStride - b * s.meanCadence) to b
            }
            return s.meanStride to 0.0
        }

    fun strideFor(cadenceHz: Double): Double {
        val (a, b) = coefficients
        return (a + b * cadenceHz).coerceIn(MIN_STRIDE, MAX_STRIDE)
    }

    fun addSample(cadenceHz: Double, strideM: Double) {
        val x = cadenceHz
        val y = strideM.coerceIn(MIN_STRIDE, MAX_STRIDE)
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
        const val MIN_STRIDE = 0.45
        const val MAX_STRIDE = 1.15
        const val DEFAULT_A = 0.25
        const val DEFAULT_B = 0.27 // ~0.74 m at 1.8 steps/s
        const val EMA_ALPHA = 0.05
        const val FULL_CALIBRATION_SAMPLES = 30.0
        const val MIN_SAMPLES_FOR_MODEL = 5
        const val MIN_SAMPLES_FOR_SLOPE = 10
    }
}

/** A stride calibration sample produced by the fusion. */
data class CalibrationSample(val timeNs: Long, val cadenceHz: Double, val speedMps: Double, val strideM: Double)

data class TickResult(val applied: Source?, val result: MeasurementResult?, val calibrations: List<CalibrationSample>)

/**
 * Fuses GPS Doppler speed and step-derived speed (stride * cadence) in a 1D Kalman filter.
 * Measurements are applied asynchronously, whenever each arrives.
 */
class SpeedFusion(
    val strideModel: StrideModel = StrideModel(),
    val config: Config = Config(),
) {
    data class Config(
        val q: Double = 0.10,
        val minGpsSigma: Double = 0.15,
        val rStepUncalibrated: Double = 0.20,
        val rStepCalibrated: Double = 0.032,
        /** Zero-speed pseudo measurement; loose enough to pass the gate and decay smoothly. */
        val rZero: Double = 0.25,
        val noStepTimeoutNs: Long = 5 * NS_PER_S,
        val gpsStoppedSpeed: Double = 0.5,
        val gpsAgreeMaxAgeNs: Long = 3 * NS_PER_S,
        val gpsUnavailableAfterNs: Long = 5 * NS_PER_S,
        val maxConsecutiveRejects: Int = 3,
        val calibMaxAccuracyM: Float = 10f,
        val calibMaxSpeedAccuracy: Float = 0.5f,
        val calibMinSpeed: Double = 0.7,
        val calibMaxSpeed: Double = 3.0,
        val calibMinIntervalNs: Long = 3 * NS_PER_S,
        val calibPendingMaxAgeNs: Long = 20 * NS_PER_S,
        /** Task 0c: Vehicle Test Mode raises sanity cap to 60 m/s and ignores step cadence. */
        val vehicleTestMode: Boolean = false,
        val sanityCapMps: Double = if (vehicleTestMode) 60.0 else 6.0,
        val initialVariance: Double = if (vehicleTestMode) 100.0 else 1.0,
        /**
         * v5 Part 1 (3 & 5): Strict walk-mode distance/speed gates:
         * - Walk-mode outlier cap = 4.5 m/s (discarded, not clamped).
         * - Step corroboration: GPS speed > 2.5 m/s with cadence < 60 spm (1.0 Hz) is rejected as jitter.
         * - Zero-velocity update (ZUPT): no steps for 3 s + low accelerometer variance (< 0.15) zeroes speed immediately.
         * - Calibration protection: requires >= 20 steps, >= 15 m segment distance, and accuracy < 15 m.
         */
        val v5StrictGates: Boolean = false,
        val walkModeOutlierCapMps: Double = 4.5,
        val runModeOutlierCapMps: Double = 9.0,
        val corroborationSpeedMps: Double = 2.5,
        val corroborationMinCadenceHz: Double = 1.0, // 60 spm
        val zuptNoStepNs: Long = 3 * NS_PER_S,
        val zuptMaxAccelVariance: Double = 0.15,
    )

    val filter = SpeedKalman(q = config.q, initialVariance = config.initialVariance, sanityCapMps = config.sanityCapMps)
    val cadence = CadenceTracker()
    val runStrideModel = RunStrideModel()

    /** v5 Part 5 (3): True when active activity is RUN (raises speed cap to 9.0 m/s and uses runStrideModel). */
    var isRunning: Boolean = false
        set(value) {
            field = value
            if (!config.vehicleTestMode) {
                filter.sanityCapMps = if (value) config.runModeOutlierCapMps else config.sanityCapMps
            }
        }

    private val rejects = mutableMapOf(Source.GPS to 0, Source.STEP to 0, Source.ZERO to 0)
    private var lastDopplerNs: Long? = null
    var lastGpsDopplerSpeedMps: Double? = null
        private set
    private var lastDopplerSpeed: Double = 0.0
    private var lastCalibrationNs: Long = Long.MIN_VALUE / 2
    private val pendingCalibration = ArrayDeque<GpsSample>()
    var latestAccelVarianceMps2: Double = 0.0

    val speedMps: Double get() = filter.speed

    /** v5 Part 1 (3): MOVING = fused speed >= 0.5 m/s AND >= 3 steps in the last 5 s (or vehicleTestMode). */
    fun isMovingAt(nowNs: Long): Boolean {
        if (config.vehicleTestMode) return filter.speed >= 0.5
        return filter.speed >= 0.5 && cadence.stepsInWindow(nowNs) >= 3
    }

    fun stepsInLast5s(nowNs: Long): Int = cadence.stepsInWindow(nowNs)

    /** Lerped from 0.20 (uncalibrated) to 0.032 (calibrated) as samples grow 0 -> ~30. */
    val stepR: Double
        get() = config.rStepUncalibrated + (config.rStepCalibrated - config.rStepUncalibrated) * strideModel.calibration

    fun lastDopplerAgeNs(nowNs: Long): Long? = lastDopplerNs?.let { nowNs - it }

    fun gpsAvailable(nowNs: Long): Boolean = lastDopplerAgeNs(nowNs)?.let { it <= config.gpsUnavailableAfterNs } ?: false

    fun stepsRecent(nowNs: Long): Boolean = cadence.lastStepNs?.let { nowNs - it <= config.noStepTimeoutNs } ?: false

    /** Stationary: no steps for 5 s and fused speed near zero. */
    fun isStationary(nowNs: Long): Boolean = !stepsRecent(nowNs) && filter.speed < 0.3

    fun currentCadenceHz(nowNs: Long): Double = if (stepsRecent(nowNs)) cadence.cadenceHz() else 0.0

    fun onStep(timestampNs: Long) {
        if (!config.vehicleTestMode) cadence.onStep(timestampNs)
    }

    /** GPS measurement update. Only fixes with Doppler speed AND speed accuracy are used. */
    fun onGps(s: GpsSample): MeasurementResult {
        if (!s.hasSpeed || !s.hasSpeedAccuracy) return MeasurementResult.IGNORED_NO_DOPPLER
        val spd = s.speedMps.toDouble()
        if (!config.vehicleTestMode && config.v5StrictGates) {
            // v5 Part 1 (3) + Part 5 (3): Speed cap: WALK 4.5 m/s, RUN 9.0 m/s — outliers are discarded, not clamped.
            val cap = if (isRunning) config.runModeOutlierCapMps else config.walkModeOutlierCapMps
            if (spd > cap) {
                return MeasurementResult.REJECTED_OUTLIER
            }
            // v5 Part 1 (3): Step corroboration — GPS speed > 2.5 m/s with cadence < 60 spm (1.0 Hz) is jitter.
            val cadHz = cadence.cadenceAt(s.timeNs).let { if (it > 0.0) it else currentCadenceHz(s.timeNs) }
            if (spd > config.corroborationSpeedMps && cadHz < config.corroborationMinCadenceHz) {
                return MeasurementResult.REJECTED_STEP_CORROBORATION
            }
        }
        lastDopplerNs = s.timeNs
        lastDopplerSpeed = spd
        lastGpsDopplerSpeedMps = spd
        val sigma = max(s.speedAccuracyMps, config.minGpsSigma.toFloat()).toDouble()
        val result = measure(Source.GPS, spd, sigma * sigma, s.timeNs)
        val maxCalibAcc = if (config.v5StrictGates) 15f else config.calibMaxAccuracyM
        if (!config.vehicleTestMode &&
            result == MeasurementResult.ACCEPTED &&
            s.accuracyM < maxCalibAcc &&
            s.speedAccuracyMps < config.calibMaxSpeedAccuracy &&
            s.speedMps > config.calibMinSpeed &&
            s.speedMps < config.calibMaxSpeed
        ) {
            // Evaluated later, once step events covering this fix have arrived (batching).
            pendingCalibration.addLast(s)
        }
        return result
    }

    /** Call about once per second with the current elapsed-realtime clock. */
    fun tick(nowNs: Long): TickResult {
        filter.predict(nowNs)
        if (config.vehicleTestMode) {
            // Vehicle Test Mode: GPS Doppler only, ignore step-cadence updates.
            // Still decay to zero if GPS agrees we stopped (< 0.5 m/s) or has dropped out for > 5 s.
            val dopplerAge = lastDopplerAgeNs(nowNs)
            val gpsAgrees = dopplerAge != null && dopplerAge <= config.gpsAgreeMaxAgeNs && lastDopplerSpeed < config.gpsStoppedSpeed
            val gpsUnavailable = dopplerAge == null || dopplerAge > config.gpsUnavailableAfterNs
            if (gpsAgrees || gpsUnavailable) {
                return TickResult(Source.ZERO, measure(Source.ZERO, 0.0, config.rZero, nowNs), emptyList())
            }
            return TickResult(null, null, emptyList())
        }
        val calibrations = evaluateCalibration(nowNs)
        val lastStep = cadence.lastStepNs

        if (lastStep != null && nowNs - lastStep <= config.noStepTimeoutNs) {
            val c = cadence.cadenceHz()
            if (c > 0.0) {
                val stride = if (isRunning) runStrideModel.strideFor(c) else strideModel.strideFor(c)
                val z = stride * c
                return TickResult(Source.STEP, measure(Source.STEP, z, stepR, nowNs), calibrations)
            }
            return TickResult(null, null, calibrations)
        }

        // v5 Part 1 (3): Zero-velocity update (ZUPT): no steps for 3 s and low accelerometer variance -> speed = 0 immediately.
        if (config.v5StrictGates) {
            val noStepsFor3s = lastStep == null || (nowNs - lastStep >= config.zuptNoStepNs)
            if (noStepsFor3s && latestAccelVarianceMps2 <= config.zuptMaxAccelVariance) {
                filter.forceZeroVelocity(nowNs)
                return TickResult(Source.ZERO, MeasurementResult.ACCEPTED, calibrations)
            }
        }
        // No steps for 5 s: decay to zero if GPS agrees (slow) or is unavailable.
        val dopplerAge = lastDopplerAgeNs(nowNs)
        val gpsAgrees = dopplerAge != null && dopplerAge <= config.gpsAgreeMaxAgeNs && lastDopplerSpeed < config.gpsStoppedSpeed
        val gpsUnavailable = dopplerAge == null || dopplerAge > config.gpsUnavailableAfterNs
        if (gpsAgrees || gpsUnavailable) {
            return TickResult(Source.ZERO, measure(Source.ZERO, 0.0, config.rZero, nowNs), calibrations)
        }
        return TickResult(null, null, calibrations)
    }

    private fun measure(source: Source, z: Double, r: Double, timeNs: Long): MeasurementResult {
        if (filter.update(z, r, timeNs)) {
            rejects[source] = 0
            return MeasurementResult.ACCEPTED
        }
        val n = (rejects[source] ?: 0) + 1
        if (n >= config.maxConsecutiveRejects) {
            // The filter is stuck on a stale belief (e.g. got into a car). Re-initialise.
            filter.reset(z, r, timeNs)
            rejects[source] = 0
            return MeasurementResult.RESET
        }
        rejects[source] = n
        return MeasurementResult.REJECTED_GATE
    }

    private fun evaluateCalibration(nowNs: Long): List<CalibrationSample> {
        if (pendingCalibration.isEmpty()) return emptyList()
        val out = ArrayList<CalibrationSample>(1)
        val lastStep = cadence.lastStepNs
        val it = pendingCalibration.iterator()
        while (it.hasNext()) {
            val s = it.next()
            when {
                nowNs - s.timeNs > config.calibPendingMaxAgeNs -> it.remove()
                lastStep != null && lastStep >= s.timeNs -> {
                    it.remove()
                    val passesV5SegmentGate = if (config.v5StrictGates) {
                        // v5 Part 1 (5): >= 20 steps in 15 s window, >= 15 m distance, and accuracy < 15 m
                        val steps15s = cadence.stepsInCustomWindow(s.timeNs, 15 * NS_PER_S)
                        val estDist15s = s.speedMps * 12.0
                        s.accuracyM < 15f && steps15s >= 20 && estDist15s >= 15.0
                    } else {
                        true
                    }
                    if (passesV5SegmentGate &&
                        s.timeNs - lastCalibrationNs >= config.calibMinIntervalNs &&
                        cadence.isSteady(s.timeNs)
                    ) {
                        val c = cadence.cadenceAt(s.timeNs)
                        if (c > 0.0) {
                            val stride = (s.speedMps / c).coerceIn(StrideModel.MIN_STRIDE, StrideModel.MAX_STRIDE)
                            strideModel.addSample(c, stride)
                            lastCalibrationNs = s.timeNs
                            out += CalibrationSample(s.timeNs, c, s.speedMps.toDouble(), stride)
                        }
                    }
                }
            }
        }
        return out
    }

    /**
     * v5 Part 1 (5): Explicit segment-level stride calibration protection gate.
     * Updates [strideModel] ONLY when the segment has `>= 20 steps`, `>= 15 m` distance,
     * `maxAccuracyM < 15 m`, and distance-per-step in `0.3..1.6 m`.
     */
    fun calibrateFromVerifiedSegment(
        timeNs: Long,
        segmentSteps: Int,
        segmentDistanceM: Double,
        segmentDurationS: Double,
        maxAccuracyM: Float,
    ): CalibrationSample? {
        if (config.vehicleTestMode) return null
        if (segmentSteps < 20 || segmentDistanceM < 15.0 || maxAccuracyM >= 15f || segmentDurationS <= 1.0) {
            return null
        }
        val rawStride = segmentDistanceM / segmentSteps
        if (rawStride !in 0.3..1.6) return null
        val cadenceHz = segmentSteps / segmentDurationS
        if (cadenceHz !in 0.8..3.7) return null
        val clampedStride = rawStride.coerceIn(StrideModel.MIN_STRIDE, StrideModel.MAX_STRIDE)
        strideModel.addSample(cadenceHz, clampedStride)
        lastCalibrationNs = timeNs
        return CalibrationSample(timeNs, cadenceHz, segmentDistanceM / segmentDurationS, clampedStride)
    }
}
