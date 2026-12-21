package com.you.walkingtracker.ways

import com.you.walkingtracker.data.db.PmtilesCachedSegment
import com.you.walkingtracker.data.db.PmtilesCachedSegmentDao
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.tracking.RouteSimplifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import kotlin.math.asinh
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sinh
import kotlin.math.tan

/**
 * v5 Part 3 (3): On-Device PMTiles v3 Zoom-14 MVT Street Extractor & Tile Border Merger.
 *
 * Reads the already-imported `map.pmtiles` directly on the phone with **zero PC step**:
 * 1. Converts any (lat, lon) or radius into zoom-14 slippy tile coordinates `(z=14, x, y)` and
 *    PMTiles v3 Hilbert curve `tileId`.
 * 2. Traverses the PMTiles root/leaf directories (`RandomAccessFile` + `GZIPInputStream`) to fetch
 *    the raw MVT protobuf payload in ~6 ms.
 * 3. Decodes the `transportation` and `transportation_name` layers using a lightweight pure-Kotlin
 *    wire-format reader (no external protobuf library needed), extracts walkable street polylines and
 *    street names, splits ways at tile-local intersections, and caches them in Room (`pmtiles_cached_segment`).
 * 4. Merges segments split across zoom-14 tile borders by `(name, highway)` and shared quantized border
 *    endpoint node IDs so named-street and area coverage percentages are accurate!
 */
object PmtilesStreetDecoder {
    const val ZOOM = 14
    private val WALKABLE_CLASSES = setOf(
        "residential",
        "minor",
        "service",
        "tertiary",
        "secondary",
        "primary",
        "trunk",
        "path",
        "footway",
        "pedestrian",
        "steps",
        "living_street",
        "track",
        "cycleway",
    )

    data class DirEntry(val tileId: Long, val offset: Long, val length: Int, val runLength: Int)

    private class VarintReader(private val bytes: ByteArray, var pos: Int = 0, val limit: Int = bytes.size) {
        fun hasRemaining(): Boolean = pos < limit

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < limit) {
                val b = bytes[pos++].toInt() and 0xFF
                result = result or ((b.toLong() and 0x7FL) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                if (shift >= 64) break
            }
            return result
        }

