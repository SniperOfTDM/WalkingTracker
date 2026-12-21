package com.you.walkingtracker.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class WalkMode { OUTDOOR, TREADMILL }

enum class TreadmillSpeedSource { STEPS, ENTERED }

enum class WalkActivity { WALK, RUN, MIXED }

enum class SegmentType { WALK, RUN }

@Entity(tableName = "walk")
data class Walk(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startTime: Long,
    val endTime: Long? = null,
    val distanceM: Double = 0.0,
    val movingTimeS: Long = 0,
    val pausedTimeS: Long = 0,
    /** m/s, distance / moving time. */
    val avgSpeed: Double = 0.0,
    /** m/s, fused speed, non-vehicle only. */
    val maxSpeed: Double = 0.0,
    val steps: Int = 0,
    val caloriesTotal: Double = 0.0,
    val caloriesActive: Double = 0.0,
    val elevationGainM: Double = 0.0,
    val floors: Int = 0,
    val label: String? = null,
    val originPlaceId: Long? = null,
    val destinationPlaceId: Long? = null,
    val batteryStartPct: Int? = null,
    val batteryEndPct: Int? = null,
    val isManualStart: Boolean = true,
    /** Comma-separated custom tags (e.g. "commute,exercise,errand"). */
    val tags: String = "",
    /** True if the walk was flagged as suspect (vehicle-contaminated or implausible speed/step ratio). */
    val isSuspect: Boolean = false,
    /** Grade-Adjusted Pace effective speed (m/s) computed via Minetti's polynomial. */
    val gapSpeedMps: Double = 0.0,
    /** v5 Part 2 (6): Smart waiting time (3-90 s traffic light / crossing waits) in seconds. */
    val waitingTimeS: Long = 0,
    /** v5 Part 2 (7): Comma-separated personal best records broken during this walk. */
    val newRecords: String = "",
    /** v5 Part 1 (2 & 4): True when distance includes pre-roll or dead-reckoning steps*stride ("~"). */
    val isApproximateDistance: Boolean = false,
    /** v5 Part 1 (4): True when dead-reckoning used uncalibrated 0.70 m fallback stride. */
    val isLowQualityStride: Boolean = false,
    /** v5 Part 4 (1): OUTDOOR or TREADMILL. */
    val mode: String = WalkMode.OUTDOOR.name,
    /** v5 Part 4 (1 & 5): Average treadmill incline percentage (0..15%). */
    val treadmillInclinePct: Float = 0f,
    /** v5 Part 4 (1 & 4): STEPS or ENTERED. */
    val treadmillSpeedSource: String = TreadmillSpeedSource.STEPS.name,
    /** v5 Part 4 (1 & 4): Optional distance entered from the treadmill console at the end (meters). */
    val treadmillDisplayDistanceM: Double? = null,
    /** v5 Part 5 (1): WALK, RUN, or MIXED (computed at end of session). */
    val activity: String = WalkActivity.WALK.name,
    val walkDistanceM: Double = 0.0,
    val runDistanceM: Double = 0.0,
    val walkTimeS: Long = 0,
    val runTimeS: Long = 0,
    /** v5 Part 5 (7): Best continuous run efforts in seconds (null if distance not reached). */
    val best1kS: Long? = null,
    val best1MiS: Long? = null,
    val best5kS: Long? = null,
    val best10kS: Long? = null,
) {
    val walkMode: WalkMode
        get() = runCatching { WalkMode.valueOf(mode) }.getOrDefault(WalkMode.OUTDOOR)

    val isTreadmill: Boolean
        get() = walkMode == WalkMode.TREADMILL

    val speedSource: TreadmillSpeedSource
        get() = runCatching { TreadmillSpeedSource.valueOf(treadmillSpeedSource) }.getOrDefault(TreadmillSpeedSource.STEPS)

    val walkActivity: WalkActivity
        get() = runCatching { WalkActivity.valueOf(activity) }.getOrDefault(WalkActivity.WALK)

    val isRun: Boolean
        get() = walkActivity == WalkActivity.RUN

    val isRunOrMixed: Boolean
        get() = walkActivity == WalkActivity.RUN || walkActivity == WalkActivity.MIXED
    val totalDurationS: Long
        get() = if (endTime != null && endTime > startTime) {
            maxOf(movingTimeS + pausedTimeS + waitingTimeS, (endTime - startTime) / 1000L)
        } else {
            movingTimeS + pausedTimeS + waitingTimeS
        }

    val batteryUsedPct: Int?
        get() = if (batteryStartPct != null && batteryEndPct != null && batteryStartPct >= batteryEndPct) {
            batteryStartPct - batteryEndPct
        } else {
            null
        }

    val tagList: List<String>
        get() = if (tags.isBlank()) emptyList() else tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    val recordList: List<String>
        get() = if (newRecords.isBlank()) emptyList() else newRecords.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    fun hasTag(tag: String): Boolean = tagList.any { it.equals(tag.trim(), ignoreCase = true) }
}

