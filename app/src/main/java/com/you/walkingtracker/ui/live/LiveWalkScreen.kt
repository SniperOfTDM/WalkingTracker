package com.you.walkingtracker.ui.live

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.data.OverlayMode
import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.AccuracyLevel
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.VoiceAnnouncer
import com.you.walkingtracker.ui.map.MapFollowMode
import com.you.walkingtracker.ui.map.OfflineMap
import com.you.walkingtracker.ways.GhostSource
import com.you.walkingtracker.ui.theme.AccuracyFair
import com.you.walkingtracker.ui.theme.AccuracyGood
import com.you.walkingtracker.ui.theme.AccuracyPoor
import com.you.walkingtracker.ui.theme.AnimatedNumberText
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.GlassIconButton
import com.you.walkingtracker.ui.theme.GlassPanel
import com.you.walkingtracker.ui.theme.LocalAnimationsEnabled
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.StatTile
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

enum class LiveSheetState {
    COLLAPSED,
    HALF,
    EXPANDED,
}

/**
 * STAGE 3: Overhauled Live Walk Screen.
 * - Full-bleed MapLibre map behind everything.
 * - Top row of 48 dp GlassIconButtons: Back/Minimize, HUD mode, Dark/Light map toggle, Recenter, and Options overflow.
 * - Maximum of 2 glass pills below top bar (GPS state / Ghost comparison / Pace Target / Test Mode).
 * - Spring-animated 3-state Glass bottom sheet (COLLAPSED ~130 dp, HALF ~330 dp default, EXPANDED ~65% screen height with live 5-min speed & elevation Canvas sparklines).
 * - Map attribution padded above the sheet's collapsed height so ornaments are never covered.
 * - Hold-to-confirm Finish button (600 ms hold with circular progress) + haptic ticks on pause/resume/finish.
 * - HUD mode: pure black (#000000), pure white text, giant speed (40% screen height), double-tap anywhere to exit.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveWalkScreen(
    viewModel: LiveWalkViewModel,
    onClose: () -> Unit,
    onWalkCompleted: (Long) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val scope = rememberCoroutineScope()
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current

    val live = state.live
    val settings = state.settings
    val units = settings.units
    val speedOpt = settings.speedUnitOption
    val testMode = live.vehicleTestMode || settings.vehicleTestMode

    var followMode by rememberSaveable { mutableStateOf(MapFollowMode.NORTH_UP) }
    var recenterTick by remember { mutableIntStateOf(0) }
    var mapError by remember { mutableStateOf<String?>(null) }
    var wasActive by remember { mutableStateOf(false) }
    var hudMode by rememberSaveable { mutableStateOf(false) }
    var keepScreenOn by rememberSaveable { mutableStateOf(false) }
    var showGhostBanner by rememberSaveable { mutableStateOf(true) }
    var showOptionsSheet by remember { mutableStateOf(false) }
    var sheetState by rememberSaveable { mutableStateOf(LiveSheetState.HALF) }

    val sysDark = isSystemInDarkTheme()
    var mapDarkOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val isDarkMap = mapDarkOverride ?: when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> sysDark
    }

    // Live 5-minute (300-sample @ 1 Hz) history for EXPANDED sparklines (only append on 1s movingTimeS ticks)
    val speedHistory = remember { mutableStateListOf<Float>() }
    val elevationHistory = remember { mutableStateListOf<Float>() }

    LaunchedEffect(live.movingTimeS) {
        if (live.movingTimeS <= 0L) return@LaunchedEffect
        val spd = if (units == Units.METRIC) (live.speedMps * 3.6).toFloat() else (live.speedMps * 2.23694).toFloat()
        speedHistory.add(spd)
        if (speedHistory.size > 300) speedHistory.removeAt(0)
        elevationHistory.add(live.elevationGainM.toFloat())
        if (elevationHistory.size > 300) elevationHistory.removeAt(0)
    }

    val shouldKeepOn = keepScreenOn || hudMode
    DisposableEffect(shouldKeepOn, view) {
        val old = view.keepScreenOn
        view.keepScreenOn = shouldKeepOn
        onDispose { view.keepScreenOn = old }
    }

    LaunchedEffect(live.state, live.lastCompletedWalkId) {
        if (live.state != TrackingState.IDLE) {
            wasActive = true
        } else if (wasActive) {
            val completedId = viewModel.consumeCompletedWalkId()
            if (completedId != null) {
                onWalkCompleted(completedId)
            } else {
                onClose()
            }
        }
    }

    if (hudMode) {
        PureBlackHudScreen(
            speedValue = Formatters.speedValue(live.speedMps, units, speedOpt),
            speedUnit = Formatters.speedUnit(units, speedOpt),
            distance = if (live.isTreadmill) "~${Formatters.distance(live.distanceM, units)}" else Formatters.distance(live.distanceM, units),
            duration = Formatters.duration(live.movingTimeS),
            steps = String.format(Locale.getDefault(), "%,d", live.steps),
            isPaused = live.state == TrackingState.PAUSED,
            onDoubleTapExit = { hudMode = false },
        )
        return
    }

    // v5 Part 4 (6): Simple Treadmill Live layout (no map)
    if (live.isTreadmill) {
        TreadmillLiveContent(
            live = live,
            units = units,
            speedOpt = speedOpt,
            showHint = !settings.treadmillHintShown,
            onDismissHint = { scope.launch { viewModel.markTreadmillHintShown() } },
            onClose = onClose,
            onEnterHud = { hudMode = true },
            onSetIncline = { pct -> viewModel.setTreadmillIncline(context, pct) },
            onSetSpeedKmh = { kmh -> viewModel.setTreadmillSpeedKmh(context, kmh) },
            onSetActivityOverride = { ov -> viewModel.setActivityOverride(context, ov) },
            onPause = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.pause(context)
            },
            onResume = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.resume(context)
            },
            onFinishConfirmed = {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                viewModel.stop(context)
            },
        )
        if (live.promptSwitchToOutdoor) {
            AlertDialog(
                onDismissRequest = { viewModel.dismissSwitchPrompts() },
                title = { Text("Outdoors?") },
                text = { Text("GPS shows more than 60 m of movement while you are still stepping. Switch this treadmill session to an outdoor walk?") },
                confirmButton = {
                    ClayButton(
                        text = "Yes, switch",
                        onClick = { viewModel.convertToOutdoor(context) },
                    )
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissSwitchPrompts() }) { Text("Stay on treadmill") }
                },
            )
        }
        return
    }

    val screenHeightDp = configuration.screenHeightDp.dp
    val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val statusTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    val collapsedHeight = 136.dp + navBottomInset
    val halfHeight = 350.dp + navBottomInset
    val expandedHeight = (screenHeightDp * 0.66f).coerceAtLeast(halfHeight)

    val targetSheetHeight = when (sheetState) {
        LiveSheetState.COLLAPSED -> collapsedHeight
        LiveSheetState.HALF -> halfHeight
        LiveSheetState.EXPANDED -> expandedHeight
    }

    val sheetHeight by animateDpAsState(
        targetValue = targetSheetHeight,
        animationSpec = if (animationsOn) {
            spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
        } else {
            tween(0)
        },
        label = "live_sheet_height",
    )

    Box(Modifier.fillMaxSize()) {
        // 1. Full-bleed MapLibre map + v5 Part 2 (8) Ghost Stickman & >30 m auto-fit
        val info = state.mapInfo
        if (info != null) {
            OfflineMap(
                mapInfo = info,
                route = live.route,
                position = live.position,
                follow = followMode != MapFollowMode.FREE,
                recenterTick = recenterTick,
                onUserGesture = { followMode = MapFollowMode.FREE },
                onError = { mapError = it },
                modifier = Modifier.fillMaxSize(),
                darkStyle = isDarkMap,
                followMode = followMode,
                bearingDeg = live.bearingDeg,
                usualStops = state.usualStops,
                ghostPosition = if (showGhostBanner) live.ghostPosition else null,
                ghostBanner = live.ghostBanner,
                ghostGapDistanceM = live.ghostGapDistanceM,
                elapsedMovingS = live.movingTimeS,
            )
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(tokens.background),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "No offline map imported.\nGPS & step fusion recording is active.",
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                    textAlign = TextAlign.Center,
                )
            }
        }

        // 2. Top row of 48 dp Glass icon buttons + at most 2 status pills
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(top = statusTopInset + WtSpacing.s12, start = WtSpacing.s16, end = WtSpacing.s16),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassIconButton(
                    icon = WtIcons.Back,
                    contentDescription = "Minimize walk",
                    onClick = onClose,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    GlassIconButton(
                        icon = WtIcons.Hud,
                        contentDescription = "Enter HUD mode",
                        onClick = { hudMode = true },
                    )
                    GlassIconButton(
                        icon = WtIcons.ThemeToggle,
                        contentDescription = "Toggle map dark or light theme",
                        onClick = { mapDarkOverride = !isDarkMap },
                    )
                    GlassIconButton(
                        icon = WtIcons.Recenter,
                        contentDescription = "Recenter map",
                        tint = if (followMode != MapFollowMode.FREE) tokens.primary else tokens.onBackground,
                        onClick = {
                            followMode = when (followMode) {
                                MapFollowMode.FREE -> MapFollowMode.NORTH_UP
                                MapFollowMode.NORTH_UP -> MapFollowMode.HEADING_UP
                                MapFollowMode.HEADING_UP -> MapFollowMode.NORTH_UP
                            }
                            recenterTick++
                        },
                    )
                    GlassIconButton(
                        icon = WtIcons.Options,
                        contentDescription = "Walk options",
                        onClick = { showOptionsSheet = true },
                    )
                }
            }

            // Maximum of 2 glass pills under the top buttons (prioritizing Gold Record/Split flash & Smart Waiting)
            val pills = buildList {
                if (live.activeFlashBanner != null) {
                    val flashColor = if (live.activeFlashIsGold) Color(0xFFFFD700) else tokens.primary
                    add(PillInfo(live.activeFlashBanner, flashColor))
                } else if (live.isWaiting) {
                    add(PillInfo("Waiting ${Formatters.duration(live.currentWaitS)}", tokens.caloriesOrange))
                } else if (testMode) {
                    val gpsKmh = live.gpsSpeedMps?.let { String.format(Locale.US, "%.1f", it * 3.6) } ?: "--"
                    val fusKmh = String.format(Locale.US, "%.1f", live.speedMps * 3.6)
                    add(PillInfo("TEST MODE · Fused $fusKmh | GPS $gpsKmh km/h", tokens.dangerRed))
                } else {
                    val gpsLabel = when (live.accuracy) {
                        AccuracyLevel.GOOD -> "GPS good" + (live.accuracyM?.let { " ±${it.toInt()} m" } ?: "")
                        AccuracyLevel.FAIR -> "GPS fair" + (live.accuracyM?.let { " ±${it.toInt()} m" } ?: "")
                        AccuracyLevel.POOR -> "GPS weak"
                    }
                    val dotColor = when (live.accuracy) {
                        AccuracyLevel.GOOD -> AccuracyGood
                        AccuracyLevel.FAIR -> AccuracyFair
                        AccuracyLevel.POOR -> AccuracyPoor
                    }
                    add(PillInfo(gpsLabel + (live.batteryPct?.let { " · $it%" } ?: ""), dotColor))
                }

                if (showGhostBanner && live.ghostBanner != null) {
                    val ahead = live.ghostBanner.contains("ahead")
                    add(PillInfo("👻 ${live.ghostBanner}", if (ahead) tokens.primary else tokens.caloriesOrange))
                } else if (settings.paceTargetEnabled) {
                    val targetStr = Formatters.speed(settings.paceTargetMps.toDouble(), units, speedOpt)
                    val ok = live.speedMps >= settings.paceTargetMps
                    add(PillInfo("Target $targetStr", if (ok) tokens.primary else tokens.caloriesOrange))
                }
            }.take(2)

            Row(
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pills.forEach { pill ->
                    GlassPanel(
                        shape = WtShapes.Pill,
                        contentPadding = PaddingValues(horizontal = WtSpacing.s12, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Box(
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(pill.dotColor, CircleShape),
                            )
                            Text(
                                text = pill.text,
                                style = WtType.Label,
                                color = tokens.onBackground,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // 3. Map attribution padded above the collapsed sheet height so ornaments are never covered
        Text(
            text = MapStyleLoader.ATTRIBUTION,
            style = WtType.Label.copy(fontSize = 10.sp),
            color = tokens.onBackground,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = WtSpacing.s12, bottom = collapsedHeight + WtSpacing.s8)
                .clip(WtShapes.Small)
                .background(tokens.glassTop, WtShapes.Small)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )

        mapError?.let {
            GlassPanel(modifier = Modifier.align(Alignment.Center).padding(WtSpacing.s16)) {
                Text("Map error: $it", style = WtType.Body, color = tokens.dangerRed)
            }
        }

        // 4. 3-State Spring-Animated Glass Bottom Sheet
        GlassBottomWalkSheet(
            sheetState = sheetState,
            sheetHeight = sheetHeight,
            onCycleState = {
                sheetState = when (sheetState) {
                    LiveSheetState.COLLAPSED -> LiveSheetState.HALF
                    LiveSheetState.HALF -> LiveSheetState.EXPANDED
                    LiveSheetState.EXPANDED -> LiveSheetState.COLLAPSED
                }
            },
            onSwipeStateChange = { newState -> sheetState = newState },
            live = live,
            units = units,
            speedOpt = speedOpt,
            showLivePace = settings.showLivePace || live.isRunning,
            paceTargetEnabled = settings.paceTargetEnabled,
            paceTargetMps = if (live.isRunning) settings.runPaceTargetMps else settings.paceTargetMps,
            speedHistory = speedHistory,
            elevationHistory = elevationHistory,
            onToggleSpeedOrPace = {
                scope.launch { viewModel.setShowLivePace(!settings.showLivePace) }
            },
            onSetActivityOverride = { ov -> viewModel.setActivityOverride(context, ov) },
            onPause = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.pause(context)
            },
            onResume = {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                viewModel.resume(context)
            },
            onFinishConfirmed = {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                viewModel.stop(context)
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    // v5 Part 4 (3): Outdoor -> Treadmill conversion prompt
    if (live.promptSwitchToTreadmill) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissSwitchPrompts() },
            title = { Text("Treadmill?") },
            text = { Text("Over 150 steps with less than 15 m GPS movement in the last 3 minutes. Switch this walk to Treadmill mode (no GPS distance)?") },
            confirmButton = {
                ClayButton(
                    text = "Yes, switch",
                    onClick = { viewModel.convertToTreadmill(context) },
                )
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissSwitchPrompts() }) { Text("No, keep outdoor") }
            },
        )
    }

    // v5 Part 2 (2): First-walk prompt offering "Display over other apps" permission for the Floating Island / Bubble
    if (live.offerOverlayPermissionPrompt && !AndroidSettings.canDrawOverlays(context)) {
        AlertDialog(
            onDismissRequest = { viewModel.dismissOverlayPrompt() },
            title = { Text("Enable Floating Walk Island / Bubble?") },
            text = {
                Text(
                    "WalkingTracker can show a compact top Island pill or edge Bubble with your live speed, elapsed time, and pause/stop controls when you switch to other apps.\n\n" +
                        "Grant 'Display over other apps' to turn it on.",
                )
            },
            confirmButton = {
                ClayButton(
                    text = "Grant Permission",
                    onClick = {
                        viewModel.dismissOverlayPrompt()
                        scope.launch { viewModel.setOverlayEnabled(true) }
                        val intent = Intent(
                            AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        runCatching { context.startActivity(intent) }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissOverlayPrompt() }) { Text("Not now") }
            },
        )
    }

    // Overflow Options Bottom Sheet
    if (showOptionsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showOptionsSheet = false },
            containerColor = tokens.clayTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WtSpacing.s20, vertical = WtSpacing.s12)
                    .padding(bottom = WtSpacing.s24),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
            ) {
                Text("Live Walk Options", style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)

                OptionSwitchRow(
                    title = "Keep screen on",
                    subtitle = "Prevent the display from turning off during this walk",
                    checked = keepScreenOn,
                    onCheckedChange = { keepScreenOn = it },
                )

                OptionSwitchRow(
                    title = "Pace target vibration",
                    subtitle = "Gentle vibration if speed stays below ${Formatters.speed(settings.paceTargetMps.toDouble(), units, speedOpt)} for 10 s",
                    checked = settings.paceTargetEnabled,
                    onCheckedChange = { scope.launch { viewModel.setPaceTargetEnabled(it) } },
                )

                if (settings.paceTargetEnabled) {
                    var sliderKmh by remember(settings.paceTargetMps) { mutableFloatStateOf(settings.paceTargetMps * 3.6f) }
                    Column {
                        Text(
                            String.format(Locale.US, "Target speed: %.1f km/h", sliderKmh),
                            style = WtType.Label,
                            color = tokens.onSurfaceMuted,
                        )
                        Slider(
                            value = sliderKmh,
                            onValueChange = {
                                sliderKmh = it
                                scope.launch { viewModel.setPaceTargetMps(it / 3.6f) }
                            },
                            valueRange = 2.5f..8.5f,
                        )
                    }
                }

                OptionSwitchRow(
                    title = "Show Pace (min/km) instead of Speed",
                    subtitle = "Also toggles by tapping the hero number in the Live sheet or Floating Overlay",
                    checked = settings.showLivePace,
                    onCheckedChange = { scope.launch { viewModel.setShowLivePace(it) } },
                )

                OptionSwitchRow(
                    title = "Show ghost comparison & stickman",
                    subtitle = "Draw animated stick-figure ghost on matched routes",
                    checked = showGhostBanner,
                    onCheckedChange = { showGhostBanner = it },
                )

                if (showGhostBanner) {
                    Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                        GhostSource.entries.forEach { gs ->
                            Chip(
                                label = "Ghost: ${gs.label}",
                                selected = settings.ghostSource == gs,
                                onClick = { scope.launch { viewModel.setGhostSource(gs) } },
                            )
                        }
                    }
                }

                val ttsStatus by VoiceAnnouncer.offlineVoiceStatus.collectAsStateWithLifecycle()
                OptionSwitchRow(
                    title = "Offline voice announcements",
                    subtitle = ttsStatus,
                    checked = settings.voiceEnabled,
                    onCheckedChange = { scope.launch { viewModel.setVoiceEnabled(it) } },
                )

                OptionSwitchRow(
                    title = "Floating Overlay (Island / Bubble)",
                    subtitle = "Show floating pill when app is in background (requires 'Display over other apps')",
                    checked = settings.overlayEnabled && AndroidSettings.canDrawOverlays(context),
                    onCheckedChange = { enabled ->
                        if (enabled && !AndroidSettings.canDrawOverlays(context)) {
                            scope.launch { viewModel.setOverlayEnabled(true) }
                            val intent = Intent(
                                AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}"),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            runCatching { context.startActivity(intent) }
                        } else {
                            scope.launch { viewModel.setOverlayEnabled(enabled) }
                        }
                    },
                )

                OptionSwitchRow(
                    title = "Vehicle Test Mode (60 m/s GPS Doppler)",
                    subtitle = "Applies on next walk start; shows Fused vs GPS-only speed",
                    checked = settings.vehicleTestMode,
                    onCheckedChange = { scope.launch { viewModel.setVehicleTestMode(it) } },
                )

                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    Chip(
                        label = "North-Up",
                        selected = followMode == MapFollowMode.NORTH_UP,
                        onClick = { followMode = MapFollowMode.NORTH_UP },
                    )
                    Chip(
                        label = "Heading-Up",
                        selected = followMode == MapFollowMode.HEADING_UP,
                        onClick = { followMode = MapFollowMode.HEADING_UP },
                    )
                }
            }
        }
    }
}

private data class PillInfo(val text: String, val dotColor: Color)

@Composable
private fun OptionSwitchRow(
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

/**
 * Hoisted Speed Readout composable so GPS speed ticks only recompose the number, not the entire map layout.
 */
