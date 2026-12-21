package com.you.walkingtracker.tracking

import android.content.Context
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToLong

/**
 * v5 Part 1 (8): Per-walk raw Flight Recorder (gzipped NDJSON in app-private storage)
 * and pure-Kotlin [ReplayHarness] test utility.
 *
 * Recorded event types:
 * - `fix`: `timeNs, wallMs, lat, lon, accuracyM, speedMps, speedAccMps, bearingDeg`
 * - `step`: `timeNs, wallMs`
 * - `ar`: `timeNs, wallMs, transition`
 * - `state`: `timeNs, wallMs, from, to, reason`
 * - `accel`: `timeNs, wallMs, varianceMps2` (1 Hz accelerometer variance)
 */
sealed interface FlightRecordEvent {
    val timeNs: Long
    val wallMs: Long

    data class FixEvent(
        override val timeNs: Long,
        override val wallMs: Long,
        val lat: Double,
        val lon: Double,
        val accuracyM: Float,
        val speedMps: Float,
        val hasSpeed: Boolean = true,
        val speedAccMps: Float = 0.25f,
        val bearingDeg: Float = 0f,
    ) : FlightRecordEvent

    data class StepEvent(
        override val timeNs: Long,
        override val wallMs: Long,
    ) : FlightRecordEvent

    data class ArEvent(
        override val timeNs: Long,
        override val wallMs: Long,
        val transition: String,
    ) : FlightRecordEvent

    data class StateEvent(
        override val timeNs: Long,
        override val wallMs: Long,
        val from: String,
        val to: String,
        val reason: String,
    ) : FlightRecordEvent

    data class AccelEvent(
        override val timeNs: Long,
        override val wallMs: Long,
        val varianceMps2: Double,
    ) : FlightRecordEvent

    /** v5 Part 5 Audit (6): Per-second running-detector telemetry for threshold tuning. */
    data class RunMetricsEvent(
        override val timeNs: Long,
        override val wallMs: Long,
        val impactPeakMps2: Double,
        val cadenceSpm: Double,
        val flightGap: Boolean,
        val activity: String,
        val signalCount: Int,
    ) : FlightRecordEvent
}

class FlightRecorder(private val rootDir: File) {
    constructor(context: Context) : this(context.filesDir)

    companion object {
        const val DIR_NAME = "flight_recorder"
        const val RETENTION_DAYS = 60L
    }

    private val dir = File(rootDir, DIR_NAME).apply { mkdirs() }
    private var activeWriter: BufferedWriter? = null
    private var activeFile: File? = null

    @Synchronized
    fun startSession(walkId: Long, startWallMs: Long, enabled: Boolean = true) =
        startRecording(walkId, startWallMs, enabled)

    @Synchronized
    fun closeSession(nowNs: Long = 0L, wallMs: Long = System.currentTimeMillis()): File? =
        stopRecording()

    fun recordStep(timeNs: Long, wallMs: Long) =
        record(FlightRecordEvent.StepEvent(timeNs, wallMs))

    fun recordAccelVariance(timeNs: Long, wallMs: Long, varianceMps2: Double) =
        record(FlightRecordEvent.AccelEvent(timeNs, wallMs, varianceMps2))

    fun recordRunMetrics(
        timeNs: Long,
        wallMs: Long,
        impactPeakMps2: Double,
        cadenceSpm: Double,
        flightGap: Boolean,
        activity: String,
        signalCount: Int,
    ) = record(
        FlightRecordEvent.RunMetricsEvent(
            timeNs = timeNs,
            wallMs = wallMs,
            impactPeakMps2 = impactPeakMps2,
            cadenceSpm = cadenceSpm,
            flightGap = flightGap,
            activity = activity,
            signalCount = signalCount,
        ),
    )

