package com.you.walkingtracker

import android.app.Application
import android.content.Context
import com.you.walkingtracker.data.CoverageRepository
import com.you.walkingtracker.data.PlaceRepository
import com.you.walkingtracker.data.SettingsRepository
import com.you.walkingtracker.data.StepRepository
import com.you.walkingtracker.data.StopRepository
import com.you.walkingtracker.data.StrideRepository
import com.you.walkingtracker.data.TriggerLogRepository
import com.you.walkingtracker.data.WalkRepository
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.map.MapFileManager
import com.you.walkingtracker.tracking.FlightRecorder
import com.you.walkingtracker.tracking.GeofenceManager
import com.you.walkingtracker.tracking.TreadmillDetector
import com.you.walkingtracker.tracking.TrackingNotifications
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.TrackingStateHolder
import com.you.walkingtracker.util.Permissions
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.google.android.gms.location.LocationServices
import com.you.walkingtracker.ways.HybridStreetGraphProvider
import com.you.walkingtracker.ways.WaysFileManager
import com.you.walkingtracker.worker.CoverageBackfillWorker
import com.you.walkingtracker.worker.DailyHealthCheckWorker
import com.you.walkingtracker.worker.DailySummaryWorker
import com.you.walkingtracker.worker.RouteGeometryBackfillWorker
import com.you.walkingtracker.worker.StepGoalNudgeWorker
import com.you.walkingtracker.worker.WeeklyJsonBackupWorker
import com.you.walkingtracker.worker.WeeklyReportWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre

/** Manual DI container. */
class AppContainer(context: Context) {
    val applicationContext: Context = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val database = AppDatabase.build(context)
    val settings = SettingsRepository(context)
    val walkRepository = WalkRepository(database)
    val stepRepository = StepRepository(database.stepDayDao())
    val strideRepository = StrideRepository(database.strideDao())
    val placeRepository = PlaceRepository(database.placeDao(), database.placePairNameDao())
    val stopRepository = StopRepository(database.stopDao())
    val triggerLogRepository = TriggerLogRepository(database.triggerLogDao())
    val coverageRepository = CoverageRepository(database.coveredSegmentDao(), database.routeFingerprintDao())
    val mapFileManager = MapFileManager(context)
    val waysFileManager = WaysFileManager(context)
    val streetGraphProvider = HybridStreetGraphProvider(
        pmtilesProvider = { mapFileManager.mapInfo.value?.file },
        cacheDao = database.pmtilesCachedSegmentDao(),
        fallbackWays = waysFileManager,
    )
    val geofenceManager = GeofenceManager(applicationContext, placeRepository)
    val flightRecorder = FlightRecorder(applicationContext)
    val treadmillDetector = TreadmillDetector()
}

class WalkingTrackerApp : Application() {
    lateinit var container: AppContainer
        private set

    private var passiveStepListener: SensorEventListener? = null
    @Volatile
    private var lastKnownLat: Double? = null
    @Volatile
    private var lastKnownLon: Double? = null

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        MapLibre.getInstance(this)
        container.appScope.launch {
            container.mapFileManager.refresh()
            container.waysFileManager.refresh()
            container.flightRecorder.cleanupOldRecordings()
            container.walkRepository.recheckAllStoredWalks()
            container.geofenceManager.syncGeofencesAndActivityTriggers()
            RouteGeometryBackfillWorker.enqueue(this@WalkingTrackerApp)
            CoverageBackfillWorker.enqueue(this@WalkingTrackerApp)
            val s = container.settings.current()
            DailySummaryWorker.scheduleOrCancel(
                this@WalkingTrackerApp,
                s.dailySummaryEnabled,
                s.dailySummaryHour,
                s.dailySummaryMinute,
            )
            WeeklyReportWorker.scheduleOrCancel(this@WalkingTrackerApp, s.weeklyReportEnabled)
            WeeklyJsonBackupWorker.scheduleOrCancel(this@WalkingTrackerApp, s.backupFolderUri)
            DailyHealthCheckWorker.schedule(this@WalkingTrackerApp)
            StepGoalNudgeWorker.scheduleOrCancel(this@WalkingTrackerApp, s.stepGoalNudgeEnabled, s.stepGoalNudgeHour)
            startPassiveTreadmillStepMonitor()
        }
    }

    /**
     * v5 Part 4 (2): Lightweight passive step monitor when IDLE so steady treadmill cadence
     * is detected anywhere (including inside dormant zones) without running GPS or a foreground service.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun startPassiveTreadmillStepMonitor() {
        if (!Permissions.hasActivityRecognition(this)) return
        val sm = getSystemService(SensorManager::class.java) ?: return
        val detector = sm.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) ?: return
        val notifications = TrackingNotifications(this).also { it.ensureChannels() }

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type != Sensor.TYPE_STEP_DETECTOR) return
                if (TrackingStateHolder.current.state != TrackingState.IDLE) return
                val ts = event.timestamp
                val wallMs = System.currentTimeMillis()
                container.appScope.launch {
                    if (Permissions.hasFineLocation(this@WalkingTrackerApp)) {
                        runCatching {
                            LocationServices.getFusedLocationProviderClient(this@WalkingTrackerApp).lastLocation
                                .addOnSuccessListener { loc ->
                                    if (loc != null) {
                                        lastKnownLat = loc.latitude
                                        lastKnownLon = loc.longitude
                                        container.treadmillDetector.onLocation(loc.latitude, loc.longitude, loc.accuracy)
                                    }
                                }
                        }
                    }
                    val settings = container.settings.current()
                    val places = container.placeRepository.getAll()
                    val detected = container.treadmillDetector.onStep(
                        timeNs = ts,
                        wallMs = wallMs,
                        enabled = settings.treadmillDetectionEnabled,
                        currentLat = lastKnownLat,
                        currentLon = lastKnownLon,
                        places = places,
                    )
                    if (detected != null) {
                        if (settings.treadmillAskBeforeStarting) {
                            notifications.postTreadmillTapToStart(detected.backfilledSteps, detected.durationS)
                        } else {
                            val started = TrackingService.startTreadmillAuto(
                                context = this@WalkingTrackerApp,
                                backfilledSteps = detected.backfilledSteps,
                                durationS = detected.durationS,
                                startedAtWallMs = detected.startedAtWallMs,
                            )
                            if (!started) {
                                notifications.postTreadmillTapToStart(detected.backfilledSteps, detected.durationS)
                            }
                        }
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        passiveStepListener = listener
        runCatching { sm.registerListener(listener, detector, SensorManager.SENSOR_DELAY_NORMAL) }
    }
}
