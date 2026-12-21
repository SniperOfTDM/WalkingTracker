package com.you.walkingtracker.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.BiometricTimeout
import com.you.walkingtracker.data.OverlayMode
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.map.ImportState
import com.you.walkingtracker.tracking.VoiceAnnouncer
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.IconBadge
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.BackupManager
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.ways.WaysImportState
import com.you.walkingtracker.worker.CoverageBackfillWorker
import com.you.walkingtracker.worker.DailySummaryWorker
import com.you.walkingtracker.worker.StepGoalNudgeWorker
import com.you.walkingtracker.worker.WeeklyJsonBackupWorker
import com.you.walkingtracker.worker.WeeklyReportWorker
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * STAGE 4 + v5 Part 3 (4, 6, 9, 10): Overhauled Settings Screen.
 * - Appearance: Dark-First default (`ThemeMode.DARK`), `"Glow effects"` toggle (default ON), `"Use system colors"` toggle.
 * - Security & Privacy: Optional `"Biometric / PIN lock"` (default OFF), timeout (`0 s / 30 s / 5 min`), and `"Hide app in Recents (FLAG_SECURE)"`.
 * - Notifications: Daily summary (21:00) + Weekly Report notification (Sunday 20:00).
 * - Data & Backup: Streaming `.json` export/import (offering **Merge** or **Replace** on import, plus legacy `.zip` support)
 *   and automatic Weekly SAF folder backup keeping the last 5 `.json` snapshots.
 */