    fun recordGpsFix(fix: LocationFix) =
        record(
            FlightRecordEvent.FixEvent(
                timeNs = fix.elapsedNs,
                wallMs = fix.wallTimeMs,
                lat = fix.lat,
                lon = fix.lon,
                accuracyM = fix.accuracyM,
                speedMps = fix.speedMps,
                hasSpeed = fix.hasSpeed,
                speedAccMps = fix.speedAccuracyMps,
            ),
        )

    fun cleanupOldRecordings(days: Long = RETENTION_DAYS): Int = cleanUpOlderThanDays(days)

    fun totalStorageBytes(): Long = totalSizeBytes()

    fun recordingCount(): Int = listRecordings().size

    fun exportLatestOrAllAsJson(maxRecordings: Int = 10): String {
        val files = listRecordings().take(maxRecordings)
        if (files.isEmpty()) return "[]"
        val baos = ByteArrayOutputStream()
        exportFileAsJson(files.first(), baos)
        return baos.toString(Charsets.UTF_8.name())
    }

    @Synchronized
    fun startRecording(walkId: Long, startWallMs: Long, enabled: Boolean = true) {
        stopRecording()
        if (!enabled) return
        runCatching {
            dir.mkdirs()
            val f = File(dir, "walk_${walkId}_${startWallMs}.ndjson.gz")
            activeFile = f
            activeWriter = BufferedWriter(
                OutputStreamWriter(GZIPOutputStream(FileOutputStream(f)), Charsets.UTF_8),
            )
        }
    }

    @Synchronized
    fun record(event: FlightRecordEvent) {
        val w = activeWriter ?: return
        runCatching {
            w.write(encodeEventNdjson(event))
            w.write("\n")
        }
    }

    @Synchronized
    fun stopRecording(): File? {
        val f = activeFile
        runCatching {
            activeWriter?.flush()
            activeWriter?.close()
        }
        activeWriter = null
        activeFile = null
        return f
    }

    fun listRecordings(): List<File> =
        dir.listFiles()?.filter { it.name.endsWith(".ndjson.gz") }?.sortedByDescending { it.lastModified() }.orEmpty()

    fun totalSizeBytes(): Long = listRecordings().sumOf { it.length() }

    fun cleanUpOlderThanDays(days: Long = RETENTION_DAYS): Int {
        val cutoffMs = System.currentTimeMillis() - days * 24L * 3600L * 1000L
        var deleted = 0
        for (f in listRecordings()) {
            if (f.lastModified() < cutoffMs && f.delete()) {
                deleted++
            }
        }
        return deleted
    }

    /** Decompresses the most recent `.ndjson.gz` flight recording into a JSON array on [out]. */
    fun exportLatestAsJson(out: OutputStream): Boolean {
        val latest = listRecordings().firstOrNull() ?: return false
        return exportFileAsJson(latest, out)
    }

