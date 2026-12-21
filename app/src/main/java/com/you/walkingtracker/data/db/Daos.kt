package com.you.walkingtracker.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface WalkDao {
    @Insert
    suspend fun insert(walk: Walk): Long

    @Update
    suspend fun update(walk: Walk)

    @Delete
    suspend fun delete(walk: Walk)

    @Query("DELETE FROM walk WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM walk WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("UPDATE walk SET label = :label WHERE id = :id")
    suspend fun updateLabel(id: Long, label: String?)

    @Query("UPDATE walk SET tags = :tags WHERE id = :id")
    suspend fun updateTags(id: Long, tags: String)

    @Query("UPDATE walk SET label = :label, tags = :tags WHERE id = :id")
    suspend fun updateLabelAndTags(id: Long, label: String?, tags: String)

    @Query("UPDATE walk SET isSuspect = :isSuspect, label = :label WHERE id = :id")
    suspend fun updateSuspectAndLabel(id: Long, isSuspect: Boolean, label: String?)

    @Query("UPDATE walk SET treadmillDisplayDistanceM = :displayDistanceM, distanceM = :distanceM, avgSpeed = :avgSpeed, isApproximateDistance = 0 WHERE id = :id")
    suspend fun updateTreadmillDisplayDistance(id: Long, displayDistanceM: Double, distanceM: Double, avgSpeed: Double)

    @Query("SELECT * FROM walk WHERE id = :id")
    suspend fun getById(id: Long): Walk?

    @Query("SELECT * FROM walk WHERE id = :id")
    fun observeById(id: Long): Flow<Walk?>

    @Query("SELECT * FROM walk WHERE startTime >= :fromMs AND startTime < :toMs ORDER BY startTime")
    fun observeStartedBetween(fromMs: Long, toMs: Long): Flow<List<Walk>>

    @Query("SELECT * FROM walk ORDER BY startTime DESC")
    fun observeAll(): Flow<List<Walk>>

    @Query("SELECT * FROM walk ORDER BY startTime DESC")
    suspend fun getAll(): List<Walk>
}

@Dao
interface TrackPointDao {
    @Insert
    suspend fun insert(point: TrackPoint): Long

    @Query("UPDATE track_point SET isVehicle = 1 WHERE walkId = :walkId AND time >= :sinceMs")
    suspend fun markVehicleSince(walkId: Long, sinceMs: Long): Int

    @Query("SELECT * FROM track_point WHERE walkId = :walkId ORDER BY time")
    suspend fun pointsForWalk(walkId: Long): List<TrackPoint>

    @Query("SELECT * FROM track_point WHERE walkId = :walkId ORDER BY time")
    fun observePointsForWalk(walkId: Long): Flow<List<TrackPoint>>

    @Query("SELECT * FROM track_point WHERE walkId IN (:walkIds) ORDER BY walkId, time")
    suspend fun pointsForWalks(walkIds: List<Long>): List<TrackPoint>
}

@Dao
interface StepDayDao {
    @Query("SELECT * FROM step_day WHERE date = :date")
    suspend fun get(date: String): StepDay?

    @Query("SELECT * FROM step_day WHERE date = :date")
    fun observe(date: String): Flow<StepDay?>

    @Query("SELECT * FROM step_day ORDER BY date DESC")
    fun observeAll(): Flow<List<StepDay>>

    @Query("SELECT * FROM step_day ORDER BY date DESC")
    suspend fun getAll(): List<StepDay>

    @Upsert
    suspend fun upsert(day: StepDay)

    @Query("DELETE FROM step_day WHERE date = :date")
    suspend fun deleteDate(date: String)
}

@Dao
interface StrideDao {
    @Insert
    suspend fun insertSample(sample: StrideSample)

    @Query("SELECT COUNT(*) FROM stride_sample")
    suspend fun sampleCount(): Int

    @Query("SELECT COUNT(*) FROM stride_sample")
    fun observeSampleCount(): Flow<Int>

    @Query("SELECT * FROM stride_model WHERE id = 1")
    suspend fun getModel(): StrideModelEntity?

    @Query("SELECT * FROM stride_model WHERE id = 1")
    fun observeModel(): Flow<StrideModelEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveModel(model: StrideModelEntity)

    @Query("DELETE FROM stride_sample")
    suspend fun clearSamples()

    @Query("DELETE FROM stride_model")
    suspend fun clearModel()
}

@Dao
interface PlaceDao {
    @Query("SELECT * FROM place ORDER BY id")
    fun observeAll(): Flow<List<Place>>

    @Query("SELECT * FROM place ORDER BY id")
    suspend fun getAll(): List<Place>

    @Query("SELECT * FROM place WHERE id = :id")
    suspend fun getById(id: Long): Place?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(place: Place): Long

    @Update
    suspend fun update(place: Place)

    @Delete
    suspend fun delete(place: Place)

    @Query("DELETE FROM place WHERE id = :id")
    suspend fun deleteById(id: Long)
}

data class StopVisitWithLocation(
    val id: Long,
    val walkId: Long,
    val stopId: Long,
    val startTime: Long,
    val endTime: Long,
    val dwellS: Long,
    val lat: Double,
    val lon: Double,
    val visitCount: Int,
    val avgWaitS: Long = 0,
) {
    val isUsualStop: Boolean get() = visitCount >= 3
}

@Dao
interface StopDao {
    @Query("SELECT * FROM stop")
    suspend fun getAllStops(): List<Stop>

    @Query("SELECT * FROM stop")
    fun observeAllStops(): Flow<List<Stop>>

    @Query("SELECT * FROM stop WHERE visitCount >= 3")
    fun observeUsualStops(): Flow<List<Stop>>

    @Insert
    suspend fun insertStop(stop: Stop): Long

    @Update
    suspend fun updateStop(stop: Stop)

    @Insert
    suspend fun insertVisit(visit: StopVisit): Long

    @Query(
        """
        SELECT v.id, v.walkId, v.stopId, v.startTime, v.endTime, v.dwellS,
               s.lat, s.lon, s.visitCount, s.avgWaitS
        FROM stop_visit v
        INNER JOIN stop s ON s.id = v.stopId
        WHERE v.walkId = :walkId
        ORDER BY v.startTime
        """,
    )
    fun observeVisitsForWalk(walkId: Long): Flow<List<StopVisitWithLocation>>

    @Query(
        """
        SELECT v.id, v.walkId, v.stopId, v.startTime, v.endTime, v.dwellS,
               s.lat, s.lon, s.visitCount, s.avgWaitS
        FROM stop_visit v
        INNER JOIN stop s ON s.id = v.stopId
        WHERE v.walkId = :walkId
        ORDER BY v.startTime
        """,
    )
    suspend fun getVisitsForWalk(walkId: Long): List<StopVisitWithLocation>
}

@Dao
interface TriggerLogDao {
    @Insert
    suspend fun insert(log: TriggerLog): Long

    @Query("DELETE FROM trigger_log WHERE id NOT IN (SELECT id FROM trigger_log ORDER BY id DESC LIMIT 200)")
    suspend fun trimTo200()

    @Query("SELECT * FROM trigger_log ORDER BY id DESC LIMIT 200")
    fun observeRecent(): Flow<List<TriggerLog>>

    @Query("SELECT * FROM trigger_log ORDER BY id DESC LIMIT 200")
    suspend fun getRecent(): List<TriggerLog>

    @Query("DELETE FROM trigger_log")
    suspend fun clear()
}

@Dao
interface RouteGeometryDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(geometry: RouteGeometry)

    @Query("SELECT * FROM route_geometry ORDER BY startTime DESC")
    fun observeAll(): Flow<List<RouteGeometry>>

    @Query("SELECT * FROM route_geometry ORDER BY startTime DESC")
    suspend fun getAll(): List<RouteGeometry>

    @Query("SELECT walkId FROM route_geometry")
    suspend fun getAllWalkIds(): List<Long>
}

