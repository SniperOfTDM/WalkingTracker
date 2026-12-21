package com.you.walkingtracker.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkSessionTest {
    private val ns = 1_000_000_000L

    private fun fix(
        sec: Long,
        lat: Double,
        lon: Double,
        acc: Float = 5f,
        speed: Float = 1.4f,
        hasSpeed: Boolean = true,
        sAcc: Float = 0.25f,
    ) = LocationFix(
        elapsedNs = sec * ns,
        wallTimeMs = 1_700_000_000_000L + sec * 1_000L,
        lat = lat,
        lon = lon,
        accuracyM = acc,
        hasSpeed = hasSpeed,
        speedMps = speed,
        hasSpeedAccuracy = hasSpeed,
        speedAccuracyMps = sAcc,
    )

    @Test
    fun dropsAccuracyAbove25m_andSavesEvery5sOr5m() {
        val fusion = SpeedFusion()
        val session = WalkSession(fusion = fusion, startNs = 0L)

        // Poor fix (> 25 m) is dropped completely
        val bad = session.onLocation(fix(sec = 1, lat = 41.0, lon = 29.0, acc = 28f))
        assertFalse(bad.accepted)
        assertNull(bad.point)

        // First good fix is accepted and saved as initial TrackPoint
        val p1 = session.onLocation(fix(sec = 2, lat = 41.0, lon = 29.0, acc = 6f))
        assertTrue(p1.accepted)
        assertNotNull(p1.point)

        // 2 s later, moved ~1.1 m (< 5 s and < 5 m): accepted for distance, not saved as TrackPoint
        val p2 = session.onLocation(fix(sec = 4, lat = 41.00001, lon = 29.0, acc = 6f))
        assertTrue(p2.accepted)
        assertNull(p2.point)

        // 3 s after p1, moved ~6.7 m (>= 5 m): saved immediately
        val p3 = session.onLocation(fix(sec = 5, lat = 41.00006, lon = 29.0, acc = 6f))
        assertTrue(p3.accepted)
        assertNotNull(p3.point)

        // 5 s after p3, moved 0 m (>= 5 s): saved due to time threshold
        val p4 = session.onLocation(fix(sec = 10, lat = 41.00006, lon = 29.0, acc = 6f))
        assertTrue(p4.accepted)
        assertNotNull(p4.point)
    }

    @Test
    fun movingTimeFreezesAfter45s_andRetroactivelySubtractsThose45s() {
        val fusion = SpeedFusion()
        val session = WalkSession(fusion = fusion, startNs = 0L)

        // 60 s of walking with steps
        for (sec in 1L..60L) {
            session.onStep(sec * ns - 500_000_000L)
            session.onStep(sec * ns)
            session.onLocation(fix(sec, 41.0 + sec * 0.000012, 29.0))
            session.tick(sec * ns, 1_700_000_000_000L + sec * 1_000L)
        }
        assertEquals(60.0, session.movingTimeS, 0.01)

        // Stop moving at t = 60 s. After 45 s of no movement, auto-pause triggers and
        // retroactively subtracts the 45 s of stationary waiting so movingTimeS returns to ~60 s.
        for (sec in 61L..125L) {
            session.onLocation(fix(sec, 41.00072, 29.0, speed = 0.0f))
            session.tick(sec * ns, 1_700_000_000_000L + sec * 1_000L)
        }
        assertTrue(session.paused)
        // Fusion decays from 1.4 m/s below 0.5 m/s over ~4 s after steps cease, then 45 s are
        // accrued and retroactively subtracted when the freeze triggers, leaving ~64 s moving time.
        assertEquals("Retroactive subtraction removes the 45s wait", 64.0, session.movingTimeS, 1.5)
        assertTrue("Stationary time moved to pausedTimeS", session.pausedTimeS >= 60.0)
    }

    @Test
    fun vehicleRule_above3MpsFor30s_excludesStatsAndRetroMarksPoints() {
        val fusion = SpeedFusion()
        val session = WalkSession(fusion = fusion, startNs = 0L)

        // Walk 20 s at 1.4 m/s
        var lat = 41.0
        for (sec in 1L..20L) {
            session.onStep(sec * ns - 500_000_000L)
            session.onStep(sec * ns)
            lat += 0.000012
            session.onLocation(fix(sec, lat, 29.0, speed = 1.4f, sAcc = 0.15f))
            session.tick(sec * ns, 1_700_000_000_000L + sec * 1_000L)
        }
        val walkDist = session.distanceM
        val walkMoving = session.movingTimeS
        val walkSteps = session.steps
        assertTrue(walkDist > 20.0)

        // Board a vehicle at t = 21 s: Wait >5 s with no steps (or jump clock to t = 30 s)
        // so step cadence stops pulling the filter back below 3 m/s after the gate reset!
        var vehicleConfirmedWallMs: Long? = null
        var lastPointInVehicle = false
        for (sec in 26L..65L) {
            lat += 0.000045
            val locOut = session.onLocation(fix(sec, lat, 29.0, speed = 5.0f, sAcc = 0.15f))
            if (locOut.point != null) {
                lastPointInVehicle = locOut.point.isVehicle
            }
            val tickOut = session.tick(sec * ns, 1_700_000_000_000L + sec * 1_000L)
            if (tickOut.vehicleSinceWallMs != null) {
                vehicleConfirmedWallMs = tickOut.vehicleSinceWallMs
            }
        }

        assertNotNull("Vehicle should be confirmed after 30 s > 3 m/s", vehicleConfirmedWallMs)
        assertTrue("TrackPoints during vehicle mode should have isVehicle=true", lastPointInVehicle)
        // Candidate distance/time/steps accrued after the filter reached >3 m/s are discarded!
        // Only the 2 fixes (t=26,27) before the 3-sigma gate reset (~10 m) were added to WALK.
        assertEquals(walkDist + 10.0, session.distanceM, 3.0)
        assertEquals(walkMoving + 7.0, session.movingTimeS, 1.5)
        assertEquals(walkSteps, session.steps)
    }

    @Test
    fun vehicleTestMode_allowsHighSpeedUpTo60Mps_ignoresSteps_andNeverFlagsVehicle() {
        val fusion = SpeedFusion(config = SpeedFusion.Config(vehicleTestMode = true))
        val session = WalkSession(fusion = fusion, startNs = 0L, vehicleTestMode = true)

        var lat = 41.0
        for (sec in 1L..45L) {
            // Feed steps that should be ignored in vehicleTestMode
            session.onStep(sec * ns)
            lat += 0.00022 // ~25 m/s (90 km/h on a motorcycle)
            val out = session.onLocation(fix(sec, lat, 29.0, speed = 25.0f, sAcc = 0.25f))
            val tick = session.tick(sec * ns, 1_700_000_000_000L + sec * 1_000L)
            assertNull(tick.vehicleSinceWallMs)
            if (out.point != null) {
                assertFalse("Vehicle Test Mode must never flag points as isVehicle", out.point.isVehicle)
            }
        }
        assertEquals(25.0, fusion.speedMps, 0.3)
        assertEquals(25.0, fusion.lastGpsDopplerSpeedMps ?: 0.0, 0.01)
        assertEquals(0.0, fusion.currentCadenceHz(45L * ns), 1e-6)
        assertTrue(session.distanceM > 800.0)
    }
}
