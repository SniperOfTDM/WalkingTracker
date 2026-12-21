package com.you.walkingtracker.ui.heatmap

import android.graphics.Color as AndroidColor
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.data.db.RouteGeometry
import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.RouteSimplifier
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.GlassPanel
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import kotlinx.coroutines.delay
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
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
import kotlin.math.roundToInt

enum class HeatmapRange(val label: String, val days: Long?) {
    D7("7d", 7L),
    D30("30d", 30L),
    Y1("1y", 365L),
    ALL("All", null),
}

private const val MAX_TIMELAPSE_FEATURES = 1200

private data class PrecomputedRouteFeature(
    val startTimeMs: Long,
    val weekBucketIndex: Int,
    val weekLabel: String,
    val feature: Feature,
)

/**
 * STAGE 4 + v5 Part 3 (8): Overhauled Heatmap Screen with Cumulative Weekly Time-Lapse.
 * - Precomputes MapLibre [Feature] lines once per filter change (capped at [MAX_TIMELAPSE_FEATURES] to limit memory).
 * - Play / Pause button, week-by-week scrubber [Slider], and `1x / 2x / 4x` playback speed chip.
 */
@Composable
fun HeatmapScreen(
    container: AppContainer,
    embeddedInHub: Boolean = false,
) {
    val tokens = LocalWtColors.current
    val geometries by container.walkRepository.observeRouteGeometries().collectAsStateWithLifecycle(initialValue = emptyList())
    val walks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())
    val usualStops by container.stopRepository.observeUsualStops().collectAsStateWithLifecycle(initialValue = emptyList())
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()

    var range by rememberSaveable { mutableStateOf(HeatmapRange.ALL) }
    var isPlaying by remember { mutableStateOf(false) }
    var speedMultiplier by rememberSaveable { mutableIntStateOf(1) }

    LaunchedEffect(Unit) {
        container.walkRepository.backfillMissingRouteGeometries()
    }

    val excludedWalkIds = remember(walks, settings.includeRunsInHeatmapAndCoverage) {
        walks.filter {
            it.isSuspect || it.isTreadmill || (!settings.includeRunsInHeatmapAndCoverage && it.isRunOrMixed)
        }.mapTo(HashSet()) { it.id }
    }
    val nowMs = System.currentTimeMillis()
    val filtered = remember(geometries, excludedWalkIds, range) {
        val cleanGeoms = geometries.filter { it.walkId !in excludedWalkIds }
        val d = range.days
        val list = if (d == null) cleanGeoms
        else cleanGeoms.filter { nowMs - it.startTime <= d * 24L * 3600L * 1000L }
        list.sortedBy { it.startTime }.takeLast(MAX_TIMELAPSE_FEATURES)
    }

    // Group routes into weekly buckets for cumulative time-lapse playback
    val weekMillis = 7L * 24L * 3600L * 1000L
    val weekFmt = remember { DateTimeFormatter.ofPattern("d MMM yyyy").withZone(ZoneId.systemDefault()) }
    val (precomputedFeatures, weekLabels) = remember(filtered) {
        if (filtered.isEmpty()) {
            emptyList<PrecomputedRouteFeature>() to listOf("No walks")
        } else {
            val minStart = filtered.first().startTime
            val maxStart = filtered.last().startTime
            val totalWeeks = (((maxStart - minStart) / weekMillis).toInt() + 1).coerceIn(1, 260)
            val labels = (0 until totalWeeks).map { idx ->
                val endMs = minOf(maxStart, minStart + (idx + 1) * weekMillis)
                "Week ${idx + 1} · ${weekFmt.format(Instant.ofEpochMilli(endMs))}"
            }
            val feats = filtered.mapNotNull { g ->
                val pts = RouteSimplifier.decode(g.encodedPoints)
                if (pts.size < 2) return@mapNotNull null
                val wIdx = (((g.startTime - minStart) / weekMillis).toInt()).coerceIn(0, totalWeeks - 1)
                val line = LineString.fromLngLats(pts.map { Point.fromLngLat(it.lon, it.lat) })
                PrecomputedRouteFeature(
                    startTimeMs = g.startTime,
                    weekBucketIndex = wIdx,
                    weekLabel = labels[wIdx],
                    feature = Feature.fromGeometry(line),
                )
            }
            feats to labels
        }
    }

    val maxWeekIdx = (weekLabels.size - 1).coerceAtLeast(0)
    var currentWeekIdx by remember(maxWeekIdx) { mutableIntStateOf(maxWeekIdx) }

    LaunchedEffect(isPlaying, speedMultiplier, maxWeekIdx) {
        if (!isPlaying) return@LaunchedEffect
        if (currentWeekIdx >= maxWeekIdx) {
            currentWeekIdx = 0
        }
        val frameDelayMs = (600L / speedMultiplier).coerceAtLeast(120L)
        while (isPlaying) {
            delay(frameDelayMs)
            if (currentWeekIdx < maxWeekIdx) {
                currentWeekIdx++
            } else {
                isPlaying = false
            }
        }
    }

    val visibleFeatures = remember(precomputedFeatures, currentWeekIdx) {
        precomputedFeatures.filter { it.weekBucketIndex <= currentWeekIdx }.map { it.feature }
    }

    val homeLatLng = remember(places) {
        val h = places.firstOrNull { it.placeType == PlaceType.Home } ?: places.firstOrNull()
        h?.let { LatLng(it.lat, it.lon) } ?: LatLng(39.9255, 32.8662)
    }

    val isDark = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = if (embeddedInHub) 0.dp else WtSpacing.s16,
                end = if (embeddedInHub) 0.dp else WtSpacing.s16,
                bottom = WtSpacing.ScreenBottomWithNav,
            ),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        if (!embeddedInHub) {
            WtTopBar(
                title = "Heatmap",
                subtitle = "${visibleFeatures.size} / ${precomputedFeatures.size} routes · ${usualStops.size} usual stops",
            )
        }

        val info = mapInfo
        if (info == null) {
            EmptyState(
                icon = WtIcons.MapFilled,
                title = "Offline map not imported",
                body = "Import your .pmtiles vector map in Settings -> Offline PMTiles Map to view your route heatmap.",
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(WtShapes.Large),
            ) {
                HeatmapMapView(
                    pmtilesUrl = info.pmtilesUrl,
                    allBoundsGeometries = filtered,
                    visibleFeatures = visibleFeatures,
                    usualStops = usualStops,
                    homeLatLng = homeLatLng,
                    darkStyle = isDark,
                )

                // Top Glass Time-Range Chips Row (7d / 30d / 1y / All)
                GlassPanel(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(WtSpacing.s12),
                    shape = WtShapes.Pill,
                    contentPadding = PaddingValues(horizontal = WtSpacing.s8, vertical = 6.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        HeatmapRange.entries.forEach { r ->
                            Chip(
                                label = r.label,
                                selected = range == r,
                                useGlass = true,
                                onClick = {
                                    isPlaying = false
                                    range = r
                                },
                            )
                        }
                    }
                }

                // Bottom Glass Panel: Cumulative Weekly Time-Lapse Scrubber + Legend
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
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "${visibleFeatures.size} / ${precomputedFeatures.size} walk routes",
                                style = WtType.Title,
                                color = tokens.onBackground,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = weekLabels.getOrElse(currentWeekIdx) { "" },
                                style = WtType.Label,
                                color = tokens.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Chip(
                                label = if (isPlaying) "Pause" else "▶ Play",
                                selected = isPlaying,
                                useGlass = true,
                                onClick = {
                                    if (!isPlaying && currentWeekIdx >= maxWeekIdx) {
                                        currentWeekIdx = 0
                                    }
                                    isPlaying = !isPlaying
                                },
                            )
                            Chip(
                                label = "${speedMultiplier}x",
                                selected = false,
                                useGlass = true,
                                onClick = {
                                    speedMultiplier = when (speedMultiplier) {
                                        1 -> 2
                                        2 -> 4
                                        else -> 1
                                    }
                                },
                            )
                        }
                    }

                    if (maxWeekIdx >= 1) {
                        Slider(
                            value = currentWeekIdx.toFloat(),
                            onValueChange = {
                                isPlaying = false
                                currentWeekIdx = it.roundToInt().coerceIn(0, maxWeekIdx)
                            },
                            valueRange = 0f..maxWeekIdx.toFloat(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Spacer(Modifier.height(6.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (filtered.isEmpty()) "Centered on Home (zoom 12)" else "Cumulative weekly time-lapse",
                            style = WtType.Label,
                            color = tokens.onSurfaceMuted,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(tokens.caloriesOrange, CircleShape))
                                Spacer(Modifier.width(4.dp))
                                Text("Routes", style = WtType.Label, color = tokens.onBackground)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(tokens.dangerRed, CircleShape))
                                Spacer(Modifier.width(4.dp))
                                Text("Usual Stops (${usualStops.size})", style = WtType.Label, color = tokens.onBackground)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeatmapMapView(
    pmtilesUrl: String,
    allBoundsGeometries: List<RouteGeometry>,
    visibleFeatures: List<Feature>,
    usualStops: List<Stop>,
    homeLatLng: LatLng,
    darkStyle: Boolean,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    val padPx = remember(density) { with(density) { 64.dp.roundToPx() } }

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
            m.cameraPosition = CameraPosition.Builder()
                .target(homeLatLng)
                .zoom(12.0)
                .build()
            val json = MapStyleLoader.styleJson(context, pmtilesUrl, dark = darkStyle)
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                s.addSource(GeoJsonSource("heatmap-routes-src"))
                s.addLayer(
                    LineLayer("heatmap-routes-layer", "heatmap-routes-src").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor(if (darkStyle) "#F59E0B" else "#E5484D")),
                        PropertyFactory.lineOpacity(0.42f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                        PropertyFactory.lineWidth(
                            Expression.interpolate(
                                Expression.linear(),
                                Expression.zoom(),
                                Expression.stop(10, 2.5f),
                                Expression.stop(14, 4.5f),
                                Expression.stop(17, 7.5f),
                            ),
                        ),
                    ),
                )

                s.addSource(GeoJsonSource("heatmap-stops-src"))
                s.addLayer(
                    CircleLayer("heatmap-stops-layer", "heatmap-stops-src").withProperties(
                        PropertyFactory.circleRadius(7f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#E5484D")),
                        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
                        PropertyFactory.circleStrokeWidth(2f),
                    ),
                )
                style = s
            }
            map = m
        }
    }

    // Update visible line features on scrubber change without re-animating camera every frame
    LaunchedEffect(style, visibleFeatures) {
        val s = style ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>("heatmap-routes-src")
            ?.setGeoJson(FeatureCollection.fromFeatures(visibleFeatures))
    }

    // Update stops & fit camera only when the filter range or full geometry set changes
    LaunchedEffect(style, allBoundsGeometries, usualStops, homeLatLng) {
        val s = style ?: return@LaunchedEffect
        val m = map ?: return@LaunchedEffect

        val stopFeatures = usualStops.map { st ->
            Feature.fromGeometry(Point.fromLngLat(st.lon, st.lat))
        }
        s.getSourceAs<GeoJsonSource>("heatmap-stops-src")
            ?.setGeoJson(FeatureCollection.fromFeatures(stopFeatures))

        if (allBoundsGeometries.isEmpty()) {
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(homeLatLng, 12.0), 500)
        } else {
            val rawMinLat = allBoundsGeometries.minOf { it.minLat }
            val rawMaxLat = allBoundsGeometries.maxOf { it.maxLat }
            val rawMinLon = allBoundsGeometries.minOf { it.minLon }
            val rawMaxLon = allBoundsGeometries.maxOf { it.maxLon }
            val midLat = (rawMinLat + rawMaxLat) * 0.5
            val midLon = (rawMinLon + rawMaxLon) * 0.5
            val halfLat = maxOf((rawMaxLat - rawMinLat) * 0.5, 0.0025)
            val halfLon = maxOf((rawMaxLon - rawMinLon) * 0.5, 0.0025)

            val bounds = LatLngBounds.from(
                midLat + halfLat,
                midLon + halfLon,
                midLat - halfLat,
                midLon - halfLon,
            )
            mapView.post {
                runCatching {
                    m.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, padPx), 650)
                }
            }
        }
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}
