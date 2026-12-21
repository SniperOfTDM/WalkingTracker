package com.you.walkingtracker.worker

import android.content.Context
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.you.walkingtracker.WalkingTrackerApp
import com.you.walkingtracker.tracking.StepGoalNudgeCalculator
import com.you.walkingtracker.tracking.TrackingNotifications
import com.you.walkingtracker.util.BackupManager
import com.you.walkingtracker.util.Formatters
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.flow.first
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Task 6: WorkManager backfill that computes Douglas-Peucker simplified `RouteGeometry` rows
 * for any existing walks saved before v3 Part A.
 */
class RouteGeometryBackfillWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        app.container.walkRepository.backfillMissingRouteGeometries()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "route_geometry_backfill"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<RouteGeometryBackfillWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.KEEP,
                req,
            )
        }
    }
}

/**
 * Resumable WorkManager backfill that runs [MapMatcher] over old walks once `ways.sqlite`
 * or an offline `.pmtiles` map is imported, populating `CoveredSegment` and `RouteFingerprint`.
 */
class CoverageBackfillWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val graph = app.container.streetGraphProvider
        app.container.waysFileManager.refresh()
        if (!graph.isAvailable) return Result.success()

        val allWalks = app.container.walkRepository.getAllWalks()
        val places = app.container.placeRepository.getAll()
        app.container.coverageRepository.backfillWalks(
            walks = allWalks,
            pointsLoader = { id -> app.container.walkRepository.points(id) },
            graph = graph,
            dormantPlaces = places,
        )
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "coverage_backfill"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<CoverageBackfillWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req,
            )
        }
    }
}

/**
 * Task 7: Optional daily summary notification worker (default off, default 21:00, offline):
 * posts today's steps, distance, and % of goal.
 */
class DailySummaryWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val settings = app.container.settings.current()
        if (!settings.dailySummaryEnabled) return Result.success()

        val today = LocalDate.now()
        val stepDay = app.container.stepRepository.observe(today).first()
        val walks = app.container.walkRepository.observeWalksOn(today).first()
        val steps = stepDay?.steps ?: 0L
        val distM = walks.sumOf { it.distanceM }
        val pct = ((steps * 100L) / settings.stepGoal.coerceAtLeast(1)).toInt()

        val title = "Daily Walk Summary ($pct% of goal)"
        val body = "${String.format(Locale.getDefault(), "%,d", steps)} steps · ${Formatters.distance(distM, settings.units)}"
        TrackingNotifications(applicationContext).postDailySummary(title, body)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "daily_summary_notification"

        fun scheduleOrCancel(context: Context, enabled: Boolean, hour: Int = 21, minute: Int = 0) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val now = LocalDateTime.now()
            var target = now.toLocalDate().atTime(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
            if (!target.isAfter(now)) {
                target = target.plusDays(1)
            }
            val initialDelayMinutes = Duration.between(now, target).toMinutes().coerceAtLeast(1)
            val req = PeriodicWorkRequestBuilder<DailySummaryWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                req,
            )
        }
    }
}

/**
 * v5 Part 3 (4): Weekly Report Notification Worker (Sunday 20:00, toggleable in Settings).
 */
class WeeklyReportWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val settings = app.container.settings.current()
        if (!settings.weeklyReportEnabled) return Result.success()

        val nowMs = System.currentTimeMillis()
        val weekWalks = app.container.walkRepository.getAllWalks()
            .filter { !it.isSuspect && nowMs - it.startTime <= 7L * 24 * 3600 * 1000 }
        val totalDistM = weekWalks.sumOf { it.distanceM }
        val today = LocalDate.now()
        val weekSteps = app.container.stepRepository.observeAll().first()
            .filter { runCatching { !LocalDate.parse(it.date).isBefore(today.minusDays(6)) }.getOrDefault(false) }
            .sumOf { it.steps }

        val title = "Your Weekly Walk Report is Ready"
        val body = "${String.format(Locale.getDefault(), "%,d", weekSteps)} steps · ${Formatters.distance(totalDistM, settings.units)} across ${weekWalks.size} walks. Tap to view."
        TrackingNotifications(applicationContext).postWeeklyReport(title, body)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "weekly_report_sunday_20"

        fun scheduleOrCancel(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val now = LocalDateTime.now()
            var target = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
                .withHour(20).withMinute(0).withSecond(0)
            if (!target.isAfter(now)) {
                target = target.plusWeeks(1)
            }
            val delayMinutes = Duration.between(now, target).toMinutes().coerceAtLeast(1)
            val req = PeriodicWorkRequestBuilder<WeeklyReportWorker>(7, TimeUnit.DAYS)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}