    fun exportFileAsJson(gzFile: File, out: OutputStream): Boolean = runCatching {
        BufferedReader(InputStreamReader(GZIPInputStream(FileInputStream(gzFile)), Charsets.UTF_8)).use { reader ->
            val writer = BufferedWriter(OutputStreamWriter(out, Charsets.UTF_8))
            writer.write("[\n")
            var first = true
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isBlank()) continue
                if (!first) writer.write(",\n")
                writer.write("  ")
                writer.write(line)
                first = false
            }
            writer.write("\n]\n")
            writer.flush()
        }
        true
    }.getOrDefault(false)

    private fun encodeEventNdjson(e: FlightRecordEvent): String = when (e) {
        is FlightRecordEvent.FixEvent -> String.format(
            Locale.US,
            "{\"type\":\"fix\",\"timeNs\":%d,\"wallMs\":%d,\"lat\":%.7f,\"lon\":%.7f,\"acc\":%.2f,\"spd\":%.3f,\"sAcc\":%.2f,\"brg\":%.1f}",
            e.timeNs,
            e.wallMs,
            e.lat,
            e.lon,
            e.accuracyM,
            e.speedMps,
            e.speedAccMps,
            e.bearingDeg,
        )
        is FlightRecordEvent.StepEvent ->
            "{\"type\":\"step\",\"timeNs\":${e.timeNs},\"wallMs\":${e.wallMs}}"
        is FlightRecordEvent.ArEvent ->
            "{\"type\":\"ar\",\"timeNs\":${e.timeNs},\"wallMs\":${e.wallMs},\"transition\":\"${e.transition}\"}"
        is FlightRecordEvent.StateEvent ->
            "{\"type\":\"state\",\"timeNs\":${e.timeNs},\"wallMs\":${e.wallMs},\"from\":\"${e.from}\",\"to\":\"${e.to}\",\"reason\":\"${e.reason.replace('\"', '\'')}\"}"
        is FlightRecordEvent.AccelEvent -> String.format(
            Locale.US,
            "{\"type\":\"accel\",\"timeNs\":%d,\"wallMs\":%d,\"var\":%.4f}",
            e.timeNs,
            e.wallMs,
            e.varianceMps2,
        )
        is FlightRecordEvent.RunMetricsEvent -> String.format(
            Locale.US,
            "{\"type\":\"run_metrics\",\"timeNs\":%d,\"wallMs\":%d,\"impactPeak\":%.2f,\"cadence\":%.1f,\"flightGap\":%b,\"activity\":\"%s\",\"signals\":%d}",
            e.timeNs,
            e.wallMs,
            e.impactPeakMps2,
            e.cadenceSpm,
            e.flightGap,
            e.activity,
            e.signalCount,
        )
    }
}

/**
 * v5 Part 1 (8 & 10): Pure-Kotlin ReplayHarness that feeds a synthetic or recorded
 * stream of [FlightRecordEvent]s through the v5 Part 1 engine (`SpeedFusion` + `WalkSession` +
 * `RtsTrackSmoother` + `WalkIntegrityValidator`) and returns the end-to-end outcome.
 */
object ReplayHarness {
    private const val NS_PER_S = 1_000_000_000L

    data class ReplayOutcome(
        val distanceM: Double,
        val smoothedDistanceM: Double,
        val movingTimeS: Long,
        val pausedTimeS: Long,
        val waitingTimeS: Long,
        val steps: Int,
        /** Null ("--") if movingTimeS < 10 s or distanceM < 20 m. */
        val validAvgSpeedMps: Double?,
        val isSuspect: Boolean,
        val shouldDiscard: Boolean,
        val suspectReasons: List<String>,
        val isApproximateDistance: Boolean,
        val isLowQualityStride: Boolean,
        val savedPoints: List<TrackPoint>,
    )

