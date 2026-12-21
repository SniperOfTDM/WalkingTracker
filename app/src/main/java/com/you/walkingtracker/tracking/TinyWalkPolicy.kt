package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.Walk

/**
 * Task 0.1: Tiny walk discard rule (pure Kotlin, unit-testable).
 *
 * - Thresholds as constants: [MIN_DISTANCE_M] = 30.0 m, [MIN_DURATION_S] = 120L (2 minutes).
 * - Auto-discards a finished walk if `distanceM < 30 m AND durationS < 120 s`.
 * - Never discards a walk started manually that ran >= 2 minutes (and any walk with
 *   distance >= 30 m or duration >= 2 minutes is kept).
 */
object TinyWalkPolicy {
    const val MIN_DISTANCE_M: Double = 30.0
    const val MIN_DURATION_S: Long = 120L

    fun shouldDiscard(
        distanceM: Double,
        durationS: Long,
        isManualStart: Boolean,
        discardEnabled: Boolean = true,
    ): Boolean {
        if (!discardEnabled) return false
        if (isManualStart && durationS >= MIN_DURATION_S) return false
        return distanceM < MIN_DISTANCE_M && durationS < MIN_DURATION_S
    }

    fun isTinyWalk(walk: Walk): Boolean =
        shouldDiscard(
            distanceM = walk.distanceM,
            durationS = walk.totalDurationS,
            isManualStart = walk.isManualStart,
            discardEnabled = true,
        )
}