@Composable
private fun HoistedSpeedDisplay(
    speedMps: Double,
    units: Units,
    speedOpt: SpeedUnitOption,
    showLivePace: Boolean,
    compact: Boolean,
    onToggleUnit: () -> Unit,
) {
    val tokens = LocalWtColors.current
    val speedColor = when {
        speedMps < 0.9 -> tokens.speedBlue
        speedMps <= 1.65 -> tokens.primary
        else -> tokens.caloriesOrange
    }
    val textStyle = (if (compact) WtType.Display else WtType.DisplayXL).copy(
        shadow = Shadow(
            color = if (tokens.isDark) Color.Black.copy(alpha = 0.7f) else Color.White.copy(alpha = 0.85f),
            offset = Offset(0f, 2f),
            blurRadius = 4f,
        ),
    )

    val valueStr = if (showLivePace) {
        Formatters.pace(speedMps, units).substringBefore(' ')
    } else {
        Formatters.speedValue(speedMps, units, speedOpt)
    }
    val unitStr = if (showLivePace) {
        if (units == Units.METRIC) "min/km" else "min/mi"
    } else {
        Formatters.speedUnit(units, speedOpt)
    }

    Row(
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.clickable(role = Role.Button, onClick = onToggleUnit),
    ) {
        AnimatedNumberText(
            value = valueStr,
            style = textStyle,
            color = speedColor,
        )
        Spacer(Modifier.width(WtSpacing.s4))
        Text(
            text = unitStr,
            style = WtType.Label,
            color = tokens.onSurfaceMuted,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(bottom = if (compact) 8.dp else 14.dp),
            maxLines = 1,
        )
    }
}