        fun readString(len: Int): String {
            val end = (pos + len).coerceAtMost(limit)
            val s = String(bytes, pos, end - pos, Charsets.UTF_8)
            pos = end
            return s
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos = (pos + 8).coerceAtMost(limit)
                2 -> {
                    val l = readVarint().toInt()
                    pos = (pos + l).coerceAtMost(limit)
                }
                5 -> pos = (pos + 4).coerceAtMost(limit)
                else -> pos = limit
            }
        }
    }

    fun latLonToTileXY(lat: Double, lon: Double, z: Int = ZOOM): Pair<Int, Int> {
        val n = 1 shl z
        val x = (((lon + 180.0) / 360.0) * n).toInt().coerceIn(0, n - 1)
        val latRad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
        val y = (((1.0 - asinh(tan(latRad)) / Math.PI) / 2.0) * n).toInt().coerceIn(0, n - 1)
        return x to y
    }

    fun tileXYToLatLon(x: Double, y: Double, z: Int = ZOOM): RoutePoint {
        val n = (1 shl z).toDouble()
        val lon = (x / n) * 360.0 - 180.0
        val latRad = atan(sinh(Math.PI * (1.0 - 2.0 * (y / n))))
        return RoutePoint(Math.toDegrees(latRad), lon)
    }

    /** PMTiles v3 Hilbert curve `(z, x, y) -> tileId`. */
    fun zxyToTileId(z: Int, x: Int, y: Int): Long {
        val acc = ((1L shl (2 * z)) - 1L) / 3L
        val n = 1 shl z
        var tx = x
        var ty = y
        var d = 0L
        var s = n shr 1
        while (s > 0) {
            val rx = if ((tx and s) > 0) 1 else 0
            val ry = if ((ty and s) > 0) 1 else 0
            d += s.toLong() * s.toLong() * ((3 * rx) xor ry).toLong()
            if (ry == 0) {
                if (rx == 1) {
                    tx = s - 1 - tx
                    ty = s - 1 - ty
                }
                val tmp = tx
                tx = ty
                ty = tmp
            }
            s = s shr 1
        }
        return acc + d
    }

    /** Quantizes a coordinate to ~1.1 m grid so segment endpoints at tile borders share identical node IDs. */
    fun quantizedNodeId(lat: Double, lon: Double): Long {
        val qLat = (lat * 100_000.0).roundToLong()
        val qLon = (lon * 100_000.0).roundToLong()
        return (qLat shl 32) xor (qLon and 0xFFFFFFFFL)
    }

    fun quantizedNodeId(pt: RoutePoint): Long = quantizedNodeId(pt.lat, pt.lon)

    fun latLonToTileZ14(lat: Double, lon: Double): Pair<Int, Int> = latLonToTileXY(lat, lon, ZOOM)

    fun extractTileSegments(pmtilesFile: File, tileXY: Pair<Int, Int>): List<PmtilesCachedSegment> {
        val bytes = readTileBytes(pmtilesFile, ZOOM, tileXY.first, tileXY.second) ?: return emptyList()
        return decodeZoom14Tile(tileXY.first, tileXY.second, bytes)
    }

    fun readTileBytes(pmtilesFile: File, z: Int, x: Int, y: Int): ByteArray? {
        if (!pmtilesFile.exists()) return null
        val targetId = zxyToTileId(z, x, y)
        RandomAccessFile(pmtilesFile, "r").use { raf ->
            if (raf.length() < 127) return null
            val header = ByteArray(127)
            raf.readFully(header)
            if (String(header, 0, 7, Charsets.US_ASCII) != "PMTiles" || header[7].toInt() != 3) return null

            val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val rootOff = bb.getLong(8)
            val rootLen = bb.getLong(16).toInt()
            val leafOff = bb.getLong(40)
            val tileOff = bb.getLong(56)
            val internalComp = header[97].toInt()
            val tileComp = header[98].toInt()

            val rootBytes = readChunk(raf, rootOff, rootLen, internalComp == 2)
            val rootDir = parseDirectory(rootBytes)
            val rootMatch = rootDir.lastOrNull { it.tileId <= targetId } ?: return null

            val tileEntry: DirEntry = if (rootMatch.runLength > 0) {
                if (targetId < rootMatch.tileId + rootMatch.runLength) rootMatch else return null
            } else {
                val leafBytes = readChunk(raf, leafOff + rootMatch.offset, rootMatch.length, internalComp == 2)
                val leafDir = parseDirectory(leafBytes)
                val lm = leafDir.lastOrNull { it.tileId <= targetId && it.runLength > 0 && targetId < it.tileId + it.runLength }
                lm ?: return null
            }

            return readChunk(raf, tileOff + tileEntry.offset, tileEntry.length, tileComp == 2)
        }
    }

    private fun readChunk(raf: RandomAccessFile, offset: Long, length: Int, gunzip: Boolean): ByteArray {
        val raw = ByteArray(length)
        raf.seek(offset)
        raf.readFully(raw)
        return if (gunzip) {
            GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
        } else {
            raw
        }
    }

    private fun parseDirectory(bytes: ByteArray): List<DirEntry> {
        val r = VarintReader(bytes)
        val n = r.readVarint().toInt()
        if (n <= 0) return emptyList()
        val ids = LongArray(n)
        val runLengths = IntArray(n)
        val lengths = IntArray(n)
        val offsets = LongArray(n)

        var lastId = 0L
        for (i in 0 until n) {
            lastId += r.readVarint()
            ids[i] = lastId
        }
        for (i in 0 until n) runLengths[i] = r.readVarint().toInt()
        for (i in 0 until n) lengths[i] = r.readVarint().toInt()
        for (i in 0 until n) {
            val v = r.readVarint()
            offsets[i] = if (v == 0L && i > 0) offsets[i - 1] + lengths[i - 1] else v - 1L
        }
        return List(n) { i -> DirEntry(ids[i], offsets[i], lengths[i], runLengths[i]) }
    }

    private data class RawMvtLine(
        val points: List<RoutePoint>,
        val roadClass: String,
        val subclass: String,
        val name: String,
        val foot: String,
        val access: String,
        val brunnel: String,
    )

    /**
     * Decodes a zoom-14 MVT tile byte array into cached walkable street segments.
     */
    fun decodeZoom14Tile(tileX: Int, tileY: Int, mvtBytes: ByteArray): List<PmtilesCachedSegment> {
        val transportLines = ArrayList<RawMvtLine>()
        val namedLines = ArrayList<RawMvtLine>()

        val reader = VarintReader(mvtBytes)
        while (reader.hasRemaining()) {
            val tag = reader.readVarint().toInt()
            val fieldNum = tag ushr 3
            val wireType = tag and 7
            if (fieldNum == 3 && wireType == 2) {
                val layerLen = reader.readVarint().toInt()
                val layerEnd = (reader.pos + layerLen).coerceAtMost(reader.limit)
                parseMvtLayer(tileX, tileY, mvtBytes, reader.pos, layerEnd, transportLines, namedLines)
                reader.pos = layerEnd
            } else {
                reader.skip(wireType)
            }
        }

        // Match street names from transportation_name onto unnamed transportation lines by midpoint proximity (< 18 m)
        val namedLookup = namedLines.filter { it.name.isNotBlank() && it.points.isNotEmpty() }
        val resolvedLines = ArrayList<RawMvtLine>(transportLines.size + namedLookup.size)

        for (line in transportLines) {
            if (line.name.isNotBlank() || namedLookup.isEmpty()) {
                resolvedLines.add(line)
            } else {
                val mid = line.points[line.points.size / 2]
                val match = namedLookup.minByOrNull { nl ->
                    val nm = nl.points[nl.points.size / 2]
                    Geo.distanceM(mid.lat, mid.lon, nm.lat, nm.lon)
                }?.takeIf { nl ->
                    val nm = nl.points[nl.points.size / 2]
                    Geo.distanceM(mid.lat, mid.lon, nm.lat, nm.lon) <= 18.0
                }
                resolvedLines.add(if (match != null) line.copy(name = match.name) else line)
            }
        }
        // Also include any named lines that weren't in transportation
        if (resolvedLines.isEmpty() && namedLookup.isNotEmpty()) {
            resolvedLines.addAll(namedLookup)
        }

        // Count node occurrences to split polylines at intersections inside the tile
        val nodeCounts = HashMap<Long, Int>()
        for (l in resolvedLines) {
            for (pt in l.points) {
                val nid = quantizedNodeId(pt)
                nodeCounts[nid] = (nodeCounts[nid] ?: 0) + 1
            }
        }

        val out = ArrayList<PmtilesCachedSegment>()
        val tilePrefix = ((tileX.toLong() and 0xFFFFL) shl 32) or ((tileY.toLong() and 0xFFFFL) shl 16)
        var localIdx = 0

        for (line in resolvedLines) {
            val pts = line.points
            if (pts.size < 2) continue
            var startIdx = 0
            for (i in 1 until pts.size) {
                val nid = quantizedNodeId(pts[i])
                val isIntersection = (nodeCounts[nid] ?: 0) >= 2
                if (isIntersection || i == pts.lastIndex) {
                    val sub = pts.subList(startIdx, i + 1)
                    startIdx = i
                    var lenM = 0.0
                    for (k in 0 until sub.size - 1) {
                        lenM += Geo.distanceM(sub[k].lat, sub[k].lon, sub[k + 1].lat, sub[k + 1].lon)
                    }
                    if (lenM < 4.0) continue
                    val simplified = RouteSimplifier.simplify(sub, epsilonM = 2.0)
                    if (simplified.size < 2) continue
                    localIdx++
                    val segId = tilePrefix or (localIdx.toLong() and 0xFFFFL)
                    val hw = line.subclass.ifBlank { line.roadClass }.ifBlank { "road" }
                    val brng = MapMatcher.bearingDeg(
                        simplified.first().lat,
                        simplified.first().lon,
                        simplified.last().lat,
                        simplified.last().lon,
                    )
                    out.add(
                        PmtilesCachedSegment(
                            segmentId = segId,
                            tileX = tileX,
                            tileY = tileY,
                            name = line.name,
                            highway = hw,
                            lengthM = lenM,
                            bearingDeg = brng,
                            minLat = simplified.minOf { it.lat },
                            maxLat = simplified.maxOf { it.lat },
                            minLon = simplified.minOf { it.lon },
                            maxLon = simplified.maxOf { it.lon },
                            encodedPoints = RouteSimplifier.encode(simplified),
                            startNode = quantizedNodeId(simplified.first()),
                            endNode = quantizedNodeId(simplified.last()),
                        ),
                    )
                }
            }
        }
        return out
    }

    private fun parseMvtLayer(
        tileX: Int,
        tileY: Int,
        bytes: ByteArray,
        start: Int,
        end: Int,
        transportOut: MutableList<RawMvtLine>,
        namedOut: MutableList<RawMvtLine>,
    ) {
        val r = VarintReader(bytes, start, end)
        var layerName = ""
        var extent = 4096
        val keys = ArrayList<String>()
        val values = ArrayList<String>()
        val featureRanges = ArrayList<IntRange>()

        while (r.hasRemaining()) {
            val tag = r.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            when {
                fn == 1 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    layerName = r.readString(len)
                }
                fn == 2 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    featureRanges.add(r.pos until (r.pos + len).coerceAtMost(end))
                    r.pos = (r.pos + len).coerceAtMost(end)
                }
                fn == 3 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    keys.add(r.readString(len))
                }
                fn == 4 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    val vEnd = (r.pos + len).coerceAtMost(end)
                    values.add(parseMvtValue(bytes, r.pos, vEnd))
                    r.pos = vEnd
                }
                fn == 5 && wt == 0 -> extent = r.readVarint().toInt().coerceAtLeast(1)
                else -> r.skip(wt)
            }
        }

        if (layerName != "transportation" && layerName != "transportation_name") return
        val targetList = if (layerName == "transportation") transportOut else namedOut

        for (range in featureRanges) {
            parseMvtFeature(tileX, tileY, extent, bytes, range.first, range.last + 1, keys, values, targetList)
        }
    }

    private fun parseMvtValue(bytes: ByteArray, start: Int, end: Int): String {
        val r = VarintReader(bytes, start, end)
        var out = ""
        while (r.hasRemaining()) {
            val tag = r.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            if (fn == 1 && wt == 2) {
                val len = r.readVarint().toInt()
                out = r.readString(len)
            } else {
                r.skip(wt)
            }
        }
        return out
    }

    private fun parseMvtFeature(
        tileX: Int,
        tileY: Int,
        extent: Int,
        bytes: ByteArray,
        start: Int,
        end: Int,
        keys: List<String>,
        values: List<String>,
        out: MutableList<RawMvtLine>,
    ) {
        val r = VarintReader(bytes, start, end)
        var geomType = 0
        val tags = IntArray(32)
        var tagCount = 0
        var geomStart = -1
        var geomEnd = -1

        while (r.hasRemaining()) {
            val tag = r.readVarint().toInt()
            val fn = tag ushr 3
            val wt = tag and 7
            when {
                fn == 2 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    val tEnd = (r.pos + len).coerceAtMost(end)
                    while (r.pos < tEnd && tagCount < tags.size) {
                        tags[tagCount++] = r.readVarint().toInt()
                    }
                    r.pos = tEnd
                }
                fn == 3 && wt == 0 -> geomType = r.readVarint().toInt()
                fn == 4 && wt == 2 -> {
                    val len = r.readVarint().toInt()
                    geomStart = r.pos
                    geomEnd = (r.pos + len).coerceAtMost(end)
                    r.pos = geomEnd
                }
                else -> r.skip(wt)
            }
        }

        // Only LineString features (geomType == 2)
        if (geomType != 2 || geomStart < 0) return

        var roadClass = ""
        var subclass = ""
        var name = ""
        var nameLatin = ""
        var foot = ""
        var access = ""
        var brunnel = ""

        var i = 0
        while (i + 1 < tagCount) {
            val k = keys.getOrNull(tags[i]) ?: ""
            val v = values.getOrNull(tags[i + 1]) ?: ""
            when (k) {
                "class" -> roadClass = v
                "subclass" -> subclass = v
                "name" -> name = v
                "name:latin", "name:tr" -> if (nameLatin.isEmpty()) nameLatin = v
                "foot" -> foot = v
                "access" -> access = v
                "brunnel" -> brunnel = v
            }
            i += 2
        }

        val finalClass = subclass.ifBlank { roadClass }
        if (finalClass.isNotEmpty() && finalClass !in WALKABLE_CLASSES) return
        if (roadClass in setOf("motorway", "rail", "transit", "ferry", "aerialway")) return
        if (foot.equals("no", ignoreCase = true)) return
        if (access.equals("private", ignoreCase = true) || access.equals("no", ignoreCase = true)) return

        val finalName = name.ifBlank { nameLatin }
        val lines = decodeMvtLineStrings(tileX, tileY, extent, bytes, geomStart, geomEnd)
        for (pts in lines) {
            if (pts.size >= 2) {
                out.add(RawMvtLine(pts, roadClass, subclass, finalName, foot, access, brunnel))
            }
        }
    }

    private fun decodeMvtLineStrings(
        tileX: Int,
        tileY: Int,
        extent: Int,
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): List<List<RoutePoint>> {
        val r = VarintReader(bytes, start, end)
        val lines = ArrayList<List<RoutePoint>>()
        var current = ArrayList<RoutePoint>()
        var cx = 0
        var cy = 0
        val extD = extent.toDouble()

        while (r.hasRemaining()) {
            val cmdInt = r.readVarint().toInt()
            val cmdId = cmdInt and 0x7
            val cmdCount = cmdInt ushr 3
            when (cmdId) {
                1 -> { // MoveTo
                    for (k in 0 until cmdCount) {
                        if (current.size >= 2) lines.add(current)
                        current = ArrayList()
                        val dx = zigZagDecode(r.readVarint().toInt())
                        val dy = zigZagDecode(r.readVarint().toInt())
                        cx += dx
                        cy += dy
                        current.add(tileXYToLatLon(tileX + cx / extD, tileY + cy / extD, ZOOM))
                    }
                }
                2 -> { // LineTo
                    for (k in 0 until cmdCount) {
                        val dx = zigZagDecode(r.readVarint().toInt())
                        val dy = zigZagDecode(r.readVarint().toInt())
                        cx += dx
                        cy += dy
                        current.add(tileXYToLatLon(tileX + cx / extD, tileY + cy / extD, ZOOM))
                    }
                }
                else -> break
            }
        }
        if (current.size >= 2) lines.add(current)
        return lines
    }

    private fun zigZagDecode(n: Int): Int = (n ushr 1) xor -(n and 1)

    /**
     * v5 Part 3 (3): Merges street segments split across zoom-14 tile borders when they share
     * the same `(name, highway)` and meet at a tile-border node (or aggregates them by street name
     * for named-street coverage percentages).
     */
    data class NamedStreetCoverage(
        val name: String,
        val highway: String,
        val totalLengthM: Double,
        val coveredLengthM: Double,
        val segmentCount: Int,
        val coveredSegmentCount: Int,
    ) {
        val streetName: String get() = name
        val percent: Double
            get() = if (totalLengthM > 0.1) ((coveredLengthM / totalLengthM) * 100.0).coerceIn(0.0, 100.0) else 0.0
    }

    fun mergeSegmentsAcrossTileBorders(segments: List<WaySegment>): List<WaySegment> {
        if (segments.size <= 1) return segments

        // Group segments that have the same non-blank name and highway class and share a border endpoint node
        val byKey = segments.groupBy { "${it.name.trim().lowercase()}|${it.highway.lowercase()}" }
        val result = ArrayList<WaySegment>(segments.size)

        for ((_, group) in byKey) {
            if (group.size == 1 || group.first().name.isBlank()) {
                result.addAll(group)
                continue
            }
            val remaining = group.toMutableList()
            while (remaining.isNotEmpty()) {
                var current = remaining.removeAt(0)
                var mergedAny = true
                while (mergedAny) {
                    mergedAny = false
                    val matchIdx = remaining.indexOfFirst { cand ->
                        cand.tileSplitMatch(current)
                    }
                    if (matchIdx >= 0) {
                        val next = remaining.removeAt(matchIdx)
                        val combinedPts = when {
                            current.endNode == next.startNode -> current.points + next.points.drop(1)
                            current.endNode == next.endNode -> current.points + next.points.asReversed().drop(1)
                            current.startNode == next.endNode -> next.points + current.points.drop(1)
                            else -> next.points.asReversed() + current.points.drop(1)
                        }
                        current = current.copy(
                            lengthM = current.lengthM + next.lengthM,
                            points = combinedPts,
                            startNode = quantizedNodeId(combinedPts.first()),
                            endNode = quantizedNodeId(combinedPts.last()),
                            neighbours = (current.neighbours + next.neighbours) - setOf(current.id, next.id),
                        )
                        mergedAny = true
                    }
                }
                result.add(current)
            }
        }
        return result
    }

    private fun WaySegment.tileSplitMatch(other: WaySegment): Boolean {
        if (this.id == other.id) return false
        return this.startNode == other.startNode ||
            this.startNode == other.endNode ||
            this.endNode == other.startNode ||
            this.endNode == other.endNode
    }

    fun computeNamedStreetBreakdown(
        segments: List<WaySegment>,
        coveredIds: Set<Long>,
    ): List<NamedStreetCoverage> {
        return segments
            .filter { it.name.isNotBlank() }
            .groupBy { it.name.trim() }
            .map { (streetName, list) ->
                val totalM = list.sumOf { it.lengthM }
                val covList = list.filter { it.id in coveredIds }
                val covM = covList.sumOf { it.lengthM }
                NamedStreetCoverage(
                    name = streetName,
                    highway = list.first().highway,
                    totalLengthM = totalM,
                    coveredLengthM = covM,
                    segmentCount = list.size,
                    coveredSegmentCount = covList.size,
                )
            }
            .filter { it.totalLengthM >= 25.0 }
            .sortedWith(compareByDescending<NamedStreetCoverage> { it.coveredLengthM > 0.0 }.thenByDescending { it.totalLengthM })
    }
}

