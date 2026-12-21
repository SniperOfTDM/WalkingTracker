package com.you.walkingtracker.ways

import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PART 3: MapMatcher unit tests on a synthetic street grid:
 * 1. Walking past a perpendicular side street must NOT cover it.
 * 2. GPS jitter along a street still matches and covers the street.
 * 3. U-turns along a segment track continuous coverage properly.
 * 4. Short segments (< 20 m) count as covered when the matched path passes fully through them.
 * 5. A gap in points (> 60 m or > 45 s) splits continuous runs so jumping across endpoints does NOT falsely cover a street.
 */
class MapMatcherTest {

    // 1 degree latitude = ~111,320 m -> 0.001 deg lat = ~111.32 m
    // At lat 40.0, 1 degree longitude = ~85,276 m -> 0.001 deg lon = ~85.28 m
    private val baseLat = 40.0000
    private val baseLon = 32.0000

    /**
     * Synthetic grid:
     * - Segment 1: Main Street South (100 m north-bound from baseLat to baseLat + 0.00090, node 1 -> 2)
     * - Segment 2: Short Connector (12 m north-bound from baseLat + 0.00090 to baseLat + 0.00101, node 2 -> 3)
     * - Segment 3: Main Street North (100 m north-bound from baseLat + 0.00101 to baseLat + 0.00191, node 3 -> 4)
     * - Segment 4: Perpendicular Side Street East at intersection node 2 (85 m east-bound from baseLon to baseLon + 0.00100, node 2 -> 5)
     */
    private class SyntheticGrid : WayGraphProvider {
        val seg1 = makeSeg(
            id = 1L,
            name = "Main St South",
            p0 = RoutePoint(40.00000, 32.00000),
            p1 = RoutePoint(40.00090, 32.00000),
            startNode = 1L,
            endNode = 2L,
            neighbours = setOf(2L, 4L),
        )
        val seg2Short = makeSeg(
            id = 2L,
            name = "Short Plaza Bridge",
            p0 = RoutePoint(40.00090, 32.00000),
            p1 = RoutePoint(40.00101, 32.00000),
            startNode = 2L,
            endNode = 3L,
            neighbours = setOf(1L, 3L, 4L),
        )
        val seg3 = makeSeg(
            id = 3L,
            name = "Main St North",
            p0 = RoutePoint(40.00101, 32.00000),
            p1 = RoutePoint(40.00191, 32.00000),
            startNode = 3L,
            endNode = 4L,
            neighbours = setOf(2L),
        )
        val seg4PerpSide = makeSeg(
            id = 4L,
            name = "Side St East",
            p0 = RoutePoint(40.00090, 32.00000),
            p1 = RoutePoint(40.00090, 32.00100),
            startNode = 2L,
            endNode = 5L,
            neighbours = setOf(1L, 2L),
        )

        val all = mapOf(1L to seg1, 2L to seg2Short, 3L to seg3, 4L to seg4PerpSide)

        override fun queryCandidatesWithinM(lat: Double, lon: Double, radiusM: Double): List<WaySegment> =
            all.values.filter { seg ->
                MapMatcher.projectOntoPolyline(lat, lon, seg.points).first <= radiusM
            }

        override fun getSegment(id: Long): WaySegment? = all[id]

        override fun areNeighboursWithin2Hops(segA: Long, segB: Long): Boolean {
            if (segA == segB) return true
            val a = all[segA] ?: return false
            if (segB in a.neighbours) return true
            return a.neighbours.any { mid -> segB in (all[mid]?.neighbours ?: emptySet()) }
        }

        companion object {
            private fun makeSeg(
                id: Long,
                name: String,
                p0: RoutePoint,
                p1: RoutePoint,
                startNode: Long,
                endNode: Long,
                neighbours: Set<Long>,
            ): WaySegment {
                val len = Geo.distanceM(p0.lat, p0.lon, p1.lat, p1.lon)
                val brng = MapMatcher.bearingDeg(p0.lat, p0.lon, p1.lat, p1.lon)
                return WaySegment(
                    id = id,
                    wayId = id * 10,
                    name = name,
                    highway = "residential",
                    lengthM = len,
                    bearingDeg = brng,
                    points = listOf(p0, p1),
                    startNode = startNode,
                    endNode = endNode,
                    neighbours = neighbours,
                )
            }
        }
    }

