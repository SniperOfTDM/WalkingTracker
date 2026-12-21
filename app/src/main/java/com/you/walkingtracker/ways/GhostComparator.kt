package com.you.walkingtracker.ways

import com.you.walkingtracker.data.db.RouteFingerprint
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.util.Formatters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

enum class GhostSource(val label: String) {
    BEST("Best"),
    LAST("Last"),
    AVERAGE("Average"),
}

data class GhostStatus(
    val routeKey: String,
    /** Positive = ahead of best (faster), Negative = behind best (slower). */
    val deltaVsBestS: Long,
    /** Positive = ahead of last walk on this route, Negative = behind last walk. */
    val deltaVsLastS: Long?,
    /** Positive = ahead of selected source (Best/Last/Average), Negative = behind. */
    val deltaVsSelectedS: Long = deltaVsBestS,
    val selectedSource: GhostSource = GhostSource.BEST,
    val bannerText: String,
    val stickmanLabel: String = GhostCodec.formatStickmanLabel(deltaVsSelectedS),
    /** v5 Part 2 (8): Ghost Stickman live coordinate along the ghost route + gap in meters. */
    val ghostPosition: RoutePoint? = null,
    val gapDistanceM: Double = 0.0,
    /** e.g. "Walk #14 on this route · best 12:40 · average 13:10" */
    val routeCounterSummary: String? = null,
    val priorWalkCount: Int = 0,
    val bestTotalTimeS: Long = 0L,
    val avgTotalTimeS: Long = 0L,
)

/**
 * PART 5 + v5 Part 2 (8): Pure Kotlin Ghost Comparison & Ghost Stickman engine.
 *
 * - Matches an active live walk against stored routes with the same origin once the first
 *   150-300 m of matched segments overlap (`>= 60%` segment prefix overlap), OR falls back softly
 *   if only 1+ prior walk exists for the same origin place and polyline proximity <= 35 m.
 * - Supports selectable Ghost source: [GhostSource.BEST], [GhostSource.LAST], or [GhostSource.AVERAGE].
 * - Computes the Ghost Stickman's live `(lat, lon)` coordinate along the stored route geometry
 *   at the ghost's pace for `elapsedMovingS`, plus the distance gap (`gapDistanceM`) between the
 *   walker and the ghost stickman.
 * - Formats `"Ghost: +14 s ahead"` and the route counter `"Walk #N on this route · best 12:40 · average 13:10"`.
 */
