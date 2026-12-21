package com.you.walkingtracker.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Exports a Walk and its non-vehicle TrackPoints to a standard GPX 1.1 file and shares it. */
object GpxExporter {
    fun buildGpx(walk: Walk, points: List<TrackPoint>): String {
        val sb = StringBuilder()
        val name = escapeXml(walk.label ?: "Walk #${walk.id}")
        val startIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(walk.startTime))
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<gpx version="1.1" creator="WalkingTracker" xmlns="http://www.topografix.com/GPX/1/1">""")
        sb.appendLine("  <metadata>")
        sb.appendLine("    <name>$name</name>")
        sb.appendLine("    <time>$startIso</time>")
        sb.appendLine("  </metadata>")
        sb.appendLine("  <trk>")
        sb.appendLine("    <name>$name</name>")
        sb.appendLine("    <trkseg>")
        for (p in points) {
            if (p.isVehicle) continue
            val timeIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(p.time))
            val lat = String.format(Locale.US, "%.7f", p.lat)
            val lon = String.format(Locale.US, "%.7f", p.lon)
            sb.appendLine("""      <trkpt lat="$lat" lon="$lon">""")
            p.relAltitude?.let {
                sb.appendLine("        <ele>${String.format(Locale.US, "%.2f", it)}</ele>")
            }
            sb.appendLine("        <time>$timeIso</time>")
            sb.appendLine("      </trkpt>")
        }
        sb.appendLine("    </trkseg>")
        sb.appendLine("  </trk>")
        sb.appendLine("</gpx>")
        return sb.toString()
    }

    fun exportAndShare(context: Context, walk: Walk, points: List<TrackPoint>) {
        val gpxDir = File(context.cacheDir, "gpx").apply { mkdirs() }
        val file = File(gpxDir, "walk_${walk.id}.gpx")
        file.writeText(buildGpx(walk, points), Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(share, "Export GPX").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