    @Test
    fun walkingPastPerpendicularSideStreet_mustNotCoverSideStreet_andCoversShortPassThroughSegment() {
        val grid = SyntheticGrid()
        val matcher = MapMatcher(grid)

        // Walk straight north from 40.00000 to 40.00191 (across seg1 -> seg2Short -> seg3),
        // passing right across intersection node 2 where perpendicular seg4PerpSide branches east.
        val points = (0..40).map { i ->
            val frac = i / 40.0
            val lat = 40.00000 + frac * 0.00191
            MatchInputPoint(timeMs = i * 4_000L, lat = lat, lon = baseLon)
        }

        val res = matcher.matchWalk(points)

        // seg1 (100 m), seg2Short (12 m < 20 m short pass-through), and seg3 (100 m) must all be covered
        assertTrue("Main St South (seg 1) should be covered", 1L in res.coveredSegmentIds)
        assertTrue("Short connector < 20 m (seg 2) passed through must be covered", 2L in res.coveredSegmentIds)
        assertTrue("Main St North (seg 3) should be covered", 3L in res.coveredSegmentIds)

        // Perpendicular side street (seg 4) must NOT be covered!
        assertFalse("Perpendicular side street (seg 4) must NOT be covered", 4L in res.coveredSegmentIds)
    }

    @Test
    fun gpsJitter_alongMainStreet_stillCoversStreetWithoutCoveringSideStreet() {
        val grid = SyntheticGrid()
        val matcher = MapMatcher(grid)

        // Walk north along seg1 with +/- 6 m lateral GPS jitter
        val points = (0..25).map { i ->
            val frac = i / 25.0
            val lat = 40.00000 + frac * 0.00090
            val jitterLon = baseLon + (if (i % 2 == 0) 0.00006 else -0.00006)
            MatchInputPoint(timeMs = i * 3_000L, lat = lat, lon = jitterLon)
        }

        val res = matcher.matchWalk(points)
        assertTrue("Seg 1 should still be covered despite GPS jitter", 1L in res.coveredSegmentIds)
        assertFalse("Perpendicular side street must not be covered by jitter at intersection", 4L in res.coveredSegmentIds)
    }

    @Test
    fun uTurn_halfwayDownStreet_doesNotCountAs80PercentCovered_whileFullUTurnDoes() {
        val grid = SyntheticGrid()
        val matcher = MapMatcher(grid)

        // Walk only 0% -> 50% of seg1 and U-turn back 50% -> 0%: max continuous span is 50% (< 80%)
        val halfTurn = (0..10).map { i ->
            val frac = (i / 10.0) * 0.50
            MatchInputPoint(timeMs = i * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        } + (1..10).map { i ->
            val frac = 0.50 - (i / 10.0) * 0.50
            MatchInputPoint(timeMs = (10 + i) * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        }
        val resHalf = matcher.matchWalk(halfTurn)
        assertFalse("50% U-turn must not satisfy 80% coverage threshold", 1L in resHalf.coveredSegmentIds)

        // Walk 0% -> 85% and U-turn back 85% -> 0%: continuous span = 85% (>= 80%) -> covered!
        val fullTurn = (0..10).map { i ->
            val frac = (i / 10.0) * 0.85
            MatchInputPoint(timeMs = i * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        } + (1..10).map { i ->
            val frac = 0.85 - (i / 10.0) * 0.85
            MatchInputPoint(timeMs = (10 + i) * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        }
        val resFull = matcher.matchWalk(fullTurn)
        assertTrue("85% U-turn satisfies 80% coverage threshold", 1L in resFull.coveredSegmentIds)
    }

    @Test
    fun gapInPoints_breaksContinuousInterval_soEndpointJumpDoesNotCoverStreet() {
        val grid = SyntheticGrid()
        val matcher = MapMatcher(grid)

        // Walk only the first 15% of seg1 (0..15 m), then a 90-second GPS dropout / 75 m jump
        // to the last 10% of seg1 (90..100 m). Because of the gap, the two short runs (15% and 10%)
        // are NOT continuous and must NOT be merged into a 100% span.
        val beforeGap = (0..3).map { i ->
            val frac = (i / 3.0) * 0.15
            MatchInputPoint(timeMs = i * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        }
        val afterGap = (0..3).map { i ->
            val frac = 0.90 + (i / 3.0) * 0.10
            MatchInputPoint(timeMs = 100_000L + i * 3_000L, lat = 40.00000 + frac * 0.00090, lon = baseLon)
        }
        val res = matcher.matchWalk(beforeGap + afterGap)
        val cov = res.segmentCoverage[1L]
        assertFalse("Gap in points must prevent stitching endpoints into >=80% coverage", 1L in res.coveredSegmentIds)
        assertTrue((cov?.maxContinuousFraction ?: 0f) < 0.25f)
    }
}
