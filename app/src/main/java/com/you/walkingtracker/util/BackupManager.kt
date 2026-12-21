package com.you.walkingtracker.util

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.MainActivity
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.CoveredSegment
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlacePairName
import com.you.walkingtracker.data.db.RouteFingerprint
import com.you.walkingtracker.data.db.RouteGeometry
import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.TreadmillSpeedSource
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkMode
import com.you.walkingtracker.data.db.WalkSegment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream
import kotlin.system.exitProcess

/**
 * v5 Part 3 (6): Streaming JSON Backup & Restore + Legacy `.zip` Import Support.
 *
 * - Primary Export: Streams a single `.json` file using a pure-Kotlin streaming [PureJsonWriter]
 *   (avoiding OOM on large track_point tables AND working 100% natively in JVM unit tests without
 *   Android `android.util.JsonWriter` or `org.json.JSONObject` stubs) containing `schemaVersion`,
 *   `exportedAtMs`, `settings`, `places`, `placePairNames`, `walks`, `trackPoints`, `stepDays`,
 *   `stops`, `coveredSegments`, `routeFingerprints`, and `routeGeometries`.
 * - Primary Import: Validates `schemaVersion` (`1..AppDatabase.SCHEMA_VERSION`) and supports both
 *   **MERGE** (inserts non-duplicate walks/places/steps/coverage without wiping current data) and
 *   **REPLACE** (wipes tables and restores the JSON snapshot).
 * - Legacy `.zip` backups from v3/v4 remain readable (import-only).
 * - Automatic Weekly SAF folder backup (`writeWeeklyBackupToSafFolder`) keeps the last 5 `.json` backups.
 */
object BackupManager {
    private const val ENTRY_DB = "walkingtracker.db"
    private const val ENTRY_SETTINGS = "settings.json"
    private const val ENTRY_META = "backup_meta.json"

    enum class RestoreMode { MERGE, REPLACE }

    data class BackupSnapshot(
        val schemaVersion: Int,
        val exportedAtMs: Long,
        val settingsJson: String,
        val places: List<Place>,
        val placePairNames: List<PlacePairName>,
        val walks: List<Walk>,
        val trackPoints: List<TrackPoint>,
        val stepDays: List<StepDay>,
        val stops: List<Stop>,
        val coveredSegments: List<CoveredSegment>,
        val routeFingerprints: List<RouteFingerprint>,
        val routeGeometries: List<RouteGeometry>,
        val walkSegments: List<WalkSegment> = emptyList(),
    )

    data class BackupInspection(
        val valid: Boolean,
        val isLegacyZip: Boolean,
        val schemaVersion: Int,
        val walkCount: Int,
        val exportedAtMs: Long,
        val error: String? = null,
    )

    /**
     * Lightweight pure-Kotlin streaming JSON writer with zero Android class dependencies.
     */
    private class PureJsonWriter(private val out: Writer) {
        private val stack = IntArray(32)
        private var depth = 0
        private var needComma = false

        fun beginObject(): PureJsonWriter {
            beforeValue()
            out.write("{")
            stack[depth++] = 1
            needComma = false
            return this
        }

        fun endObject(): PureJsonWriter {
            depth--
            out.write("}")
            needComma = true
            return this
        }

        fun beginArray(): PureJsonWriter {
            beforeValue()
            out.write("[")
            stack[depth++] = 2
            needComma = false
            return this
        }

        fun endArray(): PureJsonWriter {
            depth--
            out.write("]")
            needComma = true
            return this
        }

        fun name(key: String): PureJsonWriter {
            if (needComma) out.write(",")
            writeEscapedString(key)
            out.write(":")
            needComma = false
            return this
        }

        fun value(v: String?): PureJsonWriter {
            beforeValue()
            if (v == null) out.write("null") else writeEscapedString(v)
            needComma = true
            return this
        }

        fun value(v: Long?): PureJsonWriter {
            beforeValue()
            out.write(v?.toString() ?: "null")
            needComma = true
            return this
        }

        fun value(v: Int?): PureJsonWriter {
            beforeValue()
            out.write(v?.toString() ?: "null")
            needComma = true
            return this
        }

        fun value(v: Double?): PureJsonWriter {
            beforeValue()
            if (v == null || !v.isFinite()) out.write("null") else out.write(v.toString())
            needComma = true
            return this
        }

        fun value(v: Boolean): PureJsonWriter {
            beforeValue()
            out.write(if (v) "true" else "false")
            needComma = true
            return this
        }