@Composable
fun SettingsScreen(
    container: AppContainer,
    onOpenHyperOsHelper: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDataStorage: () -> Unit = {},
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val importState by container.mapFileManager.importState.collectAsStateWithLifecycle()
    val waysInfo by container.waysFileManager.waysInfo.collectAsStateWithLifecycle()
    val waysImportState by container.waysFileManager.importState.collectAsStateWithLifecycle()

    var goalText by remember(settings.stepGoal) { mutableStateOf(settings.stepGoal.toString()) }
    var weightText by remember(settings.weightKg) { mutableStateOf(settings.weightKg.toInt().toString()) }
    var targetKmh by remember(settings.paceTargetMps) { mutableFloatStateOf(settings.paceTargetMps * 3.6f) }
    var runTargetKmh by remember(settings.runPaceTargetMps) { mutableFloatStateOf(settings.runPaceTargetMps * 3.6f) }
    var runCadenceThreshold by remember(settings.runCadenceThresholdSpm) { mutableFloatStateOf(settings.runCadenceThresholdSpm.toFloat()) }
    var recoveryLimitS by remember(settings.recoveryWalkLimitS) { mutableFloatStateOf(settings.recoveryWalkLimitS.toFloat()) }

    var tinyWalksToClean by remember { mutableStateOf<List<Walk>?>(null) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var pendingRestoreInfo by remember { mutableStateOf<BackupManager.BackupInspection?>(null) }

    val mapPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            container.appScope.launch {
                val ok = container.mapFileManager.import(uri)
                if (ok) CoverageBackfillWorker.enqueue(context)
            }
        }
    }

    val waysPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            container.appScope.launch {
                val ok = container.waysFileManager.import(uri)
                if (ok) {
                    container.settings.setReimportWaysHint(false)
                    CoverageBackfillWorker.enqueue(context)
                }
            }
        }
    }

    val jsonBackupExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch {
                val res = BackupManager.exportJsonBackup(context, container, uri)
                val msg = if (res.isSuccess) "JSON backup exported" else "Backup failed: ${res.exceptionOrNull()?.message}"
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    val flightRecordingExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                val json = container.flightRecorder.exportLatestOrAllAsJson(maxRecordings = 10)
                val res = runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    } ?: error("Could not open output stream")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    val msg = if (res.isSuccess) "Flight recording exported (JSON)" else "Export failed: ${res.exceptionOrNull()?.message}"
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val backupRestorer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val info = BackupManager.inspectBackup(context, uri)
                if (!info.valid) {
                    Toast.makeText(context, "Invalid backup: ${info.error}", Toast.LENGTH_LONG).show()
                } else {
                    pendingRestoreUri = uri
                    pendingRestoreInfo = info
                }
            }
        }
    }

    val safFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                )
            }
            scope.launch {
                container.settings.setBackupFolderUri(treeUri.toString())
                WeeklyJsonBackupWorker.scheduleOrCancel(context, true)
                val immediate = BackupManager.writeWeeklyBackupToSafFolder(context, container)
                val msg = immediate.fold(
                    onSuccess = { "Weekly auto-backup folder set (saved $it)" },
                    onFailure = { "Folder set, initial backup error: ${it.message}" },
                )
                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.ScreenBottomWithNav + WtSpacing.s24),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(
            title = "Settings",
            subtitle = "Offline preferences, dark glow, security & JSON backup",
            onBack = onBack,
        )

        // 1. APPEARANCE & GLOW POLISH
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.ThemeToggle, accent = tokens.primary, title = "Appearance")
            Spacer(Modifier.height(WtSpacing.s12))
            Text("Theme & Map Style (Dark by default)", style = WtType.BodyBold, color = tokens.onBackground)
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                listOf(
                    ThemeMode.DARK to "Dark",
                    ThemeMode.LIGHT to "Light",
                    ThemeMode.AUTO to "Auto",
                ).forEach { (mode, label) ->
                    Chip(
                        label = label,
                        selected = settings.themeMode == mode,
                        onClick = { scope.launch { container.settings.setThemeMode(mode) } },
                    )
                }
            }
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Glow effects",
                subtitle = "Accent text glow on hero numbers, primary button rim light & nav pill glow (HUD stays pure black)",
                checked = settings.glowEffects,
                onCheckedChange = { scope.launch { container.settings.setGlowEffects(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Use system colors",
                subtitle = "Material You dynamic wallpaper palette (off by default to keep brand colors)",
                checked = settings.useSystemColors,
                onCheckedChange = { scope.launch { container.settings.setUseSystemColors(it) } },
            )
        }

        // 2. BIOMETRIC LOCK & PRIVACY (v5 Part 3 item 9)
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.Privacy, accent = tokens.elevationViolet, title = "Biometric Lock & Privacy")
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Biometric / Device PIN lock",
                subtitle = "Require fingerprint, face, or PIN when reopening the app (background tracking service is unaffected)",
                checked = settings.biometricLockEnabled,
                onCheckedChange = { scope.launch { container.settings.setBiometricLockEnabled(it) } },
            )
            if (settings.biometricLockEnabled) {
                Spacer(Modifier.height(WtSpacing.s8))
                Text("Lock after background timeout", style = WtType.BodyBold, color = tokens.onBackground)
                Spacer(Modifier.height(WtSpacing.s8))
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    BiometricTimeout.entries.forEach { t ->
                        Chip(
                            label = t.label,
                            selected = settings.biometricTimeout == t,
                            onClick = { scope.launch { container.settings.setBiometricTimeout(t) } },
                        )
                    }
                }
            }
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Hide app preview in Recents",
                subtitle = "Sets FLAG_SECURE so the app switcher obscures your maps and walk history",
                checked = settings.hideInRecents,
                onCheckedChange = { scope.launch { container.settings.setHideInRecents(it) } },
            )
        }

        // 3. UNITS & PROFILE
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.Walk, accent = tokens.speedBlue, title = "Units & Profile")
            Spacer(Modifier.height(WtSpacing.s12))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = goalText,
                    onValueChange = { goalText = it },
                    label = { Text("Daily step goal") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Save",
                    onClick = {
                        val g = goalText.toIntOrNull() ?: 8000
                        scope.launch { container.settings.setStepGoal(g) }
                        Toast.makeText(context, "Step goal saved", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = weightText,
                    onValueChange = { weightText = it },
                    label = { Text("Weight (kg)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Save",
                    onClick = {
                        val w = weightText.toFloatOrNull() ?: 70f
                        scope.launch { container.settings.setWeightKg(w) }
                        Toast.makeText(context, "Weight saved", Toast.LENGTH_SHORT).show()
                    },
                )
            }
            Spacer(Modifier.height(WtSpacing.s12))
            Text("Distance units", style = WtType.BodyBold, color = tokens.onBackground)
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                Units.entries.forEach { u ->
                    Chip(
                        label = u.name,
                        selected = settings.units == u,
                        onClick = { scope.launch { container.settings.setUnits(u) } },
                    )
                }
            }
            Spacer(Modifier.height(WtSpacing.s12))
            Text("Speed readout unit", style = WtType.BodyBold, color = tokens.onBackground)
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                listOf(
                    SpeedUnitOption.KMH to "km/h",
                    SpeedUnitOption.MPS to "m/s",
                    SpeedUnitOption.MPH to "mph",
                ).forEach { (opt, label) ->
                    Chip(
                        label = label,
                        selected = settings.speedUnitOption == opt,
                        onClick = { scope.launch { container.settings.setSpeedUnitOption(opt) } },
                    )
                }
            }
        }

        // 4. TRACKING
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.Speed, accent = tokens.primary, title = "Tracking")
            Spacer(Modifier.height(WtSpacing.s12))

            SettingsSwitchRow(
                title = "Adaptive GPS interval",
                subtitle = "Drops GPS interval to 3 s when speed is steady for 30 s, 1 s on cadence change >15%, 10 s when paused",
                checked = settings.adaptiveGps,
                onCheckedChange = { scope.launch { container.settings.setAdaptiveGps(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s12))

            SettingsSwitchRow(
                title = "Pace target vibration",
                subtitle = "Gentle vibration if fused speed stays below target for 10 s (max once per 60 s)",
                checked = settings.paceTargetEnabled,
                onCheckedChange = { scope.launch { container.settings.setPaceTargetEnabled(it) } },
            )
            Text(
                String.format(Locale.US, "Target speed: %.1f km/h (%.2f m/s)", targetKmh, targetKmh / 3.6f),
                style = WtType.Label,
                color = tokens.primary,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = WtSpacing.s4),
            )
            Slider(
                value = targetKmh,
                onValueChange = {
                    targetKmh = it
                    scope.launch { container.settings.setPaceTargetMps(it / 3.6f) }
                },
                valueRange = 2.5f..8.5f,
            )

            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Discard tiny walks",
                subtitle = "Auto-discard finished walks with distance < 30 m AND duration < 2 minutes",
                checked = settings.discardTinyWalks,
                onCheckedChange = { scope.launch { container.settings.setDiscardTinyWalks(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = "Clean up tiny walks",
                    variant = ClayButtonVariant.SECONDARY,
                    onClick = {
                        scope.launch {
                            val matching = container.walkRepository.findTinyWalks()
                            if (matching.isEmpty()) {
                                Toast.makeText(context, "No tiny walks found in History", Toast.LENGTH_SHORT).show()
                            } else {
                                tinyWalksToClean = matching
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Re-check old walks",
                    variant = ClayButtonVariant.SECONDARY,
                    onClick = {
                        scope.launch {
                            val suspectCount = container.walkRepository.recheckAllStoredWalks()
                            Toast.makeText(
                                context,
                                "Re-checked old walks: $suspectCount flagged as suspect (none auto-deleted)",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Flight Recorder (.ndjson.gz raw logs)",
                subtitle = "Records GPS fixes, steps, AR transitions, state changes & 1 Hz accel variance per walk (auto-deleted after 60 days)",
                checked = settings.flightRecorderEnabled,
                onCheckedChange = { scope.launch { container.settings.setFlightRecorderEnabled(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            ClayButton(
                text = "Export recording (JSON)",
                variant = ClayButtonVariant.SECONDARY,
                onClick = { flightRecordingExporter.launch("walkingtracker_flight_recording.json") },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Treadmill auto-detection",
                subtitle = "Detects steady 100–170 spm cadence for >= 2 min with no GPS movement (works everywhere except excluded places)",
                checked = settings.treadmillDetectionEnabled,
                onCheckedChange = { scope.launch { container.settings.setTreadmillDetectionEnabled(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Ask before starting treadmill",
                subtitle = "Post a tap-to-start notification instead of starting automatically",
                checked = settings.treadmillAskBeforeStarting,
                onCheckedChange = { scope.launch { container.settings.setTreadmillAskBeforeStarting(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            val tmStrideDesc = if (settings.treadmillStrideM > 0f) {
                String.format(Locale.US, "Reset treadmill stride (%.2f m · %d calibs)", settings.treadmillStrideM, settings.treadmillStrideSamples)
            } else {
                "Reset treadmill stride (using outdoor / 0.70 m)"
            }
            ClayButton(
                text = tmStrideDesc,
                variant = ClayButtonVariant.SECONDARY,
                onClick = {
                    scope.launch {
                        container.settings.resetTreadmillStride()
                        Toast.makeText(context, "Treadmill stride reset", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Run auto-detection",
                subtitle = "Detects outdoor & treadmill running from cadence, impact & GPS (switches after 20 s)",
                checked = settings.runDetectionEnabled,
                onCheckedChange = { scope.launch { container.settings.setRunDetectionEnabled(it) } },
            )
            Text(
                text = "Run cadence threshold: ${runCadenceThreshold.toInt()} spm",
                style = WtType.Label,
                color = tokens.speedBlue,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = WtSpacing.s4),
            )
            Slider(
                value = runCadenceThreshold,
                onValueChange = {
                    runCadenceThreshold = it
                    scope.launch { container.settings.setRunCadenceThresholdSpm(it.toInt()) }
                },
                valueRange = 135f..180f,
            )
            Text(
                text = String.format(Locale.US, "Run pace target: %.1f km/h (%s)", runTargetKmh, Formatters.pace(runTargetKmh / 3.6, settings.units)),
                style = WtType.Label,
                color = tokens.speedBlue,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = WtSpacing.s4),
            )
            Slider(
                value = runTargetKmh,
                onValueChange = {
                    runTargetKmh = it
                    scope.launch { container.settings.setRunPaceTargetMps(it / 3.6f) }
                },
                valueRange = 6.5f..18.0f,
            )
            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Recovery walks stay part of the run",
                subtitle = "Short walk breaks inside a run stay in the run segment and are tracked as recovery time",
                checked = settings.recoveryWalksStayInRun,
                onCheckedChange = { scope.launch { container.settings.setRecoveryWalksStayInRun(it) } },
            )
            if (settings.recoveryWalksStayInRun) {
                Text(
                    text = "Recovery walk limit: ${recoveryLimitS.toInt()} s",
                    style = WtType.Label,
                    color = tokens.speedBlue,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = WtSpacing.s4),
                )
                Slider(
                    value = recoveryLimitS,
                    onValueChange = {
                        recoveryLimitS = it
                        scope.launch { container.settings.setRecoveryWalkLimitS(it.toInt()) }
                    },
                    valueRange = 30f..300f,
                )
            }
            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Include runs in Heatmap & Coverage",
                subtitle = "When OFF, outdoor runs are excluded from the route heatmap and street coverage",
                checked = settings.includeRunsInHeatmapAndCoverage,
                onCheckedChange = { scope.launch { container.settings.setIncludeRunsInHeatmapAndCoverage(it) } },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            val runStrideDesc = if (settings.runStrideM > 0f) {
                String.format(Locale.US, "Reset run stride (%.2f m · %d calibs)", settings.runStrideM, settings.runStrideSamples)
            } else {
                "Reset run stride (using 1.00 m default)"
            }
            ClayButton(
                text = runStrideDesc,
                variant = ClayButtonVariant.SECONDARY,
                onClick = {
                    scope.launch {
                        container.settings.resetRunStride()
                        Toast.makeText(context, "Run stride reset", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Vehicle Test Mode (Debug)",
                subtitle = "Raises sanity cap to 60 m/s, disables 3 m/s vehicle exclusion, ignores step cadence, uses GPS Doppler only",
                checked = settings.vehicleTestMode,
                onCheckedChange = { scope.launch { container.settings.setVehicleTestMode(it) } },
            )
        }

        // 4B. FLOATING OVERLAY (ISLAND / BUBBLE) & OFFLINE VOICE (v5 Part 2 items 2, 3, 5)
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.Hud, accent = tokens.primary, title = "Floating Overlay & Offline Voice")
            Spacer(Modifier.height(WtSpacing.s12))
            val hasOverlayPerm = AndroidSettings.canDrawOverlays(context)
            SettingsSwitchRow(
                title = "Floating Walk Overlay (Island / Bubble)",
                subtitle = if (hasOverlayPerm) {
                    "Shows floating pill at 1 Hz while recording in the background with screen on"
                } else {
                    "Default OFF until 'Display over other apps' permission is granted"
                },
                checked = settings.overlayEnabled && hasOverlayPerm,
                onCheckedChange = { enabled ->
                    if (enabled && !AndroidSettings.canDrawOverlays(context)) {
                        scope.launch { container.settings.setOverlayEnabled(true) }
                        openOverlayPermissionSettings(context)
                    } else {
                        scope.launch { container.settings.setOverlayEnabled(enabled) }
                    }
                },
            )
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                OverlayMode.entries.forEach { mode ->
                    Chip(
                        label = mode.label,
                        selected = settings.overlayMode == mode,
                        onClick = { scope.launch { container.settings.setOverlayMode(mode) } },
                    )
                }
            }
            Spacer(Modifier.height(WtSpacing.s8))
            Text(
                text = String.format(Locale.US, "Overlay size: %.0f%% · Opacity: %.0f%%", settings.overlaySizeScale * 100f, settings.overlayOpacity * 100f),
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
            Slider(
                value = settings.overlaySizeScale,
                onValueChange = { scope.launch { container.settings.setOverlaySizeScale(it) } },
                valueRange = 0.85f..1.25f,
            )
            Slider(
                value = settings.overlayOpacity,
                onValueChange = { scope.launch { container.settings.setOverlayOpacity(it) } },
                valueRange = 0.65f..1.0f,
            )

            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Remember tucked state",
                subtitle = "Keep the Floating Island / Bubble tucked across walks (default OFF: resets on next walk)",
                checked = settings.overlayRememberTucked,
                onCheckedChange = { scope.launch { container.settings.setOverlayRememberTucked(it) } },
            )

            Spacer(Modifier.height(WtSpacing.s8))
            SettingsSwitchRow(
                title = "Experimental HyperOS focus notification (miui.focus.param)",
                subtitle = "Hidden flag: attaches Xiaomi focus extras to notification (HyperOS strips third-party focus without system signature; Island overlay above works on all devices)",
                checked = settings.experimentalHyperOsIsland,
                onCheckedChange = { scope.launch { container.settings.setExperimentalHyperOsIsland(it) } },
            )

            Spacer(Modifier.height(WtSpacing.s16))
            val ttsStatus by VoiceAnnouncer.offlineVoiceStatus.collectAsStateWithLifecycle()
            SettingsSwitchRow(
                title = "Offline Voice Announcements (TextToSpeech)",
                subtitle = ttsStatus,
                checked = settings.voiceEnabled,
                onCheckedChange = { scope.launch { container.settings.setVoiceEnabled(it) } },
            )
            if (settings.voiceEnabled) {
                Spacer(Modifier.height(WtSpacing.s8))
                SettingsSwitchRow(
                    title = "Only with headphones connected",
                    subtitle = "Checks wired, USB, or Bluetooth headphones before speaking (with audio-focus ducking)",
                    checked = settings.voiceHeadphonesOnly,
                    onCheckedChange = { scope.launch { container.settings.setVoiceHeadphonesOnly(it) } },
                )
                Spacer(Modifier.height(WtSpacing.s8))
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    Chip(
                        label = "Every km",
                        selected = settings.voiceEveryKm,
                        onClick = { scope.launch { container.settings.setVoiceEveryKm(!settings.voiceEveryKm) } },
                    )
                    Chip(
                        label = "Every 10 min",
                        selected = settings.voiceEvery10Min,
                        onClick = { scope.launch { container.settings.setVoiceEvery10Min(!settings.voiceEvery10Min) } },
                    )
                    Chip(
                        label = "Pace alerts",
                        selected = settings.voicePaceAlerts,
                        onClick = { scope.launch { container.settings.setVoicePaceAlerts(!settings.voicePaceAlerts) } },
                    )
                }
            }
        }

        // 5. MAP & STREET DATA
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.MapFilled, accent = tokens.elevationViolet, title = "Map & Street Network")
            Spacer(Modifier.height(WtSpacing.s12))

            Text("Offline PMTiles Vector Map (Also powers on-device Street Coverage)", style = WtType.BodyBold, color = tokens.onBackground)
            val info = mapInfo
            Text(
                text = info?.let { "${it.sizeBytes / (1024 * 1024)} MB · ${it.ageDays()} days old · zooms ${it.minZoom}..${it.maxZoom}" }
                    ?: "No offline map imported.",
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
            if (importState is ImportState.Copying || importState is ImportState.Validating) {
                Spacer(Modifier.height(WtSpacing.s8))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = if (info == null) "Import .pmtiles" else "Replace map",
                    onClick = { mapPicker.launch(arrayOf("application/octet-stream", "application/vnd.pmtiles", "*/*")) },
                    variant = ClayButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f),
                )
                if (info != null) {
                    ClayButton(
                        text = "Delete",
                        onClick = { scope.launch { container.mapFileManager.deleteMap() } },
                        variant = ClayButtonVariant.DANGER,
                        modifier = Modifier.weight(0.6f),
                    )
                }
            }

            Spacer(Modifier.height(WtSpacing.s16))
            Text("Fallback Ways Database (ways.sqlite · Optional)", style = WtType.BodyBold, color = tokens.onBackground)
            val wInfo = waysInfo
            Text(
                text = wInfo?.let {
                    String.format(
                        Locale.US,
                        "Area: (%.4f, %.4f) r=%.1f km · %.1f walkable km · %,d segments",
                        it.centerLat,
                        it.centerLon,
                        it.radiusKm,
                        it.totalKm,
                        it.segmentCount,
                    )
                } ?: "Optional fallback — on-device PMTiles MVT decoding is active automatically when map.pmtiles is imported.",
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
            if (waysImportState is WaysImportState.Copying || waysImportState is WaysImportState.Validating) {
                Spacer(Modifier.height(WtSpacing.s8))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = if (wInfo == null) "Import ways.sqlite" else "Replace ways",
                    onClick = { waysPicker.launch(arrayOf("application/octet-stream", "application/x-sqlite3", "*/*")) },
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
                if (wInfo != null) {
                    ClayButton(
                        text = "Delete",
                        onClick = { scope.launch { container.waysFileManager.deleteWaysFile() } },
                        variant = ClayButtonVariant.DANGER,
                        modifier = Modifier.weight(0.6f),
                    )
                }
            }
        }

        // 6. NOTIFICATIONS (Daily 21:00 + Weekly Sunday 20:00)
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.Flame, accent = tokens.caloriesOrange, title = "Notifications")
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Daily summary notification (21:00)",
                subtitle = "Offline summary at ${String.format(Locale.US, "%02d:%02d", settings.dailySummaryHour, settings.dailySummaryMinute)} with steps, distance, and % of goal",
                checked = settings.dailySummaryEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        container.settings.setDailySummaryEnabled(enabled)
                        DailySummaryWorker.scheduleOrCancel(context, enabled, settings.dailySummaryHour, settings.dailySummaryMinute)
                    }
                },
            )
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Weekly report notification (Sunday 20:00)",
                subtitle = "Opens your Weekly Report & Monthly Recap screen every Sunday evening",
                checked = settings.weeklyReportEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        container.settings.setWeeklyReportEnabled(enabled)
                        WeeklyReportWorker.scheduleOrCancel(context, enabled)
                    }
                },
            )
            Spacer(Modifier.height(WtSpacing.s12))
            SettingsSwitchRow(
                title = "Evening step goal nudge (${String.format(Locale.US, "%02d:00", settings.stepGoalNudgeHour)})",
                subtitle = "If steps < 60% of goal at 18:00, posts a silent nudge with remaining steps and walking minutes",
                checked = settings.stepGoalNudgeEnabled,
                onCheckedChange = { enabled ->
                    scope.launch {
                        container.settings.setStepGoalNudgeEnabled(enabled)
                        StepGoalNudgeWorker.scheduleOrCancel(context, enabled, settings.stepGoalNudgeHour)
                    }
                },
            )
        }

        // 7. DATA, STREAMING JSON BACKUP & DIAGNOSTICS
        ClayCard(Modifier.fillMaxWidth()) {
            SettingsSectionTitle(icon = WtIcons.SettingsGear, accent = tokens.speedBlue, title = "JSON Backup & Diagnostics")
            Spacer(Modifier.height(WtSpacing.s12))
            Text(
                "Streams all walks, track points, places, pair names, tags, records, and settings into a single .json file (legacy .zip backups remain importable).",
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
            Spacer(Modifier.height(WtSpacing.s8))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = "Export .json",
                    onClick = { jsonBackupExporter.launch("walkingtracker_backup.json") },
                    variant = ClayButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Import backup",
                    onClick = { backupRestorer.launch(arrayOf("application/json", "application/zip", "application/octet-stream", "*/*")) },
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(WtSpacing.s12))
            Text(
                text = if (settings.backupFolderUri.isNotBlank()) {
                    "Weekly Auto-Backup SAF Folder: Configured (keeps last 5 .json files)"
                } else {
                    "Weekly Auto-Backup SAF Folder: Not configured"
                },
                style = WtType.Label,
                color = if (settings.backupFolderUri.isNotBlank()) tokens.primary else tokens.onSurfaceMuted,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(WtSpacing.s8))
            ClayButton(
                text = if (settings.backupFolderUri.isBlank()) "Choose Weekly Auto-Backup Folder" else "Change Auto-Backup Folder",
                variant = ClayButtonVariant.SECONDARY,
                onClick = { safFolderPicker.launch(null) },
                modifier = Modifier.fillMaxWidth(),
            )

            Spacer(Modifier.height(WtSpacing.s12))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = "Reset step baseline",
                    variant = ClayButtonVariant.SECONDARY,
                    onClick = {
                        scope.launch {
                            container.stepRepository.resetTodayBaseline()
                            Toast.makeText(context, "Today's step baseline reset to 0", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Reset stride model",
                    variant = ClayButtonVariant.SECONDARY,
                    onClick = {
                        scope.launch {
                            container.strideRepository.reset()
                            Toast.makeText(context, "Stride calibration reset", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            Spacer(Modifier.height(WtSpacing.s12))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                ClayButton(
                    text = "Diagnostics",
                    onClick = onOpenDiagnostics,
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Data & Sizes",
                    onClick = onOpenDataStorage,
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(WtSpacing.s8))
            ClayButton(
                text = "Xiaomi / HyperOS Background Guide",
                onClick = onOpenHyperOsHelper,
                variant = ClayButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    // Confirmation dialog for "Clean up tiny walks"
    tinyWalksToClean?.let { list ->
        val fmt = remember { DateTimeFormatter.ofPattern("d MMM HH:mm").withZone(ZoneId.systemDefault()) }
        AlertDialog(
            onDismissRequest = { tinyWalksToClean = null },
            title = { Text("Clean up ${list.size} tiny walks?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("These walks are under 30 m and shorter than 2 minutes:")
                    list.take(8).forEach { w ->
                        Text(
                            "• ${fmt.format(Instant.ofEpochMilli(w.startTime))} — ${Formatters.distance(w.distanceM, settings.units)} (${w.totalDurationS}s)",
                            style = WtType.Label,
                        )
                    }
                    if (list.size > 8) {
                        Text("…and ${list.size - 8} more", style = WtType.Label)
                    }
                }
            },
            confirmButton = {
                ClayButton(
                    text = "Delete ${list.size}",
                    variant = ClayButtonVariant.DANGER,
                    onClick = {
                        val ids = list.map { it.id }
                        tinyWalksToClean = null
                        scope.launch {
                            container.walkRepository.deleteWalks(ids)
                            container.triggerLogRepository.log("SERVICE", "DISCARDED", "Cleaned up ${ids.size} old tiny walks from Settings")
                            Toast.makeText(context, "Deleted ${ids.size} tiny walks", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { tinyWalksToClean = null }) { Text("Cancel") }
            },
        )
    }

    // v5 Part 3 (6): JSON Restore dialog offering MERGE or REPLACE (plus legacy ZIP support)
    val restoreUri = pendingRestoreUri
    val restoreInfo = pendingRestoreInfo
    if (restoreUri != null && restoreInfo != null) {
        AlertDialog(
            onDismissRequest = {
                pendingRestoreUri = null
                pendingRestoreInfo = null
            },
            title = {
                Text(if (restoreInfo.isLegacyZip) "Restore legacy ZIP backup?" else "Import JSON Backup (v${restoreInfo.schemaVersion})")
            },
            text = {
                if (restoreInfo.isLegacyZip) {
                    Text(
                        "Legacy .zip backup schema v${restoreInfo.schemaVersion}.\n\n" +
                            "WalkingTracker will replace the database and restart.",
                    )
                } else {
                    Text(
                        "Found ${restoreInfo.walkCount} walks in JSON backup (schema v${restoreInfo.schemaVersion}).\n\n" +
                            "• Merge: Keeps your current data and adds non-duplicate walks, places, steps & coverage.\n" +
                            "• Replace: Clears current data and restores this backup snapshot.",
                    )
                }
            },
            confirmButton = {
                if (restoreInfo.isLegacyZip) {
                    ClayButton(
                        text = "Restore & Restart",
                        onClick = {
                            pendingRestoreUri = null
                            pendingRestoreInfo = null
                            scope.launch {
                                val res = BackupManager.restoreBackup(context, container, restoreUri, BackupManager.RestoreMode.REPLACE)
                                res.onFailure {
                                    Toast.makeText(context, "Restore failed: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        },
                    )
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ClayButton(
                            text = "Merge",
                            variant = ClayButtonVariant.PRIMARY,
                            onClick = {
                                pendingRestoreUri = null
                                pendingRestoreInfo = null
                                scope.launch {
                                    val res = BackupManager.restoreBackup(context, container, restoreUri, BackupManager.RestoreMode.MERGE)
                                    val msg = res.fold(onSuccess = { it }, onFailure = { "Import failed: ${it.message}" })
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                        )
                        ClayButton(
                            text = "Replace",
                            variant = ClayButtonVariant.DANGER,
                            onClick = {
                                pendingRestoreUri = null
                                pendingRestoreInfo = null
                                scope.launch {
                                    val res = BackupManager.restoreBackup(context, container, restoreUri, BackupManager.RestoreMode.REPLACE)
                                    val msg = res.fold(onSuccess = { it }, onFailure = { "Import failed: ${it.message}" })
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }
                            },
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingRestoreUri = null
                        pendingRestoreInfo = null
                    },
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun SettingsSectionTitle(
    icon: ImageVector,
    accent: Color,
    title: String,
) {
    val tokens = LocalWtColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon = icon, accent = accent, size = 36.dp)
        Spacer(Modifier.width(WtSpacing.s12))
        Text(
            text = title,
            style = WtType.Title,
            color = tokens.onBackground,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val tokens = LocalWtColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = WtSpacing.s12)) {
            Text(title, style = WtType.BodyBold, color = tokens.onBackground)
            Text(subtitle, style = WtType.Label, color = tokens.onSurfaceMuted)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun HyperOsHelperScreen(onBack: () -> Unit) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(
            title = "HyperOS Background Guide",
            subtitle = "Keep background walk triggers & sensors alive on Poco / Xiaomi",
            onBack = onBack,
        )

        GuideStepClayCard(
            number = "1. Enable Background Autostart",
            description = "Allows WalkingTracker to re-arm geofences after a phone reboot and respond to walk transitions.",
            actionLabel = "Open Autostart Settings",
            onClick = { openHyperOsAutostart(context) },
        )

        GuideStepClayCard(
            number = "2. Set Battery Saver to \"No restrictions\"",
            description = "In App Info -> Battery, choose \"No restrictions\" so HyperOS does not freeze GPS or step batching with the screen off.",
            actionLabel = "Open Battery / App Settings",
            onClick = { openAppDetails(context) },
        )

        GuideStepClayCard(
            number = "3. Lock WalkingTracker in Recents (Padlock)",
            description = "Open the Recent Apps switcher, long-press the WalkingTracker card (or pull it down), and tap the Padlock icon so \"Clear All\" never kills it.",
            actionLabel = null,
            onClick = {},
        )

        GuideStepClayCard(
            number = "4. Turn OFF \"Pause app activity if unused\"",
            description = "In App Info -> Permissions, switch OFF \"Pause app activity if unused\" so your \"Allow all the time\" location permission is never auto-revoked.",
            actionLabel = "Open App Info",
            onClick = { openAppDetails(context) },
        )

        GuideStepClayCard(
            number = "5. Enable \"Display pop-up windows while running in the background\" (HyperOS)",
            description = "In App Info -> Other permissions, allow \"Display pop-up windows while running in the background\" so the Floating Island / Bubble can appear when a walk starts automatically.",
            actionLabel = "Open HyperOS Other Permissions",
            onClick = { openHyperOsOtherPermissions(context) },
        )

        GuideStepClayCard(
            number = "6. Grant \"Display over other apps\" (Floating Island / Bubble)",
            description = "Allows WalkingTracker's top camera-cutout Island or edge Bubble to float above other apps while you are recording a walk.",
            actionLabel = "Grant Display Over Other Apps",
            onClick = { openOverlayPermissionSettings(context) },
        )
    }
}

@Composable
private fun GuideStepClayCard(
    number: String,
    description: String,
    actionLabel: String?,
    onClick: () -> Unit,
) {
    val tokens = LocalWtColors.current
    ClayCard(Modifier.fillMaxWidth()) {
        Text(number, style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(WtSpacing.s8))
        Text(description, style = WtType.Body, color = tokens.onSurfaceMuted)
        if (actionLabel != null) {
            Spacer(Modifier.height(WtSpacing.s12))
            ClayButton(
                text = actionLabel,
                onClick = onClick,
                variant = ClayButtonVariant.SECONDARY,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun openHyperOsAutostart(context: Context) {
    val candidates = listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
    )
    for (intent in candidates) {
        val ok = runCatching {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        if (ok) return
    }
    openAppDetails(context)
}

private fun openAppDetails(context: Context) {
    context.startActivity(
        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

private fun openOverlayPermissionSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure { openAppDetails(context) }
}

private fun openHyperOsOtherPermissions(context: Context) {
    val miuiIntent = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
        setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
        putExtra("extra_pkgname", context.packageName)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val ok = runCatching {
        context.startActivity(miuiIntent)
        true
    }.getOrDefault(false)
    if (!ok) openAppDetails(context)
}
