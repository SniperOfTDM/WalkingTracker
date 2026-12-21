package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.data.db.StopDao
import com.you.walkingtracker.data.db.StopVisit
import com.you.walkingtracker.data.db.StopVisitWithLocation
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.StopEvent
import kotlinx.coroutines.flow.Flow

/**
 * Persists detected stops and clusters any new stop within 25 m of an existing saved Stop
 * by updating its running centroid and incrementing `visitCount` (visitCount >= 3 = "Usual Stop").
 */
class StopRepository(private val dao: StopDao) {
    companion object {
        const val CLUSTER_RADIUS_M = 25.0

        /** Pure clustering helper, unit-testable without Room. */
        fun matchOrCreate(existing: List<Stop>, lat: Double, lon: Double, waitS: Long = 0L): Pair<Stop, Boolean> {
            val match = existing
                .map { it to Geo.distanceM(it.lat, it.lon, lat, lon) }
                .filter { (_, d) -> d <= CLUSTER_RADIUS_M }
                .minByOrNull { it.second }
                ?.first
            return if (match != null) {
                val n = match.visitCount + 1
                val newLat = match.lat + (lat - match.lat) / n
                val newLon = match.lon + (lon - match.lon) / n
                val newAvgWait = if (waitS > 0L) {
                    if (match.avgWaitS <= 0L) waitS else ((match.avgWaitS * match.visitCount + waitS) / n)
                } else {
                    match.avgWaitS
                }
                match.copy(lat = newLat, lon = newLon, visitCount = n, avgWaitS = newAvgWait) to false
            } else {
                Stop(lat = lat, lon = lon, visitCount = 1, avgWaitS = waitS) to true
            }
        }
    }

    fun observeVisitsForWalk(walkId: Long): Flow<List<StopVisitWithLocation>> = dao.observeVisitsForWalk(walkId)

    fun observeUsualStops(): Flow<List<Stop>> = dao.observeUsualStops()

    suspend fun getVisitsForWalk(walkId: Long): List<StopVisitWithLocation> = dao.getVisitsForWalk(walkId)

    suspend fun recordStop(walkId: Long, event: StopEvent): Stop {
        val existing = dao.getAllStops()
        val (stop, isNew) = matchOrCreate(existing, event.centroidLat, event.centroidLon, event.dwellS)
        val stopId = if (isNew) {
            dao.insertStop(stop)
        } else {
            dao.updateStop(stop)
            stop.id
        }
        dao.insertVisit(
            StopVisit(
                walkId = walkId,
                stopId = stopId,
                startTime = event.startWallMs,
                endTime = event.endWallMs,
                dwellS = event.dwellS,
            ),
        )
        return stop.copy(id = stopId)
    }

    /** v5 Part 2 (6): Clusters a 10..90 s traffic-light / crossing wait onto a Stop with running average wait time. */
    suspend fun recordCrossingWait(walkId: Long, event: StopEvent) {
        if (event.dwellS < 10L) return
        recordStop(walkId, event)
    }
}