        fun flush() = out.flush()

        private fun beforeValue() {
            if (depth > 0 && stack[depth - 1] == 2 && needComma) {
                out.write(",")
            }
        }

        private fun writeEscapedString(s: String) {
            out.write("\"")
            for (i in s.indices) {
                when (val c = s[i]) {
                    '\"' -> out.write("\\\"")
                    '\\' -> out.write("\\\\")
                    '\b' -> out.write("\\b")
                    '\u000C' -> out.write("\\f")
                    '\n' -> out.write("\\n")
                    '\r' -> out.write("\\r")
                    '\t' -> out.write("\\t")
                    else -> {
                        if (c.code < 0x20) {
                            out.write(String.format("\\u%04x", c.code))
                        } else {
                            out.write(c.code)
                        }
                    }
                }
            }
            out.write("\"")
        }
    }

    /**
     * Pure-Kotlin recursive descent JSON parser returning `Map<String, Any?>` / `List<Any?>`
     * so JSON round-trip unit tests run natively on the JVM without `org.json` Android stubs.
     */
    private class PureJsonParser(private val s: String) {
        private var pos = 0

        fun parseObject(): Map<String, Any?> {
            skipWs()
            expect('{')
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWs()
                when (val c = next()) {
                    ',' -> continue
                    '}' -> return map
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos, got '$c'")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            skipWs()
            expect('[')
            val list = ArrayList<Any?>()
            skipWs()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWs()
                when (val c = next()) {
                    ',' -> continue
                    ']' -> return list
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos, got '$c'")
                }
            }
        }

        private fun parseValue(): Any? {
            skipWs()
            return when (val c = peek()) {
                '{' -> parseObject()
                '[' -> parseArray()
                '\"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected char '$c' at $pos")
            }
        }

