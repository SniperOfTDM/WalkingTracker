package com.you.walkingtracker.tracking

private const val NS_PER_S = 1_000_000_000L

/**
 * Task 3: Pace target vibration monitor (pure Kotlin, unit-testable).
 *
 * - If enabled and fused speed stays below [targetSpeedMps] for [belowDurationNs] (10 s)
 *   while RECORDING (not paused), returns `true` to trigger a gentle vibration.
 * - Rate-limited to at most once every [cooldownNs] (60 s).
 */
class PaceTargetMonitor(
    var enabled: Boolean = false,
    var targetSpeedMps: Double = 1.25,
    private val belowDurationNs: Long = 10 * NS_PER_S,
    private val cooldownNs: Long = 60 * NS_PER_S,
) {
    private var belowSinceNs: Long? = null
    private var lastAlertNs: Long? = null

    /** Returns true if the service should vibrate on this tick. */
    fun update(nowNs: Long, isRecordingAndNotPaused: Boolean, currentSpeedMps: Double): Boolean {
        if (!enabled || !isRecordingAndNotPaused || targetSpeedMps <= 0.0) {
            belowSinceNs = null
            return false
        }
        if (currentSpeedMps >= targetSpeedMps) {
            belowSinceNs = null
            return false
        }
        val since = belowSinceNs ?: nowNs.also { belowSinceNs = it }
        if (nowNs - since < belowDurationNs) return false

        val last = lastAlertNs
        if (last != null && nowNs - last < cooldownNs) return false

        lastAlertNs = nowNs
        belowSinceNs = nowNs // reset 10 s window after firing
        return true
    }

    fun reset() {
        belowSinceNs = null
        lastAlertNs = null
    }
}
