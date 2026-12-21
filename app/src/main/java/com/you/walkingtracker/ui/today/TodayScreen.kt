package com.you.walkingtracker.ui.today

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.map.ImportState
import com.you.walkingtracker.tracking.GraceDayStreakCalculator
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.ui.history.MiniRouteThumbnail
import com.you.walkingtracker.ui.history.formatSmartWalkLabel
import com.you.walkingtracker.ui.theme.AnimatedNumberText
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.GlowText
import com.you.walkingtracker.ui.theme.LocalAnimationsEnabled
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.StatTile
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.util.Permissions
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * STAGE 4 + v5 Part 3 (5 & 10): Overhauled Today Screen with 7-Day Streak & Grace Day Goal Rings and GlowText hero numbers.
 */
@Composable
fun TodayScreen(
    viewModel: TodayViewModel,
    container: AppContainer? = null,
    onOpenLive: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenWalkDetail: (Long) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val units = state.settings.units

    LifecycleStartEffect(Unit) {
        viewModel.onStart()
        onStopOrDispose { viewModel.onStop() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importMap(uri)
    }

    val missing = Permissions.missingForTracking(context)
    val greeting = remember {
        val h = LocalTime.now().hour
        when {
            h < 12 -> "Good morning"
            h < 18 -> "Good afternoon"
            else -> "Good evening"
        }
    }
    val dateStr = remember {
        DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.getDefault()).format(LocalDate.now())
    }

    var lastWalkPoints by remember { mutableStateOf<List<TrackPoint>>(emptyList()) }
    LaunchedEffect(state.lastWalk?.id) {
        val lw = state.lastWalk
        lastWalkPoints = if (lw != null) viewModel.loadPointsForWalk(lw.id) else emptyList()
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
            title = greeting,
            subtitle = dateStr,
        )

        if (missing.isNotEmpty()) {
            ClayCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenPermissions,
            ) {
                Text(
                    "Permissions needed for background tracking",
                    style = WtType.Title,
                    color = tokens.dangerRed,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(WtSpacing.s4))
                Text(
                    "Missing: ${missing.joinToString()}. Tap to grant.",
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                )
            }
        }

        // Hero ClayCard: Animated Step Ring + Today's Distance & Active Time
        ClayCard(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(WtSpacing.s20),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
            ) {
                StepRingHero(
                    steps = state.steps,
                    goal = state.settings.stepGoal,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    HeroSubStat(
                        label = "Distance",
                        value = Formatters.distance(state.distanceM, units),
                    )
                    HeroSubStat(
                        label = "Active time",
                        value = Formatters.duration(state.movingTimeS),
                    )
                }
            }
        }

        // Primary Start Walk + Treadmill ClayButtons (or Open Live Walk / Stop when active)
        val active = state.tracking != TrackingState.IDLE
        if (!active) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                ClayButton(
                    text = "Start walk",
                    icon = WtIcons.Walk,
                    onClick = {
                        if (!Permissions.hasFineLocation(context)) {
                            onOpenPermissions()
                        } else {
                            viewModel.startWalk(context)
                            onOpenLive()
                        }
                    },
                    variant = ClayButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Treadmill",
                    onClick = {
                        viewModel.startTreadmill(context)
                        onOpenLive()
                    },
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.weight(0.68f),
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                ClayButton(
                    text = "Open live walk",
                    icon = WtIcons.Walk,
                    onClick = onOpenLive,
                    variant = ClayButtonVariant.PRIMARY,
                    modifier = Modifier.weight(1f),
                )
                ClayButton(
                    text = "Stop",
                    icon = WtIcons.Stop,
                    onClick = { viewModel.stopWalk(context) },
                    enabled = state.tracking != TrackingState.FINISHING,
                    variant = ClayButtonVariant.DANGER,
                    modifier = Modifier.weight(0.6f),
                )
            }
        }

        // v5 Part 3 (5): Streak with Grace Day & 7-Day Goal Rings Card
        StreakGoalRingsCard(
            streak = state.streakResult,
            minGoalPct = state.settings.streakMinGoalPct,
            minWalkDistM = state.settings.streakMinWalkDistanceM,
        )

        // 2-Column Grid of StatTiles (Calories, Avg speed, Floors, Walks)
        SectionHeader(title = "Today's Breakdown")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            StatTile(
                icon = WtIcons.Flame,
                value = "${state.caloriesActive.toInt()}",
                unit = "kcal",
                label = "Active calories",
                accent = tokens.caloriesOrange,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Speed,
                value = Formatters.speedValue(state.avgSpeed, units, state.settings.speedUnitOption),
                unit = Formatters.speedUnit(units, state.settings.speedUnitOption),
                label = "Avg speed",
                accent = tokens.speedBlue,
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            StatTile(
                icon = WtIcons.Elevation,
                value = "${state.floors}",
                unit = "floors",
                label = "Floors climbed",
                accent = tokens.elevationViolet,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Walk,
                value = "${state.walksCount}",
                unit = "walks",
                label = "Walks today",
                accent = tokens.primary,
                modifier = Modifier.weight(1f),
            )
        }

        // Last Walk Card (Canvas polyline preview, no MapLibre load) or Friendly EmptyState
        SectionHeader(title = "Last Walk")
        val lastWalk = state.lastWalk
        if (lastWalk != null) {
            val timeFmt = remember { DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm").withZone(ZoneId.systemDefault()) }
            val smartTitle = formatSmartWalkLabel(lastWalk)
            ClayCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onOpenWalkDetail(lastWalk.id) },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MiniRouteThumbnail(
                        points = lastWalkPoints,
                        color = tokens.primary,
                        modifier = Modifier
                            .size(64.dp)
                            .clip(WtShapes.Small)
                            .background(tokens.primarySoft, WtShapes.Small)
                            .padding(WtSpacing.s8),
                    )
                    Spacer(Modifier.width(WtSpacing.s16))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = smartTitle,
                            style = WtType.Title,
                            color = tokens.onBackground,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = timeFmt.format(Instant.ofEpochMilli(lastWalk.startTime)),
                            style = WtType.Label,
                            color = tokens.onSurfaceMuted,
                        )
                        Spacer(Modifier.height(WtSpacing.s4))
                        Text(
                            text = "${Formatters.distance(lastWalk.distanceM, units)} · ${Formatters.duration(lastWalk.movingTimeS)} · ${Formatters.speed(lastWalk.avgSpeed, units)}",
                            style = WtType.BodyBold,
                            color = tokens.primary,
                        )
                    }
                    Text("›", style = WtType.Headline, color = tokens.onSurfaceMuted)
                }
            }
        } else {
            EmptyState(
                icon = WtIcons.Walk,
                title = "No walks recorded yet",
                body = "Tap 'Start walk' above or walk outside your saved Home radius to record your first offline walk.",
            )
        }

        // Offline map prompt card if missing or importing
        if (state.mapInfo == null || state.importState !is ImportState.Idle) {
            ClayCard(Modifier.fillMaxWidth()) {
                Text("Offline PMTiles Map", style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(WtSpacing.s4))
                Text(
                    text = state.mapInfo?.let { "${it.sizeBytes / (1024 * 1024)} MB · ${it.ageDays()} days old" }
                        ?: "Import your local .pmtiles vector map for offline street rendering.",
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                )
                when (val imp = state.importState) {
                    is ImportState.Copying -> {
                        Spacer(Modifier.height(WtSpacing.s8))
                        val f = imp.fraction
                        if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Copying ${imp.copiedBytes / (1024 * 1024)} MB…", style = WtType.Label, color = tokens.onSurfaceMuted)
                    }
                    ImportState.Validating -> {
                        Spacer(Modifier.height(WtSpacing.s8))
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Validating PMTiles v3 header…", style = WtType.Label, color = tokens.onSurfaceMuted)
                    }
                    is ImportState.Failed -> {
                        Toast.makeText(context, "Import failed: ${imp.message}", Toast.LENGTH_SHORT).show()
                        viewModel.dismissImportMessage()
                    }
                    ImportState.Done -> viewModel.dismissImportMessage()
                    ImportState.Idle -> Unit
                }
                Spacer(Modifier.height(WtSpacing.s12))
                ClayButton(
                    text = if (state.mapInfo == null) "Import .pmtiles map" else "Replace map",
                    onClick = { picker.launch(arrayOf("application/octet-stream", "application/vnd.pmtiles", "*/*")) },
                    variant = ClayButtonVariant.SECONDARY,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun StreakGoalRingsCard(
    streak: GraceDayStreakCalculator.StreakResult,
    minGoalPct: Int,
    minWalkDistM: Int,
) {
    val tokens = LocalWtColors.current
    ClayCard(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    GlowText(
                        text = "${streak.currentStreakDays}-day streak",
                        style = WtType.Title,
                        color = tokens.onBackground,
                        glowColor = tokens.primary,
                    )
                    if (streak.graceUsedThisWeek) {
                        Box(
                            modifier = Modifier
                                .clip(WtShapes.Pill)
                                .background(tokens.caloriesOrange.copy(alpha = 0.2f), WtShapes.Pill)
                                .padding(horizontal = WtSpacing.s8, vertical = 2.dp),
                        ) {
                            Text(
                                text = "Grace day used",
                                style = WtType.Label,
                                color = tokens.caloriesOrange,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
                Text(
                    text = "Best: ${streak.bestStreakDays}d · ≥$minGoalPct% step goal or ≥${minWalkDistM} m walk (1 grace day/wk)",
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                )
            }
        }
        Spacer(Modifier.height(WtSpacing.s12))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            streak.last7Days.forEach { ring ->
                val ringColor = when {
                    ring.qualified -> tokens.primary
                    ring.isGraceDay -> tokens.caloriesOrange
                    else -> tokens.clayEdgeBottom
                }
                val progress = when {
                    ring.qualified -> 1f
                    ring.isGraceDay -> 1f
                    else -> maxOf(ring.stepGoalFraction, ring.walkFraction).coerceIn(0.08f, 0.95f)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize().padding(3.dp)) {
                            val stroke = 4.dp.toPx()
                            drawArc(
                                color = tokens.clayEdgeBottom,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                style = Stroke(width = stroke),
                            )
                            drawArc(
                                color = ringColor,
                                startAngle = -90f,
                                sweepAngle = 360f * progress,
                                useCenter = false,
                                style = Stroke(width = stroke, cap = StrokeCap.Round),
                            )
                        }
                        Text(
                            text = when {
                                ring.qualified -> "✓"
                                ring.isGraceDay -> "★"
                                else -> ""
                            },
                            style = WtType.Label,
                            color = ringColor,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = ring.date.dayOfWeek.name.take(2),
                        style = WtType.Label,
                        color = if (ring.qualified || ring.isGraceDay) tokens.onBackground else tokens.onSurfaceMuted,
                        fontWeight = if (ring.qualified) FontWeight.Bold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRingHero(
    steps: Long,
    goal: Int,
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val targetProgress = (steps.toFloat() / goal.coerceAtLeast(1)).coerceIn(0f, 1f)
    val progress by animateFloatAsState(
        targetValue = targetProgress,
        animationSpec = if (animationsOn) tween(500) else tween(0),
        label = "step_ring_progress",
    )

    Box(
        modifier = Modifier.size(196.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().padding(10.dp)) {
            val stroke = 18.dp.toPx()
            drawArc(
                color = tokens.clayEdgeBottom,
                startAngle = 0f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = stroke),
            )
            drawArc(
                color = tokens.primary,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            AnimatedNumberText(
                value = String.format(Locale.getDefault(), "%,d", steps),
                style = WtType.Display,
                color = tokens.onBackground,
                glowColor = tokens.primary,
            )
            Text(
                text = "of ${String.format(Locale.getDefault(), "%,d", goal)} steps",
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
        }
    }
}

@Composable
private fun HeroSubStat(label: String, value: String) {
    val tokens = LocalWtColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        GlowText(
            text = value,
            style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
            color = tokens.onBackground,
            glowColor = tokens.primary,
        )
        Text(
            text = label,
            style = WtType.Label,
            color = tokens.onSurfaceMuted,
        )
    }
}
