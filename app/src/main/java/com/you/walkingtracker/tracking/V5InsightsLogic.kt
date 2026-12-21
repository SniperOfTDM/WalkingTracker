package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlacePairName
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.pow

/**
 * v5 Part 3 (1): Auto-naming from Place Pairs + custom tags (`commute`, `exercise`, `errand`).
 *
 * Rules:
 * - If a custom name exists in `place_pair_name` for `"$originId->$destId"`, use it.
 * - If `origin.id == dest.id` (X -> X): `"Around ${origin.name}"`.
 * - Home -> Okul / Uni: `"Going to school"`
 * - Okul / Uni -> Home: `"Leaving school"`
 * - Okul / Uni -> Gym: `"School to gym"`
 * - Gym -> Okul / Uni: `"Gym to school"`
 * - Home -> Gym: `"Home to gym"`
 * - Gym -> Home: `"Gym to home"`
 * - Any other saved place pair A -> B: `"${origin.name} to ${dest.name}"`
 */
object PlacePairNamer {
    val STANDARD_TAGS = listOf("commute", "exercise", "errand")

    fun pairKey(originId: Long, destId: Long): String = "$originId->$destId"

    fun autoName(
        origin: Place?,
        destination: Place?,
        customPairNames: Map<String, String> = emptyMap(),
    ): String? {
        if (origin == null || destination == null) return null
        val key = pairKey(origin.id, destination.id)
        customPairNames[key]?.takeIf { it.isNotBlank() }?.let { return it }

        if (origin.id == destination.id || origin.name.equals(destination.name, ignoreCase = true)) {
            return "Around ${origin.name}"
        }

        val origIsHome = isHome(origin)
        val destIsHome = isHome(destination)
        val origIsSchool = isSchool(origin)
        val destIsSchool = isSchool(destination)
        val origIsGym = isGym(origin)
        val destIsGym = isGym(destination)

        return when {
            origIsHome && destIsSchool -> "Going to school"
            origIsSchool && destIsHome -> "Leaving school"
            origIsSchool && destIsGym -> "School to gym"
            origIsGym && destIsSchool -> "Gym to school"
            origIsHome && destIsGym -> "Home to gym"
            origIsGym && destIsHome -> "Gym to home"
            else -> "${origin.name} to ${destination.name}"
        }
    }

    fun resolvePairLabel(
        origin: Place?,
        destination: Place?,
        customPairName: String? = null,
    ): String? {
        if (origin == null || destination == null) return null
        if (!customPairName.isNullOrBlank()) return customPairName.trim()
        return autoName(origin, destination)
    }

    /** Suggests default tag (`commute` or `exercise`) when a place pair finishes. */
    fun defaultTagForPair(origin: Place?, destination: Place?): String? {
        if (origin == null || destination == null) return null
        return when {
            origin.id == destination.id -> "exercise"
            isGym(origin) || isGym(destination) -> "exercise"
            isSchool(origin) || isSchool(destination) -> "commute"
            else -> "commute"
        }
    }

    fun defaultTagsForPair(origin: Place?, destination: Place?): List<String> =
        listOfNotNull(defaultTagForPair(origin, destination))

    private fun isHome(p: Place): Boolean =
        p.placeType == PlaceType.Home || p.name.equals("Home", ignoreCase = true) || p.name.equals("Ev", ignoreCase = true)

    private fun isSchool(p: Place): Boolean =
        p.placeType == PlaceType.Uni ||
            p.name.equals("Okul", ignoreCase = true) ||
            p.name.equals("Uni", ignoreCase = true) ||
            p.name.equals("School", ignoreCase = true) ||
            p.name.equals("University", ignoreCase = true)

    private fun isGym(p: Place): Boolean =
        p.placeType == PlaceType.Gym || p.name.equals("Gym", ignoreCase = true) || p.name.equals("Spor", ignoreCase = true)
}

/**
 * v5 Part 3 (7): Grade-Adjusted Pace (GAP) using Minetti's walking energy cost polynomial:
 *   C(g) = 280.5*g^5 - 58.7*g^4 - 76.8*g^3 + 51.9*g^2 + 19.6*g + 2.5
 * where `g` is slope as a fraction (`dh / dd`), clamped to `[-0.15, +0.15]`, and `C(0) = 2.5`.
 *
 * Effective speed = `speed * C(g) / C(0)`, integrated over a smoothed ~20 m distance window.
 */
