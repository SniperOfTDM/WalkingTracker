package com.you.walkingtracker.tracking

/**
 * Interval-based MET calorie calculator (pure Kotlin, unit-testable).
 *
 * Speed brackets (km/h):
 * - < 3.2 km/h: 2.8 MET
 * - 3.2..4.5 km/h: 3.5 MET
 * - 4.5..5.6 km/h: 4.3 MET
 * - 5.6..6.5 km/h: 5.0 MET
 * - > 6.5 km/h: 7.0 MET
 *
 * kcal = MET * weightKg * hours.
 * Active kcal = (MET - 1.0) * weightKg * hours.
 * Stop and vehicle intervals are skipped.
 */
class CalorieCalculator(var weightKg: Double = 70.0) {
    data class Totals(val totalKcal: Double, val activeKcal: Double)

    var totalKcal: Double = 0.0
        private set
    var activeKcal: Double = 0.0
        private set

    fun addInterval(
        dtSeconds: Double,
        speedMps: Double,
        isStoppedOrPaused: Boolean,
        isVehicle: Boolean,
    ) {
        if (dtSeconds <= 0.0 || isStoppedOrPaused || isVehicle) return
        if (speedMps < 0.2) return // standing still
        val met = metForSpeedMps(speedMps)
        val hours = dtSeconds / 3600.0
        totalKcal += met * weightKg * hours
        activeKcal += (met - 1.0).coerceAtLeast(0.0) * weightKg * hours
    }

    /** v5 Part 5 (4): ACSM interval calories for outdoor walking/running with barometer grade. */
    fun addAcsmInterval(
        dtSeconds: Double,
        speedMps: Double,
        gradeFraction: Double,
        activity: com.you.walkingtracker.data.db.SegmentType,
        isStoppedOrPaused: Boolean,
        isVehicle: Boolean,
    ) {
        if (dtSeconds <= 0.0 || isStoppedOrPaused || isVehicle || speedMps < 0.2) return
        val rate = ActivityAcsmCalories.kcalPerMinute(speedMps, gradeFraction, weightKg, activity)
        val minutes = dtSeconds / 60.0
        totalKcal += rate.totalKcalPerMin * minutes
        activeKcal += rate.activeKcalPerMin * minutes
    }

    fun totals(): Totals = Totals(totalKcal, activeKcal)

    companion object {
        fun metForSpeedMps(speedMps: Double): Double = metForSpeedKmh(speedMps * 3.6)

        fun metForSpeedKmh(kmh: Double): Double = when {
            kmh < 3.2 -> 2.8
            kmh <= 4.5 -> 3.5
            kmh <= 5.6 -> 4.3
            kmh <= 6.5 -> 5.0
            else -> 7.0
        }
    }
}