class GhostSession(
    candidatesForOrigin: List<RouteFingerprint>,
    private val routePolylinesByWalkId: Map<Long, List<RoutePoint>> = emptyMap(),
    var ghostSource: GhostSource = GhostSource.BEST,
    private val matchMinDistanceM: Double = 150.0,
    private val matchMaxWindowM: Double = 300.0,
    private val minPrefixOverlapRatio: Double = 0.60,
    private val updateIntervalS: Long = 1L,
    private val offRouteDropAfterS: Long = 60L,
) {
    private val candidatesByRouteKey: Map<String, List<RouteFingerprint>> =
        candidatesForOrigin.filter { it.totalDistanceM >= matchMinDistanceM && it.totalTimeS > 0 }
            .groupBy { it.routeKey }

    private val liveMatchedSegments = LinkedHashSet<Long>()
    private var lockedRouteKey: String? = null
    private var lockedGroup: List<RouteFingerprint> = emptyList()
    private var bestFp: RouteFingerprint? = null
    private var lastFp: RouteFingerprint? = null
    private var bestSegmentSet: Set<Long> = emptySet()
    private var ghostPolyline: List<RoutePoint> = emptyList()

    private var offRouteSinceS: Long? = null
    private var dropped: Boolean = false
    private var lastBannerUpdateS: Long = -100L

    var currentStatus: GhostStatus? = null
        private set

    fun onLiveProgress(
        elapsedMovingS: Long,
        cumulativeDistanceM: Double,
        currentSegmentId: Long?,
        currentPosition: RoutePoint? = null,
    ): GhostStatus? {
        if (dropped || candidatesByRouteKey.isEmpty()) return null
        if (currentSegmentId != null) {
            liveMatchedSegments.add(currentSegmentId)
        }

        // Step 1: Lock onto a stored route once we are in the 150..300 m window (or beyond)
        if (lockedRouteKey == null) {
            if (cumulativeDistanceM < matchMinDistanceM) {
                return null
            }
            var bestMatchKey: String? = null
            var bestOverlap = 0.0
            for ((routeKey, list) in candidatesByRouteKey) {
                val rep = list.minByOrNull { it.totalTimeS } ?: continue
                val repSegs = GhostCodec.decodeSegmentIds(rep.orderedSegmentIds)
                if (repSegs.isNotEmpty() && liveMatchedSegments.isNotEmpty()) {
                    val prefixCount = maxOf(3, (repSegs.size * (cumulativeDistanceM / rep.totalDistanceM.coerceAtLeast(300.0))).toInt())
                        .coerceAtMost(repSegs.size)
                    val prefixSet = repSegs.take(prefixCount).toHashSet()
                    val overlapCount = liveMatchedSegments.count { it in prefixSet }
                    val ratio = overlapCount.toDouble() / liveMatchedSegments.size.coerceAtLeast(1)
                    if (ratio >= minPrefixOverlapRatio && ratio > bestOverlap) {
                        bestOverlap = ratio
                        bestMatchKey = routeKey
                    }
                } else if (currentPosition != null) {
                    // Fail-soft geometric proximity match when segment IDs are unavailable
                    val poly = routePolylinesByWalkId[rep.walkId].orEmpty()
                    if (poly.size >= 2) {
                        val (distToPolyM, _, _) = MapMatcher.projectOntoPolyline(currentPosition.lat, currentPosition.lon, poly)
                        if (distToPolyM <= 35.0 && bestMatchKey == null) {
                            bestMatchKey = routeKey
                            bestOverlap = 0.65
                        }
                    }
                }
            }
            if (bestMatchKey != null) {
                val group = candidatesByRouteKey[bestMatchKey].orEmpty()
                lockedRouteKey = bestMatchKey
                lockedGroup = group
                bestFp = group.minByOrNull { it.totalTimeS }
                lastFp = group.maxByOrNull { it.startTime }
                bestSegmentSet = group.flatMap { GhostCodec.decodeSegmentIds(it.orderedSegmentIds) }.toHashSet()
                val polyFp = when (ghostSource) {
                    GhostSource.LAST -> lastFp ?: bestFp
                    else -> bestFp
                }
                ghostPolyline = polyFp?.let { routePolylinesByWalkId[it.walkId] }.orEmpty()
            } else if (cumulativeDistanceM > matchMaxWindowM * 1.5) {
                dropped = true
                return null
            } else {
                return null
            }
        }

        // Step 2: Check if user left the locked route for > 60 s (fail soft if segment set is empty)
        if (bestSegmentSet.isNotEmpty()) {
            val onRoute = currentSegmentId != null && currentSegmentId in bestSegmentSet
            if (!onRoute) {
                val since = offRouteSinceS ?: elapsedMovingS.also { offRouteSinceS = it }
                if (elapsedMovingS - since > offRouteDropAfterS) {
                    dropped = true
                    currentStatus = null
                    return null
                }
            } else {
                offRouteSinceS = null
            }
        }

        if (elapsedMovingS - lastBannerUpdateS < updateIntervalS && currentStatus != null) {
            return currentStatus
        }
        val best = bestFp ?: return null
        val bestTimeAtDist = GhostCodec.interpolateTimeAtDistance(best, cumulativeDistanceM) ?: return null
        val deltaBestS = bestTimeAtDist - elapsedMovingS

        val last = lastFp
        val deltaLastS: Long? = if (last != null) {
            GhostCodec.interpolateTimeAtDistance(last, cumulativeDistanceM)?.let { it - elapsedMovingS }
        } else {
            null
        }

        val avgTimeAtDist: Long = if (lockedGroup.size > 1) {
            val times = lockedGroup.mapNotNull { GhostCodec.interpolateTimeAtDistance(it, cumulativeDistanceM) }
            if (times.isNotEmpty()) times.average().roundToLong() else bestTimeAtDist
        } else {
            bestTimeAtDist
        }
        val deltaAvgS = avgTimeAtDist - elapsedMovingS

        val selectedDeltaS = when (ghostSource) {
            GhostSource.BEST -> deltaBestS
            GhostSource.LAST -> deltaLastS ?: deltaBestS
            GhostSource.AVERAGE -> deltaAvgS
        }

        // Compute Ghost Stickman distance & position along the polyline at elapsedMovingS
        val activeFpForPace = when (ghostSource) {
            GhostSource.LAST -> last ?: best
            else -> best
        }
        val ghostDistAtNowM = when (ghostSource) {
            GhostSource.AVERAGE -> {
                val avgTotalDist = lockedGroup.map { it.totalDistanceM }.average()
                val avgTotalTime = lockedGroup.map { it.totalTimeS }.average().coerceAtLeast(1.0)
                (elapsedMovingS / avgTotalTime) * avgTotalDist
            }
            else -> GhostCodec.interpolateDistanceAtTime(activeFpForPace, elapsedMovingS)
        }
        val poly = routePolylinesByWalkId[activeFpForPace.walkId].takeIf { !it.isNullOrEmpty() } ?: ghostPolyline
        val ghostPos = if (poly.size >= 2) {
            GhostCodec.interpolateLatLonAlongPolyline(poly, ghostDistAtNowM)
        } else {
            null
        }
        val gapM = if (ghostPos != null && currentPosition != null) {
            Geo.distanceM(currentPosition.lat, currentPosition.lon, ghostPos.lat, ghostPos.lon)
        } else {
            abs(cumulativeDistanceM - ghostDistAtNowM)
        }

        val walkNumberOnRoute = lockedGroup.size + 1
        val bestTotalS = best.totalTimeS
        val avgTotalS = lockedGroup.map { it.totalTimeS }.average().roundToLong()
        val counterSummary = "Walk #$walkNumberOnRoute on this route · best ${Formatters.duration(bestTotalS)} · average ${Formatters.duration(avgTotalS)}"

        lastBannerUpdateS = elapsedMovingS
        val banner = GhostCodec.formatBanner(lockedRouteKey!!, deltaBestS, deltaLastS)
        val stickLabel = GhostCodec.formatStickmanLabel(selectedDeltaS)
        currentStatus = GhostStatus(
            routeKey = lockedRouteKey!!,
            deltaVsBestS = deltaBestS,
            deltaVsLastS = deltaLastS,
            deltaVsSelectedS = selectedDeltaS,
            selectedSource = ghostSource,
            bannerText = banner,
            stickmanLabel = stickLabel,
            ghostPosition = ghostPos,
            gapDistanceM = gapM,
            routeCounterSummary = counterSummary,
            priorWalkCount = lockedGroup.size,
            bestTotalTimeS = bestTotalS,
            avgTotalTimeS = avgTotalS,
        )
        return currentStatus
    }
}