        private fun parseString(): String {
            expect('\"')
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                if (c == '\"') return sb.toString()
                if (c == '\\') {
                    if (pos >= s.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = s[pos++]) {
                        '\"' -> sb.append('\"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = s.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            var isFloat = false
            if (peek() == '-') pos++
            while (pos < s.length) {
                val c = s[pos]
                if (c in '0'..'9') {
                    pos++
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    isFloat = true
                    pos++
                } else {
                    break
                }
            }
            val token = s.substring(start, pos)
            return if (isFloat) token.toDouble() else token.toLong()
        }

        private fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        private fun peek(): Char = if (pos < s.length) s[pos] else '\u0000'
        private fun next(): Char = if (pos < s.length) s[pos++] else '\u0000'

        private fun expect(expected: Char) {
            val actual = next()
            if (actual != expected) {
                throw IllegalArgumentException("Expected '$expected' at ${pos - 1}, got '$actual'")
            }
        }

        private fun expectLiteral(lit: String) {
            if (!s.startsWith(lit, pos)) {
                throw IllegalArgumentException("Expected '$lit' at $pos")
            }
            pos += lit.length
        }
    }

    /** Pure streaming writer so unit tests can round-trip [BackupSnapshot] in memory without Android Uri. */
    fun streamWriteJson(out: OutputStream, snapshot: BackupSnapshot) {
        val buffered = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))
        val writer = PureJsonWriter(buffered)
        writer.beginObject()
        writer.name("schemaVersion").value(snapshot.schemaVersion.toLong())
        writer.name("exportedAtMs").value(snapshot.exportedAtMs)
        writer.name("settings").value(snapshot.settingsJson)

        writer.name("places").beginArray()
        for (p in snapshot.places) {
            writer.beginObject()
            writer.name("id").value(p.id)
            writer.name("name").value(p.name)
            writer.name("lat").value(p.lat)
            writer.name("lon").value(p.lon)
            writer.name("radiusM").value(p.radiusM.toDouble())
            writer.name("type").value(p.type)
            writer.name("dormant").value(p.dormant)
            writer.name("dormantRadiusM").value(p.dormantRadiusM.toDouble())
            writer.name("treadmillExcluded").value(p.treadmillExcluded)
            writer.endObject()
        }
        writer.endArray()

        writer.name("placePairNames").beginArray()
        for (pn in snapshot.placePairNames) {
            writer.beginObject()
            writer.name("pairKey").value(pn.pairKey)
            writer.name("originPlaceId").value(pn.originPlaceId)
            writer.name("destinationPlaceId").value(pn.destinationPlaceId)
            writer.name("customName").value(pn.customName)
            writer.endObject()
        }
        writer.endArray()

        writer.name("walks").beginArray()
        for (w in snapshot.walks) {
            writer.beginObject()
            writer.name("id").value(w.id)
            writer.name("startTime").value(w.startTime)
            writer.name("endTime").value(w.endTime)
            writer.name("distanceM").value(w.distanceM)
            writer.name("movingTimeS").value(w.movingTimeS)
            writer.name("pausedTimeS").value(w.pausedTimeS)
            writer.name("avgSpeed").value(w.avgSpeed)
            writer.name("maxSpeed").value(w.maxSpeed)
            writer.name("steps").value(w.steps)
            writer.name("caloriesTotal").value(w.caloriesTotal)
            writer.name("caloriesActive").value(w.caloriesActive)
            writer.name("elevationGainM").value(w.elevationGainM)
            writer.name("floors").value(w.floors)
            writer.name("label").value(w.label)
            writer.name("originPlaceId").value(w.originPlaceId)
            writer.name("destinationPlaceId").value(w.destinationPlaceId)
            writer.name("batteryStartPct").value(w.batteryStartPct)
            writer.name("batteryEndPct").value(w.batteryEndPct)
            writer.name("isManualStart").value(w.isManualStart)
            writer.name("tags").value(w.tags)
            writer.name("isSuspect").value(w.isSuspect)
            writer.name("gapSpeedMps").value(w.gapSpeedMps)
            writer.name("waitingTimeS").value(w.waitingTimeS)
            writer.name("newRecords").value(w.newRecords)
            writer.name("isApproximateDistance").value(w.isApproximateDistance)
            writer.name("isLowQualityStride").value(w.isLowQualityStride)
            writer.name("mode").value(w.mode)
            writer.name("treadmillInclinePct").value(w.treadmillInclinePct.toDouble())
            writer.name("treadmillSpeedSource").value(w.treadmillSpeedSource)
            writer.name("treadmillDisplayDistanceM").value(w.treadmillDisplayDistanceM)
            writer.name("activity").value(w.activity)
            writer.name("walkDistanceM").value(w.walkDistanceM)
            writer.name("runDistanceM").value(w.runDistanceM)
            writer.name("walkTimeS").value(w.walkTimeS)
            writer.name("runTimeS").value(w.runTimeS)
            writer.name("best1kS").value(w.best1kS)
            writer.name("best1MiS").value(w.best1MiS)
            writer.name("best5kS").value(w.best5kS)
            writer.name("best10kS").value(w.best10kS)
            writer.endObject()
        }
        writer.endArray()

        writer.name("trackPoints").beginArray()
        for (tp in snapshot.trackPoints) {
            writer.beginObject()
            writer.name("id").value(tp.id)
            writer.name("walkId").value(tp.walkId)
            writer.name("time").value(tp.time)
            writer.name("lat").value(tp.lat)
            writer.name("lon").value(tp.lon)
            writer.name("accuracy").value(tp.accuracy.toDouble())
            writer.name("gpsSpeed").value(tp.gpsSpeed?.toDouble())
            writer.name("fusedSpeed").value(tp.fusedSpeed.toDouble())
            writer.name("cadence").value(tp.cadence.toDouble())
            writer.name("relAltitude").value(tp.relAltitude?.toDouble())
            writer.name("isVehicle").value(tp.isVehicle)
            writer.endObject()
        }
        writer.endArray()

        writer.name("stepDays").beginArray()
        for (sd in snapshot.stepDays) {
            writer.beginObject()
            writer.name("date").value(sd.date)
            writer.name("baseline").value(sd.baseline)
            writer.name("lastRaw").value(sd.lastRaw)
            writer.name("steps").value(sd.steps)
            writer.endObject()
        }
        writer.endArray()

        writer.name("stops").beginArray()
        for (st in snapshot.stops) {
            writer.beginObject()
            writer.name("id").value(st.id)
            writer.name("lat").value(st.lat)
            writer.name("lon").value(st.lon)
            writer.name("visitCount").value(st.visitCount)
            writer.name("avgWaitS").value(st.avgWaitS)
            writer.endObject()
        }
        writer.endArray()

        writer.name("coveredSegments").beginArray()
        for (cs in snapshot.coveredSegments) {
            writer.beginObject()
            writer.name("segmentId").value(cs.segmentId)
            writer.name("coveredFraction").value(cs.coveredFraction.toDouble())
            writer.name("firstWalked").value(cs.firstWalked)
            writer.name("lastWalked").value(cs.lastWalked)
            writer.name("timesWalked").value(cs.timesWalked)
            writer.endObject()
        }
        writer.endArray()

        writer.name("routeFingerprints").beginArray()
        for (fp in snapshot.routeFingerprints) {
            writer.beginObject()
            writer.name("walkId").value(fp.walkId)
            writer.name("routeKey").value(fp.routeKey)
            writer.name("originPlaceId").value(fp.originPlaceId)
            writer.name("destinationPlaceId").value(fp.destinationPlaceId)
            writer.name("startTime").value(fp.startTime)
            writer.name("orderedSegmentIds").value(fp.orderedSegmentIds)
            writer.name("timeAtDistanceSamples").value(fp.timeAtDistanceSamples)
            writer.name("totalDistanceM").value(fp.totalDistanceM)
            writer.name("totalTimeS").value(fp.totalTimeS)
            writer.endObject()
        }
        writer.endArray()

        writer.name("routeGeometries").beginArray()
        for (rg in snapshot.routeGeometries) {
            writer.beginObject()
            writer.name("walkId").value(rg.walkId)
            writer.name("startTime").value(rg.startTime)
            writer.name("pointCount").value(rg.pointCount)
            writer.name("minLat").value(rg.minLat)
            writer.name("maxLat").value(rg.maxLat)
            writer.name("minLon").value(rg.minLon)
            writer.name("maxLon").value(rg.maxLon)
            writer.name("encodedPoints").value(rg.encodedPoints)
            writer.endObject()
        }
        writer.endArray()

        writer.name("walkSegments").beginArray()
        for (seg in snapshot.walkSegments) {
            writer.beginObject()
            writer.name("id").value(seg.id)
            writer.name("walkId").value(seg.walkId)
            writer.name("type").value(seg.type)
            writer.name("startMs").value(seg.startMs)
            writer.name("endMs").value(seg.endMs)
            writer.name("distanceM").value(seg.distanceM)
            writer.name("steps").value(seg.steps)
            writer.name("avgPaceSecPerKm").value(seg.avgPaceSecPerKm)
            writer.name("recoveryTimeS").value(seg.recoveryTimeS)
            writer.name("recoveryDistanceM").value(seg.recoveryDistanceM)
            writer.endObject()
        }
        writer.endArray()

        writer.endObject()
        writer.flush()
    }