object WalkTags {
    const val COMMUTE = "commute"
    const val EXERCISE = "exercise"
    const val ERRAND = "errand"
    val PRESET_TAGS = listOf(COMMUTE, EXERCISE, ERRAND)
}

@Entity(
    tableName = "track_point",
    foreignKeys = [
        ForeignKey(
            entity = Walk::class,
            parentColumns = ["id"],
            childColumns = ["walkId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("walkId"), Index(value = ["walkId", "time"])],
)
data class TrackPoint(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val walkId: Long,
    /** Wall-clock epoch millis of the fix. */
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracy: Float,
    val gpsSpeed: Float?,
    val fusedSpeed: Float,
    /** Steps per second. */
    val cadence: Float,
    val relAltitude: Float?,
    val isVehicle: Boolean,
)

@Entity(tableName = "step_day")
data class StepDay(
    /** ISO local date, yyyy-MM-dd. */
    @PrimaryKey val date: String,
    /** steps = lastRaw - baseline. After a reboot baseline is re-derived so the total is kept. */
    val baseline: Long,
    val lastRaw: Long,
    val steps: Long,
)

@Entity(tableName = "stride_sample")
data class StrideSample(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Steps per second. */
    val cadence: Double,
    /** m/s (GPS Doppler). */
    val speed: Double,
    /** Metres. */
    val stride: Double,
    val time: Long,
)

/** Single-row table holding the EMA moments of the stride = a + b*cadence model. */
@Entity(tableName = "stride_model")
data class StrideModelEntity(
    @PrimaryKey val id: Int = 1,
    val samples: Int,
    val meanCadence: Double,
    val meanStride: Double,
    val meanCadenceSq: Double,
    val meanCadenceStride: Double,
    val updatedAt: Long,
)

enum class PlaceType { Home, Uni, Gym, Other }

@Entity(tableName = "place")
data class Place(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val lat: Double,
    val lon: Double,
    val radiusM: Float = 100f,
    val type: String = PlaceType.Other.name,
    /** Dormant zone (default true for Home, School/Uni, Gym). No GPS/fusion while inside. */
    val dormant: Boolean = true,
    /** v5 Part 1 (1): Dormant radius (default 120 m; exit uses hysteresis dormantRadiusM + 30 m). */
    val dormantRadiusM: Float = 120f,
    /** v5 Part 4 (1 & 9): When true, automatic treadmill detection never starts or prompts inside this place. */
    val treadmillExcluded: Boolean = false,
) {
    val placeType: PlaceType
        get() = runCatching { PlaceType.valueOf(type) }.getOrDefault(PlaceType.Other)

    /** Effective exit radius including +30 m hysteresis for dormant zones. */
    val exitHysteresisRadiusM: Float
        get() = if (dormant) maxOf(radiusM, dormantRadiusM) + 30f else radiusM
}

@Entity(tableName = "stop")
data class Stop(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val lat: Double,
    val lon: Double,
    val visitCount: Int = 1,
    /** v5 Part 2 (6): Running average crossing wait time in seconds at this cluster. */
    val avgWaitS: Long = 0,
) {
    val isUsualStop: Boolean get() = visitCount >= 3
}

@Entity(
    tableName = "stop_visit",
    foreignKeys = [
        ForeignKey(
            entity = Walk::class,
            parentColumns = ["id"],
            childColumns = ["walkId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = Stop::class,
            parentColumns = ["id"],
            childColumns = ["stopId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("walkId"), Index("stopId")],
)
data class StopVisit(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val walkId: Long,
    val stopId: Long,
    val startTime: Long,
    val endTime: Long,
    val dwellS: Long,
)

@Entity(tableName = "trigger_log")
data class TriggerLog(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val time: Long,
    val source: String,
    val decision: String,
    val reason: String,
)

@Entity(
    tableName = "route_geometry",
    foreignKeys = [
        ForeignKey(
            entity = Walk::class,
            parentColumns = ["id"],
            childColumns = ["walkId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class RouteGeometry(
    @PrimaryKey val walkId: Long,
    val startTime: Long,
    val pointCount: Int,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val encodedPoints: String,
)

@Entity(tableName = "covered_segment")
data class CoveredSegment(
    @PrimaryKey val segmentId: Long,
    val coveredFraction: Float,
    val firstWalked: Long,
    val lastWalked: Long,
    val timesWalked: Int,
)

@Entity(
    tableName = "route_fingerprint",
    foreignKeys = [
        ForeignKey(
            entity = Walk::class,
            parentColumns = ["id"],
            childColumns = ["walkId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("routeKey"), Index("walkId")],
)
data class RouteFingerprint(
    @PrimaryKey val walkId: Long,
    val routeKey: String,
    val originPlaceId: Long?,
    val destinationPlaceId: Long?,
    val startTime: Long,
    val orderedSegmentIds: String,
    val timeAtDistanceSamples: String,
    val totalDistanceM: Double,
    val totalTimeS: Long,
)

/**
 * v5 Part 3 (1): Editable custom name per origin->destination place pair (`pairKey = "$originId->$destId"`).
 */
@Entity(tableName = "place_pair_name")
data class PlacePairName(
    @PrimaryKey val pairKey: String,
    val originPlaceId: Long,
    val destinationPlaceId: Long,
    val customName: String,
) {
    companion object {
        fun keyFor(originId: Long, destId: Long): String = "$originId->$destId"
    }
}

/**
 * Cached zoom-14 MVT street segments decoded directly on-device from the imported offline `.pmtiles` map.
 */
@Entity(
    tableName = "pmtiles_cached_segment",
    indices = [Index(value = ["tileX", "tileY"])],
)
data class PmtilesCachedSegment(
    @PrimaryKey val segmentId: Long,
    val tileX: Int,
    val tileY: Int,
    val name: String,
    val highway: String,
    val lengthM: Double,
    val bearingDeg: Double,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
    val encodedPoints: String,
    val startNode: Long,
    val endNode: Long,
)

/**
 * v5 Part 5 (1): Individual WALK or RUN segment within a session.
 */
@Entity(
    tableName = "walk_segment",
    foreignKeys = [
        ForeignKey(
            entity = Walk::class,
            parentColumns = ["id"],
            childColumns = ["walkId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("walkId")],
)
data class WalkSegment(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val walkId: Long,
    /** WALK or RUN. */
    val type: String = SegmentType.WALK.name,
    val startMs: Long,
    val endMs: Long,
    val distanceM: Double = 0.0,
    val steps: Int = 0,
    val avgPaceSecPerKm: Double = 0.0,
    /** v5 Part 5 Addon: Time spent walking inside a RUN segment (recovery walk), in seconds. */
    val recoveryTimeS: Long = 0,
    /** v5 Part 5 Audit (1): Distance walked during recovery inside a RUN segment, in meters. */
    val recoveryDistanceM: Double = 0.0,
) {
    val segmentType: SegmentType
        get() = runCatching { SegmentType.valueOf(type) }.getOrDefault(SegmentType.WALK)

    val durationS: Long
        get() = ((endMs - startMs) / 1000L).coerceAtLeast(0L)
}
