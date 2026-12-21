package com.you.walkingtracker.ui.summary

import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import com.you.walkingtracker.tracking.WalkDisplayRules
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.GlassPanel
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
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
import java.util.Locale

/**
 * STAGE 4 + v5 Part 3 (1 & 7): Overhauled Walk Finish Summary Screen with interactive Tag Chips
 * (`commute`, `exercise`, `errand` + custom tag) and Grade-Adjusted Pace (GAP).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WalkSummaryScreen(
    walkId: Long,
    container: AppContainer,
    onDone: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val walk by container.walkRepository.observeWalk(walkId).collectAsStateWithLifecycle(initialValue = null)
    val points by container.walkRepository.observePoints(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val segments by container.walkRepository.observeSegments(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val stops by container.stopRepository.observeVisitsForWalk(walkId).collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()

    val w = walk
    if (w == null) {
        Column(Modifier.fillMaxSize().padding(WtSpacing.s16)) {
            WtTopBar(title = "Walk Complete")
            EmptyState(
                icon = WtIcons.Walk,
                title = "Walk summary unavailable",
                body = "Returning to Today screen.",
                actionLabel = "Done",
                onAction = onDone,
            )
        }
        return
    }

    var labelText by remember(w.id, w.label) { mutableStateOf(w.label.orEmpty()) }
    var selectedTags by remember(w.id, w.tags) { mutableStateOf(w.tagList.toSet()) }
    var treadmillDisplayDistText by remember(w.id, w.treadmillDisplayDistanceM) {
        val init = w.treadmillDisplayDistanceM?.let { m ->
            val v = if (settings.units == Units.METRIC) m / 1000.0 else m / 1609.344
            String.format(Locale.US, "%.2f", v)
        }.orEmpty()
        mutableStateOf(init)
    }
    val cleanPoints = remember(points) { points.filter { !it.isVehicle } }
    val units = settings.units
    val isDark = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }
    val mapHeaderHeight = (configuration.screenHeightDp.dp * 0.38f).coerceIn(210.dp, 320.dp)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        val topTitle = when {
            w.isTreadmill && w.walkActivity == WalkActivity.RUN -> "Treadmill Run Complete"
            w.isTreadmill -> "Treadmill Complete"
            w.walkActivity == WalkActivity.RUN -> "Run Complete"
            w.walkActivity == WalkActivity.MIXED -> "Walk & Run Complete"
            else -> "Walk Complete"
        }
        WtTopBar(
            title = topTitle,
            subtitle = if (w.isTreadmill) "Estimated distance & ACSM incline calories saved." else "Great effort! Your offline session has been saved.",
        )

        if (w.isTreadmill) {
            // Treadmill Summary Card (no map)
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(
                    title = "Treadmill Summary",
                    trailing = String.format(Locale.US, "Avg incline %.1f%% · %s", w.treadmillInclinePct, w.speedSource.name),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    SummaryCell(
                        "Distance",
                        WalkDisplayRules.formatDistanceWithApproximatePrefix(
                            Formatters.distance(w.distanceM, units),
                            w.isApproximateDistance,
                        ),
                    )
                    SummaryCell("Time", Formatters.duration(w.movingTimeS))
                    SummaryCell("Avg speed", Formatters.speed(w.avgSpeed, units))
                    SummaryCell("Steps", String.format(Locale.getDefault(), "%,d", w.steps))
                }
            }

            // v5 Part 4 (4): Optional "Treadmill display distance" to calibrate treadmillStride via EMA
            ClayCard(Modifier.fillMaxWidth()) {
                val unitLbl = if (units == Units.METRIC) "km" else "mi"
                SectionHeader(title = "Treadmill Display Distance ($unitLbl)")
                OutlinedTextField(
                    value = treadmillDisplayDistText,
                    onValueChange = { treadmillDisplayDistText = it },
                    label = { Text("Enter distance shown on treadmill console ($unitLbl)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(WtSpacing.s4))
                Text(
                    "Optional: entering the console distance calibrates your treadmill stride for future sessions.",
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                )
            }
        } else {
            // Map header + Glass stat strip
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(mapHeaderHeight)
                    .clip(WtShapes.Large),
            ) {
                val info = mapInfo
                if (info != null && cleanPoints.isNotEmpty()) {
                    SummaryMapView(
                        pmtilesUrl = info.pmtilesUrl,
                        points = cleanPoints,
                        stops = stops,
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
                            if (info == null) "No offline map imported" else "No GPS points recorded",
                            style = WtType.Body,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                }

                GlassPanel(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(WtSpacing.s12),
                    shape = WtShapes.Medium,
                    contentPadding = PaddingValues(horizontal = WtSpacing.s16, vertical = WtSpacing.s12),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SummaryCell("Distance", Formatters.distance(w.distanceM, units))
                        SummaryCell("Moving", Formatters.duration(w.movingTimeS))
                        SummaryCell("Avg speed", Formatters.speed(w.avgSpeed, units))
                        SummaryCell("Steps", String.format(Locale.getDefault(), "%,d", w.steps))
                    }
                }
            }
        }

        // v5 Part 5 (7): Walk vs Run colored segment strip & breakdown
        if (segments.isNotEmpty() || w.isRunOrMixed) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(
                    title = "Activity Segments",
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
                    SummaryCell("Walk", "${Formatters.distance(w.walkDistanceM, units)} · ${Formatters.duration(w.walkTimeS)}")
                    SummaryCell(
                        if (totalRecS > 0L) "Run (incl. ${Formatters.duration(totalRecS)} rec)" else "Run",
                        "${Formatters.distance(w.runDistanceM, units)} · ${Formatters.duration(w.runTimeS)}",
                    )
                }
                if (runPaceMps > 0.0) {
                    Spacer(Modifier.height(WtSpacing.s8))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        SummaryCell("Run pace (no rec)", Formatters.pace(runPaceMps, units))
                        SummaryCell("Overall pace", Formatters.pace(w.avgSpeed, units))
                    }
                }
            }
        }

        // v5 Part 5 (7): Run Best Efforts (1 km / 1 mile / 5 km / 10 km)
        if (w.best1kS != null || w.best1MiS != null || w.best5kS != null || w.best10kS != null) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Run Best Efforts")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    w.best1kS?.let { SummaryCell("1 km", Formatters.duration(it)) }
                    w.best1MiS?.let { SummaryCell("1 mi", Formatters.duration(it)) }
                    w.best5kS?.let { SummaryCell("5 km", Formatters.duration(it)) }
                    w.best10kS?.let { SummaryCell("10 km", Formatters.duration(it)) }
                }
            }
        }

        // v5 Part 2 (7): Live Record Celebration Banner
        if (w.recordList.isNotEmpty()) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Personal Records Broken!")
                w.recordList.forEach { rec ->
                    Text(
                        text = rec,
                        style = WtType.BodyBold,
                        color = tokens.caloriesOrange,
                    )
                }
            }
        }

        // Rename field + v5 Part 3 (1): Custom Tag Chips after finishing
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "Walk Name & Tags")
            OutlinedTextField(
                value = labelText,
                onValueChange = { labelText = it },
                label = { Text("Label (e.g. Going to school)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(WtSpacing.s12))
            Text("Tags (tap to toggle)", style = WtType.Label, color = tokens.onSurfaceMuted)
            Spacer(Modifier.height(WtSpacing.s8))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
            ) {
                WalkTags.PRESET_TAGS.forEach { tag ->
                    val isSelected = tag in selectedTags
                    Chip(
                        label = "#$tag",
                        selected = isSelected,
                        onClick = {
                            selectedTags = if (isSelected) selectedTags - tag else selectedTags + tag
                        },
                    )
                }
            }
        }

        // Detailed Stats ClayCard (with GAP)
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "Summary Details")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val gapVal = if (w.gapSpeedMps > 0.0) w.gapSpeedMps else w.avgSpeed
                SummaryCell("GAP speed", Formatters.speed(gapVal, units))
                SummaryCell("Max speed", Formatters.speed(w.maxSpeed, units))
                SummaryCell("Active / Total", "${w.caloriesActive.toInt()} / ${w.caloriesTotal.toInt()} kcal")
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = WtSpacing.s12),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                SummaryCell("Elevation", "+${w.elevationGainM.toInt()} m (${w.floors} fl)")
                SummaryCell("Waiting / Paused", "${Formatters.duration(w.waitingTimeS)} / ${Formatters.duration(w.pausedTimeS)}")
                SummaryCell(
                    "Battery used",
                    w.batteryUsedPct?.let { "-$it% (${w.batteryStartPct}%→${w.batteryEndPct}%)" } ?: "--",
                )
            }
        }

        if (stops.isNotEmpty()) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Stops (${stops.size})")
                stops.forEach { sv ->
                    val mins = (sv.dwellS / 60).coerceAtLeast(1)
                    val usual = if (sv.isUsualStop) " · Usual Stop (${sv.visitCount} visits)" else ""
                    Text("• Stopped ${mins}m$usual", style = WtType.Body, color = tokens.onBackground)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            ClayButton(
                text = "Done",
                onClick = {
                    scope.launch {
                        container.walkRepository.updateWalkLabelAndTags(
                            id = w.id,
                            label = labelText.trim().ifEmpty { null },
                            tags = selectedTags.toList(),
                        )
                        if (w.isTreadmill) {
                            val enteredVal = treadmillDisplayDistText.trim().replace(',', '.').toDoubleOrNull()
                            if (enteredVal != null && enteredVal > 0.0) {
                                val distM = if (units == Units.METRIC) enteredVal * 1000.0 else enteredVal * 1609.344
                                container.walkRepository.saveTreadmillDisplayDistance(w.id, distM, w.movingTimeS)
                                if (w.runTimeS > w.walkTimeS) {
                                    container.settings.updateRunStrideFromDisplay(distM, w.steps)
                                } else {
                                    container.settings.updateTreadmillStrideFromDisplay(distM, w.steps)
                                }
                            }
                        }
                        onDone()
                    }
                },
                variant = ClayButtonVariant.PRIMARY,
                modifier = Modifier.weight(1f),
            )
            ClayButton(
                text = "Delete",
                onClick = {
                    scope.launch {
                        container.walkRepository.deleteWalk(w.id)
                        onDone()
                    }
                },
                variant = ClayButtonVariant.DANGER,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SummaryCell(label: String, value: String) {
    val tokens = LocalWtColors.current
    Column {
        Text(value, style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
        Text(label, style = WtType.Label, color = tokens.onSurfaceMuted)
    }
}

@Composable
private fun SummaryMapView(
    pmtilesUrl: String,
    points: List<TrackPoint>,
    stops: List<StopVisitWithLocation>,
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

    LaunchedEffect(pmtilesUrl, points, stops, darkStyle) {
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
                val line = LineString.fromLngLats(points.map { Point.fromLngLat(it.lon, it.lat) })
                s.addSource(GeoJsonSource("sum-route-src", Feature.fromGeometry(line)))
                s.addLayer(
                    LineLayer("sum-route-layer", "sum-route-src").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor("#2E9E6B")),
                        PropertyFactory.lineWidth(5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    ),
                )
                val stopFeatures = stops.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
                s.addSource(GeoJsonSource("sum-stops-src", FeatureCollection.fromFeatures(stopFeatures)))
                s.addLayer(
                    CircleLayer("sum-stops-layer", "sum-stops-src").withProperties(
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#E5484D")),
                        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
                        PropertyFactory.circleStrokeWidth(2f),
                    ),
                )
            }
        }
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}
