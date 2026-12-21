package com.you.walkingtracker.ui.stats

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.db.WalkTags
import com.you.walkingtracker.tracking.GraceDayStreakCalculator
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayButtonVariant
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.GlowText
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.SectionHeader
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/**
 * v5 Part 3 (4): Weekly Report & Monthly Recap Screen.
 * - Opened from the Sunday 20:00 Weekly Report notification, Stats screen, or More screen.
 * - Weekly Report: Steps-per-day bar chart, total distance, longest walk, best pace, streak,
 *   tag breakdown, and "vs last week" comparison.
 * - Monthly Recap Card: Renders a high-contrast dark-glow recap poster into a [Bitmap] and saves
 *   it to `MediaStore.Images.Media` (`Pictures/WalkingTracker`) completely offline.
 */
@Composable
fun ReportRecapScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tokens = LocalWtColors.current
    val scope = rememberCoroutineScope()
    val rawWalks by container.walkRepository.observeAllWalks().collectAsStateWithLifecycle(initialValue = emptyList())
    val stepDays by container.stepRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())
    val units = settings.units

    val walks = remember(rawWalks) { rawWalks.filter { !it.isSuspect } }
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    val nowMs = System.currentTimeMillis()
    val weekMs = 7L * 24L * 3600L * 1000L

    val thisWeekWalks = remember(walks, nowMs) {
        walks.filter { nowMs - it.startTime <= weekMs && it.distanceM >= 30.0 }
    }
    val lastWeekWalks = remember(walks, nowMs) {
        walks.filter { val age = nowMs - it.startTime; age in (weekMs + 1)..(2 * weekMs) && it.distanceM >= 30.0 }
    }

    val stepsByDate = remember(stepDays) { stepDays.associate { it.date to it.steps } }
    val last7StepBars = remember(stepsByDate, today) {
        (6 downTo 0).map { offset ->
            val d = today.minusDays(offset.toLong())
            d.dayOfWeek.name.take(2) to (stepsByDate[d.toString()] ?: 0L)
        }
    }

    val thisWeekSteps = remember(last7StepBars) { last7StepBars.sumOf { it.second } }
    val thisWeekDistM = remember(thisWeekWalks) { thisWeekWalks.sumOf { it.distanceM } }
    val lastWeekDistM = remember(lastWeekWalks) { lastWeekWalks.sumOf { it.distanceM } }
    val vsLastWeekDeltaM = thisWeekDistM - lastWeekDistM

    val longestWeekWalk = remember(thisWeekWalks) { thisWeekWalks.maxByOrNull { it.distanceM } }
    val bestPaceWeekWalk = remember(thisWeekWalks) {
        thisWeekWalks.filter { it.distanceM >= 50.0 && it.movingTimeS > 0 }.maxByOrNull { it.avgSpeed }
    }

    val streak = remember(stepDays, walks, settings) {
        GraceDayStreakCalculator.evaluate(
            today = today,
            stepDays = stepDays,
            walks = walks,
            stepGoal = settings.stepGoal,
            minGoalPct = settings.streakMinGoalPct,
            minWalkDistanceM = settings.streakMinWalkDistanceM.toDouble(),
        )
    }

    val weeklyTagCounts: List<Pair<String, Int>> = remember(thisWeekWalks) {
        WalkTags.PRESET_TAGS.mapNotNull { tag: String ->
            val c = thisWeekWalks.count { it.hasTag(tag) }
            if (c > 0) Pair(tag, c) else null
        }
    }

    // Monthly Recap data (current YearMonth)
    val currentYm = remember { YearMonth.from(today) }
    val monthWalks = remember(walks, currentYm, zone) {
        walks.filter {
            val d = Instant.ofEpochMilli(it.startTime).atZone(zone).toLocalDate()
            YearMonth.from(d) == currentYm && it.distanceM >= 30.0
        }
    }
    val monthSteps = remember(stepDays, currentYm) {
        stepDays.filter {
            runCatching { YearMonth.from(LocalDate.parse(it.date)) == currentYm }.getOrDefault(false)
        }.sumOf { it.steps }
    }
    val monthDistM = remember(monthWalks) { monthWalks.sumOf { it.distanceM } }
    val monthMovingS = remember(monthWalks) { monthWalks.sumOf { it.movingTimeS } }
    val monthCalories = remember(monthWalks) { monthWalks.sumOf { it.caloriesActive }.toInt() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(
            title = "Weekly Report & Recap",
            subtitle = "7-day breakdown & offline monthly recap card",
            onBack = onBack,
        )

        // Weekly Report Card
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(
                title = "This Week's Report",
                trailing = "${thisWeekWalks.size} walks",
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    GlowText(
                        text = Formatters.distance(thisWeekDistM, units),
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                        color = tokens.onBackground,
                    )
                    Text("Total distance", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    GlowText(
                        text = String.format(Locale.getDefault(), "%,d", thisWeekSteps),
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                        color = tokens.onBackground,
                    )
                    Text("7-day steps", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    GlowText(
                        text = "${streak.currentStreakDays}d",
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                        color = tokens.primary,
                    )
                    Text("Active streak", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }

            Spacer(Modifier.height(WtSpacing.s12))
            val sign = if (vsLastWeekDeltaM >= 0) "+" else "-"
            Text(
                text = "Vs last week: $sign${Formatters.distance(kotlin.math.abs(vsLastWeekDeltaM), units)} " +
                    "(last week: ${Formatters.distance(lastWeekDistM, units)})",
                style = WtType.BodyBold,
                color = if (vsLastWeekDeltaM >= 0) tokens.primary else tokens.caloriesOrange,
            )

            Spacer(Modifier.height(WtSpacing.s12))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(
                        text = longestWeekWalk?.let { Formatters.distance(it.distanceM, units) } ?: "--",
                        style = WtType.Title,
                        color = tokens.onBackground,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("Longest walk", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    Text(
                        text = bestPaceWeekWalk?.let { Formatters.pace(it.avgSpeed, units) } ?: "--",
                        style = WtType.Title,
                        color = tokens.speedBlue,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("Best pace", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    Text(
                        text = if (weeklyTagCounts.isEmpty()) "No tags"
                        else weeklyTagCounts.joinToString(" · ") { "#${it.first}: ${it.second}" },
                        style = WtType.Label,
                        color = tokens.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text("Tag breakdown", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }

            Spacer(Modifier.height(WtSpacing.s16))
            Text("Steps per day (Last 7 days)", style = WtType.Label, color = tokens.onSurfaceMuted)
            Spacer(Modifier.height(WtSpacing.s8))
            val maxSteps = (last7StepBars.maxOfOrNull { it.second } ?: 1L).coerceAtLeast(1L)
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(110.dp),
            ) {
                val count = last7StepBars.size
                val slotW = size.width / count
                val barW = slotW * 0.56f
                last7StepBars.forEachIndexed { idx, (_, st) ->
                    val frac = (st.toFloat() / maxSteps.toFloat()).coerceIn(0.06f, 1f)
                    val barH = frac * (size.height - 6.dp.toPx())
                    val x = idx * slotW + (slotW - barW) / 2f
                    val y = size.height - barH
                    drawRoundRect(
                        color = if (st >= settings.stepGoal) tokens.primary else tokens.speedBlue,
                        topLeft = Offset(x, y),
                        size = Size(barW, barH),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
                last7StepBars.forEach { (lbl, _) ->
                    Text(lbl, style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }
        }

        // Monthly Recap Card + Save to Pictures button
        val monthDisplayTitle = remember(currentYm) {
            val raw = currentYm.month.name.lowercase(Locale.US)
            "${raw.take(1).uppercase(Locale.US)}${raw.drop(1)} ${currentYm.year}"
        }
        ClayCard(Modifier.fillMaxWidth()) {
            SectionHeader(
                title = "$monthDisplayTitle Recap",
                trailing = "${monthWalks.size} walks",
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    GlowText(
                        text = Formatters.distance(monthDistM, units),
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                    )
                    Text("Monthly distance", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    GlowText(
                        text = String.format(Locale.getDefault(), "%,d", monthSteps),
                        style = WtType.Headline.copy(fontWeight = FontWeight.Bold),
                    )
                    Text("Monthly steps", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }
            Spacer(Modifier.height(WtSpacing.s12))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column {
                    Text(Formatters.duration(monthMovingS), style = WtType.Title, color = tokens.onBackground, fontWeight = FontWeight.Bold)
                    Text("Moving time", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    Text("$monthCalories kcal", style = WtType.Title, color = tokens.caloriesOrange, fontWeight = FontWeight.Bold)
                    Text("Active calories", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
                Column {
                    Text("${streak.bestStreakDays} days", style = WtType.Title, color = tokens.primary, fontWeight = FontWeight.Bold)
                    Text("Best streak", style = WtType.Label, color = tokens.onSurfaceMuted)
                }
            }
            Spacer(Modifier.height(WtSpacing.s16))
            ClayButton(
                text = "Save Monthly Recap Image",
                icon = WtIcons.StatsFilled,
                variant = ClayButtonVariant.PRIMARY,
                onClick = {
                    scope.launch {
                        val saved = saveMonthlyRecapBitmapToPictures(
                            context = context,
                            monthTitle = "${currentYm.month.name} ${currentYm.year}",
                            distanceStr = Formatters.distance(monthDistM, units),
                            stepsStr = String.format(Locale.getDefault(), "%,d", monthSteps),
                            walksCount = monthWalks.size,
                            movingTimeStr = Formatters.duration(monthMovingS),
                            caloriesStr = "$monthCalories kcal",
                            streakStr = "${streak.currentStreakDays} days (best ${streak.bestStreakDays}d)",
                        )
                        Toast.makeText(
                            context,
                            if (saved != null) "Saved recap card to Pictures/WalkingTracker/$saved" else "Failed to save image",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private suspend fun saveMonthlyRecapBitmapToPictures(
    context: Context,
    monthTitle: String,
    distanceStr: String,
    stepsStr: String,
    walksCount: Int,
    movingTimeStr: String,
    caloriesStr: String,
    streakStr: String,
): String? = withContext(Dispatchers.IO) {
    runCatching {
        val w = 1080
        val h = 1350
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                0f,
                0f,
                h.toFloat(),
                AndroidColor.parseColor("#14171A"),
                AndroidColor.parseColor("#0D1012"),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), bgPaint)

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#23292E")
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#5BD19A")
            style = Paint.Style.STROKE
            strokeWidth = 4f
        }
        val cardRect = RectF(64f, 80f, w - 64f, h - 80f)
        canvas.drawRoundRect(cardRect, 56f, 56f, cardPaint)
        canvas.drawRoundRect(cardRect, 56f, 56f, borderPaint)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#5BD19A")
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 68f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val heroValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 96f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(24f, 0f, 0f, AndroidColor.parseColor("#665BD19A"))
        }
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#C9D1D9")
            textSize = 36f
        }
        val statValPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 54f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }

        canvas.drawText("WALKINGTRACKER · OFFLINE RECAP", 120f, 180f, titlePaint)
        canvas.drawText(monthTitle, 120f, 270f, headerPaint)

        canvas.drawText(distanceStr, 120f, 440f, heroValPaint)
        canvas.drawText("Total Distance Walked", 120f, 495f, labelPaint)

        canvas.drawText(stepsStr, 120f, 660f, heroValPaint)
        canvas.drawText("Total Steps", 120f, 715f, labelPaint)

        canvas.drawText("$walksCount walks", 120f, 880f, statValPaint)
        canvas.drawText("Completed Walks", 120f, 930f, labelPaint)

        canvas.drawText(movingTimeStr, 560f, 880f, statValPaint)
        canvas.drawText("Active Moving Time", 560f, 930f, labelPaint)

        canvas.drawText(caloriesStr, 120f, 1080f, statValPaint)
        canvas.drawText("Active Calories", 120f, 1130f, labelPaint)

        canvas.drawText(streakStr, 560f, 1080f, statValPaint)
        canvas.drawText("Streak", 560f, 1130f, labelPaint)

        val fileName = "walkingtracker_recap_${monthTitle.lowercase().replace(' ', '_')}_${System.currentTimeMillis() / 1000}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/WalkingTracker")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
        resolver.openOutputStream(uri)?.use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        bmp.recycle()
        fileName
    }.getOrNull()
}