/**
 * v5 Part 3 (6): Weekly Automatic JSON Backup Worker to a user-chosen SAF folder (keeps last 5).
 */
class WeeklyJsonBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val uriStr = app.container.settings.current().backupFolderUri
        if (uriStr.isBlank()) return Result.success()
        BackupManager.writeWeeklyBackupToSafFolder(applicationContext, app.container)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "weekly_saf_json_backup"

        fun scheduleOrCancel(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val req = PeriodicWorkRequestBuilder<WeeklyJsonBackupWorker>(7, TimeUnit.DAYS)
                .setInitialDelay(1, TimeUnit.HOURS)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        fun scheduleOrCancel(context: Context, folderUri: String) {
            scheduleOrCancel(context, folderUri.isNotBlank())
        }
    }
}

/**
 * v5 Part 2 (9): Daily WorkManager Health Check.
 *
 * Checks:
 * 1. Saved places & geofences registered (re-syncs if needed)
 * 2. Location / Activity Recognition / Notification permissions
 * 3. Battery optimization exemption (`isIgnoringBatteryOptimizations`)
 * 4. Overlay permission (`Settings.canDrawOverlays`, if `overlayEnabled` is ON)
 *
 * Notifies **only** when something is broken, max once per day, naming the exact reason(s).
 */
class DailyHealthCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val settings = app.container.settings.current()
        if (!settings.onboardingDone) return Result.success()

        val todayStr = LocalDate.now().toString()
        if (settings.lastHealthAlertDate == todayStr) return Result.success()

        val reasons = ArrayList<String>()
        val missingPerms = Permissions.missingForTracking(applicationContext)
        if (missingPerms.isNotEmpty()) {
            reasons.add("Missing permissions (${missingPerms.joinToString()})")
        }

        val places = app.container.placeRepository.getAll()
        if (places.isNotEmpty()) {
            app.container.geofenceManager.syncGeofencesAndActivityTriggers()
            if (app.container.geofenceManager.registeredGeofenceCount == 0 && Permissions.hasBackgroundLocation(applicationContext)) {
                reasons.add("Geofences not registered")
            }
        }

        val pm = applicationContext.getSystemService(PowerManager::class.java)
        if (pm != null && !pm.isIgnoringBatteryOptimizations(applicationContext.packageName)) {
            reasons.add("Battery optimization is active")
        }

        if (settings.overlayEnabled && !AndroidSettings.canDrawOverlays(applicationContext)) {
            reasons.add("Floating overlay permission revoked")
        }

        if (reasons.isNotEmpty()) {
            app.container.settings.setLastHealthAlertDate(todayStr)
            TrackingNotifications(applicationContext).postHealthCheckIssue(reasons)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "daily_health_check_worker"

        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<DailyHealthCheckWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(2, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req,
            )
        }
    }
}

/**
 * v5 Part 2 (10): Step Goal Nudge Worker (runs daily at 18:00, configurable).
 * If steps < 60% of goal, posts a silent notification: `"2,900 steps left, about 28 min of walking"`.
 */
class StepGoalNudgeWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? WalkingTrackerApp ?: return Result.success()
        val settings = app.container.settings.current()
        if (!settings.stepGoalNudgeEnabled) return Result.success()

        val today = LocalDate.now()
        val stepDay = app.container.stepRepository.observe(today).first()
        val currentSteps = stepDay?.steps ?: 0L

        val nudge = StepGoalNudgeCalculator.evaluate(
            currentSteps = currentSteps,
            stepGoal = settings.stepGoal,
        )
        if (nudge.shouldNudge) {
            TrackingNotifications(applicationContext).postStepGoalNudge(nudge.title, nudge.body)
        }
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "step_goal_nudge_18"

        fun scheduleOrCancel(context: Context, enabled: Boolean, hour: Int = 18) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(WORK_NAME)
                return
            }
            val now = LocalDateTime.now()
            var target = now.toLocalDate().atTime(LocalTime.of(hour.coerceIn(0, 23), 0))
            if (!target.isAfter(now)) {
                target = target.plusDays(1)
            }
            val delayMinutes = Duration.between(now, target).toMinutes().coerceAtLeast(1)
            val req = PeriodicWorkRequestBuilder<StepGoalNudgeWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
                .build()
            wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }
    }
}