    /** Pure JSON parser so unit tests can verify round-trip serialization on the JVM. */
    @Suppress("UNCHECKED_CAST")
    fun parseJsonBackup(jsonText: String): BackupSnapshot {
        val root = PureJsonParser(jsonText).parseObject()
        val schema = (root["schemaVersion"] as? Number)?.toInt() ?: -1
        if (schema !in 1..AppDatabase.SCHEMA_VERSION) {
            throw IllegalArgumentException("Unsupported JSON schema version $schema")
        }
        val exportedAt = (root["exportedAtMs"] as? Number)?.toLong() ?: 0L
        val settingsStr = (root["settings"] as? String) ?: "{}"

        fun Map<String, Any?>.long(k: String, def: Long = 0L): Long = (this[k] as? Number)?.toLong() ?: def
        fun Map<String, Any?>.longOrNull(k: String): Long? = (this[k] as? Number)?.toLong()
        fun Map<String, Any?>.int(k: String, def: Int = 0): Int = (this[k] as? Number)?.toInt() ?: def
        fun Map<String, Any?>.intOrNull(k: String): Int? = (this[k] as? Number)?.toInt()
        fun Map<String, Any?>.double(k: String, def: Double = 0.0): Double = (this[k] as? Number)?.toDouble() ?: def
        fun Map<String, Any?>.doubleOrNull(k: String): Double? = (this[k] as? Number)?.toDouble()
        fun Map<String, Any?>.floatOrNull(k: String): Float? = (this[k] as? Number)?.toFloat()
        fun Map<String, Any?>.str(k: String, def: String = ""): String = (this[k] as? String) ?: def
        fun Map<String, Any?>.strOrNull(k: String): String? = this[k] as? String
        fun Map<String, Any?>.bool(k: String, def: Boolean = false): Boolean = (this[k] as? Boolean) ?: def

        fun <T> parseList(key: String, transform: (Map<String, Any?>) -> T): List<T> {
            val raw = root[key] as? List<*> ?: return emptyList()
            return raw.mapNotNull { item ->
                val obj = item as? Map<String, Any?> ?: return@mapNotNull null
                transform(obj)
            }
        }

        val places = parseList("places") { o ->
            Place(
                id = o.long("id"),
                name = o.str("name"),
                lat = o.double("lat"),
                lon = o.double("lon"),
                radiusM = o.double("radiusM", 100.0).toFloat(),
                type = o.str("type", "Other"),
                dormant = o.bool("dormant", true),
                dormantRadiusM = o.double("dormantRadiusM", 120.0).toFloat(),
                treadmillExcluded = o.bool("treadmillExcluded", false),
            )
        }

        val pairNames = parseList("placePairNames") { o ->
            PlacePairName(
                pairKey = o.str("pairKey"),
                originPlaceId = o.long("originPlaceId"),
                destinationPlaceId = o.long("destinationPlaceId"),
                customName = o.str("customName"),
            )
        }

        val walks = parseList("walks") { o ->
            Walk(
                id = o.long("id"),
                startTime = o.long("startTime"),
                endTime = o.longOrNull("endTime"),
                distanceM = o.double("distanceM", 0.0),
                movingTimeS = o.long("movingTimeS", 0L),
                pausedTimeS = o.long("pausedTimeS", 0L),
                avgSpeed = o.double("avgSpeed", 0.0),
                maxSpeed = o.double("maxSpeed", 0.0),
                steps = o.int("steps", 0),
                caloriesTotal = o.double("caloriesTotal", 0.0),
                caloriesActive = o.double("caloriesActive", 0.0),
                elevationGainM = o.double("elevationGainM", 0.0),
                floors = o.int("floors", 0),
                label = o.strOrNull("label"),
                originPlaceId = o.longOrNull("originPlaceId"),
                destinationPlaceId = o.longOrNull("destinationPlaceId"),
                batteryStartPct = o.intOrNull("batteryStartPct"),
                batteryEndPct = o.intOrNull("batteryEndPct"),
                isManualStart = o.bool("isManualStart", true),
                tags = o.str("tags", ""),
                isSuspect = o.bool("isSuspect", false),
                gapSpeedMps = o.double("gapSpeedMps", 0.0),
                waitingTimeS = o.long("waitingTimeS", 0L),
                newRecords = o.str("newRecords", ""),
                isApproximateDistance = o.bool("isApproximateDistance", false),
                isLowQualityStride = o.bool("isLowQualityStride", false),
                mode = o.str("mode", WalkMode.OUTDOOR.name),
                treadmillInclinePct = o.double("treadmillInclinePct", 0.0).toFloat(),
                treadmillSpeedSource = o.str("treadmillSpeedSource", TreadmillSpeedSource.STEPS.name),
                treadmillDisplayDistanceM = o.doubleOrNull("treadmillDisplayDistanceM"),
                activity = o.str("activity", WalkActivity.WALK.name),
                walkDistanceM = o.double("walkDistanceM", 0.0),
                runDistanceM = o.double("runDistanceM", 0.0),
                walkTimeS = o.long("walkTimeS", 0L),
                runTimeS = o.long("runTimeS", 0L),
                best1kS = o.longOrNull("best1kS"),
                best1MiS = o.longOrNull("best1MiS"),
                best5kS = o.longOrNull("best5kS"),
                best10kS = o.longOrNull("best10kS"),
            )
        }

        val trackPoints = parseList("trackPoints") { o ->
            TrackPoint(
                id = o.long("id", 0L),
                walkId = o.long("walkId"),
                time = o.long("time"),
                lat = o.double("lat"),
                lon = o.double("lon"),
                accuracy = o.double("accuracy", 5.0).toFloat(),
                gpsSpeed = o.floatOrNull("gpsSpeed"),
                fusedSpeed = o.double("fusedSpeed", 0.0).toFloat(),
                cadence = o.double("cadence", 0.0).toFloat(),
                relAltitude = o.floatOrNull("relAltitude"),
                isVehicle = o.bool("isVehicle", false),
            )
        }

        val stepDays = parseList("stepDays") { o ->
            StepDay(
                date = o.str("date"),
                baseline = o.long("baseline"),
                lastRaw = o.long("lastRaw"),
                steps = o.long("steps"),
            )
        }

        val stops = parseList("stops") { o ->
            Stop(
                id = o.long("id"),
                lat = o.double("lat"),
                lon = o.double("lon"),
                visitCount = o.int("visitCount", 1),
                avgWaitS = o.long("avgWaitS", 0L),
            )
        }

        val coveredSegments = parseList("coveredSegments") { o ->
            CoveredSegment(
                segmentId = o.long("segmentId"),
                coveredFraction = o.double("coveredFraction", 1.0).toFloat(),
                firstWalked = o.long("firstWalked"),
                lastWalked = o.long("lastWalked"),
                timesWalked = o.int("timesWalked", 1),
            )
        }

        val routeFingerprints = parseList("routeFingerprints") { o ->
            RouteFingerprint(
                walkId = o.long("walkId"),
                routeKey = o.str("routeKey"),
                originPlaceId = o.longOrNull("originPlaceId"),
                destinationPlaceId = o.longOrNull("destinationPlaceId"),
                startTime = o.long("startTime"),
                orderedSegmentIds = o.str("orderedSegmentIds"),
                timeAtDistanceSamples = o.str("timeAtDistanceSamples"),
                totalDistanceM = o.double("totalDistanceM"),
                totalTimeS = o.long("totalTimeS"),
            )
        }

        val routeGeometries = parseList("routeGeometries") { o ->
            RouteGeometry(
                walkId = o.long("walkId"),
                startTime = o.long("startTime"),
                pointCount = o.int("pointCount"),
                minLat = o.double("minLat"),
                maxLat = o.double("maxLat"),
                minLon = o.double("minLon"),
                maxLon = o.double("maxLon"),
                encodedPoints = o.str("encodedPoints"),
            )
        }

        val walkSegments = parseList("walkSegments") { o ->
            WalkSegment(
                id = o.long("id", 0L),
                walkId = o.long("walkId"),
                type = o.str("type", "WALK"),
                startMs = o.long("startMs"),
                endMs = o.long("endMs"),
                distanceM = o.double("distanceM", 0.0),
                steps = o.int("steps", 0),
                avgPaceSecPerKm = o.double("avgPaceSecPerKm", 0.0),
                recoveryTimeS = o.long("recoveryTimeS", 0L),
                recoveryDistanceM = o.double("recoveryDistanceM", 0.0),
            )
        }

        return BackupSnapshot(
            schemaVersion = schema,
            exportedAtMs = exportedAt,
            settingsJson = settingsStr,
            places = places,
            placePairNames = pairNames,
            walks = walks,
            trackPoints = trackPoints,
            stepDays = stepDays,
            stops = stops,
            coveredSegments = coveredSegments,
            routeFingerprints = routeFingerprints,
            routeGeometries = routeGeometries,
            walkSegments = walkSegments,
        )
    }