@Composable
private fun GlassBottomWalkSheet(
    sheetState: LiveSheetState,
    sheetHeight: androidx.compose.ui.unit.Dp,
    onCycleState: () -> Unit,
    onSwipeStateChange: (LiveSheetState) -> Unit,
    live: com.you.walkingtracker.tracking.LiveSnapshot,
    units: Units,
    speedOpt: SpeedUnitOption,
    showLivePace: Boolean,
    paceTargetEnabled: Boolean,
    paceTargetMps: Float,
    speedHistory: List<Float>,
    elevationHistory: List<Float>,
    onToggleSpeedOrPace: () -> Unit,
    onSetActivityOverride: (com.you.walkingtracker.tracking.ActivityOverride) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinishConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val isPaused = live.state == TrackingState.PAUSED

    // Blinking timer alpha when paused
    val timerAlpha = if (isPaused && animationsOn) {
        val inf = rememberInfiniteTransition(label = "pause_blink")
        val a by inf.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
            label = "pause_alpha",
        )
        a
    } else {
        1f
    }

    var dragAccum by remember { mutableFloatStateOf(0f) }

    GlassPanel(
        modifier = modifier
            .fillMaxWidth()
            .height(sheetHeight)
            .pointerInput(sheetState) {
                detectVerticalDragGestures(
                    onDragStart = { dragAccum = 0f },
                    onVerticalDrag = { _, dragAmount ->
                        dragAccum += dragAmount
                    },
                    onDragEnd = {
                        if (dragAccum < -60f) {
                            when (sheetState) {
                                LiveSheetState.COLLAPSED -> onSwipeStateChange(LiveSheetState.HALF)
                                LiveSheetState.HALF -> onSwipeStateChange(LiveSheetState.EXPANDED)
                                LiveSheetState.EXPANDED -> Unit
                            }
                        } else if (dragAccum > 60f) {
                            when (sheetState) {
                                LiveSheetState.EXPANDED -> onSwipeStateChange(LiveSheetState.HALF)
                                LiveSheetState.HALF -> onSwipeStateChange(LiveSheetState.COLLAPSED)
                                LiveSheetState.COLLAPSED -> Unit
                            }
                        }
                    },
                )
            },
        shape = WtShapes.GlassTopSheet,
        contentPadding = PaddingValues(horizontal = WtSpacing.s16, vertical = WtSpacing.s12),
    ) {
        // Drag handle (tap cycles COLLAPSED -> HALF -> EXPANDED)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(24.dp)
                .clickable(role = Role.Button, onClick = onCycleState)
                .semantics { contentDescription = "Cycle walk panel size" },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier
                    .width(44.dp)
                    .height(5.dp)
                    .clip(WtShapes.Pill)
                    .background(
                        if (isPaused) tokens.caloriesOrange else tokens.onSurfaceMuted.copy(alpha = 0.45f),
                        WtShapes.Pill,
                    ),
            )
        }

        // Amber Paused or Smart Waiting Header Banner
        if (isPaused || live.isWaiting) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = WtSpacing.s8)
                    .clip(WtShapes.Small)
                    .background(tokens.caloriesOrange.copy(alpha = 0.22f), WtShapes.Small)
                    .padding(horizontal = WtSpacing.s12, vertical = 4.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = when {
                        live.isWaiting -> "WAITING ${Formatters.duration(live.currentWaitS)} (Resumes on first step)"
                        live.isAutoPaused -> "PAUSED (Auto-paused after 90s still)"
                        else -> "PAUSED"
                    },
                    style = WtType.Label,
                    color = tokens.caloriesOrange,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Top Primary Row (always visible in COLLAPSED, HALF, and EXPANDED):
        // Speed/Pace + Distance + Moving Time + Quick Pause/Resume button in COLLAPSED mode
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            HoistedSpeedDisplay(
                speedMps = live.speedMps,
                units = units,
                speedOpt = speedOpt,
                showLivePace = showLivePace,
                compact = sheetState == LiveSheetState.COLLAPSED,
                onToggleUnit = onToggleSpeedOrPace,
            )

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = Formatters.distance(live.distanceM, units),
                    style = WtType.Headline,
                    color = tokens.onBackground,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    text = Formatters.duration(live.movingTimeS),
                    style = WtType.Title,
                    color = tokens.onBackground.copy(alpha = timerAlpha),
                    maxLines = 1,
                )
            }

            if (sheetState == LiveSheetState.COLLAPSED) {
                GlassIconButton(
                    icon = if (isPaused) WtIcons.Play else WtIcons.Pause,
                    contentDescription = if (isPaused) "Resume walk" else "Pause walk",
                    tint = if (isPaused) tokens.primary else tokens.caloriesOrange,
                    onClick = { if (isPaused) onResume() else onPause() },
                )
            }
        }

        if (sheetState != LiveSheetState.COLLAPSED) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                // v5 Part 5 (2 & 6): Activity chip row (Auto / Walk / Run)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    com.you.walkingtracker.tracking.ActivityOverride.entries.forEach { ov ->
                        val label = if (ov == com.you.walkingtracker.tracking.ActivityOverride.AUTO) {
                            if (live.isRunning) "Auto (Run)" else "Auto (Walk)"
                        } else {
                            ov.label
                        }
                        Chip(
                            label = label,
                            selected = live.activityOverride == ov,
                            useGlass = true,
                            onClick = { onSetActivityOverride(ov) },
                        )
                    }
                }
                // Pace target progress bar if active
                if (paceTargetEnabled) {
                    val ratio = (live.speedMps / paceTargetMps.coerceAtLeast(0.1f)).toFloat().coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(WtShapes.Pill),
                            color = if (live.speedMps >= paceTargetMps) tokens.primary else tokens.caloriesOrange,
                        )
                    }
                }

                // 2x3 Grid of StatTiles: Avg speed, Steps, Cadence, Calories, Elevation, Floors
                val spm = (live.cadenceHz * 60.0).roundToInt()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    StatTile(
                        icon = WtIcons.Speed,
                        value = Formatters.speedValue(live.avgSpeed, units, speedOpt),
                        unit = Formatters.speedUnit(units, speedOpt),
                        label = "Avg speed",
                        accent = tokens.speedBlue,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        icon = WtIcons.Walk,
                        value = String.format(Locale.getDefault(), "%,d", live.steps),
                        unit = "",
                        label = "Steps",
                        accent = tokens.primary,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        icon = WtIcons.Walk,
                        value = "$spm",
                        unit = "spm",
                        label = "Cadence",
                        accent = tokens.primary,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    StatTile(
                        icon = WtIcons.Flame,
                        value = "${live.caloriesActive.toInt()}",
                        unit = "kcal",
                        label = "Calories",
                        accent = tokens.caloriesOrange,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        icon = WtIcons.Elevation,
                        value = "+${live.elevationGainM.toInt()}",
                        unit = "m",
                        label = "Elevation",
                        accent = tokens.elevationViolet,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                    StatTile(
                        icon = WtIcons.Elevation,
                        value = "${live.floors}",
                        unit = "fl",
                        label = "Floors",
                        accent = tokens.elevationViolet,
                        useGlass = true,
                        modifier = Modifier.weight(1f),
                    )
                }

                // Pause / Resume + 600ms Hold-to-Confirm Finish button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
                ) {
                    if (isPaused) {
                        ClayButton(
                            text = "Resume",
                            icon = WtIcons.Play,
                            onClick = onResume,
                            variant = ClayButtonVariant.PRIMARY,
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        ClayButton(
                            text = "Pause",
                            icon = WtIcons.Pause,
                            onClick = onPause,
                            variant = ClayButtonVariant.SECONDARY,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    HoldToConfirmFinishButton(
                        onConfirmed = onFinishConfirmed,
                        enabled = live.state != TrackingState.FINISHING,
                        modifier = Modifier.weight(1f),
                    )
                }

                // v5 Part 2 (8): Ghost Route Counter ("Walk #14 on this route · best 12:40 · average 13:10")
                live.ghostRouteCounterSummary?.let { summary ->
                    Text(
                        text = summary,
                        style = WtType.Label,
                        color = tokens.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }

                // v5 Part 2 (4): Live Km Splits list
                if (live.completedSplits.isNotEmpty()) {
                    GlassPanel(
                        shape = WtShapes.Medium,
                        contentPadding = PaddingValues(WtSpacing.s12),
                    ) {
                        Text("Live Splits", style = WtType.Label, color = tokens.onSurfaceMuted, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        live.completedSplits.takeLast(5).forEach { sp ->
                            Text(
                                text = sp.formatBanner(units),
                                style = WtType.BodyBold,
                                color = tokens.primary,
                            )
                        }
                    }
                }

                // EXPANDED state: live speed sparkline & elevation sparkline (last 5 minutes, Canvas)
                if (sheetState == LiveSheetState.EXPANDED) {
                    SparklineCard(
                        title = "Live Speed (last 5 min · ${Formatters.speedUnit(units, speedOpt)})",
                        values = speedHistory,
                        color = tokens.speedBlue,
                    )
                    SparklineCard(
                        title = "Live Elevation Gain (last 5 min · m)",
                        values = elevationHistory,
                        color = tokens.elevationViolet,
                    )
                }
            }
        }
    }
}

/**
 * STAGE 3: Finish button requiring a 600 ms hold-to-confirm with a circular progress indicator
 * to prevent accidental walk stops.
 */
@Composable
private fun HoldToConfirmFinishButton(
    onConfirmed: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalWtColors.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var progress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPressed, enabled) {
        if (isPressed && enabled) {
            val steps = 20
            val stepDelayMs = 600L / steps
            for (i in 1..steps) {
                delay(stepDelayMs)
                progress = i.toFloat() / steps
            }
            onConfirmed()
            progress = 0f
        } else {
            progress = 0f
        }
    }

    val animProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(40),
        label = "hold_finish_progress",
    )

    Row(
        modifier = modifier
            .heightIn(min = WtSpacing.PrimaryButtonHeight)
            .clip(WtShapes.Medium)
            .background(tokens.dangerRed.copy(alpha = if (enabled) 0.92f else 0.4f), WtShapes.Medium)
            .border(BorderStroke(1.5.dp, Color(0xFF7F1D1D)), WtShapes.Medium)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {},
            )
            .padding(horizontal = WtSpacing.s16),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(26.dp)) {
            CircularProgressIndicator(
                progress = { animProgress },
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.25f),
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(24.dp),
            )
            Icon(
                imageVector = WtIcons.Stop,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(12.dp),
            )
        }
        Spacer(Modifier.width(WtSpacing.s8))
        Text(
            text = if (isPressed) "Hold…" else "Hold Finish",
            style = WtType.Title.copy(fontSize = 16.sp),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SparklineCard(
    title: String,
    values: List<Float>,
    color: Color,
) {
    val tokens = LocalWtColors.current
    GlassPanel(
        shape = WtShapes.Medium,
        contentPadding = PaddingValues(WtSpacing.s12),
    ) {
        val latest = values.lastOrNull() ?: 0f
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = WtType.Label, color = tokens.onSurfaceMuted)
            Text(String.format(Locale.US, "%.1f", latest), style = WtType.Label, color = color, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(WtSpacing.s8))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
        ) {
            if (values.size < 2) {
                drawLine(
                    color = color.copy(alpha = 0.4f),
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = 2.dp.toPx(),
                )
                return@Canvas
            }
            val minV = values.minOrNull() ?: 0f
            val maxV = values.maxOrNull() ?: 1f
            val span = (maxV - minV).coerceAtLeast(0.5f)
            val path = Path()
            values.forEachIndexed { idx, v ->
                val x = (idx.toFloat() / (values.size - 1)) * size.width
                val y = (1f - ((v - minV) / span)) * (size.height - 8.dp.toPx()) + 4.dp.toPx()
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color = color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

/**
 * STAGE 3: Pure black (#000000) HUD mode with pure white text, no effects, no gradients, no shadows.
 * Giant speed fills ~40% of the screen, followed by distance, time, and steps. Double-tap exits HUD.
 */
@Composable
private fun PureBlackHudScreen(
    speedValue: String,
    speedUnit: String,
    distance: String,
    duration: String,
    steps: String,
    isPaused: Boolean,
    onDoubleTapExit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { onDoubleTapExit() })
            }
            .padding(WtSpacing.s24),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = if (isPaused) "PAUSED · DOUBLE-TAP TO EXIT HUD" else "HUD · DOUBLE-TAP TO EXIT",
            style = WtType.Label,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(top = WtSpacing.s16),
        )

        // Giant speed occupying ~40% of the screen
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.42f),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = speedValue,
                    style = WtType.DisplayXL.copy(fontSize = 124.sp, lineHeight = 128.sp),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                Text(
                    text = speedUnit,
                    style = WtType.Headline,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth().padding(bottom = WtSpacing.s24),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
        ) {
            HudStatRow(label = "DISTANCE", value = distance)
            HudStatRow(label = "TIME", value = duration)
            HudStatRow(label = "STEPS", value = steps)
        }
    }
}