    fun replay(
        events: List<FlightRecordEvent>,
        vehicleTestMode: Boolean = false,
        initialStrideModel: StrideModel = StrideModel(),
    ): ReplayOutcome {
        val sorted = events.sortedBy { it.timeNs }
        val startNs = sorted.firstOrNull()?.timeNs ?: 0L
        val startWallMs = sorted.firstOrNull()?.wallMs ?: 1_700_000_000_000L

        val fusion = SpeedFusion(
            strideModel = initialStrideModel,
            config = SpeedFusion.Config(
                vehicleTestMode = vehicleTestMode,
                v5StrictGates = true,
            ),
        )
        val session = WalkSession(
            fusion = fusion,
            startNs = startNs,
            vehicleTestMode = vehicleTestMode,
            enableSmartWaiting = true,
            v5StrictIntegrity = true,
        )

        val savedPoints = ArrayList<TrackPoint>()
        var nextTickNs = startNs + NS_PER_S
        var lastWallMs = startWallMs

        for (ev in sorted) {
            while (nextTickNs < ev.timeNs) {
                val tickWall = startWallMs + ((nextTickNs - startNs) / 1_000_000L)
                session.tick(nextTickNs, tickWall)
                nextTickNs += NS_PER_S
            }
            lastWallMs = ev.wallMs
            when (ev) {
                is FlightRecordEvent.StepEvent -> session.onStep(ev.timeNs, ev.wallMs)
                is FlightRecordEvent.AccelEvent -> fusion.latestAccelVarianceMps2 = ev.varianceMps2
                is FlightRecordEvent.FixEvent -> {
                    val locOut = session.onLocation(
                        LocationFix(
                            elapsedNs = ev.timeNs,
                            wallTimeMs = ev.wallMs,
                            lat = ev.lat,
                            lon = ev.lon,
                            accuracyM = ev.accuracyM,
                            hasSpeed = ev.hasSpeed,
                            speedMps = ev.speedMps,
                            hasSpeedAccuracy = ev.hasSpeed,
                            speedAccuracyMps = ev.speedAccMps,
                        ),
                    )
                    locOut.point?.let { p ->
                        savedPoints.add(
                            TrackPoint(
                                id = (savedPoints.size + 1).toLong(),
                                walkId = 1L,
                                time = p.wallTimeMs,
                                lat = p.lat,
                                lon = p.lon,
                                accuracy = p.accuracyM,
                                gpsSpeed = p.gpsSpeed,
                                fusedSpeed = p.fusedSpeed,
                                cadence = p.cadenceHz,
                                relAltitude = p.relAltitude,
                                isVehicle = p.isVehicle,
                            ),
                        )
                    }
                }
                else -> Unit
            }
        }

        val endNs = sorted.lastOrNull()?.timeNs ?: startNs
        while (nextTickNs <= endNs) {
            val tickWall = startWallMs + ((nextTickNs - startNs) / 1_000_000L)
            session.tick(nextTickNs, tickWall)
            nextTickNs += NS_PER_S
        }
        session.finish(endNs, lastWallMs)

        val liveDist = session.distanceM
        val moveS = session.movingTimeS.roundToLong()
        val smoothed = RtsTrackSmoother.smoothTrackPoints(savedPoints)
        val finalDist = if (savedPoints.size >= 3 && !session.isApproximateDistance && smoothed.totalDistanceM > 0.0 && liveDist > 0.0) {
            maxOf(liveDist, minOf(smoothed.totalDistanceM, session.steps * 1.6))
        } else {
            liveDist
        }

        val validAvg = WalkDisplayRules.validAvgSpeedMps(finalDist, moveS)
        val walk = Walk(
            id = 1L,
            startTime = startWallMs,
            endTime = lastWallMs,
            distanceM = finalDist,
            movingTimeS = moveS,
            pausedTimeS = session.pausedTimeS.roundToLong(),
            waitingTimeS = session.waitingTimeS.roundToLong(),
            avgSpeed = validAvg ?: 0.0,
            maxSpeed = session.maxSpeed,
            steps = session.steps,
            caloriesTotal = session.calories.totals().totalKcal,
            caloriesActive = session.calories.totals().activeKcal,
            elevationGainM = session.elevation.elevationGainM,
            floors = session.elevation.floors,
            isManualStart = false,
            isApproximateDistance = session.isApproximateDistance,
            isLowQualityStride = session.isLowQualityStride,
        )

        val validation = WalkIntegrityValidator.evaluate(
            walk = walk,
            points = savedPoints,
            vehicleTestMode = vehicleTestMode,
        )

        return ReplayOutcome(
            distanceM = finalDist,
            smoothedDistanceM = smoothed.totalDistanceM,
            movingTimeS = moveS,
            pausedTimeS = walk.pausedTimeS,
            waitingTimeS = walk.waitingTimeS,
            steps = walk.steps,
            validAvgSpeedMps = validAvg,
            isSuspect = validation.isSuspect,
            shouldDiscard = validation.shouldDiscardOnFinish,
            suspectReasons = validation.reasons,
            isApproximateDistance = walk.isApproximateDistance,
            isLowQualityStride = walk.isLowQualityStride,
            savedPoints = savedPoints,
        )
    }
}
