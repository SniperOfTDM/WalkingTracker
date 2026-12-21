package com.you.walkingtracker.ui.stats

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkTags
import com.you.walkingtracker.tracking.ActivityModeFilter
import com.you.walkingtracker.tracking.GraceDayStreakCalculator
import com.you.walkingtracker.tracking.RunStatsRules
import com.you.walkingtracker.tracking.TreadmillStatsRules
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.GlowText
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.StatTile
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.ways.GhostCodec
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong

const val FASTEST_WALK_MIN_DISTANCE_M = 50.0

enum class StatsPeriod(val label: String, val days: Int?) {
    WEEK("Week", 7),
    MONTH("Month", 30),
    YEAR("Year", 365),
    ALL("All", null),
}

private data class RouteBreakdown(
    val label: String,
    val count: Int,
    val avgMovingS: Long,
    val bestMovingS: Long,
    val worstMovingS: Long,
    val bestWalkId: Long,
    val latestWalkOnTodayS: Long?,
    val avgDistanceM: Double,
    val avgElevationGainM: Double,
    val timesOverWeeksS: List<Long>,
    val trendText: String,
)

private data class TagStatRow(
    val tag: String,
    val count: Int,
    val avgTimeS: Long,
    val avgSpeedMps: Double,
)

private data class BarBucket(
    val label: String,
    val tooltipTitle: String,
    val distanceM: Double,
    val steps: Long,
)