    private suspend fun buildLiveSnapshot(container: AppContainer): BackupSnapshot {
        val db = container.database
        val walks = db.walkDao().getAll()
        val points = if (walks.isEmpty()) emptyList() else db.trackPointDao().pointsForWalks(walks.map { it.id })
        return BackupSnapshot(
            schemaVersion = AppDatabase.SCHEMA_VERSION,
            exportedAtMs = System.currentTimeMillis(),
            settingsJson = container.settings.exportToJson(),
            places = db.placeDao().getAll(),
            placePairNames = db.placePairNameDao().getAll(),
            walks = walks,
            trackPoints = points,
            stepDays = db.stepDayDao().getAll(),
            stops = db.stopDao().getAllStops(),
            coveredSegments = db.coveredSegmentDao().getAll(),
            routeFingerprints = db.routeFingerprintDao().getAll(),
            routeGeometries = db.routeGeometryDao().getAll(),
            walkSegments = db.walkSegmentDao().getAll(),
        )
    }

    suspend fun exportJsonBackup(context: Context, container: AppContainer, targetUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val snapshot = buildLiveSnapshot(container)
                val outStream = context.contentResolver.openOutputStream(targetUri)
                    ?: throw IllegalStateException("Could not open output stream")
                outStream.use { rawOut ->
                    streamWriteJson(rawOut, snapshot)
                }
            }
        }

