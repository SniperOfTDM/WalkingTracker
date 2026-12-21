package com.you.walkingtracker.ui.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkTags
import com.you.walkingtracker.tracking.ActivityModeFilter
import com.you.walkingtracker.tracking.RunStatsRules
import com.you.walkingtracker.tracking.TinyWalkPolicy
import com.you.walkingtracker.tracking.WalkDisplayRules
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import kotlinx.coroutines.launch
import com.you.walkingtracker.ui.theme.EmptyState
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class TimeFilter(val label: String) {
    ALL("All time"),
    WEEK("Last 7 days"),
    MONTH("Last 30 days"),
}

/**
 * STAGE 4 Rule: A walk with distance < tiny threshold (30 m) must NOT show "Home -> Walk".
 */
fun formatSmartWalkLabel(walk: Walk): String {
    if (walk.isTreadmill) {
        return walk.label?.trim()?.takeIf { it.isNotEmpty() } ?: "Treadmill"
    }
    if (walk.distanceM < TinyWalkPolicy.MIN_DISTANCE_M) {
        return "Short walk"
    }
    val normalized = WalkDisplayRules.normalizePlaceLabel(
        originName = null,
        destinationName = null,
        existingLabel = walk.label,
        netDisplacementM = walk.distanceM,
    )
    val raw = normalized?.trim().orEmpty()
    if (raw.isEmpty()) return "Walk"
    val isPartialAutoLabel = raw.endsWith("-> Walk") || raw.startsWith("Walk ->")
    if (isPartialAutoLabel) {
        return if (walk.distanceM < 100.0) "Short walk" else "Walk"
    }
    if (raw.contains("->") && (walk.originPlaceId == null || walk.destinationPlaceId == null) && walk.distanceM < 100.0) {
        return "Short walk"
    }
    return raw
}

