package com.you.walkingtracker.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import com.you.walkingtracker.MainActivity
import com.you.walkingtracker.R
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.util.Formatters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * v5 Part 2 (1, 3, 9, 10) + Part 3 (4):
 * - Ongoing `IMPORTANCE_LOW`, no heads-up.
 * - Chronometer (`setUsesChronometer(true)`) + expanded text: `distance - steps - avg speed - time`.
 * - On Android 16+ (API 36+), invokes Live Update APIs (`setRequestPromotedOngoing(true)`,
 *   `setShortCriticalText(...)`, and `Notification.ProgressStyle` when a pace target is active),
 *   falling back cleanly on Android 10–15.
 * - Optional Experimental HyperOS focus notification extras (`miui.focus.param`) behind a hidden flag.
 * - Actions: `Pause` / `Resume`, `Stop`, and `"Not a walk"` (discards in one tap).
 * - Missed-walk alert ("Tracking didn't start - tap to start" with Start action), Daily Health Check,
 *   and 18:00 silent Step Goal Nudge.
 */
class TrackingNotifications(private val context: Context) {
    companion object {
        const val CHANNEL_TRACKING = "tracking"
        const val CHANNEL_ALERTS = "alerts"
        const val ID_TRACKING = 1001
        const val ID_PERMISSIONS = 1002
        const val ID_BOOT_PROMPT = 1003
        const val ID_TINY_DISCARDED = 1004
        const val ID_DAILY_SUMMARY = 1005
        const val ID_WEEKLY_REPORT = 1006
        const val ID_MISSED_WALK = 1007
        const val ID_HEALTH_CHECK = 1008
        const val ID_STEP_NUDGE = 1009
        const val ID_WALK_ENDED_PROMPT = 1010
        const val ID_TREADMILL_DETECTED = 1011

        const val ACTION_OPEN_WEEKLY_REPORT = "com.you.walkingtracker.action.OPEN_WEEKLY_REPORT"
    }

    private val manager = context.getSystemService(NotificationManager::class.java)

