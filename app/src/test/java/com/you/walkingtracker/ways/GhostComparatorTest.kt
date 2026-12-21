package com.you.walkingtracker.ways

import com.you.walkingtracker.data.db.RouteFingerprint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PART 5: Unit tests for Ghost Comparison progress / time-delta interpolation, 150-300 m route
 * matching, ahead/behind banner formatting, and 60 s off-route drop.
 */
class GhostComparatorTest {

    private val storedBest = RouteFingerprint(
        walkId = 10L,
        routeKey = "Home -> Okul",
        originPlaceId = 1L,
        destinationPlaceId = 2L,
        startTime = 1_700_000_000_000L,
        orderedSegmentIds = "101,102,103,104,105",
        // At 100 m -> 80 s, at 200 m -> 160 s, at 400 m -> 320 s, at 600 m -> 480 s
        timeAtDistanceSamples = "100.0,80;200.0,160;400.0,320;600.0,480",
        totalDistanceM = 600.0,
        totalTimeS = 480L,
    )

    private val storedLastSlower = RouteFingerprint(
        walkId = 11L,
        routeKey = "Home -> Okul",
        originPlaceId = 1L,
        destinationPlaceId = 2L,
        startTime = 1_700_100_000_000L,
        orderedSegmentIds = "101,102,103,104,105",
        // At 100 m -> 90 s, at 200 m -> 180 s, at 400 m -> 360 s, at 600 m -> 540 s
        timeAtDistanceSamples = "100.0,90;200.0,180;400.0,360;600.0,540",
        totalDistanceM = 600.0,
        totalTimeS = 540L,
    )

    @Test
    fun interpolateTimeAtDistance_interpolatesLinearlyBetweenSamples() {
        // Exactly at 200 m -> 160 s
        assertEquals(160L, GhostCodec.interpolateTimeAtDistance(storedBest, 200.0))
        // Halfway between 200 m (160 s) and 400 m (320 s) -> 300 m = 240 s
        assertEquals(240L, GhostCodec.interpolateTimeAtDistance(storedBest, 300.0))
    }

    @Test
    fun ghostSession_locksAfter150m_computesAheadAndBehindDeltas_andDropsAfter60sOffRoute() {
        val session = GhostSession(listOf(storedBest, storedLastSlower))

        // Before 150 m (at 80 m): no ghost banner yet
        session.onLiveProgress(elapsedMovingS = 50L, cumulativeDistanceM = 50.0, currentSegmentId = 101L)
        val early = session.onLiveProgress(elapsedMovingS = 60L, cumulativeDistanceM = 80.0, currentSegmentId = 102L)
        assertNull("Must wait until >= 150 m before locking onto a ghost route", early)

        // At 200 m (inside 150..300 m window) on segment 102:
        // Best walk took 160 s at 200 m; Last walk took 180 s at 200 m.
        // Live walk is at 118 s -> +42 s ahead of best (+0:42), +62 s ahead of last (+1:02).
        val locked = session.onLiveProgress(elapsedMovingS = 118L, cumulativeDistanceM = 200.0, currentSegmentId = 102L)
        assertNotNull(locked)
        assertEquals("Home -> Okul", locked!!.routeKey)
        assertEquals(42L, locked.deltaVsBestS)
        assertEquals(62L, locked.deltaVsLastS)
        assertTrue(locked.bannerText.contains("+0:42 ahead of best"))
        assertTrue(locked.bannerText.contains("+1:02 vs last"))

        // 12 seconds later (t = 130 s, still only 210 m -> slowed down, wait until t = 260 s at 300 m where best=240 s):
        // At 300 m, best = 240 s, live = 258 s -> -18 s behind (-0:18 behind)
        val behind = session.onLiveProgress(elapsedMovingS = 258L, cumulativeDistanceM = 300.0, currentSegmentId = 103L)
        assertNotNull(behind)
        assertEquals(-18L, behind!!.deltaVsBestS)
        assertTrue("Banner (${behind.bannerText}) should show -0:18 behind", behind.bannerText.contains("-0:18 behind"))

        // Leave the route (segment 999 is not in stored route) for > 60 s -> ghost is dropped!
        session.onLiveProgress(elapsedMovingS = 270L, cumulativeDistanceM = 315.0, currentSegmentId = 999L)
        val stillInGrace = session.onLiveProgress(elapsedMovingS = 310L, cumulativeDistanceM = 350.0, currentSegmentId = 999L)
        assertNotNull("Within 60 s off-route grace period, ghost stays active", stillInGrace)

        val dropped = session.onLiveProgress(elapsedMovingS = 335L, cumulativeDistanceM = 380.0, currentSegmentId = 999L)
        assertNull("After > 60 s off-route, ghost must be dropped", dropped)
    }
}