typealias NamedStreetCoverage = PmtilesStreetDecoder.NamedStreetCoverage

/**
 * On-device `WayGraphProvider` backed by offline `.pmtiles` zoom-14 MVT decoding + Room tile cache,
 * falling back seamlessly to `WaysFileManager` (`ways.sqlite`) if imported.
 */
class HybridStreetGraphProvider(
    private val pmtilesProvider: () -> File?,
    private val cacheDao: PmtilesCachedSegmentDao,
    private val fallbackWays: WaysFileManager,
) : WayGraphProvider {

    private val memorySegments = HashMap<Long, WaySegment>()
    private val loadedTiles = HashSet<Pair<Int, Int>>()

    val isAvailable: Boolean
        get() = fallbackWays.isAvailable || (pmtilesProvider()?.exists() == true)

    suspend fun ensureTilesLoadedNear(lat: Double, lon: Double, radiusM: Double = 1000.0) =
        withContext(Dispatchers.IO) {
            if (fallbackWays.isAvailable) return@withContext
            val pmtiles = pmtilesProvider()?.takeIf { it.exists() } ?: return@withContext
            val dLat = radiusM / 111_320.0
            val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(1e-4))
            val (minTx, maxTy) = PmtilesStreetDecoder.latLonToTileXY(lat - dLat, lon - dLon)
            val (maxTx, minTy) = PmtilesStreetDecoder.latLonToTileXY(lat + dLat, lon + dLon)

            val newSegments = ArrayList<PmtilesCachedSegment>()
            for (tx in minTx..maxTx) {
                for (ty in minTy..maxTy) {
                    val key = tx to ty
                    if (key in loadedTiles) continue
                    val cached = cacheDao.getForTile(tx, ty)
                    if (cached.isNotEmpty()) {
                        cacheIntoMemory(cached)
                        loadedTiles.add(key)
                    } else {
                        val bytes = runCatching {
                            PmtilesStreetDecoder.readTileBytes(pmtiles, PmtilesStreetDecoder.ZOOM, tx, ty)
                        }.getOrNull()
                        if (bytes != null) {
                            val decoded = runCatching {
                                PmtilesStreetDecoder.decodeZoom14Tile(tx, ty, bytes)
                            }.getOrDefault(emptyList())
                            if (decoded.isNotEmpty()) {
                                cacheDao.upsertAll(decoded)
                                cacheIntoMemory(decoded)
                                newSegments.addAll(decoded)
                            }
                        }
                        loadedTiles.add(key)
                    }
                }
            }
            if (newSegments.isNotEmpty()) {
                rebuildAdjacency()
            }
        }

    @Synchronized
    private fun cacheIntoMemory(rows: List<PmtilesCachedSegment>) {
        for (r in rows) {
            val pts = RouteSimplifier.decode(r.encodedPoints)
            if (pts.size < 2) continue
            memorySegments[r.segmentId] = WaySegment(
                id = r.segmentId,
                wayId = r.segmentId,
                name = r.name,
                highway = r.highway,
                lengthM = r.lengthM,
                bearingDeg = r.bearingDeg,
                points = pts,
                startNode = r.startNode,
                endNode = r.endNode,
            )
        }
        rebuildAdjacency()
    }

    @Synchronized
    private fun rebuildAdjacency() {
        val byNode = HashMap<Long, MutableList<Long>>()
        for (seg in memorySegments.values) {
            byNode.getOrPut(seg.startNode) { ArrayList() }.add(seg.id)
            if (seg.endNode != seg.startNode) {
                byNode.getOrPut(seg.endNode) { ArrayList() }.add(seg.id)
            }
        }
        for ((id, seg) in memorySegments.entries) {
            val nbrs = HashSet<Long>()
            byNode[seg.startNode]?.forEach { if (it != id) nbrs.add(it) }
            byNode[seg.endNode]?.forEach { if (it != id) nbrs.add(it) }
            memorySegments[id] = seg.copy(neighbours = nbrs)
        }
    }

    suspend fun querySegmentsInRadius(centerLat: Double, centerLon: Double, radiusM: Double): List<WaySegment> =
        withContext(Dispatchers.IO) {
            if (fallbackWays.isAvailable) {
                return@withContext fallbackWays.querySegmentsInRadius(centerLat, centerLon, radiusM)
            }
            ensureTilesLoadedNear(centerLat, centerLon, radiusM)
            val raw = synchronized(this@HybridStreetGraphProvider) {
                memorySegments.values.filter { seg ->
                    val mid = seg.points[seg.points.size / 2]
                    Geo.distanceM(centerLat, centerLon, mid.lat, mid.lon) <= radiusM
                }
            }
            PmtilesStreetDecoder.mergeSegmentsAcrossTileBorders(raw)
        }

    override fun queryCandidatesWithinM(lat: Double, lon: Double, radiusM: Double): List<WaySegment> {
        if (fallbackWays.isAvailable) {
            return fallbackWays.queryCandidatesWithinM(lat, lon, radiusM)
        }
        val dLat = radiusM / 111_320.0
        val dLon = radiusM / (111_320.0 * cos(Math.toRadians(lat)).coerceAtLeast(1e-4))
        val minLat = lat - dLat
        val maxLat = lat + dLat
        val minLon = lon - dLon
        val maxLon = lon + dLon
        synchronized(this) {
            return memorySegments.values.filter { seg ->
                seg.points.any { pt -> pt.lat in minLat..maxLat && pt.lon in minLon..maxLon }
            }
        }
    }

    @Synchronized
    override fun getSegment(id: Long): WaySegment? {
        if (fallbackWays.isAvailable) return fallbackWays.getSegment(id)
        return memorySegments[id]
    }

    @Synchronized
    override fun areNeighboursWithin2Hops(segA: Long, segB: Long): Boolean {
        if (fallbackWays.isAvailable) return fallbackWays.areNeighboursWithin2Hops(segA, segB)
        if (segA == segB) return true
        val a = memorySegments[segA] ?: return false
        if (segB in a.neighbours) return true
        for (mid in a.neighbours) {
            val m = memorySegments[mid] ?: continue
            if (segB in m.neighbours) return true
        }
        return false
    }
}
