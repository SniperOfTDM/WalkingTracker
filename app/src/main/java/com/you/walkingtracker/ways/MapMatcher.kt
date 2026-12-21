package com.you.walkingtracker.ways

import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Input point for [MapMatcher] (pure Kotlin, no Android deps). */
data class MatchInputPoint(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
)

/** Per-segment coverage summary produced by [MapMatcher]. */
data class SegmentCoverageResult(
    val segmentId: Long,
    val lengthM: Double,
    val maxContinuousFraction: Float,
    val isCovered: Boolean,
)

/** Complete walk map-matching output. */
data class WalkMatchResult(
    val orderedSegmentIds: List<Long>,
    val segmentCoverage: Map<Long, SegmentCoverageResult>,
    /** Cumulative matched distance (m) to elapsed walk time (s) samples for Ghost comparison. */
    val timeAtDistanceSamples: List<Pair<Double, Long>>,
) {
    val coveredSegmentIds: Set<Long>
        get() = segmentCoverage.values.filter { it.isCovered }.mapTo( LinkedHashSet() ) { it.segmentId }
}

/**
 * PART 3: MapMatcher (pure Kotlin, unit-testable, no Android deps).
 *
 * - For each accepted non-vehicle TrackPoint, finds candidate segments within 20 m (`CANDIDATE_RADIUS_M`).
 * - Computes movement bearing from the last 3 points (only when moved > 3 m).
 * - Scores each candidate by:
 *   1. Orthogonal distance to segment polyline (0..20 m).
 *   2. Bearing alignment (within ~30 degrees in either direction; penalizes perpendicular side streets heavily).
 *   3. Continuity (prefers the previous matched segment or a neighbour within 2 hops).
 * - Tracks continuous traversed intervals `[minFrac, maxFrac]` along each segment (splitting into a new
 *   interval if there is a time gap > 45 s, distance jump > 60 m, or intermediate non-neighbour segments).
 * - A segment counts as covered when:
 *   - For segments >= 20 m: at least 80% (`0.80f`) of its length is traversed continuously.
 *   - For short segments (< 20 m): the matched path passes fully through them (continuous span >= 80% or
 *     both ends `<= 0.20` and `>= 0.80` are reached, or entered from a connected neighbour and exited to a connected neighbour).
 */