object GhostCodec {
    fun encodeSegmentIds(ids: List<Long>): String = ids.joinToString(",")

    fun decodeSegmentIds(encoded: String): List<Long> =
        if (encoded.isBlank()) emptyList() else encoded.split(',').mapNotNull { it.trim().toLongOrNull() }

    fun encodeTimeSamples(samples: List<Pair<Double, Long>>): String =
        samples.joinToString(";") { (d, t) -> String.format(Locale.US, "%.1f,%d", d, t) }

    fun decodeTimeSamples(encoded: String): List<Pair<Double, Long>> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split(';').mapNotNull { token ->
            val parts = token.split(',')
            if (parts.size != 2) return@mapNotNull null
            val d = parts[0].toDoubleOrNull() ?: return@mapNotNull null
            val t = parts[1].toLongOrNull() ?: return@mapNotNull null
            d to t
        }
    }

    /** Linearly interpolates the stored walk's elapsed time (seconds) at distance [distanceM]. */
    fun interpolateTimeAtDistance(fp: RouteFingerprint, distanceM: Double): Long? {
        if (distanceM <= 0.0 || fp.totalDistanceM <= 0.0 || fp.totalTimeS <= 0L) return null
        val samples = decodeTimeSamples(fp.timeAtDistanceSamples)
        if (samples.isEmpty()) {
            val ratio = (distanceM / fp.totalDistanceM).coerceIn(0.0, 1.2)
            return (fp.totalTimeS * ratio).roundToLong()
        }
        val first = samples.first()
        if (distanceM <= first.first) {
            if (first.first <= 0.01) return first.second
            return ((distanceM / first.first) * first.second).roundToLong()
        }
        for (i in 0 until samples.size - 1) {
            val a = samples[i]
            val b = samples[i + 1]
            if (distanceM in a.first..b.first) {
                val span = (b.first - a.first).coerceAtLeast(0.01)
                val frac = (distanceM - a.first) / span
                return (a.second + frac * (b.second - a.second)).roundToLong()
            }
        }
        val last = samples.last()
        if (distanceM <= fp.totalDistanceM && fp.totalDistanceM > last.first) {
            val span = fp.totalDistanceM - last.first
            val frac = (distanceM - last.first) / span
            return (last.second + frac * (fp.totalTimeS - last.second)).roundToLong()
        }
        val avgPaceSPerM = fp.totalTimeS.toDouble() / fp.totalDistanceM
        return (distanceM * avgPaceSPerM).roundToLong()
    }

    /** Inverse of [interpolateTimeAtDistance]: returns the ghost's distance (m) at elapsed time [elapsedS]. */
    fun interpolateDistanceAtTime(fp: RouteFingerprint, elapsedS: Long): Double {
        if (elapsedS <= 0L || fp.totalDistanceM <= 0.0 || fp.totalTimeS <= 0L) return 0.0
        val samples = decodeTimeSamples(fp.timeAtDistanceSamples)
        if (samples.isEmpty()) {
            return ((elapsedS.toDouble() / fp.totalTimeS.toDouble()) * fp.totalDistanceM).coerceIn(0.0, fp.totalDistanceM)
        }
        val first = samples.first()
        if (elapsedS <= first.second) {
            if (first.second <= 0L) return first.first
            return (elapsedS.toDouble() / first.second.toDouble()) * first.first
        }
        for (i in 0 until samples.size - 1) {
            val a = samples[i]
            val b = samples[i + 1]
            if (elapsedS in a.second..b.second) {
                val spanT = (b.second - a.second).coerceAtLeast(1L).toDouble()
                val frac = (elapsedS - a.second) / spanT
                return a.first + frac * (b.first - a.first)
            }
        }
        val last = samples.last()
        if (elapsedS <= fp.totalTimeS && fp.totalTimeS > last.second) {
            val spanT = (fp.totalTimeS - last.second).coerceAtLeast(1L).toDouble()
            val frac = (elapsedS - last.second) / spanT
            return (last.first + frac * (fp.totalDistanceM - last.first)).coerceIn(0.0, fp.totalDistanceM)
        }
        return fp.totalDistanceM
    }

    /** Interpolates a (lat, lon) coordinate at distance [targetDistM] along a polyline. */
    fun interpolateLatLonAlongPolyline(polyline: List<RoutePoint>, targetDistM: Double): RoutePoint? {
        if (polyline.isEmpty()) return null
        if (polyline.size == 1 || targetDistM <= 0.0) return polyline.first()
        var accM = 0.0
        for (i in 0 until polyline.size - 1) {
            val a = polyline[i]
            val b = polyline[i + 1]
            val segM = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
            if (accM + segM >= targetDistM && segM > 0.01) {
                val frac = ((targetDistM - accM) / segM).coerceIn(0.0, 1.0)
                return RoutePoint(
                    lat = a.lat + frac * (b.lat - a.lat),
                    lon = a.lon + frac * (b.lon - a.lon),
                )
            }
            accM += segM
        }
        return polyline.last()
    }

    fun formatDelta(deltaS: Long): String {
        val sign = if (deltaS >= 0) "+" else "-"
        val absS = abs(deltaS)
        val m = absS / 60
        val s = absS % 60
        return String.format(Locale.US, "%s%d:%02d", sign, m, s)
    }

    /** v5 Part 2 (8): Formats `"Ghost: +14 s ahead"` or `"Ghost: -1:05 behind"`. */
    fun formatStickmanLabel(deltaS: Long): String {
        val sign = if (deltaS >= 0) "+" else "-"
        val dir = if (deltaS >= 0) "ahead" else "behind"
        val absS = abs(deltaS)
        return if (absS < 60L) {
            "Ghost: $sign${absS} s $dir"
        } else {
            "Ghost: ${formatDelta(deltaS)} $dir"
        }
    }

    fun formatBanner(routeKey: String, deltaVsBestS: Long, deltaVsLastS: Long?): String {
        val bestPart = if (deltaVsBestS >= 0) {
            "${formatDelta(deltaVsBestS)} ahead of best"
        } else {
            "${formatDelta(deltaVsBestS)} behind"
        }
        val lastPart = if (deltaVsLastS != null && deltaVsLastS != deltaVsBestS) {
            " · ${formatDelta(deltaVsLastS)} vs last"
        } else {
            ""
        }
        return "$routeKey: $bestPart$lastPart"
    }
}