    /**
     * Weekly WorkManager SAF folder backup: writes `walkingtracker_backup_YYYYMMDD_HHMM.json`
     * into the user-selected SAF tree URI and trims older backups so only the last 5 remain.
     */
    suspend fun writeWeeklyBackupToSafFolder(context: Context, container: AppContainer): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val folderUriStr = container.settings.current().backupFolderUri
                if (folderUriStr.isBlank()) throw IllegalStateException("No SAF backup folder configured")
                val treeUri = Uri.parse(folderUriStr)
                val dir = DocumentFile.fromTreeUri(context, treeUri)
                    ?: throw IllegalStateException("Cannot access SAF backup folder")

                val stamp = DateTimeFormatter.ofPattern("yyyyMMdd_HHmm").withZone(ZoneOffset.UTC).format(Instant.now())
                val fileName = "walkingtracker_backup_$stamp.json"
                val doc = dir.createFile("application/json", fileName)
                    ?: throw IllegalStateException("Failed to create $fileName in SAF folder")

                val snapshot = buildLiveSnapshot(container)
                context.contentResolver.openOutputStream(doc.uri)?.use { out ->
                    streamWriteJson(out, snapshot)
                } ?: throw IllegalStateException("Could not open SAF output stream")

                // Keep only the last 5 backups
                val existingBackups = dir.listFiles()
                    .filter { it.name?.startsWith("walkingtracker_backup_") == true && it.name?.endsWith(".json") == true }
                    .sortedByDescending { it.name ?: "" }
                if (existingBackups.size > 5) {
                    existingBackups.drop(5).forEach { it.delete() }
                }
                fileName
            }
        }

    suspend fun inspectBackup(context: Context, sourceUri: Uri): BackupInspection =
        withContext(Dispatchers.IO) {
            try {
                val headBytes = context.contentResolver.openInputStream(sourceUri)?.use { ins ->
                    val b = ByteArray(4)
                    val n = ins.read(b)
                    if (n > 0) b.copyOf(n) else ByteArray(0)
                } ?: return@withContext BackupInspection(false, false, 0, 0, 0, "Cannot open selected file")

                // Check for legacy ZIP magic ('PK\x03\x04')
                val isZip = headBytes.size >= 2 && headBytes[0] == 'P'.code.toByte() && headBytes[1] == 'K'.code.toByte()
                if (isZip) {
                    return@withContext inspectLegacyZip(context, sourceUri)
                }

                val text = context.contentResolver.openInputStream(sourceUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                    ?: return@withContext BackupInspection(false, false, 0, 0, 0, "Cannot read JSON file")
                val snapshot = parseJsonBackup(text)
                BackupInspection(
                    valid = true,
                    isLegacyZip = false,
                    schemaVersion = snapshot.schemaVersion,
                    walkCount = snapshot.walks.size,
                    exportedAtMs = snapshot.exportedAtMs,
                )
            } catch (e: Exception) {
                BackupInspection(false, false, 0, 0, 0, e.message ?: e.javaClass.simpleName)
            }
        }

    suspend fun restoreBackup(
        context: Context,
        container: AppContainer,
        sourceUri: Uri,
        mode: RestoreMode,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val inspection = inspectBackup(context, sourceUri)
            if (!inspection.valid) throw IllegalArgumentException(inspection.error ?: "Invalid backup")

            if (inspection.isLegacyZip) {
                restoreLegacyZipAndRestart(context, container, sourceUri)
                return@runCatching "Restored legacy ZIP backup"
            }

            val jsonText = context.contentResolver.openInputStream(sourceUri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("Cannot read JSON backup")
            val snapshot = parseJsonBackup(jsonText)
            applyJsonSnapshot(container, snapshot, mode)
            "Restored ${snapshot.walks.size} walks (${mode.name})"
        }
    }

    suspend fun applyJsonSnapshot(
        container: AppContainer,
        snapshot: BackupSnapshot,
        mode: RestoreMode,
    ) {
        val db = container.database
        if (snapshot.settingsJson.isNotBlank() && snapshot.settingsJson.startsWith("{")) {
            container.settings.importFromJson(snapshot.settingsJson)
        }
        if (mode == RestoreMode.REPLACE) {
            db.clearAllTables()
        }

        val existingWalkTimes = db.walkDao().getAll().mapTo(HashSet()) { it.startTime }
        for (p in snapshot.places) {
            db.placeDao().insert(p)
        }
        for (pn in snapshot.placePairNames) {
            db.placePairNameDao().upsert(pn)
        }
        val pointsByWalkId = snapshot.trackPoints.groupBy { it.walkId }
        val fpByWalkId = snapshot.routeFingerprints.associateBy { it.walkId }
        val geomByWalkId = snapshot.routeGeometries.associateBy { it.walkId }

        for (w in snapshot.walks) {
            if (mode == RestoreMode.MERGE && w.startTime in existingWalkTimes) continue
            val newWalkId = db.walkDao().insert(if (mode == RestoreMode.MERGE) w.copy(id = 0) else w)
            val targetId = if (mode == RestoreMode.MERGE) newWalkId else w.id
            pointsByWalkId[w.id]?.forEach { tp ->
                db.trackPointDao().insert(tp.copy(id = 0, walkId = targetId))
            }
            fpByWalkId[w.id]?.let { fp ->
                db.routeFingerprintDao().upsert(fp.copy(walkId = targetId))
            }
            geomByWalkId[w.id]?.let { rg ->
                db.routeGeometryDao().upsert(rg.copy(walkId = targetId))
            }
        }
        for (sd in snapshot.stepDays) {
            val existing = db.stepDayDao().get(sd.date)
            if (existing == null || sd.steps > existing.steps) {
                db.stepDayDao().upsert(sd)
            }
        }
        for (cs in snapshot.coveredSegments) {
            db.coveredSegmentDao().upsert(cs)
        }
    }

    private fun inspectLegacyZip(context: Context, sourceUri: Uri): BackupInspection {
        val ins = context.contentResolver.openInputStream(sourceUri)
            ?: return BackupInspection(false, true, 0, 0, 0, "Cannot open legacy zip")
        var metaMap: Map<String, Any?>? = null
        var dbSize = 0L
        var hasSettings = false

        ins.use { rawIn ->
            ZipInputStream(rawIn.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when (entry.name) {
                        ENTRY_META -> metaMap = PureJsonParser(String(zip.readBytes(), Charsets.UTF_8)).parseObject()
                        ENTRY_SETTINGS -> {
                            zip.readBytes()
                            hasSettings = true
                        }
                        ENTRY_DB -> {
                            val buf = ByteArray(8192)
                            var total = 0L
                            var firstChunk: ByteArray? = null
                            while (true) {
                                val n = zip.read(buf)
                                if (n < 0) break
                                if (firstChunk == null && n >= 16) firstChunk = buf.copyOfRange(0, 16)
                                total += n
                            }
                            val header = firstChunk?.let { String(it, 0, 15, Charsets.US_ASCII) }
                            if (header != "SQLite format 3") {
                                return BackupInspection(false, true, 0, 0, 0, "Invalid SQLite database in legacy zip")
                            }
                            dbSize = total
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        val meta = metaMap ?: return BackupInspection(false, true, 0, 0, 0, "Missing backup_meta.json")
        val schema = (meta["schemaVersion"] as? Number)?.toInt() ?: -1
        if (schema !in 1..AppDatabase.SCHEMA_VERSION || dbSize <= 0L || !hasSettings) {
            return BackupInspection(false, true, schema, 0, 0, "Unsupported legacy zip schema $schema")
        }
        return BackupInspection(
            valid = true,
            isLegacyZip = true,
            schemaVersion = schema,
            walkCount = -1,
            exportedAtMs = (meta["exportedAtMs"] as? Number)?.toLong() ?: 0L,
        )
    }

    private suspend fun restoreLegacyZipAndRestart(context: Context, container: AppContainer, sourceUri: Uri) {
        val tempDb = File(context.cacheDir, "restore_temp.db")
        var settingsJson: String? = null
        val ins = context.contentResolver.openInputStream(sourceUri) ?: throw IllegalStateException("Cannot open backup file")
        ins.use { rawIn ->
            ZipInputStream(rawIn.buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    when (entry.name) {
                        ENTRY_DB -> tempDb.outputStream().buffered().use { zip.copyTo(it) }
                        ENTRY_SETTINGS -> {
                            val baos = ByteArrayOutputStream()
                            zip.copyTo(baos)
                            settingsJson = String(baos.toByteArray(), Charsets.UTF_8)
                        }
                    }
                    zip.closeEntry()
                }
            }
        }
        SQLiteDatabase.openDatabase(tempDb.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { checkDb ->
            val ver = checkDb.version
            if (ver !in 1..AppDatabase.SCHEMA_VERSION) {
                tempDb.delete()
                throw IllegalStateException("Database user_version $ver exceeds supported ${AppDatabase.SCHEMA_VERSION}")
            }
        }
        settingsJson?.let { container.settings.importFromJson(it) }
        container.database.close()
        val dbFile = context.getDatabasePath(AppDatabase.DB_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        val safetyCopy = File(dbFile.path + ".safety_backup")
        if (dbFile.exists()) dbFile.copyTo(safetyCopy, overwrite = true)
        if (walFile.exists()) walFile.delete()
        if (shmFile.exists()) shmFile.delete()
        tempDb.copyTo(dbFile, overwrite = true)
        tempDb.delete()

        val restartIntent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        context.startActivity(restartIntent)
        exitProcess(0)
    }
}
