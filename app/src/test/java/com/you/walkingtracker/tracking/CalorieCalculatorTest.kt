package com.you.walkingtracker.tracking

import org.junit.Assert.assertEquals
import org.junit.Test

class CalorieCalculatorTest {

    @Test
    fun metBrackets_matchSpecification() {
        assertEquals(2.8, CalorieCalculator.metForSpeedKmh(2.5), 1e-9)
        assertEquals(3.5, CalorieCalculator.metForSpeedKmh(3.8), 1e-9)
        assertEquals(4.3, CalorieCalculator.metForSpeedKmh(5.0), 1e-9)
        assertEquals(5.0, CalorieCalculator.metForSpeedKmh(6.0), 1e-9)
        assertEquals(7.0, CalorieCalculator.metForSpeedKmh(7.2), 1e-9)
    }

    @Test
    fun accumulatesTotalAndActiveCalories_andSkipsStopsAndVehicle() {
        val calc = CalorieCalculator(weightKg = 70.0)

        // 30 minutes (1800 s) at 5.0 km/h (1.3889 m/s -> MET 4.3):
        // Total = 4.3 * 70 * 0.5 = 150.5 kcal
        // Active = (4.3 - 1.0) * 70 * 0.5 = 115.5 kcal
        calc.addInterval(dtSeconds = 1800.0, speedMps = 5.0 / 3.6, isStoppedOrPaused = false, isVehicle = false)
        assertEquals(150.5, calc.totalKcal, 0.01)
        assertEquals(115.5, calc.activeKcal, 0.01)

        // Stop interval (600 s) and Vehicle interval (600 s) must be skipped completely
        calc.addInterval(dtSeconds = 600.0, speedMps = 5.0 / 3.6, isStoppedOrPaused = true, isVehicle = false)
        calc.addInterval(dtSeconds = 600.0, speedMps = 12.0, isStoppedOrPaused = false, isVehicle = true)

        assertEquals(150.5, calc.totalKcal, 0.01)
        assertEquals(115.5, calc.activeKcal, 0.01)
    }
}
