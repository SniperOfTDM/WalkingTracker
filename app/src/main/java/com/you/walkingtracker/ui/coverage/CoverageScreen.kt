package com.you.walkingtracker.ui.coverage

import android.annotation.SuppressLint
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.location.LocationServices
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.CoverageRepository
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.SuggestedLoop
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.GlassPanel
import com.you.walkingtracker.ui.theme.GlowText
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.util.Permissions
import com.you.walkingtracker.ways.NamedStreetCoverage
import com.you.walkingtracker.ways.PmtilesStreetDecoder
import com.you.walkingtracker.ways.WaySegment
import com.you.walkingtracker.worker.CoverageBackfillWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.util.Locale

private enum class RadiusChoice(val label: String, val meters: Double) {
    R_500M("500 m", 500.0),
    R_1KM("1 km", 1000.0),
    R_2KM("2 km", 2000.0),
    R_5KM("5 km", 5000.0),
}

/**
 * STAGE 4 + v5 Part 3 (3): Reworked Street Coverage Screen.
 * - Primary source: Decodes zoom-14 MVT `transportation` + `transportation_name` layers directly on-device
 *   from the already-imported `turkey.pmtiles` (`map.pmtiles`), caches per tile in Room (`pmtiles_cached_segment`),
 *   and merges segments split at tile borders by `(name, highway)` and quantized border node ID! No PC step needed.
 * - Fallback source: `ways.sqlite` (built with `tools/build_ways.py --center` or `--bbox`).
 * - Shows percentage overall, by neighbourhood radius, and by named street.
 */
