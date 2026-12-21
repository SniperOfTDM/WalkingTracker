package com.you.walkingtracker.ways

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.OpenableColumns
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.coroutines.coroutineContext
import kotlin.math.cos

data class WaySegment(
    val id: Long,
    val wayId: Long,
    val name: String,
    val highway: String,
    val lengthM: Double,
    val bearingDeg: Double,
    val points: List<RoutePoint>,
    val startNode: Long,
    val endNode: Long,
    val neighbours: Set<Long> = emptySet(),
)

data class WaysInfo(
    val file: File,
    val sizeBytes: Long,
    val centerLat: Double,
    val centerLon: Double,
    val radiusKm: Double,
    val totalKm: Double,
    val segmentCount: Int,
    val createdTime: Instant,
    val sourceTime: Instant,
) {
    fun ageDays(now: Instant = Instant.now()): Long =
        ChronoUnit.DAYS.between(sourceTime, now).coerceAtLeast(0)
}

sealed interface WaysImportState {
    data object Idle : WaysImportState
    data class Copying(val copiedBytes: Long, val totalBytes: Long?) : WaysImportState
    data object Validating : WaysImportState
    data class Failed(val message: String) : WaysImportState
    data object Done : WaysImportState
}

/** Abstraction over the street network so [MapMatcher] can run against an in-memory grid in unit tests or SQLite R-tree on device. */
interface WayGraphProvider {
    fun queryCandidatesWithinM(lat: Double, lon: Double, radiusM: Double = 20.0): List<WaySegment>
    fun getSegment(id: Long): WaySegment?
    fun areNeighboursWithin2Hops(segA: Long, segB: Long): Boolean
}

/**
 * PART 2: Owns the imported `ways.sqlite` file in app-private storage (`filesDir/ways/ways.sqlite`).
 * - Validates schema (`segment`, `neighbour`, `meta`, `seg_rtree`) and metadata before atomically replacing any existing file.
 * - Opens read-only and queries candidate segments through the SQLite R-tree (`seg_rtree`).
 */
class WaysFileManager(private val context: Context) : WayGraphProvider {
    private val dir = File(context.filesDir, "ways")
    private val current = File(dir, "ways.sqlite")
    private val temp = File(dir, "ways.sqlite.importing")

    private val _waysInfo = MutableStateFlow<WaysInfo?>(null)
    val waysInfo: StateFlow<WaysInfo?> = _waysInfo.asStateFlow()

    private val _importState = MutableStateFlow<WaysImportState>(WaysImportState.Idle)
    val importState: StateFlow<WaysImportState> = _importState.asStateFlow()

    @Volatile
    private var readOnlyDb: SQLiteDatabase? = null
    private val segmentCache = HashMap<Long, WaySegment>()

