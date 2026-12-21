package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.util.Formatters
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * v5 Part 2 (4): Live Km / Mile Split Tracker.
 *
 * Fires once each time cumulative walk distance crosses a full `splitDistanceM` boundary
 * (1000.0 m for metric, 1609.344 m for imperial).
 */
data class LiveSplitEvent(
    val splitNumber: Int,
    val splitDistanceM: Double,
    val splitDurationS: Long,
    val cumulativeDistanceM: Double,
    val cumulativeMovingTimeS: Long,
) {
    val speedMps: Double
        get() = if (splitDurationS > 0L) splitDistanceM / splitDurationS.toDouble() else 0.0

    fun formatBanner(units: Units): String {
        val unitLabel = if (units == Units.METRIC) "km" else "mi"
        return "$unitLabel #$splitNumber · ${Formatters.duration(splitDurationS)} (${Formatters.pace(speedMps, units)})"
    }
}

class LiveSplitTracker(
    private val splitUnitDistanceM: Double = 1000.0,
) {
    private var nextSplitNumber = 1
    private var lastSplitDistanceM = 0.0
    private var lastSplitMovingTimeS = 0L
    private val _completedSplits = ArrayList<LiveSplitEvent>()

    val completedSplits: List<LiveSplitEvent>
        get() = _completedSplits.toList()

    fun update(cumulativeDistanceM: Double, cumulativeMovingTimeS: Long): LiveSplitEvent? {
        val targetDistM = nextSplitNumber * splitUnitDistanceM
        if (cumulativeDistanceM < targetDistM) return null

        val splitDist = (cumulativeDistanceM - lastSplitDistanceM).coerceAtLeast(splitUnitDistanceM)
        val splitDurS = (cumulativeMovingTimeS - lastSplitMovingTimeS).coerceAtLeast(1L)
        val ev = LiveSplitEvent(
            splitNumber = nextSplitNumber,
            splitDistanceM = splitDist,
            splitDurationS = splitDurS,
            cumulativeDistanceM = cumulativeDistanceM,
            cumulativeMovingTimeS = cumulativeMovingTimeS,
        )
        _completedSplits.add(ev)
        nextSplitNumber++
        lastSplitDistanceM = cumulativeDistanceM
        lastSplitMovingTimeS = cumulativeMovingTimeS
        return ev
    }
}

/**
 * v5 Part 2 (7): Live Record Celebration Detector.
 *
 * Detects breaking a personal best mid-walk (excluding suspect walks):
 * 1. **Fastest sustained km** (or mile split)
 * 2. **Longest distance** (requires prior best >= 500 m)
 * 3. **Longest time** (requires prior best >= 600 s = 10 min)
 *
 * Fires **at most once per record type per walk**.
 */
enum class LiveRecordType(val title: String) {
    FASTEST_KM("Fastest 1 km"),
    LONGEST_DISTANCE("Longest Walk Distance"),
    LONGEST_TIME("Longest Walk Time"),
}

data class LiveRecordEvent(
    val type: LiveRecordType,
    val description: String,
)

class LiveRecordDetector(
    priorCleanWalks: List<Walk>,
    priorBestKmSplitS: Long? = null,
    private val minDistanceBaselineM: Double = 500.0,
    private val minTimeBaselineS: Long = 600L,
) {
    private val cleanHistory = priorCleanWalks.filter { !it.isSuspect && it.distanceM >= 50.0 && it.movingTimeS > 0 }

    val baselineLongestDistanceM: Double? = cleanHistory
        .maxOfOrNull { it.distanceM }
        ?.takeIf { it >= minDistanceBaselineM }

    val baselineLongestTimeS: Long? = cleanHistory
        .maxOfOrNull { it.movingTimeS }
        ?.takeIf { it >= minTimeBaselineS }

    val baselineFastestKmS: Long? = priorBestKmSplitS ?: cleanHistory
        .filter { it.distanceM >= 1000.0 && it.avgSpeed > 0.2 }
        .minOfOrNull { (1000.0 / it.avgSpeed).roundToLong() }
        ?.takeIf { it in 180L..3600L }

    private val triggeredTypes = HashSet<LiveRecordType>()
    private val _brokenRecords = ArrayList<LiveRecordEvent>()

    val brokenRecords: List<LiveRecordEvent>
        get() = _brokenRecords.toList()

    fun checkProgress(
        currentDistanceM: Double,
        currentMovingTimeS: Long,
        latestKmSplitS: Long? = null,
        units: Units = Units.METRIC,
    ): LiveRecordEvent? {
        // 1. Check fastest sustained km split
        if (latestKmSplitS != null &&
            baselineFastestKmS != null &&
            latestKmSplitS < baselineFastestKmS &&
            LiveRecordType.FASTEST_KM !in triggeredTypes
        ) {
            triggeredTypes.add(LiveRecordType.FASTEST_KM)
            val ev = LiveRecordEvent(
                type = LiveRecordType.FASTEST_KM,
                description = "🏆 New Record: Fastest km (${Formatters.duration(latestKmSplitS)})!",
            )
            _brokenRecords.add(ev)
            return ev
        }

        // 2. Check longest walk distance
        if (baselineLongestDistanceM != null &&
            currentDistanceM > baselineLongestDistanceM &&
            LiveRecordType.LONGEST_DISTANCE !in triggeredTypes
        ) {
            triggeredTypes.add(LiveRecordType.LONGEST_DISTANCE)
            val ev = LiveRecordEvent(
                type = LiveRecordType.LONGEST_DISTANCE,
                description = "🏆 New Record: Longest walk (${Formatters.distance(currentDistanceM, units)})!",
            )
            _brokenRecords.add(ev)
            return ev
        }

        // 3. Check longest walk time
        if (baselineLongestTimeS != null &&
            currentMovingTimeS > baselineLongestTimeS &&
            LiveRecordType.LONGEST_TIME !in triggeredTypes
        ) {
            triggeredTypes.add(LiveRecordType.LONGEST_TIME)
            val ev = LiveRecordEvent(
                type = LiveRecordType.LONGEST_TIME,
                description = "🏆 New Record: Longest walk time (${Formatters.duration(currentMovingTimeS)})!",
            )
            _brokenRecords.add(ev)
            return ev
        }

        return null
    }
}

/**
 * v5 Part 2 (10): Step Goal Nudge Calculator (18:00 silent notification when steps < 60% of goal).
 */
object StepGoalNudgeCalculator {
    data class NudgeMessage(
        val shouldNudge: Boolean,
        val stepsRemaining: Long,
        val estimatedMinutes: Int,
        val title: String,
        val body: String,
    )

    fun evaluate(
        currentSteps: Long,
        stepGoal: Int,
        thresholdFraction: Double = 0.60,
        cadenceStepsPerMin: Double = 103.5,
    ): NudgeMessage {
        val goal = stepGoal.coerceAtLeast(100)
        val cutoff = (goal * thresholdFraction).toLong()
        if (currentSteps >= cutoff) {
            return NudgeMessage(false, (goal - currentSteps).coerceAtLeast(0L), 0, "", "")
        }
        val remaining = (goal - currentSteps).coerceAtLeast(1L)
        val estMin = (remaining / cadenceStepsPerMin.coerceAtLeast(60.0)).roundToInt().coerceAtLeast(1)
        val formattedRem = String.format(Locale.US, "%,d", remaining)
        val body = "$formattedRem steps left, about $estMin min of walking"
        return NudgeMessage(
            shouldNudge = true,
            stepsRemaining = remaining,
            estimatedMinutes = estMin,
            title = "Evening Step Goal Nudge",
            body = body,
        )
    }
}
