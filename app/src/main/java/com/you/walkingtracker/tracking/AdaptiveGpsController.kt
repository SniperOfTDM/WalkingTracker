package com.you.walkingtracker.tracking

private const val NS_PER_S = 1_000_000_000L

/**
 * Task 4: Adaptive GPS interval controller (pure Kotlin, unit-testable).
 *
 * - Default active interval: 1_000 ms (1 s).
 * - If fused speed is steady (filter variance <= [steadyMaxVariance] and speed sample spread
 *   low) for 30 s, drops location interval to 3_000 ms (3 s).
 * - If cadence changes by more than 15% from the steady baseline cadence, immediately returns
 *   to 1_000 ms (1 s).
 * - When PAUSED (manual or auto-paused), uses 10_000 ms (10 s).
 * - When disabled in Settings (`enabled = false`), always returns 1_000 ms (or 10_000 ms when paused).
 */
class AdaptiveGpsController(
    var enabled: Boolean = true,
    private val steadyDurationNs: Long = 30 * NS_PER_S,
    private val steadyMaxVariance: Double = 0.22,
    private val cadenceChangeRatio: Double = 0.15,
) {
    companion object {
        const val INTERVAL_FAST_MS = 1_000L
        const val INTERVAL_STEADY_MS = 3_000L
        const val INTERVAL_PAUSED_MS = 10_000L
    }

    var currentIntervalMs: Long = INTERVAL_FAST_MS
        private set

    private var steadySinceNs: Long? = null
    private var referenceCadenceHz: Double = 0.0
    private var referenceSpeedMps: Double = 0.0

    fun update(
        nowNs: Long,
        isPaused: Boolean,
        speedMps: Double,
        speedVariance: Double,
        cadenceHz: Double,
    ): Long {
        if (isPaused) {
            steadySinceNs = null
            currentIntervalMs = INTERVAL_PAUSED_MS
            return currentIntervalMs
        }
        if (!enabled) {
            steadySinceNs = null
            currentIntervalMs = INTERVAL_FAST_MS
            return currentIntervalMs
        }

        // Check if cadence changed by > 15% from baseline while in steady (3 s) mode or candidate
        if (referenceCadenceHz > 0.3 && cadenceHz > 0.0) {
            val relDiff = kotlin.math.abs(cadenceHz - referenceCadenceHz) / referenceCadenceHz
            if (relDiff > cadenceChangeRatio) {
                steadySinceNs = null
                referenceCadenceHz = cadenceHz
                referenceSpeedMps = speedMps
                currentIntervalMs = INTERVAL_FAST_MS
                return currentIntervalMs
            }
        }

        val isSpeedSteady = speedMps >= 0.6 &&
            speedVariance <= steadyMaxVariance &&
            (steadySinceNs == null || kotlin.math.abs(speedMps - referenceSpeedMps) <= 0.35)

        if (isSpeedSteady) {
            val since = steadySinceNs
            if (since == null) {
                steadySinceNs = nowNs
                referenceCadenceHz = cadenceHz
                referenceSpeedMps = speedMps
                currentIntervalMs = INTERVAL_FAST_MS
            } else if (nowNs - since >= steadyDurationNs) {
                currentIntervalMs = INTERVAL_STEADY_MS
            }
        } else {
            steadySinceNs = null
            currentIntervalMs = INTERVAL_FAST_MS
        }
        return currentIntervalMs
    }
}
