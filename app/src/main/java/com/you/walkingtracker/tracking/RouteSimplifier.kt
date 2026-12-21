package com.you.walkingtracker.tracking

import java.util.Locale
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Task 6: Pure Kotlin Douglas-Peucker route polyline simplifier + compact string codec
 * for the `RouteGeometry` table.
 */
object RouteSimplifier {
    private const val METERS_PER_DEG_LAT = 111_320.0

    /**
     * Simplifies [points] using the Ramer-Douglas-Peucker algorithm with tolerance [epsilonM] (default 6 m).
     */
    fun simplify(points: List<RoutePoint>, epsilonM: Double = 6.0): List<RoutePoint> {
        if (points.size <= 2) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.lastIndex] = true

        val stack = ArrayDeque<IntRange>()
        stack.addLast(0..points.lastIndex)

        while (stack.isNotEmpty()) {
            val range = stack.removeLast()
            val firstIdx = range.first
            val lastIdx = range.last
            if (lastIdx - firstIdx <= 1) continue

            val a = points[firstIdx]
            val b = points[lastIdx]
            var maxDist = -1.0
            var maxIdx = -1
            for (i in (firstIdx + 1) until lastIdx) {
                val d = perpendicularDistanceM(points[i], a, b)
                if (d > maxDist) {
                    maxDist = d
                    maxIdx = i
                }
            }
            if (maxDist > epsilonM && maxIdx != -1) {
                keep[maxIdx] = true
                stack.addLast(firstIdx..maxIdx)
                stack.addLast(maxIdx..lastIdx)
            }
        }

        val out = ArrayList<RoutePoint>(points.size)
        for (i in points.indices) {
            if (keep[i]) out.add(points[i])
        }
        return out
    }

    /** Perpendicular distance in metres from point [p] to segment [a]-[b]. */
    fun perpendicularDistanceM(p: RoutePoint, a: RoutePoint, b: RoutePoint): Double {
        val cosLat = cos(Math.toRadians((a.lat + b.lat) * 0.5))
        val mPerDegLon = METERS_PER_DEG_LAT * cosLat

        val ax = 0.0
        val ay = 0.0
        val bx = (b.lon - a.lon) * mPerDegLon
        val by = (b.lat - a.lat) * METERS_PER_DEG_LAT
        val px = (p.lon - a.lon) * mPerDegLon
        val py = (p.lat - a.lat) * METERS_PER_DEG_LAT

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-9) {
            return sqrt(px * px + py * py)
        }
        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = t * dx
        val projY = t * dy
        val ex = px - projX
        val ey = py - projY
        return sqrt(ex * ex + ey * ey)
    }

    fun encode(points: List<RoutePoint>): String =
        points.joinToString(";") {
            String.format(Locale.US, "%.5f,%.5f", it.lat, it.lon)
        }

    fun decode(encoded: String): List<RoutePoint> {
        if (encoded.isBlank()) return emptyList()
        return encoded.split(';').mapNotNull { token ->
            val parts = token.split(',')
            if (parts.size != 2) return@mapNotNull null
            val lat = parts[0].toDoubleOrNull() ?: return@mapNotNull null
            val lon = parts[1].toDoubleOrNull() ?: return@mapNotNull null
            RoutePoint(lat, lon)
        }
    }
}
