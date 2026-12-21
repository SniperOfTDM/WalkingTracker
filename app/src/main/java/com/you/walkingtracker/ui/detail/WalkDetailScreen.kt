package com.you.walkingtracker.ui.detail

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.CoverageRepository
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.SegmentType
import com.you.walkingtracker.data.db.StopVisitWithLocation
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkSegment
import com.you.walkingtracker.data.db.WalkTags
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.CalorieCalculator
import com.you.walkingtracker.tracking.Geo
import com.you.walkingtracker.tracking.GradeAdjustedPace
import com.you.walkingtracker.tracking.WalkDisplayRules
import com.you.walkingtracker.ui.history.formatSmartWalkLabel
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.GlassIconButton
import com.you.walkingtracker.ui.theme.GlassPanel
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.util.GpxExporter
import com.you.walkingtracker.ways.GhostCodec
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private data class SplitRow(
    val number: Int,
    val distanceM: Double,
    val durationS: Long,
    val speedMps: Double,
    val segmentLabel: String? = null,
)

/**
 * STAGE 4: Overhauled Walk Detail Screen.
 * - Map header at ~40% of the screen height with the route colored by speed (or MET pace zones) + stop pins.
 * - Floating Glass stat strip overlapping the map footer (Distance, Moving time, Avg speed, Steps).
 * - ClayCards for Splits (per km / mile), Canvas Speed & Relative Elevation charts, Stops, Ghost comparison, Calories & Cadence/Stride/Battery.
 * - Rename, Share/Export GPX, and Delete in the top-right overflow menu.
 */
