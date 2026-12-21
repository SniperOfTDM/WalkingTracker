package com.you.walkingtracker.map

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

data class MapInfo(
    val file: File,
    val sizeBytes: Long,
    /** When the OSM data was cut (from PMTiles metadata), or import time as fallback. */
    val dataTime: Instant,
    val dataTimeFromMetadata: Boolean,
    val minZoom: Int,
    val maxZoom: Int,
) {
    fun ageDays(now: Instant = Instant.now()): Long = ChronoUnit.DAYS.between(dataTime, now).coerceAtLeast(0)

    /** MapLibre Native local PMTiles URL. */
    val pmtilesUrl: String get() = "pmtiles://file://${file.absolutePath}"
}

sealed interface ImportState {
    data object Idle : ImportState
    data class Copying(val copiedBytes: Long, val totalBytes: Long?) : ImportState {
        val fraction: Float? get() = totalBytes?.takeIf { it > 0 }?.let { (copiedBytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }
    }
    data object Validating : ImportState
    data class Failed(val message: String) : ImportState
    data object Done : ImportState
}

/**
 * Owns the single offline map file in app-private storage (filesDir/maps/map.pmtiles).
 * The import copies into a temp file, validates the PMTiles v3 header, and only then
 * replaces (deletes) the previous map.
 */
class MapFileManager(private val context: Context) {
    private val dir = File(context.filesDir, "maps")
    private val current = File(dir, "map.pmtiles")
    private val temp = File(dir, "map.pmtiles.importing")

    private val _mapInfo = MutableStateFlow<MapInfo?>(null)
    val mapInfo: StateFlow<MapInfo?> = _mapInfo.asStateFlow()

    private val _importState = MutableStateFlow<ImportState>(ImportState.Idle)
    val importState: StateFlow<ImportState> = _importState.asStateFlow()

    suspend fun refresh() = withContext(Dispatchers.IO) {
        if (temp.exists()) temp.delete() // leftover from an interrupted import
        _mapInfo.value = if (current.exists()) runCatching { readInfo(current) }.getOrNull() else null
    }

    fun clearImportState() {
        if (_importState.value !is ImportState.Copying) _importState.value = ImportState.Idle
    }

    suspend fun deleteMap() = withContext(Dispatchers.IO) {
        if (temp.exists()) temp.delete()
        if (current.exists()) current.delete()
        _mapInfo.value = null
        _importState.value = ImportState.Idle
    }

    suspend fun import(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (_importState.value is ImportState.Copying || _importState.value is ImportState.Validating) return@withContext false
        try {
            dir.mkdirs()
            if (temp.exists()) temp.delete()
            val total = querySize(uri)
            _importState.value = ImportState.Copying(0, total)
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Cannot open the selected file")
            input.use { ins ->
                temp.outputStream().buffered(1 shl 20).use { out ->
                    val buf = ByteArray(1 shl 20)
                    var copied = 0L
                    var lastEmit = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        copied += n
                        if (copied - lastEmit >= (4 shl 20)) {
                            lastEmit = copied
                            _importState.value = ImportState.Copying(copied, total)
                        }
                    }
                    out.flush()
                    _importState.value = ImportState.Copying(copied, total)
                }
            }
            _importState.value = ImportState.Validating
            val info = readInfo(temp) // throws if not a valid PMTiles v3 vector archive
            // New copy is complete and valid: only now drop the old map.
            if (current.exists() && !current.delete()) throw IllegalStateException("Could not remove the old map")
            if (!temp.renameTo(current)) throw IllegalStateException("Could not move the new map into place")
            _mapInfo.value = info.copy(file = current)
            _importState.value = ImportState.Done
            true
        } catch (t: Throwable) {
            temp.delete()
            _importState.value = ImportState.Failed(t.message ?: t.javaClass.simpleName)
            if (t is kotlinx.coroutines.CancellationException) throw t
            false
        }
    }

    private fun querySize(uri: Uri): Long? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }

    companion object {
        private const val HEADER_LEN = 127

        /**
         * Smoke test of a PMTiles archive: magic "PMTiles", spec v3, MVT tiles.
         * Also extracts the OSM replication/build time from the JSON metadata for "map age".
         */
        fun readInfo(file: File): MapInfo {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < HEADER_LEN) throw IllegalArgumentException("File too small to be PMTiles")
                val h = ByteArray(HEADER_LEN)
                raf.readFully(h)
                val magic = String(h, 0, 7, Charsets.US_ASCII)
                if (magic != "PMTiles") throw IllegalArgumentException("Not a PMTiles file")
                val version = h[7].toInt()
                if (version != 3) throw IllegalArgumentException("PMTiles v$version not supported (need v3)")
                val bb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                val metaOffset = bb.getLong(24)
                val metaLength = bb.getLong(32)
                val internalCompression = h[97].toInt()
                val tileType = h[99].toInt()
                if (tileType != 1) throw IllegalArgumentException("Archive does not contain vector (MVT) tiles")
                val minZoom = h[100].toInt()
                val maxZoom = h[101].toInt()

                var dataTime: Instant? = null
                if (metaLength in 1..(8L shl 20) && metaOffset + metaLength <= raf.length()) {
                    val meta = ByteArray(metaLength.toInt())
                    raf.seek(metaOffset)
                    raf.readFully(meta)
                    dataTime = runCatching {
                        val jsonBytes = if (internalCompression == 2) {
                            GZIPInputStream(ByteArrayInputStream(meta)).use { it.readBytes() }
                        } else {
                            meta
                        }
                        val jsonString = String(jsonBytes, Charsets.UTF_8)
                        val ts = Regex(""""planetiler:osm:osmosisreplicationtime"\s*:\s*"([^"]+)"""")
                            .find(jsonString)?.groupValues?.get(1)
                            ?: Regex(""""planetiler:buildtime"\s*:\s*"([^"]+)"""")
                                .find(jsonString)?.groupValues?.get(1)
                        if (ts.isNullOrEmpty()) null else Instant.parse(ts)
                    }.getOrNull()
                }
                return MapInfo(
                    file = file,
                    sizeBytes = raf.length(),
                    dataTime = dataTime ?: Instant.ofEpochMilli(file.lastModified()),
                    dataTimeFromMetadata = dataTime != null,
                    minZoom = minZoom,
                    maxZoom = maxZoom,
                )
            }
        }
    }
}
