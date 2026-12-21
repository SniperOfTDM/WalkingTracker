package com.you.walkingtracker.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V3PartALogicTest {
    private val ns = 1_000_000_000L

    @Test
    fun tinyWalkPolicy_discardsUnder30mAndUnder2Min_neverDiscardsManualOver2Min() {
        // 0 m, 15 s (auto or manual) -> discarded
        assertTrue(TinyWalkPolicy.shouldDiscard(distanceM = 0.0, durationS = 15L, isManualStart = true))
        assertTrue(TinyWalkPolicy.shouldDiscard(distanceM = 1.2, durationS = 45L, isManualStart = false))

        // 45 m (>= 30 m), 40 s -> kept
        assertFalse(TinyWalkPolicy.shouldDiscard(distanceM = 45.0, durationS = 40L, isManualStart = false))

        // Manual walk that ran >= 2 minutes (125 s), even if 10 m -> NEVER discarded
        assertFalse(TinyWalkPolicy.shouldDiscard(distanceM = 10.0, durationS = 125L, isManualStart = true))

        // When setting is disabled -> never discarded
        assertFalse(TinyWalkPolicy.shouldDiscard(distanceM = 0.0, durationS = 5L, isManualStart = false, discardEnabled = false))
    }

    @Test
    fun paceTargetMonitor_vibratesAfter10sBelowTarget_andRateLimitsToOncePer60s() {
        val monitor = PaceTargetMonitor(enabled = true, targetSpeedMps = 1.4)

        // First 9 seconds below target (1.1 m/s < 1.4 m/s): no vibration yet
        for (sec in 0L..9L) {
            assertFalse(monitor.update(sec * ns, isRecordingAndNotPaused = true, currentSpeedMps = 1.1))
        }

        // At t = 10 s (10 s below target): vibrates!
        assertTrue(monitor.update(10L * ns, isRecordingAndNotPaused = true, currentSpeedMps = 1.1))

        // Staying slow at t = 25 s and t = 50 s: rate-limited (must wait 60 s since t = 10 s)
        for (sec in 11L..69L) {
            assertFalse("Must rate-limit within 60 s (t=$sec)", monitor.update(sec * ns, isRecordingAndNotPaused = true, currentSpeedMps = 1.1))
        }

        // At t = 70 s (60 s since last alert AND >=10 s below target): vibrates again!
        assertTrue(monitor.update(70L * ns, isRecordingAndNotPaused = true, currentSpeedMps = 1.1))

        // Never vibrates when paused
        assertFalse(monitor.update(150L * ns, isRecordingAndNotPaused = false, currentSpeedMps = 0.0))
    }

    @Test
    fun routeSimplifier_douglasPeuckerReducesCollinearPoints_andPreservesCorners() {
        // 20 collinear points heading north + 1 sharp 90-degree turn east + 20 collinear points heading east
        val points = mutableListOf<RoutePoint>()
        for (i in 0..20) {
            points += RoutePoint(lat = 41.0 + i * 0.0001, lon = 29.0)
        }
        for (i in 1..20) {
            points += RoutePoint(lat = 41.0020, lon = 29.0 + i * 0.0001)
        }
        assertEquals(41, points.size)

        val simplified = RouteSimplifier.simplify(points, epsilonM = 5.0)
        // Only start, corner, and end should remain (3 points)
        assertEquals(3, simplified.size)
        assertEquals(points.first().lat, simplified.first().lat, 1e-5)
        assertEquals(41.0020, simplified[1].lat, 1e-5)
        assertEquals(29.0, simplified[1].lon, 1e-5)
        assertEquals(points.last().lon, simplified.last().lon, 1e-5)

        // Encode & decode round-trip
        val encoded = RouteSimplifier.encode(simplified)
        val decoded = RouteSimplifier.decode(encoded)
        assertEquals(3, decoded.size)
        assertEquals(41.0020, decoded[1].lat, 1e-5)
    }

    @Test
    fun triggerStateMachine_writesDiagnosticsLogOnEveryDecision() {
        val logs = mutableListOf<Triple<String, String, String>>()
        val sm = TriggerStateMachine { src, dec, reason ->
            logs += Triple(src, dec, reason)
        }
        sm.onManualStart(0L)
        sm.onManualStart(5 * ns) // ignored duplicate
        assertEquals(2, logs.size)
        assertEquals("MANUAL", logs[0].first)
        assertEquals("ARMED", logs[0].second)
        assertEquals("MANUAL", logs[1].first)
        assertEquals("IGNORED", logs[1].second)
    }
}
