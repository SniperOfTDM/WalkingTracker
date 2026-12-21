package com.you.walkingtracker.ui.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.TriggerLog
import com.you.walkingtracker.tracking.TrackingStateHolder
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * STAGE 4: Overhauled Diagnostics Screen (ClayCards, monospace health/log text, Copy-log & Export buttons).
 */
@Composable
fun DiagnosticsScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val logs by container.triggerLogRepository.observeRecent().collectAsStateWithLifecycle(initialValue = emptyList())
    val live by TrackingStateHolder.snapshot.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())

    val timeFmt = remember {
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
    }

    val healthText = remember(live, settings, mapInfo, places) {
        buildHealthSummary(context, container, live.state.name, live.lastFixElapsedNs, settings, mapInfo != null, places.size, timeFmt)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = WtSpacing.s16),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        WtTopBar(
            title = "Diagnostics",
            subtitle = "System health & last 200 trigger decisions",
            onBack = onBack,
        )

        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "System Health Checks")
            Spacer(Modifier.height(WtSpacing.s4))
            Text(
                text = healthText,
                style = WtType.Mono,
                color = tokens.onBackground,
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
            ClayButton(
                text = "Re-register",
                onClick = {
                    scope.launch {
                        container.geofenceManager.syncGeofencesAndActivityTriggers()
                        container.triggerLogRepository.log(
                            "SERVICE",
                            "ARMED",
                            "Manual re-register geofences (${container.geofenceManager.registeredGeofenceCount} places)",
                        )
                        Toast.makeText(context, "Geofences re-registered", Toast.LENGTH_SHORT).show()
                    }
                },
                variant = ClayButtonVariant.PRIMARY,
                modifier = Modifier.weight(1f),
            )

            ClayButton(
                text = "Copy log",
                onClick = {
                    val fullText = formatFullLogText(healthText, logs, timeFmt)
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("WalkingTracker Diagnostics", fullText))
                    Toast.makeText(context, "Diagnostics copied to clipboard", Toast.LENGTH_SHORT).show()
                },
                variant = ClayButtonVariant.SECONDARY,
                modifier = Modifier.weight(1f),
            )

            ClayButton(
                text = "Share",
                onClick = { exportDiagnosticsText(context, healthText, logs, timeFmt) },
                variant = ClayButtonVariant.SECONDARY,
                modifier = Modifier.weight(0.8f),
            )
        }

        SectionHeader(title = "Trigger Log (${logs.size} / 200 rows)")

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentPadding = PaddingValues(bottom = WtSpacing.s32),
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
        ) {
            if (logs.isEmpty()) {
                item(key = "empty_logs") {
                    EmptyState(
                        icon = WtIcons.Speed,
                        title = "No trigger events logged yet",
                        body = "Start a walk or cross a saved Place geofence to record trigger decisions.",
                    )
                }
            }
            items(logs, key = { it.id }) { row ->
                ClayCard(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(WtSpacing.s12),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            text = "${row.source} → ${row.decision}",
                            style = WtType.Mono.copy(fontWeight = FontWeight.Bold),
                            color = tokens.primary,
                        )
                        Text(
                            text = timeFmt.format(Instant.ofEpochMilli(row.time)),
                            style = WtType.Mono,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                    Spacer(Modifier.height(WtSpacing.s4))
                    Text(
                        text = row.reason,
                        style = WtType.Mono,
                        color = tokens.onBackground,
                    )
                }
            }
        }
    }
}

private fun buildHealthSummary(
    context: Context,
    container: AppContainer,
    serviceState: String,
    lastFixElapsedNs: Long?,
    settings: Settings,
    mapOk: Boolean,
    placesCount: Int,
    timeFmt: DateTimeFormatter,
): String {
    val fine = Permissions.hasFineLocation(context)
    val bg = Permissions.hasBackgroundLocation(context)
    val notif = Permissions.hasNotifications(context)
    val arPerm = Permissions.hasActivityRecognition(context)

    val pm = context.getSystemService(PowerManager::class.java)
    val ignoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true

    val sm = context.getSystemService(SensorManager::class.java)
    val hasStepDetector = sm?.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null
    val hasStepCounter = sm?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
    val hasBarometer = sm?.getDefaultSensor(Sensor.TYPE_PRESSURE) != null

    val fixAgeStr = if (lastFixElapsedNs != null) {
        val ageS = ((SystemClock.elapsedRealtimeNanos() - lastFixElapsedNs).coerceAtLeast(0L)) / 1_000_000_000L
        "${ageS}s ago"
    } else {
        "No fix in session"
    }

    val bootStr = if (settings.lastBootTimeMs > 0L) {
        "${timeFmt.format(Instant.ofEpochMilli(settings.lastBootTimeMs))} (${settings.lastBootResult})"
    } else {
        settings.lastBootResult
    }

    val dbFile = context.getDatabasePath(AppDatabase.DB_NAME)
    val walFile = File(dbFile.path + "-wal")
    val dbBytes = (if (dbFile.exists()) dbFile.length() else 0L) + (if (walFile.exists()) walFile.length() else 0L)
    val dbSizeKb = String.format(Locale.US, "%.1f KB", dbBytes / 1024.0)

    return buildString {
        appendLine("Permissions : Fine=$fine | BgAllTime=$bg | Notif=$notif | Activity=$arPerm")
        appendLine("Battery Opt : Unrestricted=$ignoringBatteryOpt")
        appendLine("Geofences   : ${container.geofenceManager.registeredGeofenceCount} registered ($placesCount saved places)")
        appendLine("ActivityRec : Registered=${container.geofenceManager.activityRecognitionRegistered}")
        appendLine("Service     : State=$serviceState | LastFix=$fixAgeStr")
        appendLine("Last Boot   : $bootStr")
        appendLine("Sensors     : StepDetector=$hasStepDetector | StepCounter=$hasStepCounter | Barometer=$hasBarometer")
        append("Storage     : MapFileOK=$mapOk | DBSize=$dbSizeKb")
    }
}

private fun formatFullLogText(
    healthSummary: String,
    logs: List<TriggerLog>,
    timeFmt: DateTimeFormatter,
): String = buildString {
    appendLine("=== WalkingTracker Diagnostics ===")
    appendLine(healthSummary)
    appendLine()
    appendLine("=== Trigger Log (${logs.size} rows) ===")
    for (row in logs) {
        appendLine("[${timeFmt.format(Instant.ofEpochMilli(row.time))}] ${row.source} -> ${row.decision}: ${row.reason}")
    }
}

private fun exportDiagnosticsText(
    context: Context,
    healthSummary: String,
    logs: List<TriggerLog>,
    timeFmt: DateTimeFormatter,
) {
    val text = formatFullLogText(healthSummary, logs, timeFmt)
    val dir = File(context.cacheDir, "diag").apply { mkdirs() }
    val file = File(dir, "walkingtracker_diagnostics.txt")
    file.writeText(text, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val share = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TEXT, text)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(share, "Export Diagnostics Log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
