package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.RouteGeometry
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkMode
import com.you.walkingtracker.data.db.WalkSegment
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.tracking.RouteSimplifier
import com.you.walkingtracker.tracking.TinyWalkPolicy
import com.you.walkingtracker.tracking.WalkDisplayRules
import com.you.walkingtracker.tracking.WalkIntegrityValidator
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate
import java.time.ZoneId

class WalkRepository(private val db: AppDatabase) {
    private val walks = db.walkDao()
    private val points = db.trackPointDao()
    private val geometries = db.routeGeometryDao()
    private val segments = db.walkSegmentDao()

    suspend fun startWalk(
        startTimeMs: Long,
        originPlaceId: Long? = null,
        label: String? = null,
        batteryStartPct: Int? = null,
        isManualStart: Boolean = true,
        mode: String = WalkMode.OUTDOOR.name,
    ): Long = walks.insert(
        Walk(
            startTime = startTimeMs,
            originPlaceId = originPlaceId,
            label = label,
            batteryStartPct = batteryStartPct,
            isManualStart = isManualStart,
            mode = mode,
            isApproximateDistance = mode == WalkMode.TREADMILL.name,
        ),
    )

    suspend fun saveTreadmillDisplayDistance(walkId: Long, displayDistanceM: Double, movingTimeS: Long) {
        val avgSpd = if (movingTimeS > 0L) displayDistanceM / movingTimeS.toDouble() else 0.0
        walks.updateTreadmillDisplayDistance(walkId, displayDistanceM, displayDistanceM, avgSpd)
    }

    suspend fun updateWalk(walk: Walk) = walks.update(walk)

    suspend fun deleteWalk(id: Long) = walks.deleteById(id)

    suspend fun deleteWalks(ids: List<Long>) {
        if (ids.isNotEmpty()) walks.deleteByIds(ids)
    }

    suspend fun findTinyWalks(): List<Walk> =
        walks.getAll().filter { it.endTime != null && TinyWalkPolicy.isTinyWalk(it) }

    suspend fun renameWalk(id: Long, label: String?) = walks.updateLabel(id, label)

    suspend fun updateWalkTags(id: Long, tags: List<String>) =
        walks.updateTags(id, tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().joinToString(","))

    suspend fun updateWalkLabelAndTags(id: Long, label: String?, tags: List<String>) =
        walks.updateLabelAndTags(
            id,
            label,
            tags.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct().joinToString(","),
        )

    suspend fun getWalk(id: Long): Walk? = walks.getById(id)

    suspend fun getAllWalks(): List<Walk> = walks.getAll()

    fun observeWalk(id: Long): Flow<Walk?> = walks.observeById(id)

    fun observeAllWalks(): Flow<List<Walk>> = walks.observeAll()

    suspend fun addPoint(point: TrackPoint) = points.insert(point)

    suspend fun markVehicleSince(walkId: Long, sinceMs: Long) = points.markVehicleSince(walkId, sinceMs)

    suspend fun points(walkId: Long): List<TrackPoint> = points.pointsForWalk(walkId)

    fun observePoints(walkId: Long): Flow<List<TrackPoint>> = points.observePointsForWalk(walkId)

    suspend fun saveSegments(walkId: Long, list: List<WalkSegment>) {
        segments.deleteForWalk(walkId)
        if (list.isNotEmpty()) segments.insertAll(list.map { it.copy(walkId = walkId) })
    }

    suspend fun segments(walkId: Long): List<WalkSegment> = segments.forWalk(walkId)

    fun observeSegments(walkId: Long): Flow<List<WalkSegment>> = segments.observeForWalk(walkId)

    suspend fun pointsForWalks(walkIds: List<Long>): Map<Long, List<TrackPoint>> {
        if (walkIds.isEmpty()) return emptyMap()
        return points.pointsForWalks(walkIds).groupBy { it.walkId }
    }

    fun observeWalksOn(date: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Flow<List<Walk>> {
        val from = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return walks.observeStartedBetween(from, to)
    }

    fun observeRouteGeometries(): Flow<List<RouteGeometry>> = geometries.observeAll()

    suspend fun saveSimplifiedGeometryForWalk(walkId: Long, startTime: Long, rawPoints: List<RoutePoint>) {
        if (rawPoints.size < 2) return
        val simplified = RouteSimplifier.simplify(rawPoints, epsilonM = 6.0)
        if (simplified.size < 2) return
        val minLat = simplified.minOf { it.lat }
        val maxLat = simplified.maxOf { it.lat }
        val minLon = simplified.minOf { it.lon }
        val maxLon = simplified.maxOf { it.lon }
        geometries.upsert(
            RouteGeometry(
                walkId = walkId,
                startTime = startTime,
                pointCount = simplified.size,
                minLat = minLat,
                maxLat = maxLat,
                minLon = minLon,
                maxLon = maxLon,
                encodedPoints = RouteSimplifier.encode(simplified),
            ),
        )
    }

    suspend fun backfillMissingRouteGeometries(): Int {
        val existingIds = geometries.getAllWalkIds().toHashSet()
        val allWalks = walks.getAll()
        var count = 0
        for (w in allWalks) {
            if (w.id in existingIds || w.endTime == null || w.isTreadmill) continue
            val pts = points.pointsForWalk(w.id).filter { !it.isVehicle }.map { RoutePoint(it.lat, it.lon) }
            if (pts.size >= 2) {
                saveSimplifiedGeometryForWalk(w.id, w.startTime, pts)
                count++
            }
        }
        return count
    }

    /**
     * v5 Part 1 (6 & 9):
     * Runs WalkIntegrityValidator over all stored finished walks and marks suspect ones
     * (never auto-deletes), and fixes "X -> X" labels (e.g. "Home -> Home" on the 28 Nov 752m walk)
     * to "Around <place>" when net displacement < 100 m.
     * Returns the total number of walks marked as suspect.
     */
    suspend fun recheckAllStoredWalks(): Int {
        val allWalks = walks.getAll().filter { it.endTime != null }
        val geomByWalkId = geometries.getAll().associateBy { it.walkId }
        val placesById = db.placeDao().getAll().associateBy { it.id }
        var suspectCount = 0

        for (w in allWalks) {
            if (w.isTreadmill) continue
            val geom = geomByWalkId[w.id]
            val routePts = if (geom != null) {
                RouteSimplifier.decode(geom.encodedPoints)
            } else {
                points.pointsForWalk(w.id).filter { !it.isVehicle }.map { RoutePoint(it.lat, it.lon) }
            }
            val verdict = WalkIntegrityValidator.evaluate(
                distanceM = w.distanceM,
                movingTimeS = w.movingTimeS,
                steps = w.steps,
                points = routePts,
                vehicleTestMode = false,
            )
            val newSuspect = w.isSuspect || verdict.isSuspect
            if (newSuspect) suspectCount++

            val netDispM = if (routePts.size >= 2) {
                com.you.walkingtracker.tracking.Geo.distanceM(
                    routePts.first().lat,
                    routePts.first().lon,
                    routePts.last().lat,
                    routePts.last().lon,
                )
            } else {
                0.0
            }
            val origName = w.originPlaceId?.let { placesById[it]?.name }
            val destName = w.destinationPlaceId?.let { placesById[it]?.name }
            val fixedLabel = WalkDisplayRules.normalizePlaceLabel(
                originName = origName,
                destinationName = destName,
                existingLabel = w.label,
                netDisplacementM = netDispM,
            )

            if (newSuspect != w.isSuspect || fixedLabel != w.label) {
                walks.updateSuspectAndLabel(w.id, newSuspect, fixedLabel)
            }
        }
        return suspectCount
    }
}