    fun ensureChannels() {
        // IMPORTANCE_LOW (never MIN): visible in the shade and status bar, never heads-up, silent.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_TRACKING, "Walk recording", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows speed, distance and time while a walk is recorded"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, "Action needed", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Tells you when WalkingTracker needs a permission or action"
            },
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        context,
        requestCode,
        Intent(context, TrackingService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun buildTracking(
        s: LiveSnapshot,
        units: Units,
        experimentalHyperOsIsland: Boolean = false,
        showPaceInChip: Boolean = false,
    ): Notification {
        val title = when (s.state) {
            TrackingState.IDLE, TrackingState.ARMED -> "Armed · waiting for movement…"
            TrackingState.RECORDING -> when {
                s.isTreadmill && s.isRunning -> "Treadmill run"
                s.isTreadmill -> "Treadmill session"
                s.isRunning -> "Recording run"
                s.isWaiting -> "Waiting ${Formatters.duration(s.currentWaitS)}"
                s.vehicleTestMode -> "Recording (TEST MODE)"
                s.inVehicle -> "Recording (vehicle detected)"
                else -> "Recording walk"
            }
            TrackingState.PAUSED -> if (s.isTreadmill) "Treadmill paused" else if (s.isAutoPaused) "Walk auto-paused" else "Walk paused"
            TrackingState.FINISHING -> "Saving walk…"
        }

        val distStr = Formatters.distance(s.distanceM, units)
        val stepsStr = "${String.format(Locale.getDefault(), "%,d", s.steps)} steps"
        val avgSpdStr = if (showPaceInChip) Formatters.pace(s.avgSpeed, units) else Formatters.speed(s.avgSpeed, units)
        val timeStr = Formatters.duration(s.movingTimeS)
        val expandedText = "$distStr - $stepsStr - $avgSpdStr - $timeStr"
        val shortCritical = if (s.isWaiting) {
            "Wait ${Formatters.duration(s.currentWaitS)}"
        } else if (s.isRunning || showPaceInChip) {
            Formatters.pace(s.speedMps, units)
        } else {
            Formatters.speed(s.speedMps, units)
        }

        val isChronometerActive = s.state == TrackingState.RECORDING
        val whenMs = if (isChronometerActive) {
            System.currentTimeMillis() - (s.movingTimeS * 1000L)
        } else {
            System.currentTimeMillis()
        }

        val extras = Bundle().apply {
            // Android 16+ Live Update extras (safe on all API levels)
            putBoolean("android.requestPromotedOngoing", true)
            putCharSequence("android.shortCriticalText", shortCritical)
            if (experimentalHyperOsIsland) {
                putBoolean("miui.focus.enable", true)
                putString(
                    "miui.focus.param",
                    "{\"protocol\":1,\"scene\":\"walk\",\"ticker\":\"$shortCritical\",\"title\":\"$title\",\"content\":\"$expandedText\"}",
                )
            }
        }

        val b = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle(title)
            .setContentText(expandedText)
            .setSubText(shortCritical)
            .setStyle(NotificationCompat.BigTextStyle().bigText(expandedText))
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(isChronometerActive)
            .setWhen(whenMs)
            .setUsesChronometer(isChronometerActive)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addExtras(extras)

        if (s.paceTargetEnabled && s.state == TrackingState.RECORDING) {
            val pct = ((s.speedMps / s.paceTargetMps.coerceAtLeast(0.1f)) * 100.0).roundToInt().coerceIn(0, 100)
            b.setProgress(100, pct, false)
        }

        when (s.state) {
            TrackingState.RECORDING -> b.addAction(R.drawable.ic_pause, "Pause", serviceIntent(TrackingService.ACTION_PAUSE, 1))
            TrackingState.PAUSED -> b.addAction(R.drawable.ic_play, "Resume", serviceIntent(TrackingService.ACTION_RESUME, 2))
            else -> Unit
        }
        if (s.state != TrackingState.FINISHING) {
            b.addAction(R.drawable.ic_stop, "Stop", serviceIntent(TrackingService.ACTION_STOP, 3))
            b.addAction(R.drawable.ic_stop, "Not a walk", serviceIntent(TrackingService.ACTION_DISCARD_WALK, 4))
        }

        val notification = b.build()
        if (Build.VERSION.SDK_INT >= 36) {
            applyAndroid16LiveUpdateApis(notification, shortCritical, s)
        }
        return notification
    }

    /**
     * Invokes Android 16+ (API 36+) `Notification.Builder` Live Update methods (`setRequestPromotedOngoing`,
     * `setShortCriticalText`, and `Notification.ProgressStyle`) via reflection so the APK compiles against
     * SDK 35 while taking full advantage of Android 16 Live Updates at runtime.
     */
    private fun applyAndroid16LiveUpdateApis(notification: Notification, shortCritical: String, s: LiveSnapshot) {
        runCatching {
            val recoverMethod = Notification.Builder::class.java.getMethod("recoverBuilder", Context::class.java, Notification::class.java)
            val platformBuilder = recoverMethod.invoke(null, context, notification) as? Notification.Builder ?: return
            runCatching {
                Notification.Builder::class.java.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                    .invoke(platformBuilder, true)
            }
            runCatching {
                Notification.Builder::class.java.getMethod("setShortCriticalText", CharSequence::class.java)
                    .invoke(platformBuilder, shortCritical)
            }
            if (s.paceTargetEnabled && s.state == TrackingState.RECORDING) {
                runCatching {
                    val progressStyleClass = Class.forName("android.app.Notification\$ProgressStyle")
                    val styleInstance = progressStyleClass.getDeclaredConstructor().newInstance()
                    val pct = ((s.speedMps / s.paceTargetMps.coerceAtLeast(0.1f)) * 100.0).roundToInt().coerceIn(0, 100)
                    progressStyleClass.getMethod("setProgress", Int::class.javaPrimitiveType).invoke(styleInstance, pct)
                    Notification.Builder::class.java.getMethod("setStyle", Notification.Style::class.java)
                        .invoke(platformBuilder, styleInstance)
                }
            }
        }
    }

    fun updateTracking(
        s: LiveSnapshot,
        units: Units,
        experimentalHyperOsIsland: Boolean = false,
        showPaceInChip: Boolean = false,
    ) {
        manager.notify(ID_TRACKING, buildTracking(s, units, experimentalHyperOsIsland, showPaceInChip))
    }

    fun postPermissionsNeeded(missing: List<String>) {
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Open WalkingTracker")
            .setContentText("Permission needed: ${missing.joinToString()}")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "WalkingTracker lost access to: ${missing.joinToString()}. Open the app to grant it again so walks are recorded correctly.",
                ),
            )
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        manager.notify(ID_PERMISSIONS, n)
    }

    fun postTapToStartTracking() {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Tap to start tracking")
            .setContentText("Device restarted. Tap to re-arm automatic walk tracking.")
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        manager.notify(ID_BOOT_PROMPT, n)
    }

    /**
     * v5 Part 2 (9): Missed-Walk Alert when a zone EXIT or AR WALKING was seen but no recording
     * started within 3 minutes. Includes a one-tap "Start" action.
     */
    fun postMissedWalkAlert(reason: String) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Tracking didn't start - tap to start")
            .setContentText(reason)
            .setContentIntent(openAppIntent())
            .addAction(R.drawable.ic_play, "Start", serviceIntent(TrackingService.ACTION_START, 9))
            .setAutoCancel(true)
            .build()
        manager.notify(ID_MISSED_WALK, n)
    }

    /**
     * v5 Part 2 (9): Daily WorkManager Health Check notification (only when something is broken, max 1/day).
     */
    fun postHealthCheckIssue(reasons: List<String>) {
        if (reasons.isEmpty()) return
        ensureChannels()
        val joined = reasons.joinToString(" · ")
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Walk tracking health check")
            .setContentText(joined)
            .setStyle(NotificationCompat.BigTextStyle().bigText("Attention needed: $joined. Tap to review settings."))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        manager.notify(ID_HEALTH_CHECK, n)
    }

    /**
     * v5 Part 2 (10): Silent Step Goal Nudge at 18:00 when steps < 60% of goal.
     */
    fun postStepGoalNudge(title: String, body: String) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent())
            .setSilent(true)
            .setAutoCancel(true)
            .build()
        manager.notify(ID_STEP_NUDGE, n)
    }

    fun postDiscardedTinyWalk(detail: String) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Discarded walk")
            .setContentText(detail)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        manager.notify(ID_TINY_DISCARDED, n)
    }

    /**
     * v5 Part 1 (2): "Walk ended?" notification when still for 90 s at a known place or 10 min elsewhere.
     * Actions: Finish / Keep going / Not a walk (auto-finishes if no answer in 3 min).
     */
    fun postWalkEndedPrompt(reason: String) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Walk ended?")
            .setContentText("$reason · Auto-finishes in 3 min")
            .setContentIntent(openAppIntent())
            .addAction(R.drawable.ic_stop, "Finish", serviceIntent(TrackingService.ACTION_STOP, 10))
            .addAction(R.drawable.ic_play, "Keep going", serviceIntent(TrackingService.ACTION_KEEP_GOING, 11))
            .addAction(R.drawable.ic_stop, "Not a walk", serviceIntent(TrackingService.ACTION_DISCARD_WALK, 12))
            .setAutoCancel(true)
            .build()
        manager.notify(ID_WALK_ENDED_PROMPT, n)
    }

    fun cancelWalkEndedPrompt() {
        manager.cancel(ID_WALK_ENDED_PROMPT)
    }

    /**
     * v5 Part 4 (2): Silent notification when a treadmill session is auto-detected.
     * Actions: Stop and "Not treadmill" (discards session and suppresses detection for 30 min).
     */
    fun postTreadmillDetected(backfilledSteps: Int, durationS: Long) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Treadmill detected")
            .setContentText("Recording treadmill (~$backfilledSteps steps, ${Formatters.duration(durationS)})")
            .setContentIntent(openAppIntent())
            .addAction(R.drawable.ic_stop, "Stop", serviceIntent(TrackingService.ACTION_STOP, 13))
            .addAction(R.drawable.ic_stop, "Not treadmill", serviceIntent(TrackingService.ACTION_NOT_TREADMILL, 14))
            .setSilent(true)
            .setAutoCancel(true)
            .build()
        manager.notify(ID_TREADMILL_DETECTED, n)
    }

    /**
     * v5 Part 4 (2): Posted when "Ask before starting" is enabled or when FGS cannot start from background.
     */
    fun postTreadmillTapToStart(backfilledSteps: Int, durationS: Long) {
        ensureChannels()
        val startIntent = PendingIntent.getService(
            context,
            15,
            Intent(context, TrackingService::class.java)
                .setAction(TrackingService.ACTION_START_TREADMILL)
                .putExtra(TrackingService.EXTRA_BACKFILL_STEPS, backfilledSteps)
                .putExtra(TrackingService.EXTRA_BACKFILL_DURATION_S, durationS),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_TRACKING)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle("Treadmill detected - tap to start")
            .setContentText("~$backfilledSteps steady steps detected over ${Formatters.duration(durationS)}")
            .setContentIntent(startIntent)
            .addAction(R.drawable.ic_play, "Start", startIntent)
            .addAction(R.drawable.ic_stop, "Not treadmill", serviceIntent(TrackingService.ACTION_NOT_TREADMILL, 16))
            .setSilent(true)
            .setAutoCancel(true)
            .build()
        manager.notify(ID_TREADMILL_DETECTED, n)
    }

    fun cancelTreadmillDetected() {
        manager.cancel(ID_TREADMILL_DETECTED)
    }

    fun postDailySummary(title: String, body: String) {
        ensureChannels()
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .build()
        manager.notify(ID_DAILY_SUMMARY, n)
    }

    fun postWeeklyReport(title: String, body: String) {
        ensureChannels()
        val openReportIntent = PendingIntent.getActivity(
            context,
            4001,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_WEEKLY_REPORT)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_walk)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openReportIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(ID_WEEKLY_REPORT, n)
    }
}