object GradeAdjustedPace {
    const val C0 = 2.5
    const val MAX_ABS_GRADE = 0.15
    const val WINDOW_DISTANCE_M = 20.0

    fun minettiCost(grade: Double): Double {
        val g = grade.coerceIn(-MAX_ABS_GRADE, MAX_ABS_GRADE)
        return 280.5 * g.pow(5) - 58.7 * g.pow(4) - 76.8 * g.pow(3) + 51.9 * g.pow(2) + 19.6 * g + C0
    }

    fun costMultiplier(grade: Double): Double = minettiCost(grade) / C0

    fun effortMultiplier(grade: Double): Double = costMultiplier(grade)

    fun effectiveSpeedMps(speedMps: Double, grade: Double): Double =
        if (speedMps <= 0.0) 0.0 else speedMps * costMultiplier(grade)

    /**
     * Computes the walk-average Grade-Adjusted effective speed (m/s) across [points] using a
     * smoothed ~20 m window over relative altitude. Falls back to [fallbackAvgSpeedMps] if no
     * altitude samples exist.
     */
    fun computeWalkGapSpeedMps(points: List<TrackPoint>, fallbackAvgSpeedMps: Double): Double {
        val clean = points.filter { !it.isVehicle && it.relAltitude != null }
        if (clean.size < 2) return fallbackAvgSpeedMps

        var totalWeightedEffectiveDistM = 0.0
        var totalTimeS = 0.0

        var windowStartIdx = 0
        var accDistM = 0.0

        for (i in 1 until clean.size) {
            val prev = clean[i - 1]
            val cur = clean[i]
            val d = Geo.distanceM(prev.lat, prev.lon, cur.lat, cur.lon)
            if (d <= 0.1) continue
            accDistM += d

            while (windowStartIdx < i - 1) {
                val nextWindowDist = accDistM - Geo.distanceM(
                    clean[windowStartIdx].lat,
                    clean[windowStartIdx].lon,
                    clean[windowStartIdx + 1].lat,
                    clean[windowStartIdx + 1].lon,
                )
                if (nextWindowDist >= WINDOW_DISTANCE_M) {
                    accDistM = nextWindowDist
                    windowStartIdx++
                } else {
                    break
                }
            }

            val anchor = clean[windowStartIdx]
            val windowD = accDistM.coerceAtLeast(WINDOW_DISTANCE_M)
            val dh = (cur.relAltitude!! - anchor.relAltitude!!).toDouble()
            val grade = (dh / windowD).coerceIn(-MAX_ABS_GRADE, MAX_ABS_GRADE)
            val mult = costMultiplier(grade)

            val dtS = ((cur.time - prev.time).coerceAtLeast(1000L)) / 1000.0
            totalWeightedEffectiveDistM += d * mult
            totalTimeS += dtS
        }

        if (totalTimeS <= 1.0) return fallbackAvgSpeedMps
        return totalWeightedEffectiveDistM / totalTimeS
    }
}

/**
 * v5 Part 3 (5): Streak with Grace Day & Goal Rings (excludes suspect walks).
 *
 * - A day qualifies as an active streak day if:
 *   `steps >= (stepGoal * minGoalPct / 100)` OR any non-suspect walk on that day has `distanceM >= minWalkDistanceM` (default 500 m).
 * - Grace day rule: **One missed day per ISO week** does not break the streak!
 */
object GraceDayStreakCalculator {
    data class DayRingStatus(
        val date: LocalDate,
        val steps: Long,
        val maxWalkDistanceM: Double,
        val qualifiedBySteps: Boolean,
        val qualifiedByWalk: Boolean,
        val isGraceDay: Boolean,
        val stepGoalFraction: Float = 0f,
        val walkFraction: Float = 0f,
    ) {
        val isQualified: Boolean get() = qualifiedBySteps || qualifiedByWalk
        val qualified: Boolean get() = isQualified
    }

    data class StreakResult(
        val currentStreakDays: Int,
        val bestStreakDays: Int,
        val graceUsedThisWeek: Boolean,
        val last7DaysRings: List<DayRingStatus>,
    ) {
        val last7Days: List<DayRingStatus> get() = last7DaysRings
    }