/**
 * STAGE 4 + v5 Part 3 (1, 2, 4, 5, 7): Overhauled Stats Screen.
 * - Excludes suspect walks (`!it.isSuspect`) from records, streaks, and commute trends.
 * - Stats by Tag (`#commute`, `#exercise`, `#errand`: count, avg time, avg speed).
 * - "Hilliest route" stat (Grade-Adjusted Pace & elevation gain/km).
 * - Commute Trends route detail sheet with times-over-weeks Canvas line chart, Best/Worst/Average,
 *   "Today vs your average", and Ghost link to the personal-best walk on that route.
 * - Direct button to open the Weekly Report & Monthly Recap screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    container: AppContainer,
    onOpenWeeklyReport: () -> Unit = {},
    onOpenWalkDetail: (Long) -> Unit = {},
) {
    val tokens = LocalWtColors.current
    val rawWalks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())
    val stepDays by container.stepRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val units = settings.units

    // Exclude suspect walks from records, commute trends, and streaks
    val cleanAllWalks = remember(rawWalks) { rawWalks.filter { !it.isSuspect } }
    var period by rememberSaveable { mutableStateOf(StatsPeriod.WEEK) }
    var modeFilter by rememberSaveable { mutableStateOf(ActivityModeFilter.ALL) }
    val walks = remember(cleanAllWalks, modeFilter) { RunStatsRules.filterWalks(cleanAllWalks, modeFilter) }
    val outdoorWalks = remember(cleanAllWalks) { TreadmillStatsRules.outdoorOnlyForRecordsAndTrends(cleanAllWalks) }
    val walkOnlyRecords = remember(cleanAllWalks) { RunStatsRules.walkOnlyForWalkRecords(cleanAllWalks) }
    val treadmillRecords = remember(cleanAllWalks) { TreadmillStatsRules.treadmillRecords(cleanAllWalks) }
    val runRecords = remember(cleanAllWalks) { RunStatsRules.runRecords(cleanAllWalks) }

    var showStepsBars by rememberSaveable { mutableStateOf(false) }
    var selectedBarIndex by remember(period) { mutableIntStateOf(-1) }
    var selectedCommuteRoute by remember { mutableStateOf<RouteBreakdown?>(null) }

    val nowMs = System.currentTimeMillis()
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()

    val periodWalks = remember(walks, period, nowMs) {
        val d = period.days
        if (d == null) walks
        else walks.filter { nowMs - it.startTime <= d.toLong() * 24L * 3600L * 1000L }
    }

    val periodSteps = remember(stepDays, period, today) {
        val d = period.days
        if (d == null) stepDays.sumOf { it.steps }
        else {
            val cutoff = today.minusDays((d - 1).toLong())
            stepDays.filter { runCatching { !LocalDate.parse(it.date).isBefore(cutoff) }.getOrDefault(false) }
                .sumOf { it.steps }
        }
    }

    // Outdoor-only records (treadmill excluded from outdoor distance records and route trends)
    val longestWalkByDistance: Walk? = remember(outdoorWalks) { outdoorWalks.maxByOrNull { it.distanceM } }
    val longestWalkByTime: Walk? = remember(outdoorWalks) { outdoorWalks.maxByOrNull { it.movingTimeS } }
    // Walk-only fastest walk record (excludes RUN, MIXED, treadmill, and suspect)
    val fastestWalk: Walk? = remember(walkOnlyRecords) {
        walkOnlyRecords.filter { it.distanceM >= FASTEST_WALK_MIN_DISTANCE_M && it.movingTimeS > 0 }
            .maxByOrNull { it.avgSpeed }
    }
    val bestStepDay: StepDay? = remember(stepDays) { stepDays.maxByOrNull { it.steps } }
    val bestDistanceDay: Pair<LocalDate, Double>? = remember(outdoorWalks, zone) {
        outdoorWalks.groupBy { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
            .mapValues { (_, list) -> list.sumOf { it.distanceM } }
            .maxByOrNull { it.value }
            ?.toPair()
    }

    val streakResult = remember(stepDays, cleanAllWalks, settings) {
        GraceDayStreakCalculator.evaluate(
            today = today,
            stepDays = stepDays,
            walks = cleanAllWalks,
            stepGoal = settings.stepGoal,
            minGoalPct = settings.streakMinGoalPct,
            minWalkDistanceM = settings.streakMinWalkDistanceM.toDouble(),
        )
    }

    // v5 Part 3 (1): Stats by Tag (count, avg time, avg speed)
    val tagStats: List<TagStatRow> = remember(walks) {
        val valid = walks.filter { it.distanceM >= 30.0 && it.movingTimeS > 0 }
        val allTags = (WalkTags.PRESET_TAGS + valid.flatMap { it.tagList }).distinct()
        allTags.mapNotNull { tag ->
            val matching = valid.filter { it.hasTag(tag) }
            if (matching.isEmpty()) return@mapNotNull null
            val avgTime = matching.map { it.movingTimeS }.average().roundToLong()
            val totalM = matching.sumOf { it.distanceM }
            val totalS = matching.sumOf { it.movingTimeS }.coerceAtLeast(1L)
            TagStatRow(
                tag = tag,
                count = matching.size,
                avgTimeS = avgTime,
                avgSpeedMps = totalM / totalS,
            )
        }
    }

    val avgBatteryPctPerHour: Double? = remember(walks) {
        val valid = walks.mapNotNull { w ->
            val used = w.batteryUsedPct ?: return@mapNotNull null
            val durH = w.totalDurationS / 3600.0
            if (durH >= 0.05) used to durH else null
        }
        val totalHours = valid.sumOf { it.second }
        if (totalHours > 0.05) valid.sumOf { it.first } / totalHours else null
    }

    val buckets: List<BarBucket> = remember(walks, stepDays, period, today, zone) {
        buildBarBuckets(walks, stepDays, period, today, zone)
    }

    val speedTrend30d: List<Float> = remember(walks, units, nowMs) {
        walks.filter {
            nowMs - it.startTime <= 30L * 24 * 3600 * 1000 &&
                it.distanceM >= FASTEST_WALK_MIN_DISTANCE_M &&
                it.avgSpeed > 0.0
        }.sortedBy { it.startTime }
            .map { (if (units == Units.METRIC) it.avgSpeed * 3.6 else it.avgSpeed * 2.23694).toFloat() }
    }

    // v5 Part 3 (2 & 7): Commute Trends & Hilliest Route (excluding suspect and treadmill walks)
    val routeBreakdowns: List<RouteBreakdown> = remember(outdoorWalks, today, zone) {
        outdoorWalks.filter { !it.label.isNullOrBlank() && it.movingTimeS > 0 && it.distanceM >= 50.0 }
            .groupBy { it.label!!.trim() }
            .map { (label, list) ->
                val ordered = list.sortedBy { it.startTime }
                val last5 = ordered.takeLast(5)
                val trend = if (last5.size >= 2) {
                    val firstHalfAvg = last5.take(last5.size / 2).map { it.movingTimeS }.average()
                    val secondHalfAvg = last5.takeLast(last5.size / 2).map { it.movingTimeS }.average()
                    val diffPct = if (firstHalfAvg > 0) ((secondHalfAvg - firstHalfAvg) / firstHalfAvg) * 100.0 else 0.0
                    when {
                        diffPct <= -3.0 -> "Improving (last ${last5.size})"
                        diffPct >= 3.0 -> "Slowing (last ${last5.size})"
                        else -> "Steady (last ${last5.size})"
                    }
                } else {
                    "Need 2+ walks for trend"
                }
                val bestWalk = ordered.minBy { it.movingTimeS }
                val todayWalk = ordered.lastOrNull {
                    Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() == today
                }
                RouteBreakdown(
                    label = label,
                    count = list.size,
                    avgMovingS = list.map { it.movingTimeS }.average().roundToLong(),
                    bestMovingS = bestWalk.movingTimeS,
                    worstMovingS = ordered.maxOf { it.movingTimeS },
                    bestWalkId = bestWalk.id,
                    latestWalkOnTodayS = todayWalk?.movingTimeS,
                    avgDistanceM = list.map { it.distanceM }.average(),
                    avgElevationGainM = list.map { it.elevationGainM }.average(),
                    timesOverWeeksS = ordered.map { it.movingTimeS },
                    trendText = trend,
                )
            }
            .sortedByDescending { it.count }
    }

    val hilliestRoute: RouteBreakdown? = remember(routeBreakdowns) {
        routeBreakdowns
            .filter { it.avgDistanceM >= 100.0 && it.avgElevationGainM > 0.0 }
            .maxByOrNull { it.avgElevationGainM / (it.avgDistanceM / 1000.0) }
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
            title = "Stats",
            subtitle = "Records, tags, commute trends & weekly recap",
            trailing = {
                ClayButton(
                    text = "Recap & Report",
                    height = 42.dp,
                    onClick = onOpenWeeklyReport,
                )
            },
        )

        // Period Segmented Control (Week / Month / Year / All)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
        ) {
            StatsPeriod.entries.forEach { p ->
                Chip(
                    label = p.label,
                    selected = period == p,
                    onClick = { period = p },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // v5 Part 5 (8): Activity / Mode Filter (All / Walk / Run / Treadmill)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8),
        ) {
            ActivityModeFilter.entries.forEach { mf ->
                Chip(
                    label = mf.label,
                    selected = modeFilter == mf,
                    onClick = { modeFilter = mf },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Period Summary ClayCard
        val totalPeriodDist = periodWalks.sumOf { it.distanceM }
        val totalPeriodTime = periodWalks.sumOf { it.movingTimeS }
        val periodAvgSpeed = if (totalPeriodTime > 0) totalPeriodDist / totalPeriodTime else 0.0
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "${period.label} Summary", trailing = "${periodWalks.size} walks")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    GlowText(Formatters.distance(totalPeriodDist, units), style = WtType.Headline.copy(fontWeight = FontWeight.Bold))
                    Text("Distance", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    GlowText(Formatters.speed(periodAvgSpeed, units), style = WtType.Headline.copy(fontWeight = FontWeight.Bold), glowColor = tokens.speedBlue)
                    Text("Avg speed", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    GlowText(String.format(Locale.getDefault(), "%,d", periodSteps), style = WtType.Headline.copy(fontWeight = FontWeight.Bold))
                    Text("Steps", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }
        }

        // Interactive Canvas Bar Chart with tapped-bar tooltip
        ClayCard(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("${period.label} Chart", style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(
                        label = "Distance",
                        selected = !showStepsBars,
                        onClick = { showStepsBars = false },
                    )
                    Chip(
                        label = "Steps",
                        selected = showStepsBars,
                        onClick = { showStepsBars = true },
                    )
                }
            }

            val selectedBucket = buckets.getOrNull(selectedBarIndex) ?: buckets.lastOrNull()
            if (selectedBucket != null) {
                val valStr = if (showStepsBars) {
                    "${String.format(Locale.getDefault(), "%,d", selectedBucket.steps)} steps"
                } else {
                    Formatters.distance(selectedBucket.distanceM, units)
                }
                Text(
                    text = "${selectedBucket.tooltipTitle}: $valStr (tap any bar)",
                    style = WtType.Label,
                    color = tokens.primary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = WtSpacing.s4, bottom = WtSpacing.s8),
                )
            }

            val barValues = buckets.map { b ->
                if (showStepsBars) b.steps.toFloat() else b.distanceM.toFloat()
            }
            InteractiveBarChart(
                values = barValues,
                labels = buckets.map { it.label },
                selectedIndex = if (selectedBarIndex in buckets.indices) selectedBarIndex else buckets.lastIndex,
                barColor = tokens.primary,
                highlightColor = tokens.speedBlue,
                onSelectBar = { idx -> selectedBarIndex = idx },
            )
        }

        // 2x2 Records Grid + Hilliest Route
        SectionHeader(title = "Personal Bests")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
            StatTile(
                icon = WtIcons.Walk,
                value = longestWalkByDistance?.let { Formatters.distance(it.distanceM, units) } ?: "--",
                unit = "",
                label = "Longest walk",
                accent = tokens.primary,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Speed,
                value = fastestWalk?.let { Formatters.speedValue(it.avgSpeed, units) } ?: "--",
                unit = fastestWalk?.let { Formatters.speedUnit(units) } ?: "",
                label = "Fastest (>=50 m)",
                accent = tokens.speedBlue,
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
            StatTile(
                icon = WtIcons.Flame,
                value = bestStepDay?.let { String.format(Locale.getDefault(), "%,d", it.steps) } ?: "--",
                unit = "steps",
                label = bestStepDay?.let { "Best day (${it.date})" } ?: "Best step day",
                accent = tokens.caloriesOrange,
                modifier = Modifier.weight(1f),
            )
            StatTile(
                icon = WtIcons.Elevation,
                value = hilliestRoute?.let { "+${it.avgElevationGainM.toInt()} m" }
                    ?: (longestWalkByTime?.let { Formatters.duration(it.movingTimeS) } ?: "--"),
                unit = "",
                label = hilliestRoute?.let { "Hilliest: ${it.label}" }
                    ?: (bestDistanceDay?.let { "Best dist: ${Formatters.distance(it.second, units)}" } ?: "Longest time"),
                accent = tokens.elevationViolet,
                modifier = Modifier.weight(1f),
            )
        }

        // v5 Part 5 (8): Separate Run Personal Bests (1 km, 1 mi, 5 km, 10 km, longest run, fastest avg run)
        if (runRecords.longestRunWalk != null || modeFilter == ActivityModeFilter.RUN) {
            SectionHeader(title = "Run Personal Bests")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                StatTile(
                    icon = WtIcons.Speed,
                    value = runRecords.best1kS?.let { Formatters.duration(it) } ?: "--",
                    unit = "",
                    label = "Best 1 km",
                    accent = tokens.speedBlue,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Speed,
                    value = runRecords.best1MiS?.let { Formatters.duration(it) } ?: "--",
                    unit = "",
                    label = "Best 1 mi",
                    accent = tokens.speedBlue,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Speed,
                    value = runRecords.best5kS?.let { Formatters.duration(it) } ?: "--",
                    unit = "",
                    label = "Best 5 km",
                    accent = tokens.primary,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                StatTile(
                    icon = WtIcons.Speed,
                    value = runRecords.best10kS?.let { Formatters.duration(it) } ?: "--",
                    unit = "",
                    label = "Best 10 km",
                    accent = tokens.primary,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Walk,
                    value = runRecords.longestRunWalk?.let {
                        val d = if (it.runDistanceM > 0.0) it.runDistanceM else it.distanceM
                        Formatters.distance(d, units)
                    } ?: "--",
                    unit = "",
                    label = "Longest run",
                    accent = tokens.caloriesOrange,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Speed,
                    value = runRecords.fastestAvgRunWalk?.let { Formatters.pace(it.avgSpeed, units) } ?: "--",
                    unit = "",
                    label = "Fastest avg",
                    accent = tokens.elevationViolet,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // v5 Part 4 (8): Separate Treadmill Personal Bests (Longest time, Most steps, Best avg speed)
        if (treadmillRecords.longestTimeWalk != null || modeFilter == ActivityModeFilter.TREADMILL) {
            SectionHeader(title = "Treadmill Personal Bests")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                StatTile(
                    icon = WtIcons.Walk,
                    value = treadmillRecords.longestTimeWalk?.let { Formatters.duration(it.movingTimeS) } ?: "--",
                    unit = "",
                    label = "Longest time",
                    accent = tokens.caloriesOrange,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Walk,
                    value = treadmillRecords.mostStepsWalk?.let { String.format(Locale.getDefault(), "%,d", it.steps) } ?: "--",
                    unit = "steps",
                    label = "Most steps",
                    accent = tokens.primary,
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    icon = WtIcons.Speed,
                    value = treadmillRecords.bestAvgSpeedWalk?.let { Formatters.speedValue(it.avgSpeed, units) } ?: "--",
                    unit = treadmillRecords.bestAvgSpeedWalk?.let { Formatters.speedUnit(units) } ?: "",
                    label = "Best avg speed",
                    accent = tokens.speedBlue,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Streaks & Grace Day ClayCard
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(
                title = "Streak with Grace Day",
                trailing = avgBatteryPctPerHour?.let { String.format(Locale.US, "🔋 %.1f %%/hr", it) },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    GlowText(
                        text = "${streakResult.currentStreakDays} days",
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                        color = tokens.primary,
                    )
                    Text(
                        text = if (streakResult.graceUsedThisWeek) "Current streak (grace used)" else "Current streak",
                        style = WtType.Label,
                        color = tokens.onSurfaceMuted,
                    )
                }
                Column {
                    Text("${streakResult.bestStreakDays} days", style = WtType.Headline, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                    Text("Best streak", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }
        }

        // v5 Part 3 (1): Stats by Tag
        if (tagStats.isNotEmpty()) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Stats by Tag")
                tagStats.forEach { ts ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "#${ts.tag} (${ts.count} walks)",
                            style = WtType.BodyBold,
                            color = tokens.onBackground,
                        )
                        Text(
                            text = "avg ${Formatters.duration(ts.avgTimeS)} · ${Formatters.speed(ts.avgSpeedMps, units)}",
                            style = WtType.Body,
                            color = tokens.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }

        // 30-day Avg Speed Trend Line ClayCard
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(title = "30-Day Avg Speed Trend (${Formatters.speedUnit(units)})")
            if (speedTrend30d.size < 2) {
                Text("Record at least 2 walks (>= 50 m) to see your speed trend.", style = WtType.Body, color = tokens.onSurfaceMuted)
            } else {
                TrendLineChart(values = speedTrend30d, lineColor = tokens.speedBlue)
            }
        }

        // v5 Part 3 (2): Commute Trends (clickable to open Route Detail sheet)
        if (routeBreakdowns.isNotEmpty()) {
            ClayCard(Modifier.fillMaxWidth()) {
                SectionHeader(title = "Commute Trends (Tap route for chart)")
                routeBreakdowns.forEach { rb ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedCommuteRoute = rb }
                            .padding(vertical = 8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                text = rb.label,
                                style = WtType.BodyBold,
                                color = tokens.onBackground,
                            )
                            Text(
                                text = "${rb.count}× · avg ${Formatters.distance(rb.avgDistanceM, units)}  ›",
                                style = WtType.Label,
                                color = tokens.primary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        val todayVsAvg = rb.latestWalkOnTodayS?.let { todayS ->
                            " · Today vs avg: ${GhostCodec.formatDelta(rb.avgMovingS - todayS)}"
                        }.orEmpty()
                        Text(
                            text = "Best: ${Formatters.duration(rb.bestMovingS)} · Avg: ${Formatters.duration(rb.avgMovingS)} · Worst: ${Formatters.duration(rb.worstMovingS)}$todayVsAvg",
                            style = WtType.Label,
                            color = tokens.onSurfaceMuted,
                        )
                    }
                }
            }
        }
    }

    // v5 Part 3 (2): Dedicated Commute Route Detail Sheet
    selectedCommuteRoute?.let { route ->
        ModalBottomSheet(
            onDismissRequest = { selectedCommuteRoute = null },
            containerColor = tokens.clayTop,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = WtSpacing.s20, vertical = WtSpacing.s12)
                    .padding(bottom = WtSpacing.s24),
                verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
            ) {
                Text(
                    text = route.label,
                    style = WtType.Headline,
                    color = tokens.onBackground,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "${route.count} walks · avg ${Formatters.distance(route.avgDistanceM, units)} · ${route.trendText}",
                    style = WtType.Label,
                    color = tokens.primary,
                    fontWeight = FontWeight.Bold,
                )

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Column {
                        Text(Formatters.duration(route.bestMovingS), style = WtType.Title, color = tokens.primary, fontWeight = FontWeight.Bold)
                        Text("Best time", style = WtType.Label, color = tokens.onSurfaceMuted)
                    }
                    Column {
                        Text(Formatters.duration(route.avgMovingS), style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                        Text("Average", style = WtType.Label, color = tokens.onSurfaceMuted)
                    }
                    Column {
                        Text(Formatters.duration(route.worstMovingS), style = WtType.Title, color = tokens.caloriesOrange, fontWeight = FontWeight.Bold)
                        Text("Worst time", style = WtType.Label, color = tokens.onSurfaceMuted)
                    }
                }

                val todayS = route.latestWalkOnTodayS
                Text(
                    text = if (todayS != null) {
                        "Today vs your average: ${Formatters.duration(todayS)} (${GhostCodec.formatDelta(route.avgMovingS - todayS)})"
                    } else {
                        "Today vs your average: Not walked today (target avg ${Formatters.duration(route.avgMovingS)})"
                    },
                    style = WtType.BodyBold,
                    color = tokens.onBackground,
                )

                if (route.timesOverWeeksS.size >= 2) {
                    Text("Times over weeks (minutes)", style = WtType.Label, color = tokens.onSurfaceMuted)
                    TrendLineChart(
                        values = route.timesOverWeeksS.map { (it / 60.0).toFloat() },
                        lineColor = tokens.primary,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s12)) {
                    ClayButton(
                        text = "Open Ghost (Best Walk)",
                        onClick = {
                            val bestId = route.bestWalkId
                            selectedCommuteRoute = null
                            onOpenWalkDetail(bestId)
                        },
                        variant = ClayButtonVariant.PRIMARY,
                        modifier = Modifier.weight(1f),
                    )
                    ClayButton(
                        text = "Close",
                        onClick = { selectedCommuteRoute = null },
                        variant = ClayButtonVariant.SECONDARY,
                        modifier = Modifier.weight(0.6f),
                    )
                }
            }
        }
    }
}

@Composable
private fun InteractiveBarChart(
    values: List<Float>,
    labels: List<String>,
    selectedIndex: Int,
    barColor: Color,
    highlightColor: Color,
    onSelectBar: (Int) -> Unit,
) {
    val tokens = LocalWtColors.current
    val maxV = (values.maxOrNull() ?: 1f).coerceAtLeast(1f)
    Column {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp)
                .pointerInput(values.size) {
                    detectTapGestures { offset ->
                        if (values.isNotEmpty() && size.width > 0) {
                            val idx = ((offset.x / size.width) * values.size).toInt().coerceIn(0, values.lastIndex)
                            onSelectBar(idx)
                        }
                    }
                },
        ) {
            val count = values.size.coerceAtLeast(1)
            val slotW = size.width / count
            val barW = slotW * 0.58f
            values.forEachIndexed { idx, v ->
                val frac = (v / maxV).coerceIn(0.05f, 1f)
                val barH = frac * (size.height - 8.dp.toPx())
                val x = idx * slotW + (slotW - barW) / 2f
                val y = size.height - barH
                drawRoundRect(
                    color = if (idx == selectedIndex) highlightColor else barColor,
                    topLeft = Offset(x, y),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            labels.forEachIndexed { idx, l ->
                Text(
                    text = l,
                    style = WtType.Label,
                    color = if (idx == selectedIndex) highlightColor else tokens.onSurfaceMuted,
                    fontWeight = if (idx == selectedIndex) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
private fun TrendLineChart(
    values: List<Float>,
    lineColor: Color,
) {
    val minV = values.minOrNull() ?: 0f
    val maxV = values.maxOrNull() ?: 1f
    val span = (maxV - minV).coerceAtLeast(0.5f)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(110.dp),
    ) {
        val path = Path()
        values.forEachIndexed { i, v ->
            val x = (i.toFloat() / (values.size - 1)) * size.width
            val y = (1f - ((v - minV) / span)) * (size.height - 12.dp.toPx()) + 6.dp.toPx()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            drawCircle(color = lineColor, radius = 3.dp.toPx(), center = Offset(x, y))
        }
        drawPath(path, color = lineColor, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
    }
}

private fun buildBarBuckets(
    walks: List<Walk>,
    stepDays: List<StepDay>,
    period: StatsPeriod,
    today: LocalDate,
    zone: ZoneId,
): List<BarBucket> {
    val stepsByDate = stepDays.associate { it.date to it.steps }
    val distByDate = walks.groupBy { Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate() }
        .mapValues { (_, list) -> list.sumOf { it.distanceM } }
    val dateFmt = DateTimeFormatter.ofPattern("d MMM")

    return when (period) {
        StatsPeriod.WEEK -> {
            (6 downTo 0).map { offset ->
                val d = today.minusDays(offset.toLong())
                BarBucket(
                    label = d.dayOfWeek.name.take(2),
                    tooltipTitle = dateFmt.format(d),
                    distanceM = distByDate[d] ?: 0.0,
                    steps = stepsByDate[d.toString()] ?: 0L,
                )
            }
        }
        StatsPeriod.MONTH -> {
            (9 downTo 0).map { bucket ->
                val startD = today.minusDays((bucket * 3 + 2).toLong())
                val endD = today.minusDays((bucket * 3).toLong())
                var dist = 0.0
                var st = 0L
                var cur = startD
                while (!cur.isAfter(endD)) {
                    dist += distByDate[cur] ?: 0.0
                    st += stepsByDate[cur.toString()] ?: 0L
                    cur = cur.plusDays(1)
                }
                BarBucket(
                    label = "${endD.dayOfMonth}",
                    tooltipTitle = "${dateFmt.format(startD)}–${dateFmt.format(endD)}",
                    distanceM = dist,
                    steps = st,
                )
            }
        }
        StatsPeriod.YEAR, StatsPeriod.ALL -> {
            (11 downTo 0).map { mOffset ->
                val ym = java.time.YearMonth.from(today).minusMonths(mOffset.toLong())
                var dist = 0.0
                var st = 0L
                for (day in 1..ym.lengthOfMonth()) {
                    val d = ym.atDay(day)
                    dist += distByDate[d] ?: 0.0
                    st += stepsByDate[d.toString()] ?: 0L
                }
                BarBucket(
                    label = ym.month.name.take(1),
                    tooltipTitle = "${ym.month.name.take(3)} ${ym.year}",
                    distanceM = dist,
                    steps = st,
                )
            }
        }
    }
}
