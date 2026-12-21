package com.you.walkingtracker.ui.data

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import java.io.File
import java.util.Locale

/**
 * STAGE 4: Overhauled Data & Storage Screen (Clay + Tokens).
 */
@Composable
fun DataStorageScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val waysInfo by container.waysFileManager.waysInfo.collectAsStateWithLifecycle()
    val walks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())
    val covered by container.coverageRepository.observeCoveredSegments().collectAsStateWithLifecycle(initialValue = emptyList())
    val fingerprints by container.coverageRepository.observeFingerprints().collectAsStateWithLifecycle(initialValue = emptyList())

    val dbBytes = remember(walks.size, covered.size, fingerprints.size) {
        val dbFile = context.getDatabasePath(AppDatabase.DB_NAME)
        val walFile = File(dbFile.path + "-wal")
        val shmFile = File(dbFile.path + "-shm")
        (if (dbFile.exists()) dbFile.length() else 0L) +
            (if (walFile.exists()) walFile.length() else 0L) +
            (if (shmFile.exists()) shmFile.length() else 0L)
    }

    val mapBytes = mapInfo?.sizeBytes ?: 0L
    val waysBytes = waysInfo?.sizeBytes ?: 0L
    val flightBytes = remember(walks.size) { container.flightRecorder.totalStorageBytes() }
    val flightCount = remember(walks.size) { container.flightRecorder.recordingCount() }
    val totalBytes = mapBytes + waysBytes + dbBytes + flightBytes

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(
            title = "Data & Storage",
            subtitle = "100% app-private offline storage breakdown",
            onBack = onBack,
        )

        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "Total App-Private Storage")
            Text(
                text = formatBytes(totalBytes),
                style = WtType.Display,
                color = tokens.primary,
                fontWeight = FontWeight.Bold,
            )
        }

        StorageItemClayCard(
            title = "1. Offline Vector Map (map.pmtiles)",
            sizeStr = if (mapInfo != null) formatBytes(mapBytes) else "Not imported (0 B)",
            detail = mapInfo?.let {
                "Age: ${it.ageDays()} days · Zooms ${it.minZoom}..${it.maxZoom}"
            } ?: "Import a .pmtiles file in Today or Settings.",
        )

        StorageItemClayCard(
            title = "2. Walkable Ways Database (ways.sqlite)",
            sizeStr = if (waysInfo != null) formatBytes(waysBytes) else "Not imported (0 B)",
            detail = waysInfo?.let {
                String.format(
                    Locale.US,
                    "Center (%.4f, %.4f) · r=%.1f km · %.1f walkable km · %,d segments · %d days old",
                    it.centerLat,
                    it.centerLon,
                    it.radiusKm,
                    it.totalKm,
                    it.segmentCount,
                    it.ageDays(),
                )
            } ?: "Build ways.sqlite with tools/build_ways.py and import in Settings.",
        )

        StorageItemClayCard(
            title = "3. Room Database (walkingtracker.db + WAL)",
            sizeStr = formatBytes(dbBytes),
            detail = "${walks.size} walks · ${covered.size} covered segments · ${fingerprints.size} route fingerprints (Schema v${AppDatabase.SCHEMA_VERSION})",
        )

        StorageItemClayCard(
            title = "4. Flight Recorder (.ndjson.gz logs)",
            sizeStr = formatBytes(flightBytes),
            detail = "$flightCount per-walk raw sensor & GPS logs (auto-deleted after 60 days)",
        )
    }
}

@Composable
private fun StorageItemClayCard(
    title: String,
    sizeStr: String,
    detail: String,
) {
    val tokens = LocalWtColors.current
    ClayCard(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
            Text(sizeStr, style = WtType.Title, color = tokens.primary, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(WtSpacing.s4))
        Text(detail, style = WtType.Body, color = tokens.onSurfaceMuted)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}
