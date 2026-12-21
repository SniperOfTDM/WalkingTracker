package com.you.walkingtracker.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.RemoteViews
import com.you.walkingtracker.MainActivity
import com.you.walkingtracker.R
import com.you.walkingtracker.WalkingTrackerApp
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.TrackingStateHolder
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale

/**
 * Task 7: Upgraded Home screen AppWidget showing today's steps, distance, goal progress bar,
 * and a Start/Stop button that sends an intent to [TrackingService].
 * Throttled so updates happen at most every 30-60 s or on state change, never every second.
 */
class WalkingTrackerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetUpdater.requestUpdate(context, force = true)
    }
}

object WidgetUpdater {
    private const val MIN_UPDATE_INTERVAL_MS = 45_000L
    private var lastUpdateElapsedMs: Long = 0L
    private var lastState: TrackingState? = null

    fun requestUpdate(context: Context, force: Boolean = false) {
        val appContext = context.applicationContext
        val live = TrackingStateHolder.current
        val now = SystemClock.elapsedRealtime()
        val stateChanged = live.state != lastState
        if (!force && !stateChanged && lastUpdateElapsedMs != 0L && now - lastUpdateElapsedMs < MIN_UPDATE_INTERVAL_MS) {
            return
        }
        lastUpdateElapsedMs = now
        lastState = live.state

        val app = appContext as? WalkingTrackerApp ?: return
        val manager = AppWidgetManager.getInstance(appContext)
        val ids = manager.getAppWidgetIds(ComponentName(appContext, WalkingTrackerWidgetProvider::class.java))
        if (ids.isEmpty()) return

        app.container.appScope.launch {
            val today = LocalDate.now()
            val settings = app.container.settings.current()
            val stepDay = app.container.stepRepository.observe(today).first()
            val walks = app.container.walkRepository.observeWalksOn(today).first()
            val finishedDistance = walks.filter { it.id != live.walkId }.sumOf { it.distanceM }
            val totalDistanceM = finishedDistance + (if (live.isActive) live.distanceM else 0.0)
            val steps = stepDay?.steps ?: 0L
            val progressPct = ((steps * 100L) / settings.stepGoal.coerceAtLeast(1)).toInt().coerceIn(0, 100)

            val stateLabel = when (live.state) {
                TrackingState.IDLE -> "Idle"
                TrackingState.ARMED -> "Armed"
                TrackingState.RECORDING -> if (live.vehicleTestMode) "Test Mode" else "Recording"
                TrackingState.PAUSED -> "Paused"
                TrackingState.FINISHING -> "Saving"
            }

            val isIdle = live.state == TrackingState.IDLE
            val actionIntent = Intent(appContext, TrackingService::class.java).setAction(
                if (isIdle) TrackingService.ACTION_START else TrackingService.ACTION_STOP,
            )
            val actionPi = if (isIdle) {
                PendingIntent.getForegroundService(
                    appContext,
                    3001,
                    actionIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else {
                PendingIntent.getService(
                    appContext,
                    3002,
                    actionIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }

            val views = RemoteViews(appContext.packageName, R.layout.widget_walking_tracker).apply {
                setTextViewText(R.id.widget_title, "WalkingTracker · $stateLabel ($progressPct%)")
                setTextViewText(
                    R.id.widget_steps,
                    "${String.format(Locale.getDefault(), "%,d", steps)} steps · ${Formatters.distance(totalDistanceM, settings.units)}",
                )
                setProgressBar(R.id.widget_progress, 100, progressPct, false)
                setTextViewText(R.id.widget_action_btn, if (isIdle) "Start" else "Stop")
                setOnClickPendingIntent(R.id.widget_action_btn, actionPi)

                val openPi = PendingIntent.getActivity(
                    appContext,
                    0,
                    Intent(appContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                setOnClickPendingIntent(R.id.widget_root, openPi)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