    fun evaluate(
        today: LocalDate,
        stepDays: List<StepDay>,
        walks: List<Walk>,
        stepGoal: Int = 8000,
        minGoalPct: Int = 50,
        minWalkDistanceM: Double = 500.0,
        zone: ZoneId = ZoneId.systemDefault(),
    ): StreakResult {
        val stepThreshold = (stepGoal * (minGoalPct.coerceIn(10, 100) / 100.0)).toLong()
        val stepsByDate = stepDays.associate { it.date to it.steps }

        // Exclude suspect walks!
        val cleanWalks = walks.filter { !it.isSuspect }
        val maxWalkByDate: Map<LocalDate, Double> = cleanWalks
            .groupBy { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
            .mapValues { (_, list) -> list.maxOfOrNull { it.distanceM } ?: 0.0 }

        val allDates = (stepsByDate.keys.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() } + maxWalkByDate.keys + today)
        val earliest = allDates.minOrNull() ?: today

        fun qualifies(d: LocalDate): Pair<Boolean, Boolean> {
            val st = stepsByDate[d.toString()] ?: 0L
            val mw = maxWalkByDate[d] ?: 0.0
            return (st >= stepThreshold) to (mw >= minWalkDistanceM)
        }

        val wf = WeekFields.ISO
        fun weekKey(d: LocalDate): Pair<Int, Int> = d.get(wf.weekBasedYear()) to d.get(wf.weekOfWeekBasedYear())

        // Scan forward from earliest..today to compute bestStreak and track grace days
        var bestStreak = 0
        var runCount = 0
        val missesPerWeek = HashMap<Pair<Int, Int>, Int>()
        val graceDates = HashSet<LocalDate>()

        var cursor = earliest
        while (!cursor.isAfter(today)) {
            val (bySteps, byWalk) = qualifies(cursor)
            val wk = weekKey(cursor)
            if (bySteps || byWalk) {
                runCount++
                if (runCount > bestStreak) bestStreak = runCount
            } else if (cursor == today) {
                // Today is still in progress: don't consume a grace day or break the streak yet
            } else {
                val used = missesPerWeek[wk] ?: 0
                if (used < 1 && runCount > 0) {
                    // Grace day: 1 missed day per week does not break the streak
                    missesPerWeek[wk] = used + 1
                    graceDates.add(cursor)
                } else {
                    runCount = 0
                }
            }
            cursor = cursor.plusDays(1)
        }

        // Scan backward from today to compute currentStreak
        var currentStreak = 0
        val backwardMissesPerWeek = HashMap<Pair<Int, Int>, Int>()
        var backCursor = today
        while (!backCursor.isBefore(earliest)) {
            val (bySteps, byWalk) = qualifies(backCursor)
            val wk = weekKey(backCursor)
            if (bySteps || byWalk) {
                currentStreak++
            } else if (backCursor == today) {
                // Today not yet completed; continue checking from yesterday
            } else {
                val used = backwardMissesPerWeek[wk] ?: 0
                if (used < 1) {
                    backwardMissesPerWeek[wk] = used + 1
                } else {
                    break
                }
            }
            backCursor = backCursor.minusDays(1)
        }
        if (currentStreak > bestStreak) bestStreak = currentStreak

        val thisWeekKey = weekKey(today)
        val graceUsedThisWeek = (backwardMissesPerWeek[thisWeekKey] ?: 0) > 0 || (missesPerWeek[thisWeekKey] ?: 0) > 0

        val rings = (6 downTo 0).map { offset ->
            val d = today.minusDays(offset.toLong())
            val (bySteps, byWalk) = qualifies(d)
            val st = stepsByDate[d.toString()] ?: 0L
            val mw = maxWalkByDate[d] ?: 0.0
            DayRingStatus(
                date = d,
                steps = st,
                maxWalkDistanceM = mw,
                qualifiedBySteps = bySteps,
                qualifiedByWalk = byWalk,
                isGraceDay = !bySteps && !byWalk && d in graceDates,
                stepGoalFraction = (st.toFloat() / stepThreshold.coerceAtLeast(1L).toFloat()).coerceIn(0f, 1f),
                walkFraction = (mw / minWalkDistanceM.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f),
            )
        }

        return StreakResult(
            currentStreakDays = currentStreak,
            bestStreakDays = bestStreak,
            graceUsedThisWeek = graceUsedThisWeek,
            last7DaysRings = rings,
        )
    }
}
