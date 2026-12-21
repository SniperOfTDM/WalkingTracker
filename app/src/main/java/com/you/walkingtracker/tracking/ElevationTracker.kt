package com.you.walkingtracker.tracking

import kotlin.math.pow

private const val NS_PER_S = 1_000_000_000L

/**
 * Pure Kotlin elevation tracker (barometer primary, GPS altitude fallback).
 *
 * - Relative to walk start (`relativeAltitudeM` starts at 0 m, never exposes absolute altitude).
 * - Uses standard barometric formula equivalent to `SensorManager.getAltitude(p0, p)` with a
 *   walk-local reference pressure `referencePressureHpa`.
 * - Smooths input with a 3-5 s moving average + low-pass filter.
 * - Slowly re-baselines the reference pressure when the user is stationary so weather pressure
 *   drift over long periods doesn't invent elevation gain.
 * - Applies a `DEADBAND_M = 2.0` m threshold (constant so it can be tuned to 3.0 m) before
 *   accumulating positive elevation gain.
 * - Floors = `(elevationGainM / METERS_PER_FLOOR).toInt()` with `METERS_PER_FLOOR = 3.0`.
 */
class ElevationTracker(
    private val deadbandM: Double = DEADBAND_M,
    private val windowNs: Long = 4 * NS_PER_S,
    /** Slow weather-drift time constant (~30 min) applied while stationary. */
    private val weatherDriftTauS: Double = 1800.0,
) {
    companion object {
        /** Tunable deadband constant (2.0 m default; change to 3.0 m if desired). */
        const val DEADBAND_M: Double = 2.0
        const val METERS_PER_FLOOR: Double = 3.0

        /**
         * Same barometric equation as `android.hardware.SensorManager.getAltitude(p0, p)`:
         * 44330 * (1 - (p / p0)^(1 / 5.255)). Kept in pure Kotlin so unit tests run on the JVM;
         * the service can pass either pressure via [onPressure] or precomputed altitude.
         */
        fun pressureToAltitudeM(referencePressureHpa: Float, pressureHpa: Float): Double {
            if (referencePressureHpa <= 0f || pressureHpa <= 0f) return 0.0
            return 44330.0 * (1.0 - (pressureHpa.toDouble() / referencePressureHpa.toDouble()).pow(1.0 / 5.255))
        }
    }

    private data class Sample(val timeNs: Long, val relAltM: Double)

    private var hasBarometer = false
    private var referencePressureHpa: Float? = null
    private var initialGpsAltitudeM: Double? = null
    private var lastSampleNs: Long? = null

    private val window = ArrayDeque<Sample>()
    private var smoothedRelAltM: Double? = null
    private var valleyRelAltM: Double? = null
    private var peakRelAltM: Double? = null
    private var climbing: Boolean = false
    private var countedFromCurrentClimbM: Double = 0.0

    var relativeAltitudeM: Float? = null
        private set
    var elevationGainM: Double = 0.0
        private set
    val floors: Int
        get() = (elevationGainM / METERS_PER_FLOOR).toInt()

    /** Feed a TYPE_PRESSURE reading (hPa / millibar). */
    fun onPressure(
        pressureHpa: Float,
        timeNs: Long,
        isStationary: Boolean = false,
        altitudeComputer: (Float, Float) -> Float = { p0, p -> pressureToAltitudeM(p0, p).toFloat() },
    ) {
        if (pressureHpa <= 100f || pressureHpa >= 1200f) return
        hasBarometer = true
        val ref = referencePressureHpa
        if (ref == null) {
            referencePressureHpa = pressureHpa
            lastSampleNs = timeNs
            feedRelativeAltitude(0.0, timeNs, isStationary = false)
            return
        }
        val dtS = lastSampleNs?.let { ((timeNs - it).coerceAtLeast(0L)).toDouble() / NS_PER_S } ?: 0.0
        lastSampleNs = timeNs

        // Slow weather-drift re-baselining when stationary: shifts referencePressure toward
        // current pressure while adjusting anchor so relative altitude does not jump.
        if (isStationary && dtS > 0.0 && dtS < 30.0) {
            val alpha = (dtS / weatherDriftTauS).coerceIn(0.0, 0.01)
            referencePressureHpa = (ref + alpha * (pressureHpa - ref)).toFloat()
        }
        val relAlt = altitudeComputer(referencePressureHpa!!, pressureHpa).toDouble()
        feedRelativeAltitude(relAlt, timeNs, isStationary)
    }

    /** Fallback: feed a GPS altitude reading (only used if no barometer is present). */
    fun onGpsAltitude(altitudeM: Double, accuracyM: Float, timeNs: Long, isStationary: Boolean = false) {
        if (hasBarometer) return
        if (accuracyM > 20f) return
        val base = initialGpsAltitudeM ?: altitudeM.also { initialGpsAltitudeM = it }
        feedRelativeAltitude(altitudeM - base, timeNs, isStationary)
    }

    private fun feedRelativeAltitude(rawRelM: Double, timeNs: Long, isStationary: Boolean) {
        window.addLast(Sample(timeNs, rawRelM))
        while (window.isNotEmpty() && window.first().timeNs < timeNs - windowNs) {
            window.removeFirst()
        }
        val movingAvg = window.sumOf { it.relAltM } / window.size
        val prev = smoothedRelAltM
        val filtered = if (prev == null) movingAvg else prev + 0.35 * (movingAvg - prev)
        smoothedRelAltM = filtered
        relativeAltitudeM = filtered.toFloat()

        val valley = valleyRelAltM
        val peak = peakRelAltM
        if (valley == null || peak == null) {
            valleyRelAltM = filtered
            peakRelAltM = filtered
            return
        }
        if (isStationary) return

        if (!climbing) {
            if (filtered < valley) {
                valleyRelAltM = filtered
                peakRelAltM = filtered
            } else if (filtered - valley >= deadbandM) {
                // Confirmed climb across the deadband: count the full ascent from the valley!
                climbing = true
                peakRelAltM = filtered
                val gain = filtered - valley
                elevationGainM += gain
                countedFromCurrentClimbM = gain
            }
        } else {
            if (filtered > peak) {
                peakRelAltM = filtered
                val totalClimb = filtered - valley
                val additional = totalClimb - countedFromCurrentClimbM
                if (additional > 0.0) {
                    elevationGainM += additional
                    countedFromCurrentClimbM = totalClimb
                }
            } else if (peak - filtered >= deadbandM) {
                // Confirmed descent across the deadband: reset valley to current level
                climbing = false
                valleyRelAltM = filtered
                peakRelAltM = filtered
                countedFromCurrentClimbM = 0.0
            }
        }
    }
}
