package com.you.walkingtracker.ui.places

import android.annotation.SuppressLint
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlacePairName
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.map.MapStyleLoader
import com.you.walkingtracker.tracking.PlacePairNamer
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.IconBadge
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.launch
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * STAGE 4: Overhauled Places Screen (Clay + Tokens).
 * - Map header centered on Home (or current GPS) at zoom ~15 + radius circle polygons.
 * - List of saved Places as ClayCards with IconBadge, Name + Type chip, and 5-decimal display.
 * - Add/Edit Place modal bottom sheet preserves the FULL `Double` precision of `lat` and `lon`
 *   when saving unless the user explicitly edits the coordinate text fields (fixes the rounding bug!).
 */
@SuppressLint("MissingPermission")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlacesScreen(
    container: AppContainer,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val pairNames by container.placeRepository.observePairNames().collectAsStateWithLifecycle(initialValue = emptyList())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())

    var editingPlace by remember { mutableStateOf<Place?>(null) }
    var editingPair by remember { mutableStateOf<Triple<Place, Place, String>?>(null) }
    var currentLatLng by remember { mutableStateOf<LatLng?>(null) }
    var flyToPlace by remember { mutableStateOf<Place?>(null) }
    val customPairMap = remember(pairNames) { pairNames.associate { it.pairKey to it.customName } }

    val isDark = when (settings.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }

    LaunchedEffect(Unit) {
        if (Permissions.hasFineLocation(context)) {
            LocationServices.getFusedLocationProviderClient(context).lastLocation.addOnSuccessListener { loc ->
                if (loc != null) currentLatLng = LatLng(loc.latitude, loc.longitude)
            }
        }
    }

    val homePlace = remember(places) { places.firstOrNull { it.placeType == PlaceType.Home } ?: places.firstOrNull() }
    val initialCenter = remember(homePlace, currentLatLng) {
        homePlace?.let { LatLng(it.lat, it.lon) } ?: currentLatLng
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = WtSpacing.s16),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        WtTopBar(
            title = "Places",
            subtitle = "Long-press map to add · Tap a place card to fly to it",
            onBack = onBack,
            trailing = {
                ClayButton(
                    text = "+ Current GPS",
                    height = 42.dp,
                    onClick = {
                        val loc = currentLatLng ?: homePlace?.let { LatLng(it.lat, it.lon) } ?: LatLng(39.92553, 32.86628)
                        val hasHome = places.any { it.placeType == PlaceType.Home }
                        editingPlace = Place(
                            name = if (!hasHome) "Home" else "New Place",
                            lat = loc.latitude,
                            lon = loc.longitude,
                            radiusM = 100f,
                            type = if (!hasHome) PlaceType.Home.name else PlaceType.Other.name,
                        )
                    },
                )
            },
        )

        // Map Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .clip(WtShapes.Large),
        ) {
            val info = mapInfo
            if (info != null) {
                PlacesMapView(
                    pmtilesUrl = info.pmtilesUrl,
                    places = places,
                    initialCenter = initialCenter,
                    flyToPlace = flyToPlace,
                    darkStyle = isDark,
                    onLongPress = { latLng ->
                        val hasHome = places.any { it.placeType == PlaceType.Home }
                        editingPlace = Place(
                            name = if (!hasHome) "Home" else "Place ${places.size + 1}",
                            lat = latLng.latitude,
                            lon = latLng.longitude,
                            radiusM = 100f,
                            type = if (!hasHome) PlaceType.Home.name else PlaceType.Other.name,
                        )
                    },
                )
            } else {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(tokens.clayBottom),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "Import an offline .pmtiles map in Settings to pick on the map,\nor tap '+ Current GPS' above.",
                        style = WtType.Body,
                        color = tokens.onSurfaceMuted,
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = WtSpacing.ScreenBottomWithNav + WtSpacing.s24),
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            if (places.isEmpty()) {
                item(key = "empty_places") {
                    EmptyState(
                        icon = WtIcons.PlacePin,
                        title = "No saved places yet",
                        body = "Add Home first so automatic walk triggers know when you leave or arrive.",
                    )
                }
            }
            items(places, key = { it.id }) { place ->
                ClayCard(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { flyToPlace = place },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconBadge(icon = WtIcons.PlacePin, accent = tokens.primary, size = 42.dp)
                        Spacer(Modifier.padding(start = WtSpacing.s12))
                        Column(Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                            ) {
                                Text(
                                    text = place.name,
                                    style = WtType.Title,
                                    color = tokens.onBackground,
                                    fontWeight = FontWeight.Bold,
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(WtShapes.Pill)
                                        .background(tokens.primarySoft, WtShapes.Pill)
                                        .padding(horizontal = WtSpacing.s8, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = place.placeType.name,
                                        style = WtType.Label,
                                        color = tokens.primary,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                if (place.treadmillExcluded) {
                                    Box(
                                        modifier = Modifier
                                            .clip(WtShapes.Pill)
                                            .background(tokens.caloriesOrange.copy(alpha = 0.2f), WtShapes.Pill)
                                            .padding(horizontal = WtSpacing.s8, vertical = 2.dp),
                                    ) {
                                        Text(
                                            text = "No treadmill",
                                            style = WtType.Label,
                                            color = tokens.caloriesOrange,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                            Text(
                                text = String.format(
                                    Locale.US,
                                    "%.5f, %.5f · Radius %d m%s",
                                    place.lat,
                                    place.lon,
                                    place.radiusM.roundToInt(),
                                    if (place.dormant) " · Dormant ${place.dormantRadiusM.roundToInt()} m (+30 m exit)" else "",
                                ),
                                style = WtType.Body,
                                color = tokens.onSurfaceMuted,
                            )
                        }
                        TextButton(onClick = { editingPlace = place }) {
                            Text("Edit", color = tokens.primary, fontWeight = FontWeight.Bold)
                        }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    container.placeRepository.delete(place.id)
                                    container.geofenceManager.syncGeofencesAndActivityTriggers()
                                }
                            },
                        ) {
                            Text("Delete", color = tokens.dangerRed, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // v5 Part 3 (1): Editable Place Pair Auto-Names section
            if (places.isNotEmpty()) {
                item(key = "pair_names_header") {
                    ClayCard(Modifier.fillMaxWidth()) {
                        SectionHeader(
                            title = "Walk Auto-Names from Place Pairs",
                            trailing = "Tap Edit to customize",
                        )
                        val pairs = remember(places) {
                            val list = ArrayList<Pair<Place, Place>>()
                            for (a in places) {
                                for (b in places) {
                                    list.add(a to b)
                                }
                            }
                            list
                        }
                        pairs.forEach { (origin, dest) ->
                            val key = PlacePairName.keyFor(origin.id, dest.id)
                            val resolved = PlacePairNamer.resolvePairLabel(origin, dest, customPairMap[key]) ?: "${origin.name} -> ${dest.name}"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "${origin.name} → ${dest.name}",
                                        style = WtType.Label,
                                        color = tokens.onSurfaceMuted,
                                    )
                                    Text(
                                        text = "\"$resolved\"",
                                        style = WtType.BodyBold,
                                        color = tokens.primary,
                                    )
                                }
                                TextButton(onClick = { editingPair = Triple(origin, dest, resolved) }) {
                                    Text("Edit", color = tokens.primary, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    editingPair?.let { (origin, dest, currentName) ->
        var text by remember(origin.id, dest.id, currentName) { mutableStateOf(currentName) }
        AlertDialog(
            onDismissRequest = { editingPair = null },
            title = { Text("Auto-name for ${origin.name} → ${dest.name}") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Walk label (leave blank for default)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                ClayButton(
                    text = "Save",
                    onClick = {
                        val trimmed = text.trim()
                        editingPair = null
                        scope.launch {
                            container.placeRepository.savePairName(origin.id, dest.id, trimmed)
                        }
                    },
                )
            },
            dismissButton = {
                TextButton(onClick = { editingPair = null }) { Text("Cancel") }
            },
        )
    }

    editingPlace?.let { draft ->
        ModalBottomSheet(
            onDismissRequest = { editingPlace = null },
            containerColor = tokens.clayTop,
        ) {
            PlaceEditSheetContent(
                initial = draft,
                onDismiss = { editingPlace = null },
                onSave = { updated ->
                    editingPlace = null
                    scope.launch {
                        container.placeRepository.save(updated)
                        container.geofenceManager.syncGeofencesAndActivityTriggers()
                    }
                },
            )
        }
    }
}

/**
 * STAGE 4 Fix: Displays 5 decimals for readability, but keeps the exact full `Double` precision
 * (`initial.lat`, `initial.lon`) unless the user actually modifies the text field!
 */
@Composable
fun PlaceEditSheetContent(
    initial: Place,
    onDismiss: () -> Unit,
    onSave: (Place) -> Unit,
) {
    val tokens = LocalWtColors.current
    var name by remember(initial) { mutableStateOf(initial.name) }
    var radius by remember(initial) { mutableFloatStateOf(initial.radiusM) }
    var type by remember(initial) { mutableStateOf(initial.placeType) }
    var dormant by remember(initial) { mutableStateOf(initial.dormant) }
    var dormantRadius by remember(initial) { mutableFloatStateOf(initial.dormantRadiusM) }
    var treadmillExcluded by remember(initial) { mutableStateOf(initial.treadmillExcluded) }

    val initialLatDisplay = remember(initial.lat) { String.format(Locale.US, "%.5f", initial.lat) }
    val initialLonDisplay = remember(initial.lon) { String.format(Locale.US, "%.5f", initial.lon) }
    var latText by remember(initial) { mutableStateOf(initialLatDisplay) }
    var lonText by remember(initial) { mutableStateOf(initialLonDisplay) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = WtSpacing.s20, vertical = WtSpacing.s12)
            .padding(bottom = WtSpacing.s24),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        Text(
            text = if (initial.id == 0L) "Add Place" else "Edit Place",
            style = WtType.Headline,
            color = tokens.onBackground,
            fontWeight = FontWeight.Bold,
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Place Name") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
            PlaceType.entries.forEach { t ->
                Chip(
                    label = t.name,
                    selected = type == t,
                    onClick = {
                        type = t
                        if (name.isBlank() || name.startsWith("Place ") || name == "New Place") {
                            name = t.name
                        }
                    },
                )
            }
        }

        Text("Geofence Radius: ${radius.roundToInt()} m", style = WtType.BodyBold, color = tokens.onBackground)
        Slider(
            value = radius,
            onValueChange = { radius = it },
            valueRange = 50f..400f,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Dormant zone (no GPS/FGS indoors)", style = WtType.BodyBold, color = tokens.onBackground)
                Text(
                    "Default ON for Home, Uni & Gym. Waking starts a 60s probe (need >=60m outside & >=40 steps).",
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                )
            }
            Switch(checked = dormant, onCheckedChange = { dormant = it })
        }
        if (dormant) {
            Text(
                "Dormant Radius: ${dormantRadius.roundToInt()} m (Exit hysteresis: ${(maxOf(radius, dormantRadius) + 30f).roundToInt()} m)",
                style = WtType.BodyBold,
                color = tokens.primary,
            )
            Slider(
                value = dormantRadius,
                onValueChange = { dormantRadius = it },
                valueRange = 80f..300f,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Don't detect treadmill here", style = WtType.BodyBold, color = tokens.onBackground)
                Text(
                    "Auto treadmill detection never starts or prompts inside this place (manual start still works).",
                    style = WtType.Label,
                    color = tokens.onSurfaceMuted,
                )
            }
            Switch(checked = treadmillExcluded, onCheckedChange = { treadmillExcluded = it })
        }

        Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
            OutlinedTextField(
                value = latText,
                onValueChange = { latText = it },
                label = { Text("Latitude") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = lonText,
                onValueChange = { lonText = it },
                label = { Text("Longitude") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            ClayButton(
                text = "Cancel",
                onClick = onDismiss,
                variant = ClayButtonVariant.SECONDARY,
                modifier = Modifier.weight(1f),
            )
            ClayButton(
                text = "Save Place",
                onClick = {
                    // Preserve full Double precision unless the user manually edited the text field
                    val finalLat = if (latText == initialLatDisplay) initial.lat else (latText.toDoubleOrNull() ?: initial.lat)
                    val finalLon = if (lonText == initialLonDisplay) initial.lon else (lonText.toDoubleOrNull() ?: initial.lon)
                    onSave(
                        initial.copy(
                            name = name.ifBlank { type.name },
                            lat = finalLat,
                            lon = finalLon,
                            radiusM = radius,
                            type = type.name,
                            dormant = dormant,
                            dormantRadiusM = dormantRadius,
                            treadmillExcluded = treadmillExcluded,
                        ),
                    )
                },
                variant = ClayButtonVariant.PRIMARY,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PlacesMapView(
    pmtilesUrl: String,
    places: List<Place>,
    initialCenter: LatLng?,
    flyToPlace: Place?,
    darkStyle: Boolean,
    onLongPress: (LatLng) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var hasCenteredInitial by remember { mutableStateOf(false) }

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
            val target = initialCenter ?: LatLng(39.0, 35.0)
            m.cameraPosition = CameraPosition.Builder()
                .target(target)
                .zoom(if (initialCenter != null) 15.0 else 5.5)
                .build()
            if (initialCenter != null) hasCenteredInitial = true
            m.addOnMapLongClickListener { latLng ->
                onLongPress(latLng)
                true
            }
            val json = MapStyleLoader.styleJson(context, pmtilesUrl, dark = darkStyle)
            m.setStyle(Style.Builder().fromJson(json)) { s ->
                s.addSource(GeoJsonSource("places-radius-source"))
                s.addLayer(
                    FillLayer("places-radius-fill", "places-radius-source").withProperties(
                        PropertyFactory.fillColor(AndroidColor.parseColor("#2E9E6B")),
                        PropertyFactory.fillOpacity(0.18f),
                    ),
                )
                s.addLayer(
                    LineLayer("places-radius-outline", "places-radius-source").withProperties(
                        PropertyFactory.lineColor(AndroidColor.parseColor("#2E9E6B")),
                        PropertyFactory.lineWidth(2f),
                    ),
                )

                s.addSource(GeoJsonSource("places-source"))
                s.addLayer(
                    CircleLayer("places-layer", "places-source").withProperties(
                        PropertyFactory.circleRadius(8f),
                        PropertyFactory.circleColor(AndroidColor.parseColor("#2E9E6B")),
                        PropertyFactory.circleStrokeColor(AndroidColor.WHITE),
                        PropertyFactory.circleStrokeWidth(2.5f),
                    ),
                )
                style = s
            }
            map = m
        }
    }

    LaunchedEffect(initialCenter, map) {
        val m = map ?: return@LaunchedEffect
        val c = initialCenter ?: return@LaunchedEffect
        if (!hasCenteredInitial) {
            hasCenteredInitial = true
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(c, 15.0), 500)
        }
    }

    LaunchedEffect(flyToPlace, map) {
        val m = map ?: return@LaunchedEffect
        val p = flyToPlace ?: return@LaunchedEffect
        m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(p.lat, p.lon), 15.5), 600)
    }

    LaunchedEffect(style, places) {
        val s = style ?: return@LaunchedEffect
        val pointFeatures = places.map { Feature.fromGeometry(Point.fromLngLat(it.lon, it.lat)) }
        s.getSourceAs<GeoJsonSource>("places-source")
            ?.setGeoJson(FeatureCollection.fromFeatures(pointFeatures))

        val circleFeatures = places.map { p ->
            Feature.fromGeometry(circlePolygon(p.lat, p.lon, p.radiusM.toDouble()))
        }
        s.getSourceAs<GeoJsonSource>("places-radius-source")
            ?.setGeoJson(FeatureCollection.fromFeatures(circleFeatures))
    }

    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
}

private fun circlePolygon(centerLat: Double, centerLon: Double, radiusM: Double, steps: Int = 36): Polygon {
    val latRad = Math.toRadians(centerLat)
    val degLatPerM = 1.0 / 111_320.0
    val degLonPerM = 1.0 / (111_320.0 * cos(latRad).coerceAtLeast(1e-5))
    val ring = ArrayList<Point>(steps + 1)
    for (i in 0..steps) {
        val angle = 2.0 * Math.PI * (i % steps) / steps
        val dLat = radiusM * sin(angle) * degLatPerM
        val dLon = radiusM * cos(angle) * degLonPerM
        ring.add(Point.fromLngLat(centerLon + dLon, centerLat + dLat))
    }
    return Polygon.fromLngLats(listOf(ring))
}
