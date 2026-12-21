package com.you.walkingtracker.ui.map

import android.graphics.Color as AndroidColor
import android.graphics.PointF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.you.walkingtracker.map.MapInfo
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtType
import kotlinx.coroutines.delay
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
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
import kotlin.math.roundToInt
import kotlin.math.sin

private const val ROUTE_SOURCE = "wt-route"
private const val ROUTE_LAYER = "wt-route-line"
private const val ME_SOURCE = "wt-me"
private const val ME_LAYER = "wt-me-dot"
private const val USUAL_STOPS_SOURCE = "wt-usual-stops"
private const val USUAL_STOPS_LAYER = "wt-usual-stops-pin"

enum class MapFollowMode {
    FREE,
    NORTH_UP,
    HEADING_UP,
}

/**
 * MapLibre MapView inside Compose, rendering the local PMTiles map (Light or Dark) + live route,
 * position, usual stops, and v5 Part 2 (8) Ghost Stickman marker + >30 m auto-fit camera.
 */
@Composable
fun OfflineMap(
    mapInfo: MapInfo,
    route: List<RoutePoint>,
    position: RoutePoint?,
    follow: Boolean,
    recenterTick: Int,
    onUserGesture: () -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
    darkStyle: Boolean = isSystemInDarkTheme(),
    followMode: MapFollowMode = if (follow) MapFollowMode.NORTH_UP else MapFollowMode.FREE,
    bearingDeg: Float = 0f,
    usualStops: List<RoutePoint> = emptyList(),
    ghostPosition: RoutePoint? = null,
    ghostBanner: String? = null,
    ghostGapDistanceM: Double = 0.0,
    elapsedMovingS: Long = 0L,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentOnGesture by rememberUpdatedState(onUserGesture)
    val currentOnError by rememberUpdatedState(onError)

    val mapView = remember {
        MapView(context).apply {
            onCreate(null)
            addOnDidFailLoadingMapListener { msg -> currentOnError(msg) }
        }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var ghostScreenPx by remember { mutableStateOf<PointF?>(null) }
    var isAutoFittingGhost by remember { mutableStateOf(false) }
    var lastGhostAutoFitMs by remember { mutableLongStateOf(0L) }
    val fitPadPx = remember(density) { with(density) { 88.dp.roundToPx() } }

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
            val s = lifecycle.currentState
            if (s.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (s.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapInfo.pmtilesUrl, darkStyle) {
        style = null
        mapView.getMapAsync { m ->
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isRotateGesturesEnabled = true
            m.setMinZoomPreference(mapInfo.minZoom.toDouble())
            m.setMaxZoomPreference(20.0)
            if (map == null) {
                m.cameraPosition = CameraPosition.Builder()
                    .target(position?.let { LatLng(it.lat, it.lon) } ?: LatLng(39.0, 35.0))
                    .zoom(if (position != null) 16.0 else 5.0)
                    .build()
                m.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) currentOnGesture()
                }
                m.addOnCameraMoveListener {
                    val gp = ghostPosition
                    if (gp != null) {
                        ghostScreenPx = m.projection.toScreenLocation(LatLng(gp.lat, gp.lon))
                    }
                }
            }
            val json = MapStyleLoader.styleJson(context, mapInfo.pmtilesUrl, dark = darkStyle)
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                s.addSource(GeoJsonSource(ROUTE_SOURCE))
                s.addLayer(
                    LineLayer(ROUTE_LAYER, ROUTE_SOURCE).withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor(if (darkStyle) "#64B5F6" else "#1565C0")),
                        PropertyFactory.lineWidth(5f),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    ),
                )
                s.addSource(GeoJsonSource(USUAL_STOPS_SOURCE))
                s.addLayer(
                    CircleLayer(USUAL_STOPS_LAYER, USUAL_STOPS_SOURCE).withProperties(
                        PropertyFactory.circleRadius(6.5f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#FFB300")),
                        PropertyFactory.circleStrokeColor(AndroidColor.BLACK),
                        PropertyFactory.circleStrokeWidth(2f),
                    ),
                )
                s.addSource(GeoJsonSource(ME_SOURCE))
                s.addLayer(
                    CircleLayer(ME_LAYER, ME_SOURCE).withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#1E88E5")),
                        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
                        PropertyFactory.circleStrokeWidth(3f),
                    ),
                )
                style = s
            }
            map = m
        }
    }

    LaunchedEffect(style, usualStops) {
        val src = style?.getSourceAs<GeoJsonSource>(USUAL_STOPS_SOURCE) ?: return@LaunchedEffect
        val features = usualStops.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
        src.setGeoJson(FeatureCollection.fromFeatures(features))
    }

    LaunchedEffect(style, route) {
        val src = style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE) ?: return@LaunchedEffect
        if (route.size < 2) {
            src.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
        } else {
            src.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(route.map { Point.fromLngLat(it.lon, it.lat) })))
        }
    }

    // Update Ghost Stickman screen projection whenever ghostPosition or camera changes
    LaunchedEffect(map, ghostPosition, position) {
        val m = map ?: return@LaunchedEffect
        val gp = ghostPosition
        ghostScreenPx = if (gp != null) {
            runCatching { m.projection.toScreenLocation(LatLng(gp.lat, gp.lon)) }.getOrNull()
        } else {
            null
        }
    }

    // v5 Part 2 (8): When gap > 30 m between you and the ghost, auto-fit camera to both, then return
    LaunchedEffect(map, position, ghostPosition, ghostGapDistanceM, followMode) {
        val m = map ?: return@LaunchedEffect
        val p = position ?: return@LaunchedEffect
        val gp = ghostPosition ?: return@LaunchedEffect
        if (followMode == MapFollowMode.FREE) return@LaunchedEffect

        val nowMs = System.currentTimeMillis()
        if (ghostGapDistanceM > 30.0 && !isAutoFittingGhost && nowMs - lastGhostAutoFitMs >= 30_000L) {
            isAutoFittingGhost = true
            lastGhostAutoFitMs = nowMs
            val minLat = minOf(p.lat, gp.lat) - 0.0004
            val maxLat = maxOf(p.lat, gp.lat) + 0.0004
            val minLon = minOf(p.lon, gp.lon) - 0.0004
            val maxLon = maxOf(p.lon, gp.lon) + 0.0004
            val bounds = LatLngBounds.from(maxLat, maxLon, minLat, minLon)
            runCatching {
                m.easeCamera(CameraUpdateFactory.newLatLngBounds(bounds, fitPadPx), 650)
            }
            delay(3_500L)
            isAutoFittingGhost = false
        }
    }

    LaunchedEffect(style, position, followMode, bearingDeg, isAutoFittingGhost) {
        val s = style ?: return@LaunchedEffect
        val p = position ?: return@LaunchedEffect
        s.getSourceAs<GeoJsonSource>(ME_SOURCE)?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(p.lon, p.lat)))
        val m = map ?: return@LaunchedEffect
        if (followMode != MapFollowMode.FREE && !isAutoFittingGhost) {
            val zoom = if (m.cameraPosition.zoom < 14.0) 16.0 else m.cameraPosition.zoom
            val targetBearing = if (followMode == MapFollowMode.HEADING_UP) bearingDeg.toDouble() else 0.0
            val cam = CameraPosition.Builder()
                .target(LatLng(p.lat, p.lon))
                .zoom(zoom)
                .bearing(targetBearing)
                .build()
            m.animateCamera(CameraUpdateFactory.newCameraPosition(cam), 550)
        }
    }

    LaunchedEffect(recenterTick) {
        if (recenterTick == 0) return@LaunchedEffect
        val m = map ?: return@LaunchedEffect
        val p = position ?: return@LaunchedEffect
        isAutoFittingGhost = false
        val targetBearing = if (followMode == MapFollowMode.HEADING_UP) bearingDeg.toDouble() else 0.0
        val cam = CameraPosition.Builder()
            .target(LatLng(p.lat, p.lon))
            .zoom(16.5)
            .bearing(targetBearing)
            .build()
        m.animateCamera(CameraUpdateFactory.newCameraPosition(cam), 500)
    }

    Box(modifier = modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())

        // v5 Part 2 (8): Original simple stick-figure marker rendered in Compose Canvas at ghost's screen coordinates
        val gPx = ghostScreenPx
        if (gPx != null && ghostPosition != null) {
            GhostStickmanOverlay(
                screenX = gPx.x,
                screenY = gPx.y,
                label = ghostBanner ?: "Ghost",
                elapsedS = elapsedMovingS,
            )
        }
    }
}