@Composable
private fun HudStatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom,
    ) {
        Text(text = label, style = WtType.Title, color = Color.White)
        Text(text = value, style = WtType.Display, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/**
 * v5 Part 4 (4, 5, 6): Simple Treadmill Live screen with NO map:
 * big speed, time, steps, estimated distance ("~"), ACSM calories, cadence,
 * incline stepper (0-15%), optional console speed stepper (0.1 km/h), Pause, and hold-to-finish.
 */
@Composable
private fun TreadmillLiveContent(
    live: com.you.walkingtracker.tracking.LiveSnapshot,
    units: Units,
    speedOpt: SpeedUnitOption,
    showHint: Boolean,
    onDismissHint: () -> Unit,
    onClose: () -> Unit,
    onEnterHud: () -> Unit,
    onSetIncline: (Float) -> Unit,
    onSetSpeedKmh: (Double?) -> Unit,
    onSetActivityOverride: (com.you.walkingtracker.tracking.ActivityOverride) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinishConfirmed: () -> Unit,
) {
    val tokens = LocalWtColors.current
    val statusTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val isPaused = live.state == TrackingState.PAUSED
    val spm = (live.cadenceHz * 60.0).roundToInt()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(tokens.background)
            .verticalScroll(rememberScrollState())
            .padding(
                top = statusTopInset + WtSpacing.s12,
                bottom = navBottomInset + WtSpacing.s24,
                start = WtSpacing.s16,
                end = WtSpacing.s16,
            ),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(
                icon = WtIcons.Back,
                contentDescription = "Minimize treadmill",
                onClick = onClose,
            )
            Text(
                text = if (isPaused) "TREADMILL · PAUSED" else "TREADMILL MODE",
                style = WtType.Title,
                color = if (isPaused) tokens.caloriesOrange else tokens.primary,
                fontWeight = FontWeight.Bold,
            )
            GlassIconButton(
                icon = WtIcons.Hud,
                contentDescription = "Enter HUD mode",
                onClick = onEnterHud,
            )
        }

        if (showHint) {
            ClayCard(Modifier.fillMaxWidth()) {
                Text(
                    text = "Keep the phone on your body (pocket or armband). On the treadmill console it will not count steps.",
                    style = WtType.Body,
                    color = tokens.onBackground,
                )
                Spacer(Modifier.height(WtSpacing.s8))
                ClayButton(
                    text = "Got it",
                    variant = ClayButtonVariant.SECONDARY,
                    onClick = onDismissHint,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Big Speed + Time Hero Card
        ClayCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(WtSpacing.s20),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
            ) {
                Text(
                    text = if (live.treadmillEnteredSpeedKmh != null) "ENTERED SPEED" else "ESTIMATED SPEED (STEPS)",
                    style = WtType.Label,
                    color = tokens.primary,
                    fontWeight = FontWeight.Bold,
                )
                Row(verticalAlignment = Alignment.Bottom) {
                    val usePace = live.isRunning
                    AnimatedNumberText(
                        value = if (usePace) Formatters.pace(live.speedMps, units).substringBefore(' ') else Formatters.speedValue(live.speedMps, units, speedOpt),
                        style = WtType.DisplayXL,
                        color = if (live.isRunning) tokens.speedBlue else tokens.primary,
                    )
                    Spacer(Modifier.width(WtSpacing.s8))
                    Text(
                        text = if (usePace) (if (units == Units.METRIC) "/km" else "/mi") else Formatters.speedUnit(units, speedOpt),
                        style = WtType.Title,
                        color = tokens.onSurfaceMuted,
                        modifier = Modifier.padding(bottom = 12.dp),
                    )
                }
                // v5 Part 5 (5 & 6): Activity chip (Auto / Walk / Run) on treadmill live screen
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    com.you.walkingtracker.tracking.ActivityOverride.entries.forEach { ov ->
                        val lbl = if (ov == com.you.walkingtracker.tracking.ActivityOverride.AUTO) {
                            if (live.isRunning) "Auto (Run)" else "Auto (Walk)"
                        } else {
                            ov.label
                        }
                        Chip(
                            label = lbl,
                            selected = live.activityOverride == ov,
                            onClick = { onSetActivityOverride(ov) },
                        )
                    }
                }
                Text(
                    text = Formatters.duration(live.movingTimeS),
                    style = WtType.Display,
                    color = tokens.onBackground,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Core Metrics 2x2 Grid: Estimated Distance, Steps, ACSM Calories, Cadence
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
            StatTile(
                icon = WtIcons.Walk,
                value = "~${Formatters.distance(live.distanceM, units)}",
                unit = "",
                label = "Est. distance",
                accent = tokens.primary,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Walk,
                value = String.format(Locale.getDefault(), "%,d", live.steps),
                unit = "",
                label = "Steps",
                accent = tokens.speedBlue,
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
            StatTile(
                icon = WtIcons.Flame,
                value = "${live.caloriesActive.toInt()}",
                unit = "kcal",
                label = "Active kcal (ACSM)",
                accent = tokens.caloriesOrange,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Speed,
                value = "$spm",
                unit = "spm",
                label = "Cadence",
                accent = tokens.elevationViolet,
                modifier = Modifier.weight(1f),
            )
        }

        // Incline Stepper (0-15%)
        ClayCard(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text("Incline (Grade)", style = WtType.Label, color = tokens.onSurfaceMuted)
                    Text(
                        text = String.format(Locale.US, "%.1f%%", live.treadmillInclinePct),
                        style = WtType.Headline,
                        color = tokens.onBackground,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    ClayButton(
                        text = "-1%",
                        variant = ClayButtonVariant.SECONDARY,
                        height = 48.dp,
                        onClick = { onSetIncline((live.treadmillInclinePct - 1f).coerceAtLeast(0f)) },
                    )
                    ClayButton(
                        text = "+1%",
                        variant = ClayButtonVariant.SECONDARY,
                        height = 48.dp,
                        onClick = { onSetIncline((live.treadmillInclinePct + 1f).coerceAtMost(15f)) },
                    )
                }
            }
        }

        // Optional Enter Treadmill Speed Stepper (0.1 km/h)
        ClayCard(Modifier.fillMaxWidth()) {
            val entered = live.treadmillEnteredSpeedKmh
            val baseKmh = entered ?: (live.speedMps * 3.6).coerceIn(1.0, 15.0)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Enter treadmill speed (0.1 km/h)", style = WtType.Label, color = tokens.onSurfaceMuted)
                    Text(
                        text = if (entered != null) String.format(Locale.US, "%.1f km/h (locked)", entered) else "Auto from steps",
                        style = WtType.Title,
                        color = if (entered != null) tokens.primary else tokens.onBackground,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ClayButton(
                        text = "-0.1",
                        variant = ClayButtonVariant.SECONDARY,
                        height = 46.dp,
                        onClick = {
                            val next = ((baseKmh * 10).roundToInt() - 1).coerceAtLeast(10) / 10.0
                            onSetSpeedKmh(next)
                        },
                    )
                    ClayButton(
                        text = "+0.1",
                        variant = ClayButtonVariant.SECONDARY,
                        height = 46.dp,
                        onClick = {
                            val next = ((baseKmh * 10).roundToInt() + 1).coerceAtMost(250) / 10.0
                            onSetSpeedKmh(next)
                        },
                    )
                }
            }
            if (entered != null) {
                Spacer(Modifier.height(WtSpacing.s8))
                TextButton(onClick = { onSetSpeedKmh(null) }) {
                    Text("Reset to step-estimated speed", color = tokens.onSurfaceMuted)
                }
            }
        }

        // Pause / Resume + Hold-to-Finish (same as outdoor)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            if (isPaused) {
                ClayButton(
                    text = "Resume",
                    icon = WtIcons.Play,
                    onClick = onResume,
                    variant = ClayButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f),
                )
            } else {
                ClayButton(
                    text = "Pause",
                    icon = WtIcons.Pause,
                    onClick = onPause,
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(1f),
                )
            }
            HoldToConfirmFinishButton(
                onConfirmed = onFinishConfirmed,
                enabled = live.state != TrackingState.FINISHING,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
