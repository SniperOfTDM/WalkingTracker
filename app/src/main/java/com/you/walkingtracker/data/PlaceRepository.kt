package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlaceDao
import com.you.walkingtracker.data.db.PlacePairName
import com.you.walkingtracker.data.db.PlacePairNameDao
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.PlacePairNamer
import kotlinx.coroutines.flow.Flow

class PlaceRepository(
    private val dao: PlaceDao,
    private val pairNameDao: PlacePairNameDao? = null,
) {
    fun observeAll(): Flow<List<Place>> = dao.observeAll()

    fun observePairNames(): Flow<List<PlacePairName>> =
        pairNameDao?.observeAll() ?: kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun getAllPairNamesMap(): Map<String, String> =
        pairNameDao?.getAll()?.associate { it.pairKey to it.customName } ?: emptyMap()

    suspend fun savePairName(originId: Long, destId: Long, customName: String) {
        val key = PlacePairNamer.pairKey(originId, destId)
        if (customName.isBlank()) {
            pairNameDao?.deleteByKey(key)
        } else {
            pairNameDao?.upsert(PlacePairName(key, originId, destId, customName.trim()))
        }
    }

    suspend fun getAll(): List<Place> = dao.getAll()

    suspend fun getById(id: Long): Place? = dao.getById(id)

    suspend fun save(place: Place): Long =
        if (place.id == 0L) dao.insert(place) else {
            dao.update(place)
            place.id
        }

    suspend fun delete(id: Long) = dao.deleteById(id)

    /** Returns the saved Place containing (lat, lon), or the nearest containing Place if overlapping. */
    suspend fun findContainingPlace(lat: Double, lon: Double): Place? {
        val all = dao.getAll()
        return all
            .map { it to Geo.distanceM(it.lat, it.lon, lat, lon) }
            .filter { (p, d) -> d <= p.radiusM }
            .minByOrNull { it.second }
            ?.first
    }
}