/**
 * v5 Part 2 (8): Original simple stick-figure marker (head circle, torso line, swinging arms & legs)
 * plus a floating `"Ghost: +14 s ahead"` badge.
 */
@Composable
private fun GhostStickmanOverlay(
    screenX: Float,
    screenY: Float,
    label: String,
    elapsedS: Long,
) {
    val swing = sin(elapsedS * 1.9).toFloat() * 7f
    val stickColor = Color(0xFF5BD19A)
    val haloColor = Color(0xFF0A1F14)

    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            if (screenX < -50f || screenY < -50f || screenX > size.width + 50f || screenY > size.height + 50f) {
                return@Canvas
            }
            val footY = screenY
            val hipY = footY - 14.dp.toPx()
            val shoulderY = hipY - 14.dp.toPx()
            val headCenter = Offset(screenX, shoulderY - 7.dp.toPx())
            val swingPx = swing.dp.toPx()

            // Soft shadow halo beneath feet
            drawCircle(
                color = haloColor.copy(alpha = 0.55f),
                radius = 12.dp.toPx(),
                center = Offset(screenX, footY),
            )

            // Head
            drawCircle(
                color = haloColor,
                radius = 6.5.dp.toPx(),
                center = headCenter,
            )
            drawCircle(
                color = stickColor,
                radius = 5.dp.toPx(),
                center = headCenter,
                style = Stroke(width = 2.5.dp.toPx()),
            )

            // Spine / torso
            drawLine(
                color = stickColor,
                start = Offset(screenX, shoulderY - 1.dp.toPx()),
                end = Offset(screenX, hipY),
                strokeWidth = 3.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // Left & right arms swinging with pace
            drawLine(
                color = stickColor,
                start = Offset(screenX, shoulderY + 2.dp.toPx()),
                end = Offset(screenX - 7.dp.toPx() - swingPx * 0.5f, hipY - 2.dp.toPx()),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = stickColor,
                start = Offset(screenX, shoulderY + 2.dp.toPx()),
                end = Offset(screenX + 7.dp.toPx() + swingPx * 0.5f, hipY - 2.dp.toPx()),
                strokeWidth = 2.5.dp.toPx(),
                cap = StrokeCap.Round,
            )

            // Left & right legs striding with pace
            drawLine(
                color = stickColor,
                start = Offset(screenX, hipY),
                end = Offset(screenX - 5.dp.toPx() + swingPx, footY),
                strokeWidth = 2.8.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = stickColor,
                start = Offset(screenX, hipY),
                end = Offset(screenX + 5.dp.toPx() - swingPx, footY),
                strokeWidth = 2.8.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }

        // Floating label pill above the stickman
        if (screenX > 20f && screenY > 60f) {
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = (screenX - 110f).roundToInt().coerceAtLeast(8),
                            y = (screenY - 135f).roundToInt().coerceAtLeast(8),
                        )
                    }
                    .clip(WtShapes.Pill)
                    .background(Color(0xD914181C), WtShapes.Pill)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    text = label,
                    style = WtType.Label.copy(fontSize = 11.sp),
                    color = stickColor,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}