/**
 * STAGE 4 + v5 Part 3 (1): Overhauled History Screen with Tag filter (`commute`, `exercise`, `errand`).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HistoryScreen(
    container: AppContainer,
    onOpenWalkDetail: (Long) -> Unit,
) {
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val walks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())

    var timeFilter by rememberSaveable { mutableStateOf(TimeFilter.ALL) }
    var modeFilter by rememberSaveable { mutableStateOf(ActivityModeFilter.ALL) }
    var selectedPlaceId by rememberSaveable { mutableStateOf<Long?>(null) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var showTinyWalks by rememberSaveable { mutableStateOf(false) }
    var showSuspectOnly by rememberSaveable { mutableStateOf(false) }
    var temporarilyHiddenIds by remember { mutableStateOf(setOf<Long>()) }
    var pointsByWalk by remember { mutableStateOf<Map<Long, List<TrackPoint>>>(emptyMap()) }

    LaunchedEffect(walks) {
        val ids = walks.map { it.id }
        pointsByWalk = container.walkRepository.pointsForWalks(ids)
    }

    val nowMs = System.currentTimeMillis()
    val baseFiltered = remember(walks, timeFilter, modeFilter, selectedPlaceId, selectedTag, temporarilyHiddenIds) {
        RunStatsRules.filterWalks(walks, modeFilter).filter { w ->
            if (w.id in temporarilyHiddenIds) return@filter false
            val timeOk = when (timeFilter) {
                TimeFilter.ALL -> true
                TimeFilter.WEEK -> nowMs - w.startTime <= 7L * 24 * 3600 * 1000
                TimeFilter.MONTH -> nowMs - w.startTime <= 30L * 24 * 3600 * 1000
            }
            val placeOk = selectedPlaceId == null ||
                w.originPlaceId == selectedPlaceId ||
                w.destinationPlaceId == selectedPlaceId
            val tagOk = selectedTag == null || w.hasTag(selectedTag!!)
            timeOk && placeOk && tagOk
        }
    }

    val tinyCount = remember(baseFiltered) {
        baseFiltered.count { it.distanceM < TinyWalkPolicy.MIN_DISTANCE_M }
    }
    val suspectWalks = remember(baseFiltered) {
        baseFiltered.filter { it.isSuspect }
    }
    val suspectCount = suspectWalks.size
    val visibleWalks = remember(baseFiltered, showTinyWalks, showSuspectOnly) {
        val list = if (showTinyWalks || showSuspectOnly) baseFiltered else baseFiltered.filter { it.distanceM >= TinyWalkPolicy.MIN_DISTANCE_M }
        if (showSuspectOnly) list.filter { it.isSuspect } else list
    }

    val zone = ZoneId.systemDefault()
    val today = LocalDate.now()
    val dayFmt = remember { DateTimeFormatter.ofPattern("EEEE, d MMM yyyy") }
    val groupedByDay = remember(visibleWalks, zone, today) {
        visibleWalks.groupBy { w ->
            val d = Instant.ofEpochMilli(w.startTime).atZone(zone).toLocalDate()
            when (d) {
                today -> "Today"
                today.minusDays(1) -> "Yesterday"
                else -> dayFmt.format(d)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = WtSpacing.s16),
            verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
        ) {
            WtTopBar(
                title = "History",
                subtitle = "${visibleWalks.size} walks",
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
            ) {
                TimeFilter.entries.forEach { tf ->
                    Chip(
                        label = tf.label,
                        selected = timeFilter == tf,
                        onClick = { timeFilter = tf },
                    )
                }
                ActivityModeFilter.entries.forEach { mf ->
                    Chip(
                        label = mf.label,
                        selected = modeFilter == mf,
                        onClick = { modeFilter = mf },
                    )
                }
                if (tinyCount > 0) {
                    Chip(
                        label = if (showTinyWalks) "Hide tiny walks ($tinyCount)" else "Show tiny walks ($tinyCount)",
                        selected = showTinyWalks,
                        onClick = { showTinyWalks = !showTinyWalks },
                    )
                }
                if (suspectCount > 0) {
                    Chip(
                        label = "⚠ Suspect walks ($suspectCount)",
                        selected = showSuspectOnly,
                        onClick = { showSuspectOnly = !showSuspectOnly },
                    )
                }
            }
            if (showSuspectOnly && suspectCount > 0) {
                ClayButton(
                    text = "Bulk delete $suspectCount suspect walk(s)",
                    variant = ClayButtonVariant.DANGER,
                    onClick = {
                        val ids = suspectWalks.map { it.id }
                        showSuspectOnly = false
                        scope.launch {
                            container.walkRepository.deleteWalks(ids)
                            snackbarHostState.showSnackbar("Deleted ${ids.size} suspect walk(s)")
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // v5 Part 3 (1): Filter by tag chips (All tags, #commute, #exercise, #errand)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
            ) {
                Chip(
                    label = "All tags",
                    selected = selectedTag == null,
                    onClick = { selectedTag = null },
                )
                WalkTags.PRESET_TAGS.forEach { tag ->
                    Chip(
                        label = "#$tag",
                        selected = selectedTag == tag,
                        onClick = { selectedTag = if (selectedTag == tag) null else tag },
                    )
                }
            }

            if (places.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                    verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                ) {
                    Chip(
                        label = "All places",
                        selected = selectedPlaceId == null,
                        onClick = { selectedPlaceId = null },
                    )
                    places.forEach { p: Place ->
                        Chip(
                            label = p.name,
                            selected = selectedPlaceId == p.id,
                            onClick = { selectedPlaceId = if (selectedPlaceId == p.id) null else p.id },
                        )
                    }
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = WtSpacing.ScreenBottomWithNav + WtSpacing.s24),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                if (visibleWalks.isEmpty()) {
                    item(key = "empty_history") {
                        EmptyState(
                            icon = WtIcons.HistoryFilled,
                            title = "No walks to show",
                            body = if (tinyCount > 0 && !showTinyWalks) {
                                "Only $tinyCount tiny walk(s) (< 30 m) match. Tap 'Show tiny walks ($tinyCount)' above to view or delete them."
                            } else {
                                "Completed walks will appear here grouped by day."
                            },
                        )
                    }
                }

                groupedByDay.forEach { (dayHeader, dayWalks) ->
                    stickyHeader(key = "header_$dayHeader") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(tokens.background)
                                .padding(vertical = WtSpacing.s4),
                        ) {
                            Text(
                                text = dayHeader,
                                style = WtType.Title,
                                color = tokens.onBackground,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    items(dayWalks, key = { it.id }) { walk ->
                        val dismissState = rememberSwipeToDismissBoxState()
                        LaunchedEffect(dismissState.currentValue) {
                            if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart ||
                                dismissState.currentValue == SwipeToDismissBoxValue.StartToEnd
                            ) {
                                temporarilyHiddenIds = temporarilyHiddenIds + walk.id
                                val res = snackbarHostState.showSnackbar(
                                    message = "Deleted ${formatSmartWalkLabel(walk)}",
                                    actionLabel = "Undo",
                                    duration = SnackbarDuration.Short,
                                )
                                if (res == SnackbarResult.ActionPerformed) {
                                    temporarilyHiddenIds = temporarilyHiddenIds - walk.id
                                    dismissState.reset()
                                } else {
                                    container.walkRepository.deleteWalk(walk.id)
                                }
                            }
                        }

                        SwipeToDismissBox(
                            state = dismissState,
                            backgroundContent = {
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .clip(WtShapes.Large)
                                        .background(tokens.dangerRed.copy(alpha = 0.2f), WtShapes.Large)
                                        .padding(horizontal = WtSpacing.s20),
                                    contentAlignment = Alignment.CenterEnd,
                                ) {
                                    Text(
                                        "Delete",
                                        style = WtType.Title,
                                        color = tokens.dangerRed,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            },
                        ) {
                            WalkHistoryClayCard(
                                walk = walk,
                                points = pointsByWalk[walk.id].orEmpty(),
                                settings = settings,
                                onClick = { onOpenWalkDetail(walk.id) },
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = WtSpacing.ScreenBottomWithNav),
        )
    }
}

@Composable
private fun WalkHistoryClayCard(
    walk: Walk,
    points: List<TrackPoint>,
    settings: Settings,
    onClick: () -> Unit,
) {
    val tokens = LocalWtColors.current
    val timeFormatter = remember {
        DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault())
    }
    val timeStr = timeFormatter.format(Instant.ofEpochMilli(walk.startTime))
    val tagLabel = formatSmartWalkLabel(walk)
    val units = settings.units

    ClayCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (walk.isTreadmill) {
                TreadmillGlyphThumbnail(
                    color = tokens.caloriesOrange,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(WtShapes.Small)
                        .background(tokens.caloriesOrange.copy(alpha = 0.16f), WtShapes.Small)
                        .padding(WtSpacing.s8),
                )
            } else {
                val thumbColor = if (walk.isRunOrMixed) tokens.speedBlue else tokens.primary
                MiniRouteThumbnail(
                    points = points,
                    color = thumbColor,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(WtShapes.Small)
                        .background(thumbColor.copy(alpha = 0.14f), WtShapes.Small)
                        .padding(WtSpacing.s8),
                )
            }
            Spacer(Modifier.width(WtSpacing.s16))
            Column(Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = WalkDisplayRules.formatDistanceWithApproximatePrefix(
                            Formatters.distance(walk.distanceM, units),
                            walk.isApproximateDistance,
                        ),
                        style = WtType.Headline,
                        color = tokens.onBackground,
                        fontWeight = FontWeight.Bold,
                    )
                    Box(
                        modifier = Modifier
                            .clip(WtShapes.Pill)
                            .background(tokens.primarySoft, WtShapes.Pill)
                            .padding(horizontal = WtSpacing.s12, vertical = 4.dp),
                    ) {
                        Text(
                            text = tagLabel,
                            style = WtType.Label,
                            color = tokens.primary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(WtSpacing.s4))
                val validSpd = WalkDisplayRules.validAvgSpeedMps(walk.distanceM, walk.movingTimeS, walk.avgSpeed)
                val spdStr = validSpd?.let { Formatters.speed(it, units) } ?: "--"
                Text(
                    text = "$timeStr · ${Formatters.duration(walk.movingTimeS)} · $spdStr · ${walk.steps} steps",
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                    maxLines = 1,
                )
                if (walk.tagList.isNotEmpty() || walk.isSuspect || walk.isTreadmill || walk.isRunOrMixed) {
                    Spacer(Modifier.height(WtSpacing.s4))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (walk.isRunOrMixed) {
                            Text(
                                text = if (walk.walkActivity == WalkActivity.RUN) "🏃 Run" else "🏃 Mixed",
                                style = WtType.Label,
                                color = tokens.speedBlue,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        if (walk.isTreadmill) {
                            Text(
                                text = "Treadmill",
                                style = WtType.Label,
                                color = tokens.caloriesOrange,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        walk.tagList.forEach { t ->
                            Text(
                                text = "#$t",
                                style = WtType.Label,
                                color = tokens.speedBlue,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        if (walk.isSuspect) {
                            Text(
                                text = "⚠ suspect speed",
                                style = WtType.Label,
                                color = tokens.caloriesOrange,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TreadmillGlyphThumbnail(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
        // Base belt (angled treadmill deck)
        drawLine(color = color, start = Offset(w * 0.12f, h * 0.78f), end = Offset(w * 0.88f, h * 0.66f), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
        // Upright console post & handlebar
        drawLine(color = color, start = Offset(w * 0.78f, h * 0.68f), end = Offset(w * 0.86f, h * 0.22f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.86f, h * 0.22f), end = Offset(w * 0.66f, h * 0.28f), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        // Motion ticks on belt
        val belt = Path().apply {
            moveTo(w * 0.25f, h * 0.60f)
            lineTo(w * 0.55f, h * 0.55f)
        }
        drawPath(belt, color = color.copy(alpha = 0.65f), style = stroke)
    }
}

@Composable
fun MiniRouteThumbnail(
    points: List<TrackPoint>,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val clean = remember(points) { points.filter { !it.isVehicle } }
    Canvas(modifier) {
        if (clean.size < 2) {
            drawCircle(color = color, radius = 4.dp.toPx(), center = center)
            return@Canvas
        }
        val minLat = clean.minOf { it.lat }
        val maxLat = clean.maxOf { it.lat }
        val minLon = clean.minOf { it.lon }
        val maxLon = clean.maxOf { it.lon }
        val latSpan = (maxLat - minLat).coerceAtLeast(1e-5)
        val lonSpan = (maxLon - minLon).coerceAtLeast(1e-5)

        val path = Path()
        clean.forEachIndexed { idx, pt ->
            val x = ((pt.lon - minLon) / lonSpan).toFloat() * size.width
            val y = (1f - ((pt.lat - minLat) / latSpan).toFloat()) * size.height
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = color, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
        val last = clean.last()
        drawCircle(
            color = color,
            radius = 3.dp.toPx(),
            center = Offset(
                ((last.lon - minLon) / lonSpan).toFloat() * size.width,
                (1f - ((last.lat - minLat) / latSpan).toFloat()) * size.height,
            ),
        )
    }
}