class MapMatcher(
    private val graph: WayGraphProvider,
    private val candidateRadiusM: Double = CANDIDATE_RADIUS_M,
    private val minMoveForBearingM: Double = 3.0,
    private val maxBearingDiffDeg: Double = 35.0,
    private val maxGapDistanceM: Double = 60.0,
    private val maxGapTimeMs: Long = 45_000L,
) {
    companion object {
        const val CANDIDATE_RADIUS_M = 20.0
        const val COVERAGE_THRESHOLD_FRACTION = 0.80f
        const val SHORT_SEGMENT_LENGTH_M = 20.0
        private const val METERS_PER_DEG_LAT = 111_320.0

        /** Bearing in degrees [0, 360) from (lat1, lon1) to (lat2, lon2). */
        fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val p1 = Math.toRadians(lat1)
            val p2 = Math.toRadians(lat2)
            val dl = Math.toRadians(lon2 - lon1)
            val y = sin(dl) * cos(p2)
            val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
            return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
        }

        /**
         * Undirected angle difference in degrees [0, 90] between a movement bearing and a
         * two-way street segment bearing (either direction along the segment is valid).
         */
        fun undirectedAngleDiffDeg(bearingA: Double, bearingB: Double): Double {
            val diff1 = angularDiff(bearingA, bearingB)
            val diff2 = angularDiff(bearingA, (bearingB + 180.0) % 360.0)
            return min(diff1, diff2)
        }

        private fun angularDiff(a: Double, b: Double): Double {
            val d = abs(a - b) % 360.0
            return if (d > 180.0) 360.0 - d else d
        }

        /**
         * Projects point (lat, lon) onto segment polyline [pts].
         * Returns `(distanceToPolylineM, fractionAlongSegment0to1, localSegmentBearingDeg)`.
         */
        fun projectOntoPolyline(lat: Double, lon: Double, pts: List<RoutePoint>): Triple<Double, Float, Double> {
            if (pts.size < 2) {
                val d = if (pts.isEmpty()) Double.MAX_VALUE else Geo.distanceM(lat, lon, pts[0].lat, pts[0].lon)
                return Triple(d, 0f, 0.0)
            }
            val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(1e-4)
            val mPerDegLon = METERS_PER_DEG_LAT * cosLat

            var totalLenM = 0.0
            val segLengths = DoubleArray(pts.size - 1)
            for (i in 0 until pts.size - 1) {
                val l = Geo.distanceM(pts[i].lat, pts[i].lon, pts[i + 1].lat, pts[i + 1].lon)
                segLengths[i] = l
                totalLenM += l
            }
            if (totalLenM <= 0.01) {
                return Triple(Geo.distanceM(lat, lon, pts[0].lat, pts[0].lon), 0f, 0.0)
            }

            var bestDistM = Double.MAX_VALUE
            var bestAlongM = 0.0
            var bestLocalBearing = 0.0
            var accLenM = 0.0

            for (i in 0 until pts.size - 1) {
                val a = pts[i]
                val b = pts[i + 1]
                val bx = (b.lon - a.lon) * mPerDegLon
                val by = (b.lat - a.lat) * METERS_PER_DEG_LAT
                val px = (lon - a.lon) * mPerDegLon
                val py = (lat - a.lat) * METERS_PER_DEG_LAT

                val lenSq = bx * bx + by * by
                val t = if (lenSq <= 1e-9) 0.0 else ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
                val projX = t * bx
                val projY = t * by
                val distM = sqrt((px - projX) * (px - projX) + (py - projY) * (py - projY))
                if (distM < bestDistM) {
                    bestDistM = distM
                    bestAlongM = accLenM + t * segLengths[i]
                    bestLocalBearing = bearingDeg(a.lat, a.lon, b.lat, b.lon)
                }
                accLenM += segLengths[i]
            }
            val frac = (bestAlongM / totalLenM).toFloat().coerceIn(0f, 1f)
            return Triple(bestDistM, frac, bestLocalBearing)
        }
    }

    private class ContinuousRun(var minFrac: Float, var maxFrac: Float) {
        val span: Float get() = (maxFrac - minFrac).coerceIn(0f, 1f)
        fun extend(f: Float) {
            if (f < minFrac) minFrac = f
            if (f > maxFrac) maxFrac = f
        }
    }

    fun matchWalk(points: List<MatchInputPoint>): WalkMatchResult {
        if (points.isEmpty()) {
            return WalkMatchResult(emptyList(), emptyMap(), emptyList())
        }

        val orderedSegments = ArrayList<Long>()
        val runsBySegment = HashMap<Long, MutableList<ContinuousRun>>()
        val activeRunBySegment = HashMap<Long, ContinuousRun>()
        val timeSamples = ArrayList<Pair<Double, Long>>()

        var prevSegId: Long? = null
        var prevPoint: MatchInputPoint? = null
        var cumulativeDistM = 0.0
        var nextSampleDistM = 20.0
        val startTimeMs = points.first().timeMs
        val recentForBearing = ArrayDeque<MatchInputPoint>()

        for (pt in points) {
            // Maintain a 3-point window where earliest-to-current distance > 3 m for movement bearing
            recentForBearing.addLast(pt)
            while (recentForBearing.size > 3) recentForBearing.removeFirst()

            val prev = prevPoint
            if (prev != null) {
                val stepDist = Geo.distanceM(prev.lat, prev.lon, pt.lat, pt.lon)
                val dtMs = pt.timeMs - prev.timeMs
                if (stepDist > maxGapDistanceM || dtMs > maxGapTimeMs) {
                    // Gap in points: close all active continuous runs so jumping across a gap
                    // cannot falsely stitch two endpoints into a continuous segment traversal!
                    activeRunBySegment.clear()
                    prevSegId = null
                } else {
                    cumulativeDistM += stepDist
                }
            }
            prevPoint = pt

            val moveBearing: Double? = computeMovementBearing(recentForBearing)
            val candidates = graph.queryCandidatesWithinM(pt.lat, pt.lon, candidateRadiusM)
            if (candidates.isEmpty()) continue

            var bestSeg: WaySegment? = null
            var bestScore = Double.MAX_VALUE
            var bestFrac = 0f

            for (seg in candidates) {
                val (distM, frac, localBearing) = projectOntoPolyline(pt.lat, pt.lon, seg.points)
                if (distM > candidateRadiusM) continue

                val angleDiff = if (moveBearing != null) {
                    undirectedAngleDiffDeg(moveBearing, localBearing)
                } else {
                    0.0
                }

                // Perpendicular side-street rejection: if we have a clear movement bearing and
                // this segment is angled > maxBearingDiffDeg (~35 deg) away while another aligned
                // street or current segment is nearby, heavily penalize or reject it.
                if (moveBearing != null && angleDiff > 55.0) {
                    continue
                }
                val bearingPenalty = when {
                    moveBearing == null -> 0.0
                    angleDiff <= maxBearingDiffDeg -> angleDiff * 0.25
                    else -> 20.0 + (angleDiff - maxBearingDiffDeg) * 1.2
                }

                val continuityBonus = when {
                    prevSegId == null -> 0.0
                    seg.id == prevSegId -> -6.0
                    graph.areNeighboursWithin2Hops(prevSegId, seg.id) -> -3.5
                    else -> 8.0
                }

                val score = distM + bearingPenalty + continuityBonus
                if (score < bestScore) {
                    bestScore = score
                    bestSeg = seg
                    bestFrac = frac
                }
            }

            val winner = bestSeg ?: continue
            if (prevSegId != null && prevSegId != winner.id) {
                // If we moved to a non-identical segment, close active runs on segments that are not this winner
                val toRemove = activeRunBySegment.keys.filter { it != winner.id }
                toRemove.forEach { activeRunBySegment.remove(it) }
            }

            val run = activeRunBySegment[winner.id]
            if (run == null) {
                val newRun = ContinuousRun(bestFrac, bestFrac)
                activeRunBySegment[winner.id] = newRun
                runsBySegment.getOrPut(winner.id) { ArrayList() }.add(newRun)
            } else {
                run.extend(bestFrac)
            }

            if (orderedSegments.lastOrNull() != winner.id) {
                orderedSegments.add(winner.id)
            }
            prevSegId = winner.id

            if (cumulativeDistM >= nextSampleDistM) {
                val elapsedS = ((pt.timeMs - startTimeMs).coerceAtLeast(0L)) / 1000L
                timeSamples.add(cumulativeDistM to elapsedS)
                nextSampleDistM = cumulativeDistM + 20.0
            }
        }

        // Compute coverage per segment
        // Also check short segments (< 20 m) passed through between two connected neighbours in orderedSegments
        val passedThroughShortSegments = HashSet<Long>()
        for (i in orderedSegments.indices) {
            val sid = orderedSegments[i]
            val seg = graph.getSegment(sid) ?: continue
            if (seg.lengthM < SHORT_SEGMENT_LENGTH_M) {
                val prevId = orderedSegments.getOrNull(i - 1)
                val nextId = orderedSegments.getOrNull(i + 1)
                if (prevId != null && nextId != null && prevId != nextId &&
                    prevId in seg.neighbours && nextId in seg.neighbours
                ) {
                    passedThroughShortSegments.add(sid)
                }
            }
        }

        val coverageMap = LinkedHashMap<Long, SegmentCoverageResult>()
        for ((sid, runs) in runsBySegment) {
            val seg = graph.getSegment(sid) ?: continue
            var maxSpan = runs.maxOfOrNull { it.span } ?: 0f
            val isShortPassThrough = seg.lengthM < SHORT_SEGMENT_LENGTH_M &&
                (sid in passedThroughShortSegments || runs.any { it.minFrac <= 0.20f && it.maxFrac >= 0.80f })
            if (isShortPassThrough && maxSpan < 1.0f) {
                maxSpan = 1.0f
            }
            val isCovered = maxSpan >= COVERAGE_THRESHOLD_FRACTION || isShortPassThrough
            coverageMap[sid] = SegmentCoverageResult(
                segmentId = sid,
                lengthM = seg.lengthM,
                maxContinuousFraction = maxSpan,
                isCovered = isCovered,
            )
        }

        return WalkMatchResult(
            orderedSegmentIds = orderedSegments,
            segmentCoverage = coverageMap,
            timeAtDistanceSamples = timeSamples,
        )
    }

    private fun computeMovementBearing(window: ArrayDeque<MatchInputPoint>): Double? {
        if (window.size < 2) return null
        val first = window.first()
        val last = window.last()
        val d = Geo.distanceM(first.lat, first.lon, last.lat, last.lon)
        if (d <= minMoveForBearingM) return null
        return bearingDeg(first.lat, first.lon, last.lat, last.lon)
    }
}