@Composable
fun WalkDetailScreen(
    walkId: Long,
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val walk by container.walkRepository.observeWalk(walkId).collectAsStateWithLifecycle(initialValue = null)
    val points by container.walkRepository.observePoints(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val segments by container.walkRepository.observeSegments(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val stops by container.stopRepository.observeVisitsForWalk(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val fingerprints by container.coverageRepository.observeFingerprints().collectAsStateWithLifecycle(initialValue = emptyList())
    val strideSampleCount by container.strideRepository.observeSampleCount().collectAsStateWithLifecycle(initialValue = 0)
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()

    var showRenameDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var colorByMetZone by remember { mutableStateOf(false) }

    val w = walk
    if (w == null) {
        Column(Modifier.fillMaxSize().padding(WtSpacing.s16)) {
            WtTopBar(title = "Walk Detail", onBack = onBack)
            EmptyState(
                icon = WtIcons.Walk,
                title = "Walk not found",
                body = "This walk may have been deleted.",
                actionLabel = "Go back",
                onAction = onBack,
            )
        }
        return
    }

    val cleanPoints = remember(points) { points.filter { !it.isVehicle } }
    val units = settings.units
    val isDark = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }
    val dateFormatter = remember {
        DateTimeFormatter.ofPattern("EEE, d MMM yyyy · HH:mm").withZone(ZoneId.systemDefault())
    }

    // v5 Part 1 (5): Walk Detail shows "--" for stride and cadence when steps < 20, and caps cadence at 220 spm
    val formattedCadence: String = remember(w, cleanPoints) {
        WalkDisplayRules.formatCadenceSpmOrDash(w.steps, w.movingTimeS, cleanPoints)
    }
    val formattedStride: String = remember(w) {
        WalkDisplayRules.formatStrideOrDash(w.steps, w.distanceM)
    }
    val validAvgSpeedMps: Double? = remember(w) {
        WalkDisplayRules.validAvgSpeedMps(w.distanceM, w.movingTimeS, w.avgSpeed)
    }

    // Compute per-km (or per-mile) splits from TrackPoints
    val splitUnitM = if (units == Units.METRIC) 1000.0 else 1609.344
    val splits: List<SplitRow> = remember(cleanPoints, splitUnitM, segments) {
        computeSplits(cleanPoints, splitUnitM, segments)
    }

    // Ghost comparison for this route key
    val routeKey = remember(w) { CoverageRepository.buildRouteKey(w) }
    val sameRouteFps = remember(fingerprints, routeKey) {
        if (routeKey == null) emptyList() else fingerprints.filter { it.routeKey == routeKey && it.totalTimeS > 0 }
    }
    val bestOnRoute = remember(sameRouteFps) { sameRouteFps.minByOrNull { it.totalTimeS } }

    val mapHeaderHeight = (configuration.screenHeightDp.dp * 0.40f).coerceIn(220.dp, 340.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(
            title = formatSmartWalkLabel(w),
            subtitle = dateFormatter.format(Instant.ofEpochMilli(w.startTime)),
            onBack = onBack,
            trailing = {
                Box {
                    GlassIconButton(
                        icon = WtIcons.Options,
                        contentDescription = "Walk actions menu",
                        onClick = { showOverflowMenu = true },
                    )
                    DropdownMenu(
                        expanded = showOverflowMenu,
                        onDismissRequest = { showOverflowMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Rename walk") },
                            onClick = {
                                showOverflowMenu = false
                                showRenameDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Share / Export GPX") },
                            onClick = {
                                showOverflowMenu = false
                                GpxExporter.exportAndShare(context, w, cleanPoints)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete walk", color = tokens.dangerRed) },
                            onClick = {
                                showOverflowMenu = false
                                scope.launch {
                                    container.walkRepository.deleteWalk(w.id)
                                    onBack()
                                }
                            },
                        )
                    }
                }
            },
        )

        if (w.isTreadmill) {
            // Treadmill detail header (no map or GPS route)
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(
                    title = "Treadmill Session",
                    trailing = String.format(Locale.US, "Avg incline %.1f%% · %s", w.treadmillInclinePct, w.speedSource.name),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    DetailStripStat(
                        "Distance",
                        WalkDisplayRules.formatDistanceWithApproximatePrefix(
                            Formatters.distance(w.distanceM, units),
                            w.isApproximateDistance,
                        ),
                    )
                    DetailStripStat("Moving", Formatters.duration(w.movingTimeS))
                    DetailStripStat("Avg speed", validAvgSpeedMps?.let { Formatters.speed(it, units) } ?: "--")
                    DetailStripStat("Steps", String.format(Locale.getDefault(), "%,d", w.steps))
                }
                w.treadmillDisplayDistanceM?.let { dispM ->
                    Spacer(Modifier.height(WtSpacing.s8))
                    Text(
                        text = "Console display distance: ${Formatters.distance(dispM, units)}",
                        style = WtType.Label,
                        color = tokens.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        } else {
            // Map header at 40% screen height + Glass stat strip overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(mapHeaderHeight)
                    .clip(WtShapes.Large),
            ) {
                val info = mapInfo
                if (info != null && cleanPoints.isNotEmpty()) {
                    WalkDetailMapView(
                        pmtilesUrl = info.pmtilesUrl,
                        points = cleanPoints,
                        stops = stops,
                        colorByMetZone = colorByMetZone,
                        darkStyle = isDark,
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(tokens.clayBottom),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (info == null) "Offline map not imported" else "No GPS track points recorded",
                            style = WtType.Body,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                }

                // Top-right colour mode toggle chip over map
                Chip(
                    label = if (colorByMetZone) "MET Pace Zones" else "Speed Gradient",
                    selected = true,
                    useGlass = true,
                    onClick = { colorByMetZone = !colorByMetZone },
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(WtSpacing.s12),
                )

                // Bottom Glass Stat Strip over map
                GlassPanel(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(WtSpacing.s12),
                    shape = WtShapes.Medium,
                    contentPadding = PaddingValues(horizontal = WtSpacing.s16, vertical = WtSpacing.s12),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        DetailStripStat(
                            "Distance",
                            WalkDisplayRules.formatDistanceWithApproximatePrefix(
                                Formatters.distance(w.distanceM, units),
                                w.isApproximateDistance,
                            ),
                        )
                        DetailStripStat("Moving", Formatters.duration(w.movingTimeS))
                        DetailStripStat("Avg speed", validAvgSpeedMps?.let { Formatters.speed(it, units) } ?: "--")
                        DetailStripStat("Steps", String.format(Locale.getDefault(), "%,d", w.steps))
                    }
                }
            }
        }

        // v5 Part 5 (7): Walk vs Run colored segment strip & Best Efforts
        if (segments.isNotEmpty() || w.isRunOrMixed) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(
                    title = "Walk vs Run Segments",
                    trailing = w.walkActivity.name,
                )
                val totalSegTime = (w.walkTimeS + w.runTimeS).coerceAtLeast(1L).toFloat()
                if (segments.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(WtShapes.Pill),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        segments.forEach { seg ->
                            val segDur = ((seg.endMs - seg.startMs) / 1000L).coerceAtLeast(1L).toFloat()
                            if (seg.segmentType == SegmentType.RUN && seg.recoveryTimeS > 0L) {
                                val recDur = seg.recoveryTimeS.toFloat().coerceAtMost(segDur * 0.9f)
                                val activeDur = (segDur - recDur).coerceAtLeast(1f)
                                Box(
                                    modifier = Modifier
                                        .weight((activeDur / totalSegTime).coerceAtLeast(0.03f))
                                        .fillMaxSize()
                                        .background(tokens.speedBlue),
                                )
                                Box(
                                    modifier = Modifier
                                        .weight((recDur / totalSegTime).coerceAtLeast(0.03f))
                                        .fillMaxSize()
                                        .background(tokens.speedBlue.copy(alpha = 0.40f)),
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .weight((segDur / totalSegTime).coerceAtLeast(0.04f))
                                        .fillMaxSize()
                                        .background(if (seg.segmentType == SegmentType.RUN) tokens.speedBlue else tokens.primary),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(WtSpacing.s8))
                }
                val runSegs = segments.filter { it.segmentType == SegmentType.RUN }
                val totalRecS = runSegs.sumOf { it.recoveryTimeS }
                val pureRunDistM = runSegs.sumOf { (it.distanceM - it.recoveryDistanceM).coerceAtLeast(0.0) }
                val pureRunTimeS = runSegs.sumOf { (it.durationS - it.recoveryTimeS).coerceAtLeast(0L) }
                val runPaceMps = if (pureRunDistM >= 10.0 && pureRunTimeS > 0L) {
                    pureRunDistM / pureRunTimeS.toDouble()
                } else {
                    runSegs.filter { it.avgPaceSecPerKm > 0.0 }
                        .takeIf { it.isNotEmpty() }
                        ?.let { list ->
                            val totalD = list.sumOf { (it.distanceM - it.recoveryDistanceM).coerceAtLeast(1.0) }
                            val weightedSecPerKm = list.sumOf { it.avgPaceSecPerKm * (it.distanceM - it.recoveryDistanceM).coerceAtLeast(1.0) } / totalD
                            if (weightedSecPerKm > 0.0) 1000.0 / weightedSecPerKm else 0.0
                        } ?: 0.0
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    DetailStripStat("Walk", "${Formatters.distance(w.walkDistanceM, units)} · ${Formatters.duration(w.walkTimeS)}")
                    DetailStripStat(
                        if (totalRecS > 0L) "Run (incl. ${Formatters.duration(totalRecS)} rec)" else "Run",
                        "${Formatters.distance(w.runDistanceM, units)} · ${Formatters.duration(w.runTimeS)}",
                    )
                }
                if (runPaceMps > 0.0) {
                    Spacer(Modifier.height(WtSpacing.s8))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        DetailStripStat("Run pace (no rec)", Formatters.pace(runPaceMps, units))
                        DetailStripStat("Overall pace", Formatters.pace(w.avgSpeed, units))
                    }
                }
                if (segments.isNotEmpty()) {
                    Spacer(Modifier.height(WtSpacing.s8))
                    segments.forEachIndexed { idx, seg ->
                        val durS = ((seg.endMs - seg.startMs) / 1000L).coerceAtLeast(1L)
                        val paceStr = if (seg.avgPaceSecPerKm > 0.0) {
                            val m = (seg.avgPaceSecPerKm / 60.0).toInt()
                            val s = (seg.avgPaceSecPerKm % 60.0).toInt()
                            String.format(Locale.US, "%d:%02d /km", m, s)
                        } else {
                            "--"
                        }
                        val recSuffix = if (seg.recoveryTimeS > 0L) " · ${Formatters.duration(seg.recoveryTimeS)} rec" else ""
                        Text(
                            text = "${idx + 1}. ${if (seg.segmentType == SegmentType.RUN) "Run" else "Walk"} · ${Formatters.distance(seg.distanceM, units)} · ${Formatters.duration(durS)} · $paceStr$recSuffix",
                            style = WtType.Label,
                            color = if (seg.segmentType == SegmentType.RUN) tokens.speedBlue else tokens.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        if (w.best1kS != null || w.best1MiS != null || w.best5kS != null || w.best10kS != null) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Run Best Efforts")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    w.best1kS?.let { DetailStripStat("1 km", Formatters.duration(it)) }
                    w.best1MiS?.let { DetailStripStat("1 mi", Formatters.duration(it)) }
                    w.best5kS?.let { DetailStripStat("5 km", Formatters.duration(it)) }
                    w.best10kS?.let { DetailStripStat("10 km", Formatters.duration(it)) }
                }
            }
        }

        // Ghost Comparison ClayCard (if route has history)
        if (bestOnRoute != null && routeKey != null) {
            val deltaS = bestOnRoute.totalTimeS - w.movingTimeS
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Ghost Comparison", trailing = routeKey)
                Text(
                    text = if (bestOnRoute.walkId == w.id) {
                        "🏆 Personal Best on this route (${Formatters.duration(w.movingTimeS)} across ${sameRouteFps.size} walks)"
                    } else {
                        "Best time: ${Formatters.duration(bestOnRoute.totalTimeS)} (${GhostCodec.formatDelta(deltaS)} vs best across ${sameRouteFps.size} walks)"
                    },
                    style = WtType.BodyBold,
                    color = if (deltaS >= 0) tokens.primary else tokens.caloriesOrange,
                )
            }
        }

        // v5 Part 3 (1 & 7): Tags + Grade-Adjusted Pace (GAP) Card
        val gapSpeedMps = remember(w, cleanPoints) {
            if (w.gapSpeedMps > 0.0) {
                w.gapSpeedMps
            } else {
                GradeAdjustedPace.computeWalkGapSpeedMps(cleanPoints, w.avgSpeed)
            }
        }
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(
                title = "Grade-Adjusted Pace (GAP) & Tags",
                trailing = if (w.isSuspect) "⚠ Suspect speed excluded from records" else "Minetti ±15% grade model",
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                DetailStripStat("GAP speed", Formatters.speed(gapSpeedMps, units))
                DetailStripStat("GAP pace", Formatters.pace(gapSpeedMps, units))
                DetailStripStat("Raw pace", Formatters.pace(w.avgSpeed, units))
            }
            Spacer(Modifier.height(WtSpacing.s12))
            Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                val activeTags = w.tagList.toSet()
                WalkTags.PRESET_TAGS.forEach { tag ->
                    val selected = tag in activeTags
                    Chip(
                        label = "#$tag",
                        selected = selected,
                        onClick = {
                            val next = if (selected) activeTags - tag else activeTags + tag
                            scope.launch { container.walkRepository.updateWalkTags(w.id, next.toList()) }
                        },
                    )
                }
            }
        }

        // Calories, Cadence, Stride, Elevation & Battery ClayCard
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "Calories, Gait & Battery")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                DetailStripStat("Active kcal", "${w.caloriesActive.toInt()} kcal")
                DetailStripStat("Total kcal", "${w.caloriesTotal.toInt()} kcal")
                DetailStripStat("Waiting time", Formatters.duration(w.waitingTimeS))
                DetailStripStat("Paused", Formatters.duration(w.pausedTimeS))
            }
            Spacer(Modifier.height(WtSpacing.s12))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                DetailStripStat("Avg cadence", formattedCadence)
                DetailStripStat("Avg stride", formattedStride)
                DetailStripStat("Elevation", "+${w.elevationGainM.toInt()} m (${w.floors} fl)")
                DetailStripStat(
                    "Battery",
                    w.batteryUsedPct?.let { "-$it%" } ?: (w.batteryStartPct?.let { "$it%" } ?: "--"),
                )
            }
            Spacer(Modifier.height(WtSpacing.s8))
            Text(
                text = buildString {
                    append("Stride calibration quality: $strideSampleCount GPS+step samples")
                    if (w.isLowQualityStride) append(" · ⚠ uncalibrated 0.70 m fallback stride used")
                },
                style = WtType.Label,
                color = if (w.isLowQualityStride) tokens.caloriesOrange else tokens.onSurfaceMuted,
            )
        }

        // Splits ClayCard
        if (splits.isNotEmpty()) {
            val splitLabel = if (units == Units.METRIC) "km" else "mi"
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Splits (per $splitLabel)")
                splits.forEach { sp ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        val tagSuffix = sp.segmentLabel?.let { " · $it" }.orEmpty()
                        Text(
                            text = "$splitLabel ${sp.number} (${Formatters.distance(sp.distanceM, units)})$tagSuffix",
                            style = WtType.BodyBold,
                            color = if (sp.segmentLabel == "Run") tokens.speedBlue else tokens.onBackground,
                        )
                        Text(
                            text = "${Formatters.duration(sp.durationS)} · ${Formatters.pace(sp.speedMps, units)}",
                            style = WtType.Body,
                            color = tokens.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // Stops & Crossing Wait Clusters ClayCard
        if (stops.isNotEmpty()) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Stops & Crossings (${stops.size})")
                stops.forEach { sv ->
                    val dwellDesc = if (sv.dwellS < 120L) "Crossing wait ${sv.dwellS}s" else "Stopped ${(sv.dwellS / 60).coerceAtLeast(1)}m"
                    val avgWaitDesc = if (sv.avgWaitS > 0L) " · avg wait ${sv.avgWaitS}s" else ""
                    val usualTag = if (sv.isUsualStop) " · Usual Stop (${sv.visitCount} visits)" else " (${sv.visitCount} visits)"
                    Text(
                        text = "• $dwellDesc$avgWaitDesc$usualTag",
                        style = WtType.Body,
                        color = tokens.onBackground,
                    )
                }
            }
        }

        // Canvas Speed Chart
        ChartClayCard(
            title = "Speed Profile (${Formatters.speedUnit(units)})",
            values = cleanPoints.map {
                if (units == Units.METRIC) it.fusedSpeed * 3.6f else it.fusedSpeed * 2.23694f
            },
            lineColor = tokens.speedBlue,
        )

        // Canvas Relative Elevation Chart
        ChartClayCard(
            title = "Relative Elevation (m from start)",
            values = cleanPoints.mapNotNull { it.relAltitude },
            lineColor = tokens.elevationViolet,
        )
    }

    if (showRenameDialog) {
        var text by remember(w.label) { mutableStateOf(w.label.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename walk") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Label (e.g. Home -> Uni)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                ClayButton(
                    text = "Save",
                    onClick = {
                        showRenameDialog = false
                        scope.launch { container.walkRepository.renameWalk(w.id, text.trim().ifEmpty { null }) }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DetailStripStat(label: String, value: String) {
    val tokens = LocalWtColors.current
    Column {
        Text(value, style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
        Text(label, style = WtType.Label, color = tokens.onSurfaceMuted)
    }
}

@Composable
private fun ChartClayCard(
    title: String,
    values: List<Float>,
    lineColor: Color,
) {
    val tokens = LocalWtColors.current
    ClayCard(Modifier.fillMaxWidth()) {
        val minV = values.minOrNull() ?: 0f
        val maxV = values.maxOrNull() ?: 0f
        SectionHeader(
            title = title,
            trailing = if (values.isNotEmpty()) String.format(Locale.US, "min %.1f · max %.1f", minV, maxV) else null,
        )
        Spacer(Modifier.height(WtSpacing.s8))
        if (values.size < 2) {
            Text("Not enough samples for chart", style = WtType.Body, color = tokens.onSurfaceMuted)
        } else {
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(120.dp),
            ) {
                val span = (maxV - minV).coerceAtLeast(0.5f)
                val path = Path()
                values.forEachIndexed { i, v ->
                    val x = (i.toFloat() / (values.size - 1)) * size.width
                    val y = (1f - ((v - minV) / span)) * (size.height - 8.dp.toPx()) + 4.dp.toPx()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawLine(
                    color = lineColor.copy(alpha = 0.2f),
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = 1.dp.toPx(),
                )
                drawPath(path, color = lineColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    }
}

private fun computeSplits(
    points: List<TrackPoint>,
    splitUnitM: Double,
    segments: List<WalkSegment> = emptyList(),
): List<SplitRow> {
    if (points.size < 2) return emptyList()
    val rows = ArrayList<SplitRow>()
    var splitIdx = 1
    var splitAccDist = 0.0
    var splitStartTimeMs = points.first().time

    for (i in 1 until points.size) {
        val a = points[i - 1]
        val b = points[i]
        val d = Geo.distanceM(a.lat, a.lon, b.lat, b.lon)
        splitAccDist += d
        if (splitAccDist >= splitUnitM || i == points.lastIndex) {
            if (splitAccDist >= 50.0) {
                val durS = ((b.time - splitStartTimeMs) / 1000L).coerceAtLeast(1L)
                val midTime = (splitStartTimeMs + b.time) / 2L
                val segLabel = segments.firstOrNull { midTime in it.startMs..it.endMs }?.let { seg ->
                    if (seg.segmentType == SegmentType.RUN) "Run" else "Walk"
                }
                rows.add(
                    SplitRow(
                        number = splitIdx++,
                        distanceM = splitAccDist,
                        durationS = durS,
                        speedMps = splitAccDist / durS,
                        segmentLabel = segLabel,
                    ),
                )
            }
            splitAccDist = 0.0
            splitStartTimeMs = b.time
        }
    }
    return rows
}

@Composable
private fun WalkDetailMapView(
    pmtilesUrl: String,
    points: List<TrackPoint>,
    stops: List<StopVisitWithLocation>,
    colorByMetZone: Boolean,
    darkStyle: Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }

    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            mapView.onDestroy()
        }
    }

    LaunchedEffect(pmtilesUrl, points, stops, colorByMetZone, darkStyle) {
        mapView.getMapAsync { m ->
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            val mid = points[points.size / 2]
            m.cameraPosition = CameraPosition.Builder()
                .target(LatLng(mid.lat, mid.lon))
                .zoom(15.0)
                .build()

            val json = MapStyleLoader.styleJson(context, pmtilesUrl, dark = darkStyle)
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                fun addLineBucket(id: String, features: List<Feature>, hexColor: String) {
                    s.addSource(GeoJsonSource("$id-src", FeatureCollection.fromFeatures(features)))
                    s.addLayer(
                        LineLayer("$id-layer", "$id-src").withProperties(
                            PropertyFactory.lineColor(AndroidColor.parseColor(hexColor)),
                            PropertyFactory.lineWidth(5f),
                            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        ),
                    )
                }

                if (colorByMetZone) {
                    val z1 = mutableListOf<Feature>()
                    val z2 = mutableListOf<Feature>()
                    val z3 = mutableListOf<Feature>()
                    val z4 = mutableListOf<Feature>()
                    val z5 = mutableListOf<Feature>()
                    for (i in 0 until points.size - 1) {
                        val a = points[i]
                        val b = points[i + 1]
                        val seg = Feature.fromGeometry(
                            LineString.fromLngLats(listOf(Point.fromLngLat(a.lon, a.lat), Point.fromLngLat(b.lon, b.lat))),
                        )
                        val spd = ((a.fusedSpeed + b.fusedSpeed) / 2.0)
                        when (CalorieCalculator.metForSpeedMps(spd)) {
                            2.8 -> z1 += seg
                            3.5 -> z2 += seg
                            4.3 -> z3 += seg
                            5.0 -> z4 += seg
                            else -> z5 += seg
                        }
                    }
                    addLineBucket("met-1", z1, "#3B82F6")
                    addLineBucket("met-2", z2, "#2E9E6B")
                    addLineBucket("met-3", z3, "#5BD19A")
                    addLineBucket("met-4", z4, "#F59E0B")
                    addLineBucket("met-5", z5, "#E5484D")
                } else {
                    val slowSegs = mutableListOf<Feature>()
                    val medSegs = mutableListOf<Feature>()
                    val fastSegs = mutableListOf<Feature>()
                    for (i in 0 until points.size - 1) {
                        val a = points[i]
                        val b = points[i + 1]
                        val seg = Feature.fromGeometry(
                            LineString.fromLngLats(listOf(Point.fromLngLat(a.lon, a.lat), Point.fromLngLat(b.lon, b.lat))),
                        )
                        val spd = (a.fusedSpeed + b.fusedSpeed) / 2f
                        when {
                            spd < 1.1f -> slowSegs += seg
                            spd <= 1.6f -> medSegs += seg
                            else -> fastSegs += seg
                        }
                    }
                    addLineBucket("spd-slow", slowSegs, "#3B82F6")
                    addLineBucket("spd-med", medSegs, "#2E9E6B")
                    addLineBucket("spd-fast", fastSegs, "#F59E0B")
                }

                val stopFeatures = stops.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
                s.addSource(GeoJsonSource("stops-src", FeatureCollection.fromFeatures(stopFeatures)))
                s.addLayer(
                    CircleLayer("stops-layer", "stops-src").withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#E5484D")),
                        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
                        PropertyFactory.circleStrokeWidth(2.5f),
                    ),
                )
            }
        }
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}
