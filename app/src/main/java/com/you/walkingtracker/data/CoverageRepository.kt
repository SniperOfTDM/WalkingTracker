package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.CoveredSegment
import com.you.walkingtracker.data.db.CoveredSegmentDao
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.RouteFingerprint
import com.you.walkingtracker.data.db.RouteFingerprintDao
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.ways.GhostCodec
import com.you.walkingtracker.ways.HybridStreetGraphProvider
import com.you.walkingtracker.ways.MapMatcher
import com.you.walkingtracker.ways.MatchInputPoint
import com.you.walkingtracker.ways.WayGraphProvider
import com.you.walkingtracker.ways.WaySegment
import kotlinx.coroutines.flow.Flow
import kotlin.math.max

data class SuggestedLoop(
    val segments: List<WaySegment>,
    val polyline: List<RoutePoint>,
    val totalDistanceM: Double,
    val estimatedMinutes: Int,
    val streetNames: List<String>,
)

/**
 * PART 3, PART 4 & PART 5: Coordinates street coverage (`CoveredSegment`), route fingerprints
 * (`RouteFingerprint`), and the "Walk these streets next" 20-30 min loop planner.
 */
class CoverageRepository(
    private val coveredDao: CoveredSegmentDao,
    private val fingerprintDao: RouteFingerprintDao,
) {
    fun observeCoveredSegments(): Flow<List<CoveredSegment>> = coveredDao.observeAll()

    suspend fun getAllCoveredSegments(): List<CoveredSegment> = coveredDao.getAll()

    fun observeNewStreetsSince(sinceMs: Long): Flow<Int> = coveredDao.observeNewCountSince(sinceMs)

    fun observeFingerprints(): Flow<List<RouteFingerprint>> = fingerprintDao.observeAll()

    suspend fun getFingerprintsForOrigin(originPlaceId: Long): List<RouteFingerprint> =
        fingerprintDao.getForOrigin(originPlaceId)

    suspend fun getAllFingerprints(): List<RouteFingerprint> = fingerprintDao.getAll()

    /**
     * Runs [MapMatcher] on a finished walk's non-vehicle [TrackPoint]s that pass the Part 1 gates
     * (accuracy <= 25 m, step/movement corroboration, and NOT inside a dormant saved Place zone),
     * updates `CoveredSegment` rows, and records a `RouteFingerprint`.
     */
    suspend fun processWalk(
        walk: Walk,
        points: List<TrackPoint>,
        graph: WayGraphProvider,
        dormantPlaces: List<Place> = emptyList(),
        includeRuns: Boolean = true,
    ) {
        if (walk.isSuspect || walk.isTreadmill) return
        if (!includeRuns && walk.isRunOrMixed) return
        val clean = points.filter { pt ->
            !pt.isVehicle &&
                pt.accuracy <= 25f &&
                (pt.cadence > 0f || pt.fusedSpeed >= 0.4f) &&
                dormantPlaces.none { place ->
                    Geo.distanceM(place.lat, place.lon, pt.lat, pt.lon) <= place.radiusM * 0.65
                }
        }
        if (clean.size < 2) return
        if (graph is HybridStreetGraphProvider) {
            // Ensure zoom-14 PMTiles tiles along the walk are decoded and cached
            val samplePts = clean.filterIndexed { index, _ -> index == 0 || index == clean.lastIndex || index % 10 == 0 }
            for (sp in samplePts) {
                graph.ensureTilesLoadedNear(sp.lat, sp.lon, radiusM = 300.0)
            }
        }
        val inputs = clean.map { MatchInputPoint(timeMs = it.time, lat = it.lat, lon = it.lon) }
        val matcher = MapMatcher(graph)
        val result = matcher.matchWalk(inputs)

        val walkTime = walk.endTime ?: walk.startTime
        for ((segId, cov) in result.segmentCoverage) {
            if (!cov.isCovered) continue
            val existing = coveredDao.getById(segId)
            val updated = if (existing == null) {
                CoveredSegment(
                    segmentId = segId,
                    coveredFraction = cov.maxContinuousFraction,
                    firstWalked = walk.startTime,
                    lastWalked = walkTime,
                    timesWalked = 1,
                )
            } else {
                existing.copy(
                    coveredFraction = max(existing.coveredFraction, cov.maxContinuousFraction),
                    firstWalked = minOf(existing.firstWalked, walk.startTime),
                    lastWalked = maxOf(existing.lastWalked, walkTime),
                    timesWalked = existing.timesWalked + 1,
                )
            }
            coveredDao.upsert(updated)
        }

        val routeKey = buildRouteKey(walk)
        if (routeKey != null && result.orderedSegmentIds.isNotEmpty() && walk.movingTimeS > 0 && walk.distanceM >= 100.0) {
            fingerprintDao.upsert(
                RouteFingerprint(
                    walkId = walk.id,
                    routeKey = routeKey,
                    originPlaceId = walk.originPlaceId,
                    destinationPlaceId = walk.destinationPlaceId,
                    startTime = walk.startTime,
                    orderedSegmentIds = GhostCodec.encodeSegmentIds(result.orderedSegmentIds),
                    timeAtDistanceSamples = GhostCodec.encodeTimeSamples(result.timeAtDistanceSamples),
                    totalDistanceM = walk.distanceM,
                    totalTimeS = walk.movingTimeS,
                ),
            )
        }
    }

    suspend fun backfillWalks(
        walks: List<Walk>,
        pointsLoader: suspend (Long) -> List<TrackPoint>,
        graph: WayGraphProvider,
        dormantPlaces: List<Place> = emptyList(),
    ): Int {
        val existingFpIds = fingerprintDao.getAllWalkIds().toHashSet()
        var processed = 0
        for (w in walks.sortedBy { it.startTime }) {
            if (w.endTime == null || w.id in existingFpIds || w.isTreadmill) continue
            val pts = pointsLoader(w.id)
            if (pts.size >= 2) {
                processWalk(w, pts, graph, dormantPlaces)
                processed++
            }
        }
        return processed
    }

    companion object {
        fun buildRouteKey(walk: Walk): String? {
            val label = walk.label?.trim()?.takeIf { it.isNotEmpty() && it.contains("->") }
            if (label != null) return label
            if (walk.originPlaceId != null && walk.destinationPlaceId != null) {
                return "${walk.originPlaceId}->${walk.destinationPlaceId}"
            }
            return walk.label?.trim()?.takeIf { it.isNotEmpty() }
        }

        /**
         * PART 4: "Walk these streets next" loop planner (pure Kotlin).
         * Finds the nearest cluster of unwalked segments around ([startLat], [startLon]) and
         * builds a connected short loop of ~20-30 minutes at [avgPaceMps] (default 1.3 m/s -> ~1.6..2.2 km).
         */
        fun planNextStreetsLoop(
            startLat: Double,
            startLon: Double,
            allSegmentsInArea: List<WaySegment>,
            coveredIds: Set<Long>,
            avgPaceMps: Double = 1.30,
            targetMinutes: Int = 25,
        ): SuggestedLoop? {
            val unwalked = allSegmentsInArea.filter { it.id !in coveredIds && it.points.size >= 2 }
            if (unwalked.isEmpty()) return null

            val pace = avgPaceMps.coerceIn(0.8, 2.2)
            val targetWalkM = pace * (targetMinutes * 60)

            val segById = allSegmentsInArea.associateBy { it.id }
            // Pick the unwalked segment nearest to startLat/startLon that connects to other unwalked neighbours
            val seed = unwalked.minByOrNull { seg ->
                val mid = seg.points[seg.points.size / 2]
                val d = Geo.distanceM(startLat, startLon, mid.lat, mid.lon)
                val unwalkedNbrBonus = seg.neighbours.count { it !in coveredIds } * 25.0
                (d - unwalkedNbrBonus).coerceAtLeast(0.0)
            } ?: return null

            val chosen = ArrayList<WaySegment>()
            val visited = HashSet<Long>()
            chosen.add(seed)
            visited.add(seed.id)

            var firstMid = seed.points[seed.points.size / 2]
            val approachM = Geo.distanceM(startLat, startLon, firstMid.lat, firstMid.lon)
            var clusterWalkM = seed.lengthM
            var current = seed

            // Greedily traverse connected unwalked segments up to ~55% of target loop distance
            val maxClusterM = (targetWalkM - 2 * approachM).coerceIn(400.0, targetWalkM * 0.75)
            while (clusterWalkM < maxClusterM && chosen.size < 25) {
                val next = current.neighbours
                    .mapNotNull { segById[it] }
                    .filter { it.id !in visited && it.id !in coveredIds }
                    .maxByOrNull { cand ->
                        // Prefer segments that have further unwalked neighbours and curl back toward seed
                        val unwalkedDeg = cand.neighbours.count { it !in coveredIds && it !in visited }
                        unwalkedDeg * 10.0 + cand.lengthM.coerceAtMost(150.0) * 0.1
                    } ?: unwalked
                    .filter { it.id !in visited }
                    .minByOrNull { cand ->
                        val cMid = cand.points[cand.points.size / 2]
                        val curEnd = current.points.last()
                        Geo.distanceM(curEnd.lat, curEnd.lon, cMid.lat, cMid.lon)
                    }?.takeIf { cand ->
                        val cMid = cand.points[cand.points.size / 2]
                        val curEnd = current.points.last()
                        Geo.distanceM(curEnd.lat, curEnd.lon, cMid.lat, cMid.lon) <= 120.0
                    }

                if (next == null) break
                chosen.add(next)
                visited.add(next.id)
                clusterWalkM += next.lengthM
                current = next
            }

            // Build preview loop polyline: Start -> chosen unwalked segments -> back to Start
            val poly = ArrayList<RoutePoint>()
            poly.add(RoutePoint(startLat, startLon))
            for (seg in chosen) {
                val lastPt = poly.last()
                val dStart = Geo.distanceM(lastPt.lat, lastPt.lon, seg.points.first().lat, seg.points.first().lon)
                val dEnd = Geo.distanceM(lastPt.lat, lastPt.lon, seg.points.last().lat, seg.points.last().lon)
                val oriented = if (dStart <= dEnd) seg.points else seg.points.asReversed()
                poly.addAll(oriented)
            }
            poly.add(RoutePoint(startLat, startLon))

            var totalLoopM = 0.0
            for (i in 0 until poly.size - 1) {
                totalLoopM += Geo.distanceM(poly[i].lat, poly[i].lon, poly[i + 1].lat, poly[i + 1].lon)
            }
            val estMin = ((totalLoopM / pace) / 60.0).toInt().coerceIn(5, 60)
            val names = chosen.mapNotNull { it.name.takeIf { n -> n.isNotBlank() } }.distinct().take(4)

            return SuggestedLoop(
                segments = chosen,
                polyline = poly,
                totalDistanceM = totalLoopM,
                estimatedMinutes = estMin,
                streetNames = names,
            )
        }
    }
}
