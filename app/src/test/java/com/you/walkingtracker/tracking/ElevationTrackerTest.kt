package com.you.walkingtracker.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElevationTrackerTest {
    private val ns = 1_000_000_000L

    @Test
    fun deadband_ignoresSmallFluctuationsUnder2m_andCountsRealClimbAndFloors() {
        val tracker = ElevationTracker(deadbandM = 2.0)

        // Initial pressure at walk start: 1013.25 hPa -> relative altitude = 0.0 m
        tracker.onPressure(1013.25f, 0L)
        assertEquals(0f, tracker.relativeAltitudeM ?: -1f, 0.05f)
        assertEquals(0.0, tracker.elevationGainM, 1e-6)

        // Tiny barometric noise (+/- 0.8 m, i.e. ~0.1 hPa) must NOT cross the 2 m deadband
        for (sec in 1L..20L) {
            val noisyP = if (sec % 2L == 0L) 1013.15f else 1013.35f
            tracker.onPressure(noisyP, sec * ns)
        }
        assertEquals(0.0, tracker.elevationGainM, 1e-6)
        assertEquals(0, tracker.floors)

        // Climb 3 floors (~9.5 m -> pressure drops by ~1.15 hPa to 1012.10 hPa) over 30 s
        for (sec in 21L..50L) {
            val frac = (sec - 20L).toFloat() / 30f
            val p = 1013.25f - frac * 1.15f
            tracker.onPressure(p, sec * ns, isStationary = false)
        }
        // Hold at top for smoothing window to settle
        for (sec in 51L..58L) {
            tracker.onPressure(1012.10f, sec * ns, isStationary = false)
        }

        assertNotNull(tracker.relativeAltitudeM)
        assertTrue("Relative altitude (${tracker.relativeAltitudeM}) should be ~9.5 m", tracker.relativeAltitudeM!! in 8.5f..10.5f)
        assertTrue("Elevation gain (${tracker.elevationGainM}) should be >= 9 m", tracker.elevationGainM in 8.5..10.5)
        assertEquals(3, tracker.floors)
    }

    @Test
    fun gpsFallback_worksWhenNoBarometerIsPresent() {
        val tracker = ElevationTracker(deadbandM = 2.0)
        // Start at absolute GPS altitude 850 m -> relative altitude must be 0 m
        tracker.onGpsAltitude(850.0, accuracyM = 5f, timeNs = 0L)
        assertEquals(0f, tracker.relativeAltitudeM ?: -1f, 0.01f)

        // Climb to 857 m (+7 m relative)
        for (sec in 1L..15L) {
            tracker.onGpsAltitude(857.0, accuracyM = 5f, timeNs = sec * ns)
        }
        assertEquals(7.0, tracker.elevationGainM, 0.5)
        assertEquals(2, tracker.floors)
    }
}