@Dao
interface CoveredSegmentDao {
    @Query("SELECT * FROM covered_segment")
    fun observeAll(): Flow<List<CoveredSegment>>

    @Query("SELECT * FROM covered_segment")
    suspend fun getAll(): List<CoveredSegment>

    @Query("SELECT * FROM covered_segment WHERE segmentId = :segmentId")
    suspend fun getById(segmentId: Long): CoveredSegment?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(segment: CoveredSegment)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(segments: List<CoveredSegment>)

    @Query("SELECT COUNT(*) FROM covered_segment WHERE firstWalked >= :sinceMs")
    fun observeNewCountSince(sinceMs: Long): Flow<Int>

    @Query("DELETE FROM covered_segment")
    suspend fun clearAll()
}

@Dao
interface RouteFingerprintDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(fp: RouteFingerprint)

    @Query("SELECT * FROM route_fingerprint ORDER BY startTime DESC")
    fun observeAll(): Flow<List<RouteFingerprint>>

    @Query("SELECT * FROM route_fingerprint ORDER BY startTime DESC")
    suspend fun getAll(): List<RouteFingerprint>

    @Query("SELECT * FROM route_fingerprint WHERE originPlaceId = :originPlaceId ORDER BY startTime DESC")
    suspend fun getForOrigin(originPlaceId: Long): List<RouteFingerprint>

    @Query("SELECT * FROM route_fingerprint WHERE routeKey = :routeKey ORDER BY startTime DESC")
    suspend fun getForRouteKey(routeKey: String): List<RouteFingerprint>

    @Query("SELECT walkId FROM route_fingerprint")
    suspend fun getAllWalkIds(): List<Long>
}