    val isAvailable: Boolean get() = _waysInfo.value != null && current.exists()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        if (temp.exists()) temp.delete()
        if (current.exists()) {
            val info = runCatching { readAndValidateInfo(current) }.getOrNull()
            _waysInfo.value = info
            if (info != null) openReadOnly()
        } else {
            closeDb()
            _waysInfo.value = null
        }
    }

    suspend fun deleteWaysFile() = withContext(Dispatchers.IO) {
        closeDb()
        if (temp.exists()) temp.delete()
        if (current.exists()) current.delete()
        _waysInfo.value = null
        _importState.value = WaysImportState.Idle
    }

    fun clearImportState() {
        if (_importState.value !is WaysImportState.Copying) _importState.value = WaysImportState.Idle
    }

    suspend fun import(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (_importState.value is WaysImportState.Copying || _importState.value is WaysImportState.Validating) {
            return@withContext false
        }
        try {
            dir.mkdirs()
            if (temp.exists()) temp.delete()
            val total = querySize(uri)
            _importState.value = WaysImportState.Copying(0, total)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open selected ways.sqlite file")
            input.use { ins ->
                temp.outputStream().buffered(256 * 1024).use { out ->
                    val buf = ByteArray(256 * 1024)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        _importState.value = WaysImportState.Copying(copied, total)
                    }
                    out.flush()
                }
            }
            _importState.value = WaysImportState.Validating
            val info = readAndValidateInfo(temp)

            closeDb()
            if (current.exists() && !current.delete()) {
                throw IllegalStateException("Could not remove previous ways.sqlite")
            }
            if (!temp.renameTo(current)) {
                throw IllegalStateException("Could not move ways.sqlite into place")
            }
            openReadOnly()
            _waysInfo.value = info.copy(file = current)
            _importState.value = WaysImportState.Done
            true
        } catch (t: Throwable) {
            temp.delete()
            _importState.value = WaysImportState.Failed(t.message ?: t.javaClass.simpleName)
            if (t is kotlinx.coroutines.CancellationException) throw t
            false
        }
    }

    @Synchronized
    private fun openReadOnly(): SQLiteDatabase? {
        if (!current.exists()) return null
        val existing = readOnlyDb
        if (existing != null && existing.isOpen) return existing
        segmentCache.clear()
        return runCatching {
            SQLiteDatabase.openDatabase(current.absolutePath, null, SQLiteDatabase.OPEN_READONLY).also {
                readOnlyDb = it
            }
        }.getOrNull()
    }

    @Synchronized
    private fun closeDb() {
        segmentCache.clear()
        runCatching { readOnlyDb?.close() }
        readOnlyDb = null
    }

    override fun queryCandidatesWithinM(lat: Double, lon: Double, radiusM: Double): List<WaySegment> {
        val db = openReadOnly() ?: return emptyList()
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(1e-4))
        val minLat = lat - dLat
        val maxLat = lat + dLat
        val minLon = lon - dLon
        val maxLon = lon + dLon

        val ids = ArrayList<Long>()
        db.rawQuery(
            """
            SELECT id FROM seg_rtree
            WHERE maxLat >= ? AND minLat <= ? AND maxLon >= ? AND minLon <= ?
            """.trimIndent(),
            arrayOf(minLat.toString(), maxLat.toString(), minLon.toString(), maxLon.toString()),
        ).use { c ->
            while (c.moveToNext()) {
                ids.add(c.getLong(0))
            }
        }
        return ids.mapNotNull { getSegment(it) }
    }

    @Synchronized
    override fun getSegment(id: Long): WaySegment? {
        segmentCache[id]?.let { return it }
        val db = openReadOnly() ?: return null
        var seg: WaySegment? = null
        val nbrs = HashSet<Long>()
        db.rawQuery("SELECT neighbour_id FROM neighbour WHERE segment_id = ?", arrayOf(id.toString())).use { nc ->
            while (nc.moveToNext()) nbrs.add(nc.getLong(0))
        }
        db.rawQuery(
            "SELECT id, way_id, name, highway, length_m, bearing_deg, geom, start_node, end_node FROM segment WHERE id = ?",
            arrayOf(id.toString()),
        ).use { c ->
            if (c.moveToFirst()) {
                val pts = parseGeomJson(c.getString(6))
                if (pts.size >= 2) {
                    seg = WaySegment(
                        id = c.getLong(0),
                        wayId = c.getLong(1),
                        name = c.getString(2) ?: "",
                        highway = c.getString(3) ?: "",
                        lengthM = c.getDouble(4),
                        bearingDeg = c.getDouble(5),
                        points = pts,
                        startNode = c.getLong(7),
                        endNode = c.getLong(8),
                        neighbours = nbrs,
                    )
                }
            }
        }
        if (seg != null) {
            if (segmentCache.size > 4000) segmentCache.clear()
            segmentCache[id] = seg!!
        }
        return seg
    }

    override fun areNeighboursWithin2Hops(segA: Long, segB: Long): Boolean {
        if (segA == segB) return true
        val a = getSegment(segA) ?: return false
        if (segB in a.neighbours) return true
        for (mid in a.neighbours) {
            val m = getSegment(mid) ?: continue
            if (segB in m.neighbours) return true
        }
        return false
    }

    /** Queries all segments inside a radius [radiusM] around ([centerLat], [centerLon]) off the main thread. */
    suspend fun querySegmentsInRadius(centerLat: Double, centerLon: Double, radiusM: Double): List<WaySegment> =
        withContext(Dispatchers.IO) {
            val cand = queryCandidatesWithinM(centerLat, centerLon, radiusM)
            cand.filter { seg ->
                val mid = seg.points[seg.points.size / 2]
                Geo.distanceM(centerLat, centerLon, mid.lat, mid.lon) <= radiusM
            }
        }

    private fun querySize(uri: Uri): Long? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    companion object {
        fun parseGeomJson(geom: String): List<RoutePoint> {
            // Parses compact JSON array of pairs: [[lat,lon],[lat,lon],...]
            val matches = Regex("""\[\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*]""").findAll(geom)
            val list = ArrayList<RoutePoint>()
            for (m in matches) {
                val lat = m.groupValues[1].toDoubleOrNull() ?: continue
                val lon = m.groupValues[2].toDoubleOrNull() ?: continue
                list.add(RoutePoint(lat, lon))
            }
            return list
        }

        fun readAndValidateInfo(file: File): WaysInfo {
            if (!file.exists() || file.length() < 1024) {
                throw IllegalArgumentException("File is too small to be a ways.sqlite database")
            }
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                val requiredTables = listOf("segment", "neighbour", "meta", "seg_rtree")
                for (tbl in requiredTables) {
                    db.rawQuery(
                        "SELECT name FROM sqlite_master WHERE (type='table' OR type='virtual') AND name=?",
                        arrayOf(tbl),
                    ).use { c ->
                        if (!c.moveToFirst()) {
                            throw IllegalArgumentException("Missing required table '$tbl' in ways.sqlite")
                        }
                    }
                }

                var segCount = 0
                db.rawQuery("SELECT COUNT(*) FROM segment", null).use { c ->
                    if (c.moveToFirst()) segCount = c.getInt(0)
                }

                var createdStr = ""
                var centerStr = "0.0,0.0"
                var radiusKm = 0.0
                var sourceStr = ""
                var totalKm = 0.0
                db.rawQuery("SELECT created, center, radius, source_timestamp, total_km FROM meta LIMIT 1", null).use { c ->
                    if (!c.moveToFirst()) throw IllegalArgumentException("meta table is empty in ways.sqlite")
                    createdStr = c.getString(0) ?: ""
                    centerStr = c.getString(1) ?: "0.0,0.0"
                    radiusKm = c.getDouble(2)
                    sourceStr = c.getString(3) ?: ""
                    totalKm = c.getDouble(4)
                }

                val centerParts = centerStr.split(',')
                val cLat = centerParts.getOrNull(0)?.trim()?.toDoubleOrNull() ?: 0.0
                val cLon = centerParts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: 0.0
                val createdInst = runCatching { Instant.parse(createdStr) }.getOrElse { Instant.ofEpochMilli(file.lastModified()) }
                val sourceInst = runCatching { Instant.parse(sourceStr) }.getOrElse { createdInst }

                return WaysInfo(
                    file = file,
                    sizeBytes = file.length(),
                    centerLat = cLat,
                    centerLon = cLon,
                    radiusKm = radiusKm,
                    totalKm = totalKm,
                    segmentCount = segCount,
                    createdTime = createdInst,
                    sourceTime = sourceInst,
                )
            }
        }
    }
}
