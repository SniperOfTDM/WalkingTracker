package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.StopRepository
import com.you.walkingtracker.data.db.Stop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StopDetectorTest {
    private val ns = 1_000_000_000L

    @Test
    fun autoPause_triggersAt45s_subtractsRetroactively_andResumesOnMovement() {
        val detector = StopDetector()
        var totalRetro = 0.0

        // 44 s of standing still: not auto-paused yet
        for (sec in 1L..44L) {
            val res = detector.update(
                nowNs = sec * ns,
                wallMs = sec * 1000L,
                dtS = 1.0,
                speedMps = 0.1,
                stepsRecent = false,
                lat = 41.0,
                lon = 29.0,
            )
            assertFalse(res.isAutoPaused)
            assertEquals(0.0, res.retroSubtractMovingS, 1e-9)
        }

        // At 46 s (>= 45 s elapsed since first stationary tick at t = 1 s): auto-pause triggers
        val r45 = detector.update(45L * ns, 45_000L, 1.0, 0.1, false, 41.0, 29.0)
        val r46 = detector.update(46L * ns, 46_000L, 1.0, 0.1, false, 41.0, 29.0)
        totalRetro += r45.retroSubtractMovingS + r46.retroSubtractMovingS

        assertTrue(detector.isAutoPaused)
        assertEquals(45.0, totalRetro, 1.5)

        // Resume walking: auto-pause clears immediately
        val resumed = detector.update(47L * ns, 47_000L, 1.0, 1.3, true, 41.0001, 29.0)
        assertTrue(resumed.autoPausedChanged)
        assertFalse(resumed.isAutoPaused)
    }

    @Test
    fun stopEvent_requiresMoreThan3MinutesWithin15mRadius() {
        val detector = StopDetector()

        // 2 minutes (120 s) stationary -> move away: too short (< 180 s), no stop event
        for (sec in 1L..120L) {
            val r = detector.update(sec * ns, sec * 1000L, 1.0, 0.1, false, 41.0, 29.0)
            assertNull(r.completedStop)
        }
        val shortMove = detector.update(121L * ns, 121_000L, 1.0, 1.4, true, 41.001, 29.0)
        assertNull(shortMove.completedStop)

        // 4 minutes (240 s) stationary within 15 m radius (jitter ~3 m) -> move away: records stop event
        for (sec in 200L..445L) {
            val jitterLat = 41.002 + (if (sec % 2L == 0L) 0.00001 else -0.00001)
            val r = detector.update(sec * ns, sec * 1000L, 1.0, 0.1, false, jitterLat, 29.002)
            assertNull(r.completedStop)
        }
        val moveAfter4Min = detector.update(446L * ns, 446_000L, 1.0, 1.4, true, 41.003, 29.002)
        val stop = moveAfter4Min.completedStop
        assertNotNull("4-minute stationary dwell should emit a StopEvent", stop)
        assertEquals(246L, stop!!.dwellS)
        assertEquals(41.002, stop.centroidLat, 0.0001)
        assertEquals(29.002, stop.centroidLon, 0.0001)
    }

    @Test
    fun stopClustering_within25mIncrementsVisitCount_andFlagsUsualStopAt3() {
        val existing = mutableListOf<Stop>()

        // 1st visit
        val (s1, new1) = StopRepository.matchOrCreate(existing, 41.0, 29.0)
        assertTrue(new1)
        assertEquals(1, s1.visitCount)
        assertFalse(s1.isUsualStop)
        existing += s1.copy(id = 1L)

        // 2nd visit ~10 m away (<= 25 m): clusters into existing stop
        val (s2, new2) = StopRepository.matchOrCreate(existing, 41.00008, 29.0)
        assertFalse(new2)
        assertEquals(2, s2.visitCount)
        assertFalse(s2.isUsualStop)
        existing[0] = s2

        // 3rd visit ~12 m away (<= 25 m): visitCount = 3 -> Usual Stop!
        val (s3, new3) = StopRepository.matchOrCreate(existing, 41.00010, 29.0)
        assertFalse(new3)
        assertEquals(3, s3.visitCount)
        assertTrue(s3.isUsualStop)
    }
}