@Dao
interface PlacePairNameDao {
    @Query("SELECT * FROM place_pair_name")
    fun observeAll(): Flow<List<PlacePairName>>

    @Query("SELECT * FROM place_pair_name")
    suspend fun getAll(): List<PlacePairName>

    @Query("SELECT * FROM place_pair_name WHERE pairKey = :pairKey")
    suspend fun getByKey(pairKey: String): PlacePairName?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(pair: PlacePairName)

    @Query("DELETE FROM place_pair_name WHERE pairKey = :pairKey")
    suspend fun deleteByKey(pairKey: String)
}

@Dao
interface PmtilesCachedSegmentDao {
    @Query("SELECT COUNT(*) FROM pmtiles_cached_segment WHERE tileX = :tileX AND tileY = :tileY")
    suspend fun countForTile(tileX: Int, tileY: Int): Int

    @Query("SELECT * FROM pmtiles_cached_segment WHERE tileX = :tileX AND tileY = :tileY")
    suspend fun getForTile(tileX: Int, tileY: Int): List<PmtilesCachedSegment>

    @Query(
        """
        SELECT * FROM pmtiles_cached_segment
        WHERE maxLat >= :minLat AND minLat <= :maxLat AND maxLon >= :minLon AND minLon <= :maxLon
        """,
    )
    suspend fun queryInBoundingBox(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
    ): List<PmtilesCachedSegment>

    @Query("SELECT * FROM pmtiles_cached_segment WHERE segmentId = :segmentId")
    suspend fun getById(segmentId: Long): PmtilesCachedSegment?

    @Query("SELECT * FROM pmtiles_cached_segment")
    suspend fun getAll(): List<PmtilesCachedSegment>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(segments: List<PmtilesCachedSegment>)

    @Query("DELETE FROM pmtiles_cached_segment")
    suspend fun clearAll()
}

@Dao
interface WalkSegmentDao {
    @Insert
    suspend fun insertAll(segments: List<WalkSegment>)

    @Query("SELECT * FROM walk_segment WHERE walkId = :walkId ORDER BY startMs")
    suspend fun forWalk(walkId: Long): List<WalkSegment>

    @Query("SELECT * FROM walk_segment WHERE walkId = :walkId ORDER BY startMs")
    fun observeForWalk(walkId: Long): Flow<List<WalkSegment>>

    @Query("SELECT * FROM walk_segment ORDER BY walkId, startMs")
    suspend fun getAll(): List<WalkSegment>

    @Query("DELETE FROM walk_segment WHERE walkId = :walkId")
    suspend fun deleteForWalk(walkId: Long)
}