@SuppressLint("MissingPermission")
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CoverageScreen(
    container: AppContainer,
    onStartSuggestedWalk: () -> Unit,
    embeddedInHub: Boolean = false,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val waysInfo by container.waysFileManager.waysInfo.collectAsStateWithLifecycle()
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val coveredList by container.coverageRepository.observeCoveredSegments().collectAsStateWithLifecycle(initialValue = emptyList())
    val walks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())

    val weekAgoMs = remember { System.currentTimeMillis() - 7L * 24 * 3600 * 1000 }
    val weeklyNewStreets by container.coverageRepository.observeNewStreetsSince(weekAgoMs).collectAsStateWithLifecycle(initialValue = 0)

    var radiusChoice by remember { mutableStateOf(RadiusChoice.R_1KM) }
    var aroundMe by remember { mutableStateOf(false) }
    var myLatLng by remember { mutableStateOf<LatLng?>(null) }
    var segmentsInArea by remember { mutableStateOf<List<WaySegment>>(emptyList()) }
    var namedStreets by remember { mutableStateOf<List<NamedStreetCoverage>>(emptyList()) }
    var suggestedLoop by remember { mutableStateOf<SuggestedLoop?>(null) }
    var isDecodingTiles by remember { mutableStateOf(false) }
    var showPreviewOnMap by remember { mutableStateOf(true) }
    var showHowToImportSheet by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (Permissions.hasFineLocation(context)) {
            LocationServices.getFusedLocationProviderClient(context).lastLocation.addOnSuccessListener { loc ->
                if (loc != null) myLatLng = LatLng(loc.latitude, loc.longitude)
            }
        }
    }

    val homePlace = remember(places) { places.firstOrNull { it.placeType == PlaceType.Home } ?: places.firstOrNull() }
    val latestWalkPoint = remember(walks) {
        // Fallback center if no Home or GPS yet
        LatLng(39.9255, 32.8662)
    }
    val centerLatLng = remember(aroundMe, homePlace, myLatLng, waysInfo, latestWalkPoint) {
        when {
            aroundMe && myLatLng != null -> myLatLng!!
            homePlace != null -> LatLng(homePlace.lat, homePlace.lon)
            myLatLng != null -> myLatLng!!
            waysInfo != null -> LatLng(waysInfo!!.centerLat, waysInfo!!.centerLon)
            else -> latestWalkPoint
        }
    }

    val coveredIds = remember(coveredList) { coveredList.mapTo(HashSet()) { it.segmentId } }
    val userAvgPaceMps = remember(walks) {
        val valid = walks.filter { !it.isSuspect && it.distanceM >= 100.0 && it.movingTimeS > 0 }
        val totalM = valid.sumOf { it.distanceM }
        val totalS = valid.sumOf { it.movingTimeS }
        if (totalS > 30) (totalM / totalS).coerceIn(0.9, 2.0) else 1.30
    }

    val hasAnyStreetSource = mapInfo != null || waysInfo != null

    // Trigger one-time coverage backfill if walks exist but covered_segment is empty and PMTiles is available
    LaunchedEffect(mapInfo, waysInfo, walks.size, coveredList.size) {
        if (hasAnyStreetSource && walks.isNotEmpty() && coveredList.isEmpty()) {
            CoverageBackfillWorker.enqueue(context)
        }
    }

    LaunchedEffect(mapInfo, waysInfo, centerLatLng, radiusChoice, coveredIds, userAvgPaceMps) {
        if (!hasAnyStreetSource) {
            segmentsInArea = emptyList()
            namedStreets = emptyList()
            suggestedLoop = null
            return@LaunchedEffect
        }
        isDecodingTiles = true
        val segs = withContext(Dispatchers.IO) {
            container.streetGraphProvider.querySegmentsInRadius(
                centerLat = centerLatLng.latitude,
                centerLon = centerLatLng.longitude,
                radiusM = radiusChoice.meters,
            )
        }
        segmentsInArea = segs
        namedStreets = withContext(Dispatchers.Default) {
            PmtilesStreetDecoder.computeNamedStreetBreakdown(segs, coveredIds)
        }
        suggestedLoop = withContext(Dispatchers.Default) {
            CoverageRepository.planNextStreetsLoop(
                startLat = centerLatLng.latitude,
                startLon = centerLatLng.longitude,
                allSegmentsInArea = segs,
                coveredIds = coveredIds,
                avgPaceMps = userAvgPaceMps,
                targetMinutes = 25,
            )
        }
        isDecodingTiles = false
    }

    val totalAreaKm = remember(segmentsInArea) { segmentsInArea.sumOf { it.lengthM } / 1000.0 }
    val coveredAreaKm = remember(segmentsInArea, coveredIds) {
        segmentsInArea.filter { it.id in coveredIds }.sumOf { it.lengthM } / 1000.0
    }
    val pct = if (totalAreaKm > 0.001) ((coveredAreaKm / totalAreaKm) * 100.0).coerceIn(0.0, 100.0) else 0.0
    val sourceLabel = remember(mapInfo, waysInfo) {
        when {
            mapInfo != null -> "On-device PMTiles MVT (z14)"
            waysInfo != null -> "ways.sqlite fallback"
            else -> "None"
        }
    }

    val milestoneText: String? = when {
        pct >= 100.0 -> "🏆 100% Milestone: Every single street in this area is covered!"
        pct >= 75.0 -> "🥇 75% Milestone reached!"
        pct >= 50.0 -> "🥈 50% Milestone reached!"
        pct >= 25.0 -> "🥉 25% Milestone reached!"
        else -> null
    }

    val isDark = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = if (embeddedInHub) 0.dp else WtSpacing.s16,
                end = if (embeddedInHub) 0.dp else WtSpacing.s16,
                bottom = WtSpacing.ScreenBottomWithNav + WtSpacing.s16,
            ),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        if (!embeddedInHub) {
            WtTopBar(
                title = "Street Coverage",
                subtitle = "+$weeklyNewStreets new streets this week · $sourceLabel",
            )
        }

        if (!hasAnyStreetSource) {
            EmptyState(
                icon = WtIcons.MapFilled,
                title = "Offline map not installed",
                body = "Import an offline .pmtiles map in Settings -> Offline PMTiles Map for automatic on-device street extraction (no PC step required), or import ways.sqlite.",
                actionLabel = "How it works",
                onAction = { showHowToImportSheet = true },
            )
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
            ) {
                RadiusChoice.entries.forEach { rc ->
                    Chip(
                        label = rc.label,
                        selected = radiusChoice == rc,
                        onClick = { radiusChoice = rc },
                    )
                }
                Chip(
                    label = "Around Home",
                    selected = !aroundMe,
                    onClick = { aroundMe = false },
                )
                Chip(
                    label = "Around Me",
                    selected = aroundMe,
                    onClick = { aroundMe = true },
                )
            }

            if (isDecodingTiles) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            // Map with floating Glass summary card on top
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp)
                    .clip(WtShapes.Large),
            ) {
                val info = mapInfo
                if (info != null) {
                    CoverageMapView(
                        pmtilesUrl = info.pmtilesUrl,
                        center = centerLatLng,
                        segments = segmentsInArea,
                        coveredIds = coveredIds,
                        previewLoop = if (showPreviewOnMap) suggestedLoop?.polyline.orEmpty() else emptyList(),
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
                            "Import an offline .pmtiles map in Settings to render base tiles.",
                            style = WtType.Body,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                }

                // Floating Glass summary card on top
                GlassPanel(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(WtSpacing.s12),
                    shape = WtShapes.Medium,
                    contentPadding = PaddingValues(horizontal = WtSpacing.s16, vertical = WtSpacing.s12),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        GlowText(
                            text = String.format(Locale.US, "%.1f%% covered", pct),
                            style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                            color = tokens.onBackground,
                            glowColor = tokens.primary,
                        )
                        Text(
                            text = String.format(Locale.US, "%.2f / %.2f km (%s)", coveredAreaKm, totalAreaKm, radiusChoice.label),
                            style = WtType.Label,
                            color = tokens.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(
                        progress = { (pct / 100.0).toFloat() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(WtShapes.Pill),
                        color = tokens.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Overall walked: ${coveredList.size} segments · Source: $sourceLabel",
                        style = WtType.Label,
                        color = tokens.onSurfaceMuted,
                    )
                    if (milestoneText != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(milestoneText, style = WtType.Label, color = tokens.primary, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // "Walk these streets next" ClayCard
            suggestedLoop?.let { loop ->
                ClayCard(Modifier.fillMaxWidth()) {
                    SectionHeader(
                        title = "Walk these streets next",
                        trailing = "~${loop.estimatedMinutes} min loop",
                    )
                    Text(
                        text = "${Formatters.distance(loop.totalDistanceM, settings.units)} across ${loop.segments.size} unwalked street segments",
                        style = WtType.BodyBold,
                        color = tokens.onBackground,
                    )
                    if (loop.streetNames.isNotEmpty()) {
                        Spacer(Modifier.height(WtSpacing.s4))
                        Text(
                            text = "Via: ${loop.streetNames.joinToString(", ")}",
                            style = WtType.Label,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                    Spacer(Modifier.height(WtSpacing.s12))
                    Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
                        ClayButton(
                            text = if (showPreviewOnMap) "Hide preview" else "Show preview",
                            onClick = { showPreviewOnMap = !showPreviewOnMap },
                            variant = ClayButtonVariant.SECONDARY,
                            modifier = Modifier.weight(1f),
                        )
                        ClayButton(
                            text = "Start walk",
                            icon = WtIcons.Walk,
                            onClick = {
                                TrackingService.start(context)
                                onStartSuggestedWalk()
                            },
                            variant = ClayButtonVariant.PRIMARY,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // v5 Part 3 (3): Coverage by Named Street Breakdown
            if (namedStreets.isNotEmpty()) {
                ClayCard(Modifier.fillMaxWidth()) {
                    SectionHeader(
                        title = "Named Streets in ${radiusChoice.label}",
                        trailing = "${namedStreets.count { it.percent >= 80.0 }} / ${namedStreets.size} completed",
                    )
                    namedStreets.take(25).forEach { st ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = st.streetName,
                                    style = WtType.BodyBold,
                                    color = tokens.onBackground,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.0f%% (%.0f / %.0f m)",
                                        st.percent,
                                        st.coveredLengthM,
                                        st.totalLengthM,
                                    ),
                                    style = WtType.Label,
                                    color = if (st.percent >= 80.0) tokens.primary else tokens.onSurfaceMuted,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            LinearProgressIndicator(
                                progress = { (st.percent / 100.0).toFloat() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(WtShapes.Pill),
                                color = if (st.percent >= 80.0) tokens.primary else tokens.speedBlue,
                            )
                        }
                    }
                }
            }
        }
    }

    if (showHowToImportSheet) {
        ModalBottomSheet(
            onDismissRequest = { showHowToImportSheet = false },
            containerColor = tokens.clayTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WtSpacing.s20, vertical = WtSpacing.s12)
                    .padding(bottom = WtSpacing.s24),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                Text("On-Device Street Coverage (No PC Step Required)", style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                Text(
                    "Primary (On-Device): Once you import an offline .pmtiles map under Settings -> Map & Street Network, WalkingTracker automatically decodes zoom-14 MVT transportation tiles on your phone, caches them in Room, and merges segments across tile borders.",
                    style = WtType.Body,
                    color = tokens.onBackground,
                )
                Text(
                    "Fallback (Optional PC ways.sqlite): You can also build ways.sqlite on your PC with either --center or --bbox:\n" +
                        "   python tools\\build_ways.py --bbox MIN_LAT,MIN_LON,MAX_LAT,MAX_LON --out ways.sqlite",
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                )
                ClayButton(
                    text = "Got it",
                    onClick = { showHowToImportSheet = false },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun CoverageMapView(
    pmtilesUrl: String,
    center: LatLng,
    segments: List<WaySegment>,
    coveredIds: Set<Long>,
    previewLoop: List<RoutePoint>,
    darkStyle: Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var currentZoom by remember { mutableDoubleStateOf(14.5) }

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

    LaunchedEffect(pmtilesUrl, darkStyle) {
        style = null
        mapView.getMapAsync { m ->
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            m.cameraPosition = CameraPosition.Builder().target(center).zoom(14.5).build()
            m.addOnCameraIdleListener {
                currentZoom = m.cameraPosition.zoom
            }
            val json = MapStyleLoader.styleJson(context, pmtilesUrl, dark = darkStyle)
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                s.addSource(GeoJsonSource("cov-unwalked-src"))
                s.addLayer(
                    LineLayer("cov-unwalked-layer", "cov-unwalked-src").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor(if (darkStyle) "#78909C" else "#90A4AE")),
                        PropertyFactory.lineWidth(2.5f),
                        PropertyFactory.lineOpacity(0.75f),
                        PropertyFactory.lineDasharray(arrayOf(2f, 2f)),
                    ),
                )
                s.addSource(GeoJsonSource("cov-covered-src"))
                s.addLayer(
                    LineLayer("cov-covered-layer", "cov-covered-src").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor("#5BD19A")),
                        PropertyFactory.lineWidth(4.5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    ),
                )
                s.addSource(GeoJsonSource("cov-preview-src"))
                s.addLayer(
                    LineLayer("cov-preview-layer", "cov-preview-src").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor("#3B82F6")),
                        PropertyFactory.lineWidth(4f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                    ),
                )
                style = s
            }
            map = m
        }
    }

    LaunchedEffect(center, map) {
        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(center, 14.5), 500)
    }

    LaunchedEffect(style, segments, coveredIds, previewLoop, currentZoom) {
        val s = style ?: return@LaunchedEffect
        val maxUnwalkedFeatures = when {
            currentZoom < 12.5 -> 250
            currentZoom < 14.0 -> 700
            else -> 2000
        }
        val (coveredFc, unwalkedFc, previewFc) = withContext(Dispatchers.Default) {
            val covFeatures = ArrayList<Feature>()
            val unwFeatures = ArrayList<Feature>()
            for (seg in segments) {
                if (seg.points.size < 2) continue
                val line = LineString.fromLngLats(seg.points.map { Point.fromLngLat(it.lon, it.lat) })
                if (seg.id in coveredIds) {
                    covFeatures.add(Feature.fromGeometry(line))
                } else if (unwFeatures.size < maxUnwalkedFeatures) {
                    unwFeatures.add(Feature.fromGeometry(line))
                }
            }
            val prevFeatures = if (previewLoop.size >= 2) {
                listOf(Feature.fromGeometry(LineString.fromLngLats(previewLoop.map { Point.fromLngLat(it.lon, it.lat) })))
            } else {
                emptyList()
            }
            Triple(
                FeatureCollection.fromFeatures(covFeatures),
                FeatureCollection.fromFeatures(unwFeatures),
                FeatureCollection.fromFeatures(prevFeatures),
            )
        }
        s.getSourceAs<GeoJsonSource>("cov-covered-src")?.setGeoJson(coveredFc)
        s.getSourceAs<GeoJsonSource>("cov-unwalked-src")?.setGeoJson(unwalkedFc)
        s.getSourceAs<GeoJsonSource>("cov-preview-src")?.setGeoJson(previewFc)
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}
