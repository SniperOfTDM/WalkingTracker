package com.you.walkingtracker.tracking

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.TriggerEvent
import android.hardware.TriggerEventListener
import android.location.Location
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings as AndroidSettings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.you.walkingtracker.WalkingTrackerApp
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.SegmentType
import com.you.walkingtracker.data.db.StrideSample
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.TreadmillSpeedSource
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkMode
import com.you.walkingtracker.util.Permissions
import com.you.walkingtracker.ways.GhostSession
import com.you.walkingtracker.ways.MapMatcher
import com.you.walkingtracker.widget.WalkQuickSettingsTileService
import com.you.walkingtracker.widget.WidgetUpdater
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class TrackingService : Service() {

    companion object {
        private const val TAG = "TrackingService"
        const val ACTION_START = "com.you.walkingtracker.action.START"
        const val ACTION_PAUSE = "com.you.walkingtracker.action.PAUSE"
        const val ACTION_RESUME = "com.you.walkingtracker.action.RESUME"
        const val ACTION_STOP = "com.you.walkingtracker.action.STOP"
        const val ACTION_DISCARD_WALK = "com.you.walkingtracker.action.DISCARD_WALK"
        const val ACTION_KEEP_GOING = "com.you.walkingtracker.action.KEEP_GOING"
        const val ACTION_TOGGLE = "com.you.walkingtracker.action.TOGGLE"
        const val ACTION_BOOT_ARM = "com.you.walkingtracker.action.BOOT_ARM"
        const val ACTION_TRIGGER_GEOFENCE_EXIT = "com.you.walkingtracker.action.TRIGGER_GEOFENCE_EXIT"
        const val ACTION_TRIGGER_GEOFENCE_ENTER = "com.you.walkingtracker.action.TRIGGER_GEOFENCE_ENTER"
        const val ACTION_TRIGGER_WALKING = "com.you.walkingtracker.action.TRIGGER_WALKING"
        const val ACTION_TRIGGER_SIG_MOTION = "com.you.walkingtracker.action.TRIGGER_SIG_MOTION"
        const val ACTION_START_TREADMILL = "com.you.walkingtracker.action.START_TREADMILL"
        const val ACTION_NOT_TREADMILL = "com.you.walkingtracker.action.NOT_TREADMILL"
        const val ACTION_SET_TREADMILL_INCLINE = "com.you.walkingtracker.action.SET_TREADMILL_INCLINE"
        const val ACTION_SET_TREADMILL_SPEED = "com.you.walkingtracker.action.SET_TREADMILL_SPEED"
        const val ACTION_CONVERT_TO_TREADMILL = "com.you.walkingtracker.action.CONVERT_TO_TREADMILL"
        const val ACTION_CONVERT_TO_OUTDOOR = "com.you.walkingtracker.action.CONVERT_TO_OUTDOOR"
        const val ACTION_SET_ACTIVITY_OVERRIDE = "com.you.walkingtracker.action.SET_ACTIVITY_OVERRIDE"
        const val EXTRA_PLACE_ID = "extra_place_id"
        const val EXTRA_ACTIVITY_OVERRIDE = "extra_activity_override"
        const val EXTRA_BACKFILL_STEPS = "extra_backfill_steps"
        const val EXTRA_BACKFILL_DURATION_S = "extra_backfill_duration_s"
        const val EXTRA_BACKFILL_START_WALL_MS = "extra_backfill_start_wall_ms"
        const val EXTRA_AUTO_DETECTED = "extra_auto_detected"
        const val EXTRA_INCLINE_PCT = "extra_incline_pct"
        const val EXTRA_SPEED_KMH = "extra_speed_kmh"

        private const val NS = 1_000_000_000L
        private const val MANUAL_ARMED_TIMEOUT_NS = 10 * NS
        private const val AUTO_ARMED_TIMEOUT_NS = 180 * NS
        /** v5 Part 2 (1): Refresh notification at most every 5 s. */
        private const val NOTIFY_EVERY_NS = 5 * NS
        private const val FLASH_BANNER_DURATION_NS = 7 * NS
        private const val CHECKPOINT_EVERY_TICKS = 30
        private const val MAX_ACCURACY_M = 25f

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java).setAction(ACTION_START))
        }

        fun startTreadmillManual(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, TrackingService::class.java).setAction(ACTION_START_TREADMILL),
            )
        }

        /**
         * Attempts to start a foreground health service for an auto-detected treadmill session.
         * Returns false if Android blocks background FGS start so caller can post "Treadmill detected - tap to start".
         */
        fun startTreadmillAuto(
            context: Context,
            backfilledSteps: Int,
            durationS: Long,
            startedAtWallMs: Long,
        ): Boolean = runCatching {
            val intent = Intent(context, TrackingService::class.java)
                .setAction(ACTION_START_TREADMILL)
                .putExtra(EXTRA_BACKFILL_STEPS, backfilledSteps)
                .putExtra(EXTRA_BACKFILL_DURATION_S, durationS)
                .putExtra(EXTRA_BACKFILL_START_WALL_MS, startedAtWallMs)
                .putExtra(EXTRA_AUTO_DETECTED, true)
            ContextCompat.startForegroundService(context, intent)
            true
        }.getOrDefault(false)

        fun setTreadmillIncline(context: Context, inclinePct: Float) {
            context.startService(
                Intent(context, TrackingService::class.java)
                    .setAction(ACTION_SET_TREADMILL_INCLINE)
                    .putExtra(EXTRA_INCLINE_PCT, inclinePct),
            )
        }

        fun setTreadmillSpeedKmh(context: Context, speedKmh: Double?) {
            context.startService(
                Intent(context, TrackingService::class.java)
                    .setAction(ACTION_SET_TREADMILL_SPEED)
                    .putExtra(EXTRA_SPEED_KMH, speedKmh ?: -1.0),
            )
        }

        fun setActivityOverride(context: Context, override: ActivityOverride) {
            context.startService(
                Intent(context, TrackingService::class.java)
                    .setAction(ACTION_SET_ACTIVITY_OVERRIDE)
                    .putExtra(EXTRA_ACTIVITY_OVERRIDE, override.name),
            )
        }

        fun toggle(context: Context) {
            val st = TrackingStateHolder.current.state
            if (st == TrackingState.IDLE) {
                start(context)
            } else {
                send(context, ACTION_STOP)
            }
        }

        fun startBootArmed(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, TrackingService::class.java).setAction(ACTION_BOOT_ARM))
        }

        fun geofenceExitIntent(context: Context, placeId: Long): Intent =
            Intent(context, TrackingService::class.java)
                .setAction(ACTION_TRIGGER_GEOFENCE_EXIT)
                .putExtra(EXTRA_PLACE_ID, placeId)

        fun geofenceEnterIntent(context: Context, placeId: Long): Intent =
            Intent(context, TrackingService::class.java)
                .setAction(ACTION_TRIGGER_GEOFENCE_ENTER)
                .putExtra(EXTRA_PLACE_ID, placeId)

        fun send(context: Context, action: String) {
            context.startService(Intent(context, TrackingService::class.java).setAction(action))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val container by lazy { (application as WalkingTrackerApp).container }
    private lateinit var notifications: TrackingNotifications
    private lateinit var fused: FusedLocationProviderClient
    private lateinit var sensorManager: SensorManager
    private lateinit var stepCounter: StepCounterMonitor
    private lateinit var floatingOverlay: FloatingWalkOverlay
    private lateinit var voiceAnnouncer: VoiceAnnouncer

    private val triggerMachine = TriggerStateMachine()
    private val adaptiveGps = AdaptiveGpsController()
    private val paceMonitor = PaceTargetMonitor()
    private val accelVarianceTracker = AccelVarianceTracker()
    private val recentStepTimestampsNs = ArrayDeque<Long>()
    private var ghostSession: GhostSession? = null
    private var splitTracker: LiveSplitTracker? = null
    private var recordDetector: LiveRecordDetector? = null
    private var currentLiveSegmentId: Long? = null

    private var activeFlashBanner: String? = null
    private var activeFlashIsGold: Boolean = false
    private var activeFlashIsArrival: Boolean = false
    private var flashExpiresAtNs: Long = 0L

    private var fusion: SpeedFusion? = null
    private var session: WalkSession? = null
    private var treadmillSession: TreadmillSession? = null
    private val outdoorToTreadmillMonitor = OutdoorToTreadmillSwitchMonitor()
    private var activeWalkMode: WalkMode = WalkMode.OUTDOOR
    private var walkId = 0L
    private var walkStartWallMs = 0L
    private var originPlaceId: Long? = null
    private var destinationPlaceId: Long? = null
    private var autoWalkLabel: String? = null
    private var batteryStartPct: Int? = null
    private var beginning = false
    private var manualStart = false
    private var armedByAutoTrigger = false
    private var armedSinceNs = 0L
    private var pendingPreRollDistanceM = 0.0
    private var pendingPreRollSteps = 0
    private var pendingPreRollStartCenter: RoutePoint? = null
    private var tickJob: Job? = null
    private var settingsJob: Job? = null
    private var tickCount = 0
    private var lastNotifyNs = 0L
    private var currentSettings = Settings()
    private var units = Units.METRIC
    private var weightKg = 70f
    private var vehicleTestMode = false
    private var discardTinyWalks = true
    private var lastBearingDeg = 0f
    private val route = ArrayList<RoutePoint>()
    private var lastFix: LocationFix? = null
    private var cachedPlaces: List<Place> = emptyList()
    private var locationUpdatesOn = false
    private var currentGpsIntervalMs = AdaptiveGpsController.INTERVAL_FAST_MS
    private var currentGpsPriority = Priority.PRIORITY_HIGH_ACCURACY
    private var stepDetectorOn = false
    private var pressureSensorOn = false
    private var accelSensorOn = false
    private var rotationSensorOn = false
    private var sigMotionRequested = false
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    private val sigMotionListener = object : TriggerEventListener() {
        override fun onTrigger(event: TriggerEvent?) {
            sigMotionRequested = false
            send(this@TrackingService, ACTION_TRIGGER_SIG_MOTION)
        }
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.locations.forEach { onLocation(it) }
        }
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            when (event.sensor.type) {
                Sensor.TYPE_STEP_DETECTOR -> {
                    val ts = event.timestamp
                    val wall = System.currentTimeMillis()
                    recentStepTimestampsNs.addLast(ts)
                    while (recentStepTimestampsNs.isNotEmpty() && ts - recentStepTimestampsNs.first() > 60 * NS) {
                        recentStepTimestampsNs.removeFirst()
                    }
                    triggerMachine.onStepInZoneOrProbe()
                    if (currentSettings.flightRecorderEnabled) {
                        container.flightRecorder.recordStep(ts, wall)
                    }
                    val tsSession = treadmillSession
                    if (tsSession != null && state() != TrackingState.FINISHING) {
                        tsSession.onStep(ts)
                    } else {
                        val s = session
                        if (s != null && state() != TrackingState.FINISHING) {
                            s.onStep(ts, wall)
                            outdoorToTreadmillMonitor.onStep(ts)
                        } else {
                            fusion?.onStep(ts)
                        }
                    }
                }
                Sensor.TYPE_PRESSURE -> {
                    val hpa = event.values.firstOrNull() ?: return
                    session?.onPressure(hpa, event.timestamp)
                }
                Sensor.TYPE_ACCELEROMETER -> {
                    if (event.values.size >= 3) {
                        val variance = accelVarianceTracker.onSample(
                            event.timestamp,
                            event.values[0],
                            event.values[1],
                            event.values[2],
                        )
                        if (variance != null) {
                            fusion?.latestAccelVarianceMps2 = variance
                            val peak = accelVarianceTracker.latestPeakMagnitudeMps2
                            session?.latestAccelPeakMps2 = peak
                            treadmillSession?.latestAccelPeakMps2 = peak
                            if (currentSettings.flightRecorderEnabled) {
                                container.flightRecorder.recordAccelVariance(event.timestamp, System.currentTimeMillis(), variance)
                            }
                        }
                    }
                }
                Sensor.TYPE_ROTATION_VECTOR -> {
                    runCatching {
                        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
                        SensorManager.getOrientation(rotationMatrix, orientationAngles)
                        val azimuthDeg = (Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0
                        session?.deadReckoning?.currentHeadingDeg = azimuthDeg
                    }
                }
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    override fun onCreate() {
        super.onCreate()
        notifications = TrackingNotifications(this).also { it.ensureChannels() }
        fused = LocationServices.getFusedLocationProviderClient(this)
        sensorManager = getSystemService(SensorManager::class.java)
        stepCounter = StepCounterMonitor(this, container.stepRepository, scope)
        voiceAnnouncer = VoiceAnnouncer(this)
        floatingOverlay = FloatingWalkOverlay(
            serviceContext = this,
            onTogglePaceDisplay = {
                scope.launch { container.settings.setShowLivePace(!currentSettings.showLivePace) }
            },
            onPauseWalk = { handlePause() },
            onResumeWalk = { handleResume() },
            onStopWalk = { handleStop(null, null, "Stopped from Floating Overlay") },
            onCycleActivityOverride = { cycleActivityOverride() },
            onTuckedStateChanged = { tucked ->
                scope.launch { container.settings.setOverlayTucked(tucked) }
            },
            onExpandedCardOpened = {
                scope.launch { container.settings.incrementOverlayExpandHintCount() }
            },
            onSavePosition = { mode, x, y ->
                scope.launch { container.settings.saveOverlayPosition(mode, x, y) }
            },
        )
        triggerMachine.decisionLogger = { src, dec, reason ->
            container.appScope.launch {
                container.triggerLogRepository.log(src, dec, reason)
            }
        }
        settingsJob = scope.launch {
            container.settings.settings.collect { s ->
                currentSettings = s
                units = s.units
                weightKg = s.weightKg
                adaptiveGps.enabled = s.adaptiveGps
                discardTinyWalks = s.discardTinyWalks
                paceMonitor.enabled = s.paceTargetEnabled
                val activeTargetMps = if (TrackingStateHolder.current.isRunning) s.runPaceTargetMps else s.paceTargetMps
                paceMonitor.targetSpeedMps = activeTargetMps.toDouble()
                session?.let { sObj ->
                    sObj.runDetector.enabled = s.runDetectionEnabled
                    sObj.runDetector.cadenceThresholdSpm = s.runCadenceThresholdSpm.toDouble()
                    sObj.segmentTracker.recoveryWalksStayInRun = s.recoveryWalksStayInRun
                    sObj.segmentTracker.recoveryWalkLimitS = s.recoveryWalkLimitS.toLong()
                }
                treadmillSession?.let { tsObj ->
                    tsObj.runDetector.enabled = s.runDetectionEnabled
                    tsObj.runDetector.cadenceThresholdSpm = s.runCadenceThresholdSpm.toDouble()
                    tsObj.segmentTracker.recoveryWalksStayInRun = s.recoveryWalksStayInRun
                    tsObj.segmentTracker.recoveryWalkLimitS = s.recoveryWalkLimitS.toLong()
                }
                voiceAnnouncer.enabled = s.voiceEnabled
                voiceAnnouncer.everyKm = s.voiceEveryKm
                voiceAnnouncer.every10Min = s.voiceEvery10Min
                voiceAnnouncer.paceAlerts = s.voicePaceAlerts
                voiceAnnouncer.headphonesOnly = s.voiceHeadphonesOnly
                ghostSession?.ghostSource = s.ghostSource
                floatingOverlay.update(TrackingStateHolder.current, s)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val missing = Permissions.missingForTracking(this)
        if (missing.isNotEmpty()) {
            notifications.postPermissionsNeeded(missing)
        }

        when (intent?.action) {
            ACTION_START -> handleManualStart()
            ACTION_START_TREADMILL -> handleStartTreadmill(
                backfillSteps = intent.getIntExtra(EXTRA_BACKFILL_STEPS, 0),
                backfillDurationS = intent.getLongExtra(EXTRA_BACKFILL_DURATION_S, 0L),
                backfillStartWallMs = intent.getLongExtra(EXTRA_BACKFILL_START_WALL_MS, 0L),
                autoDetected = intent.getBooleanExtra(EXTRA_AUTO_DETECTED, false),
            )
            ACTION_NOT_TREADMILL -> handleNotTreadmill()
            ACTION_SET_TREADMILL_INCLINE -> {
                val pct = intent.getFloatExtra(EXTRA_INCLINE_PCT, 0f)
                treadmillSession?.setIncline(pct)
                publish()
            }
            ACTION_SET_TREADMILL_SPEED -> {
                val kmh = intent.getDoubleExtra(EXTRA_SPEED_KMH, -1.0)
                treadmillSession?.setEnteredSpeedKmh(if (kmh > 0.0) kmh else null)
                publish()
            }
            ACTION_CONVERT_TO_TREADMILL -> handleConvertOutdoorToTreadmill()
            ACTION_CONVERT_TO_OUTDOOR -> handleConvertTreadmillToOutdoor()
            ACTION_SET_ACTIVITY_OVERRIDE -> {
                val raw = intent.getStringExtra(EXTRA_ACTIVITY_OVERRIDE)
                val ov = raw?.let { runCatching { ActivityOverride.valueOf(it) }.getOrNull() } ?: ActivityOverride.AUTO
                applyActivityOverride(ov)
            }
            ACTION_TOGGLE -> if (state() == TrackingState.IDLE) handleManualStart() else handleStop(null, null, "Stopped from Quick Access")
            ACTION_BOOT_ARM -> handleBootArm()
            ACTION_TRIGGER_GEOFENCE_EXIT -> handleGeofenceExit(intent.getLongExtra(EXTRA_PLACE_ID, -1L))
            ACTION_TRIGGER_GEOFENCE_ENTER -> handleGeofenceEnter(intent.getLongExtra(EXTRA_PLACE_ID, -1L))
            ACTION_TRIGGER_WALKING -> handleWalkingTrigger(TriggerStateMachine.SRC_AR_WALKING)
            ACTION_TRIGGER_SIG_MOTION -> handleWalkingTrigger(TriggerStateMachine.SRC_SIG_MOTION)
            ACTION_PAUSE -> handlePause()
            ACTION_RESUME -> handleResume()
            ACTION_KEEP_GOING -> handleKeepGoing()
            ACTION_STOP -> handleStop(destination = null, labelOverride = null, reason = "Stopped manually by user")
            ACTION_DISCARD_WALK -> handleDiscardNotAWalk()
            else -> if (state() == TrackingState.IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun state() = TrackingStateHolder.current.state

    private fun promoteForeground(isHealthOnly: Boolean = false): Boolean = try {
        val fgsType = if (isHealthOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
        } else if (isHealthOnly) {
            0
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(
            this,
            TrackingNotifications.ID_TRACKING,
            notifications.buildTracking(
                TrackingStateHolder.current,
                units,
                experimentalHyperOsIsland = currentSettings.experimentalHyperOsIsland,
                showPaceInChip = currentSettings.showLivePace,
            ),
            fgsType,
        )
        true
    } catch (e: Exception) {
        Log.w(TAG, "startForeground failed (isHealthOnly=$isHealthOnly)", e)
        false
    }

    private fun handleManualStart() {
        val promoted = promoteForeground()
        if (state() != TrackingState.IDLE) {
            triggerMachine.onManualStart(SystemClock.elapsedRealtimeNanos())
            return
        }
        if (!promoted || !Permissions.hasFineLocation(this)) {
            container.appScope.launch {
                container.triggerLogRepository.log(
                    TriggerStateMachine.SRC_MANUAL,
                    TriggerStateMachine.DEC_IGNORED,
                    "Manual start aborted: fine location or foreground promotion failed",
                )
            }
            shutDown()
            return
        }
        val now = SystemClock.elapsedRealtimeNanos()
        manualStart = true
        armedByAutoTrigger = false
        activeWalkMode = WalkMode.OUTDOOR
        treadmillSession = null
        outdoorToTreadmillMonitor.reset()
        triggerMachine.onManualStart(now)
        enterArmedState(now)
    }

    /**
     * v5 Part 4 (2 & 4): Starts a TREADMILL session using `FOREGROUND_SERVICE_TYPE_HEALTH` (no GPS).
     * Supports manual start as well as auto-detected start with backfilled steps and start timestamp.
     */
    private fun handleStartTreadmill(
        backfillSteps: Int,
        backfillDurationS: Long,
        backfillStartWallMs: Long,
        autoDetected: Boolean,
    ) {
        val promoted = promoteForeground(isHealthOnly = true)
        if (state() != TrackingState.IDLE) return
        if (!promoted) {
            if (autoDetected) {
                notifications.postTreadmillTapToStart(backfillSteps, backfillDurationS)
            }
            shutDown()
            return
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val nowWall = System.currentTimeMillis()
        val startWall = if (backfillStartWallMs > 0L) backfillStartWallMs else nowWall - (backfillDurationS * 1000L)
        activeWalkMode = WalkMode.TREADMILL
        manualStart = !autoDetected
        armedByAutoTrigger = autoDetected
        session = null
        fusion = null
        route.clear()
        outdoorToTreadmillMonitor.reset()
        originPlaceId = null
        destinationPlaceId = null
        autoWalkLabel = "Treadmill"
        batteryStartPct = readBatteryPercentage()

        scope.launch {
            val settings = container.settings.current()
            currentSettings = settings
            units = settings.units
            weightKg = settings.weightKg
            val outdoorModel = container.strideRepository.loadModel()
            val outdoorStride = if (outdoorModel.validSamples >= StrideModel.MIN_SAMPLES_FOR_MODEL) {
                outdoorModel.strideFor(1.8)
            } else {
                null
            }
            val resolvedStride = TreadmillStrideCalibrator.resolveStrideM(
                treadmillStrideM = settings.treadmillStrideM.toDouble(),
                outdoorStrideM = outdoorStride,
            )

            walkId = container.walkRepository.startWalk(
                startTimeMs = startWall,
                originPlaceId = null,
                label = "Treadmill",
                batteryStartPct = batteryStartPct,
                isManualStart = !autoDetected,
                mode = WalkMode.TREADMILL.name,
            )
            walkStartWallMs = startWall
            val resolvedRunStride = if (settings.runStrideM > 0f) settings.runStrideM.toDouble() else RunStrideModel.FALLBACK_RUN_STRIDE_M
            treadmillSession = TreadmillSession(
                startNs = nowNs,
                strideM = resolvedStride,
                weightKg = weightKg.toDouble(),
                initialSteps = backfillSteps.coerceAtLeast(0),
                initialMovingTimeS = backfillDurationS.coerceAtLeast(0L).toDouble(),
                runStrideM = resolvedRunStride,
                startWallMs = startWall,
            ).also {
                it.runDetector.enabled = settings.runDetectionEnabled
                it.runDetector.cadenceThresholdSpm = settings.runCadenceThresholdSpm.toDouble()
                it.segmentTracker.recoveryWalksStayInRun = settings.recoveryWalksStayInRun
                it.segmentTracker.recoveryWalkLimitS = settings.recoveryWalkLimitS.toLong()
            }
            floatingOverlay.onNewWalkStarted(currentSettings)
            TrackingStateHolder.update {
                LiveSnapshot(
                    state = TrackingState.RECORDING,
                    walkId = walkId,
                    startWallMs = startWall,
                    walkMode = WalkMode.TREADMILL,
                    batteryPct = batteryStartPct,
                )
            }
            if (autoDetected) {
                notifications.postTreadmillDetected(backfillSteps, backfillDurationS)
                container.triggerLogRepository.log(
                    source = "TREADMILL_DETECTOR",
                    decision = TriggerStateMachine.DEC_STARTED,
                    reason = "Auto-started treadmill (~$backfillSteps steps, ${backfillDurationS}s)",
                )
            }
            startSensors()
            stepCounter.start()
            startTicker()
            publish(forceNotify = true)
            WidgetUpdater.requestUpdate(this@TrackingService, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this@TrackingService)
        }
    }

    /**
     * v5 Part 4 (2): "Not treadmill" action discards the treadmill session and suppresses detection for 30 min.
     */
    private fun handleNotTreadmill() {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        container.treadmillDetector.suppressFor30Min(nowNs)
        notifications.cancelTreadmillDetected()
        if (state() == TrackingState.IDLE || state() == TrackingState.FINISHING) {
            shutDown()
            return
        }
        val id = walkId
        treadmillSession = null
        session = null
        fusion = null
        activeWalkMode = WalkMode.OUTDOOR
        stopInputs()
        scope.launch {
            withContext(NonCancellable) {
                if (id != 0L) container.walkRepository.deleteWalk(id)
                val msg = "Discarded treadmill session (suppressed 30 min)"
                container.triggerLogRepository.log("TREADMILL_DETECTOR", TriggerStateMachine.DEC_DISCARDED, msg)
                TrackingStateHolder.update {
                    LiveSnapshot(state = TrackingState.IDLE, lastDiscardedMessage = msg)
                }
            }
            triggerMachine.onIdle(SystemClock.elapsedRealtimeNanos())
            WidgetUpdater.requestUpdate(this@TrackingService, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this@TrackingService)
            shutDown()
        }
    }

    /**
     * v5 Part 4 (3): Converts an active OUTDOOR walk to TREADMILL (zero GPS distance, switches to health FGS).
     */
    private fun handleConvertOutdoorToTreadmill() {
        val s = session ?: return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val prevSteps = s.steps
        val prevMovingS = s.movingTimeS
        val outdoorStride = fusion?.strideModel?.takeIf { it.validSamples >= StrideModel.MIN_SAMPLES_FOR_MODEL }?.strideFor(1.8)
        val resolvedStride = TreadmillStrideCalibrator.resolveStrideM(
            treadmillStrideM = currentSettings.treadmillStrideM.toDouble(),
            outdoorStrideM = outdoorStride,
        )
        if (locationUpdatesOn) {
            fused.removeLocationUpdates(locationCallback)
            locationUpdatesOn = false
        }
        session = null
        fusion = null
        route.clear()
        outdoorToTreadmillMonitor.reset()
        activeWalkMode = WalkMode.TREADMILL
        autoWalkLabel = "Treadmill"
        treadmillSession = TreadmillSession(
            startNs = nowNs,
            strideM = resolvedStride,
            weightKg = weightKg.toDouble(),
            initialSteps = prevSteps,
            initialMovingTimeS = prevMovingS,
        )
        promoteForeground(isHealthOnly = true)
        TrackingStateHolder.update {
            it.copy(
                walkMode = WalkMode.TREADMILL,
                promptSwitchToTreadmill = false,
                promptSwitchToOutdoor = false,
                route = emptyList(),
            )
        }
        publish(forceNotify = true)
    }

    /**
     * v5 Part 4 (3): Converts an active TREADMILL session to OUTDOOR (enables GPS & location FGS).
     */
    private fun handleConvertTreadmillToOutdoor() {
        val ts = treadmillSession ?: return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val prevSteps = ts.steps
        val prevDist = ts.distanceM
        treadmillSession = null
        activeWalkMode = WalkMode.OUTDOOR
        autoWalkLabel = null
        outdoorToTreadmillMonitor.reset()
        promoteForeground(isHealthOnly = false)
        scope.launch {
            val strideModel = container.strideRepository.loadModel()
            val f = SpeedFusion(
                strideModel = strideModel,
                config = SpeedFusion.Config(vehicleTestMode = vehicleTestMode, v5StrictGates = true),
            )
            fusion = f
            session = WalkSession(
                fusion = f,
                startNs = nowNs,
                weightKg = weightKg.toDouble(),
                vehicleTestMode = vehicleTestMode,
                enableSmartWaiting = true,
                v5StrictIntegrity = true,
                preRollDistanceM = prevDist,
                preRollSteps = prevSteps,
            )
            startLocationUpdates(AdaptiveGpsController.INTERVAL_FAST_MS, Priority.PRIORITY_HIGH_ACCURACY)
            TrackingStateHolder.update {
                it.copy(
                    walkMode = WalkMode.OUTDOOR,
                    promptSwitchToOutdoor = false,
                    promptSwitchToTreadmill = false,
                )
            }
            publish(forceNotify = true)
        }
    }

    private fun handleBootArm() {
        val promoted = promoteForeground()
        if (state() != TrackingState.IDLE) {
            triggerMachine.onBootArmed(SystemClock.elapsedRealtimeNanos())
            return
        }
        if (!promoted || !Permissions.hasFineLocation(this)) {
            shutDown()
            return
        }
        val now = SystemClock.elapsedRealtimeNanos()
        manualStart = false
        armedByAutoTrigger = false
        if (triggerMachine.onBootArmed(now) is TriggerStateMachine.Action.EnterArmed) {
            enterArmedState(now)
        } else {
            shutDown()
        }
    }

    private fun handleGeofenceExit(placeId: Long) {
        val promoted = promoteForeground()
        if (!Permissions.hasFineLocation(this)) {
            if (state() == TrackingState.IDLE) shutDown()
            return
        }
        scope.launch {
            cachedPlaces = container.placeRepository.getAll()
            val place = cachedPlaces.firstOrNull { it.id == placeId }
            if (place == null) {
                if (state() == TrackingState.IDLE) shutDown()
                return@launch
            }
            val now = SystemClock.elapsedRealtimeNanos()
            if (place.dormant) {
                when (val act = triggerMachine.onWakeInDormantZone(TriggerStateMachine.SRC_GEOFENCE_EXIT, place, now)) {
                    is TriggerStateMachine.Action.EnterProbe -> {
                        if (!promoted) {
                            triggerMachine.onIdle()
                            shutDown()
                            return@launch
                        }
                        manualStart = false
                        armedByAutoTrigger = true
                        originPlaceId = act.zone.id
                        enterArmedState(now, isProbe = true)
                    }
                    is TriggerStateMachine.Action.SetOriginPlace -> {
                        if (originPlaceId == null) {
                            originPlaceId = act.originPlace.id
                            if (autoWalkLabel == null) {
                                autoWalkLabel = TriggerStateMachine.formatPlaceLabel(act.originPlace, null)
                            }
                        }
                    }
                    else -> if (state() == TrackingState.IDLE) shutDown()
                }
                return@launch
            }
            when (val act = triggerMachine.onGeofenceExit(place, now)) {
                is TriggerStateMachine.Action.EnterArmed -> {
                    if (!promoted) {
                        triggerMachine.onIdle()
                        shutDown()
                        return@launch
                    }
                    manualStart = false
                    armedByAutoTrigger = true
                    originPlaceId = act.originPlace?.id
                    enterArmedState(now, isProbe = false)
                }
                is TriggerStateMachine.Action.SetOriginPlace -> {
                    if (originPlaceId == null) {
                        originPlaceId = act.originPlace.id
                        if (autoWalkLabel == null) {
                            autoWalkLabel = TriggerStateMachine.formatPlaceLabel(act.originPlace, null)
                        }
                    }
                }
                else -> if (state() == TrackingState.IDLE) shutDown()
            }
        }
    }

    private fun handleGeofenceEnter(placeId: Long) {
        scope.launch {
            cachedPlaces = container.placeRepository.getAll()
            val place = cachedPlaces.firstOrNull { it.id == placeId } ?: return@launch
            val now = SystemClock.elapsedRealtimeNanos()
            // v5 Part 1 (2): Entering a dormant zone waits 60s with ~0 steps (checked in onV5ArrivalAndStillnessTick)
            if (place.dormant) {
                return@launch
            }
            when (val act = triggerMachine.onGeofenceEnter(place, now)) {
                is TriggerStateMachine.Action.AutoEndWalk -> {
                    setFlashBanner("✓ Arrived at ${place.name}", isGold = false, isArrival = true, nowNs = now)
                    handleStop(
                        destination = act.destinationPlace,
                        labelOverride = act.label,
                        reason = "Auto-ended on geofence ENTER at ${place.name}",
                    )
                }
                else -> Unit
            }
        }
    }

    private fun handleWalkingTrigger(source: String = TriggerStateMachine.SRC_AR_WALKING) {
        val promoted = promoteForeground()
        if (state() != TrackingState.IDLE) {
            triggerMachine.onWalkingTransition(SystemClock.elapsedRealtimeNanos(), lastFix?.lat, lastFix?.lon, cachedPlaces)
            return
        }
        if (!promoted || !Permissions.hasFineLocation(this)) {
            shutDown()
            return
        }
        scope.launch {
            cachedPlaces = container.placeRepository.getAll()
            val now = SystemClock.elapsedRealtimeNanos()
            val fix = lastFix
            val dormantZone = if (fix != null) {
                TriggerStateMachine.findContainingDormantZone(fix.lat, fix.lon, cachedPlaces)
            } else {
                null
            }
            if (dormantZone != null) {
                when (val act = triggerMachine.onWakeInDormantZone(source, dormantZone, now)) {
                    is TriggerStateMachine.Action.EnterProbe -> {
                        manualStart = false
                        armedByAutoTrigger = true
                        originPlaceId = act.zone.id
                        enterArmedState(now, isProbe = true)
                    }
                    else -> shutDown()
                }
                return@launch
            }
            when (val act = triggerMachine.onWalkingTransition(now, fix?.lat, fix?.lon, cachedPlaces)) {
                is TriggerStateMachine.Action.EnterArmed -> {
                    manualStart = false
                    armedByAutoTrigger = true
                    originPlaceId = act.originPlace?.id
                    enterArmedState(now, isProbe = false)
                }
                else -> shutDown()
            }
        }
    }

    private fun handleKeepGoing() {
        val now = SystemClock.elapsedRealtimeNanos()
        triggerMachine.onKeepGoing(now)
        notifications.cancelWalkEndedPrompt()
    }

    private fun enterArmedState(nowNs: Long, isProbe: Boolean = false) {
        TrackingStateHolder.update {
            LiveSnapshot(
                state = TrackingState.ARMED,
                batteryPct = readBatteryPercentage(),
            )
        }
        WidgetUpdater.requestUpdate(this, force = true)
        WalkQuickSettingsTileService.requestTileUpdate(this)
        armedSinceNs = nowNs
        route.clear()
        walkId = 0L
        destinationPlaceId = null
        autoWalkLabel = null
        batteryStartPct = readBatteryPercentage()
        beginning = false
        session = null
        lastFix = null
        pendingPreRollDistanceM = 0.0
        pendingPreRollSteps = 0
        pendingPreRollStartCenter = null
        recentStepTimestampsNs.clear()
        accelVarianceTracker.reset()
        activeFlashBanner = null
        activeFlashIsGold = false
        activeFlashIsArrival = false
        paceMonitor.reset()
        voiceAnnouncer.resetWalkCounters()

        scope.launch {
            cachedPlaces = container.placeRepository.getAll()
            val settings = container.settings.current()
            currentSettings = settings
            units = settings.units
            weightKg = settings.weightKg
            vehicleTestMode = settings.vehicleTestMode
            discardTinyWalks = settings.discardTinyWalks
            adaptiveGps.enabled = settings.adaptiveGps
            paceMonitor.enabled = settings.paceTargetEnabled
            paceMonitor.targetSpeedMps = settings.paceTargetMps.toDouble()
            val strideModel = container.strideRepository.loadModel()
            fusion = SpeedFusion(
                strideModel = strideModel,
                config = SpeedFusion.Config(
                    vehicleTestMode = vehicleTestMode,
                    v5StrictGates = true,
                ),
            )
            TrackingStateHolder.update { it.copy(vehicleTestMode = vehicleTestMode) }
            val priority = if (isProbe) Priority.PRIORITY_BALANCED_POWER_ACCURACY else Priority.PRIORITY_HIGH_ACCURACY
            val interval = if (isProbe) 5_000L else AdaptiveGpsController.INTERVAL_FAST_MS
            startLocationUpdates(interval, priority)
            startSensors()
            stepCounter.start()
            startTicker()
        }
    }

    private fun applyActivityOverride(ov: ActivityOverride) {
        session?.runDetector?.setOverride(ov)
        treadmillSession?.runDetector?.setOverride(ov)
        val isRunNow = (session?.currentActivity ?: treadmillSession?.currentActivity) == SegmentType.RUN
        fusion?.isRunning = isRunNow
        paceMonitor.targetSpeedMps = (if (isRunNow) currentSettings.runPaceTargetMps else currentSettings.paceTargetMps).toDouble()
        publish(forceNotify = true)
    }

    private fun cycleActivityOverride() {
        val cur = session?.runDetector?.override ?: treadmillSession?.runDetector?.override ?: ActivityOverride.AUTO
        val next = when (cur) {
            ActivityOverride.AUTO -> ActivityOverride.FORCE_RUN
            ActivityOverride.FORCE_RUN -> ActivityOverride.FORCE_WALK
            ActivityOverride.FORCE_WALK -> ActivityOverride.AUTO
        }
        applyActivityOverride(next)
    }

    private fun handlePause() {
        val ts = treadmillSession
        if (ts != null) {
            if (state() != TrackingState.RECORDING) return
            ts.pause()
            TrackingStateHolder.update { it.copy(state = TrackingState.PAUSED, isAutoPaused = false, isWaiting = false) }
            publish(forceNotify = true)
            WidgetUpdater.requestUpdate(this, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this)
            return
        }
        val s = session ?: return
        if (state() != TrackingState.RECORDING) return
        s.pause()
        triggerMachine.onPaused()
        TrackingStateHolder.update { it.copy(state = TrackingState.PAUSED, isAutoPaused = false, isWaiting = false) }
        updateLocationIntervalIfNeeded(isPaused = true)
        publish(forceNotify = true)
        WidgetUpdater.requestUpdate(this, force = true)
        WalkQuickSettingsTileService.requestTileUpdate(this)
    }

    private fun handleResume() {
        val ts = treadmillSession
        if (ts != null) {
            if (state() != TrackingState.PAUSED) return
            ts.resume()
            TrackingStateHolder.update { it.copy(state = TrackingState.RECORDING, isAutoPaused = false) }
            publish(forceNotify = true)
            WidgetUpdater.requestUpdate(this, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this)
            return
        }
        val s = session ?: return
        if (state() != TrackingState.PAUSED) return
        s.resume()
        triggerMachine.onResumed(SystemClock.elapsedRealtimeNanos())
        TrackingStateHolder.update { it.copy(state = TrackingState.RECORDING, isAutoPaused = false) }
        updateLocationIntervalIfNeeded(isPaused = false)
        publish(forceNotify = true)
        WidgetUpdater.requestUpdate(this, force = true)
        WalkQuickSettingsTileService.requestTileUpdate(this)
    }

    /**
     * v5 Part 2 (1): "Not a walk" one-tap action from the notification discards the current walk immediately.
     */
    private fun handleDiscardNotAWalk() {
        if (state() == TrackingState.IDLE || state() == TrackingState.FINISHING) {
            shutDown()
            return
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        triggerMachine.onFinishing(nowNs)
        stopInputs()
        val id = walkId
        session = null
        fusion = null
        scope.launch {
            withContext(NonCancellable) {
                if (id != 0L) {
                    container.walkRepository.deleteWalk(id)
                }
                val msg = "Discarded walk (marked 'Not a walk')"
                notifications.postDiscardedTinyWalk(msg)
                container.triggerLogRepository.log(
                    source = TriggerStateMachine.SRC_MANUAL,
                    decision = TriggerStateMachine.DEC_DISCARDED,
                    reason = msg,
                )
                TrackingStateHolder.update {
                    LiveSnapshot(
                        state = TrackingState.IDLE,
                        lastDiscardedMessage = msg,
                    )
                }
            }
            triggerMachine.onIdle(SystemClock.elapsedRealtimeNanos())
            WidgetUpdater.requestUpdate(this@TrackingService, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this@TrackingService)
            shutDown()
        }
    }

    private fun handleStop(destination: Place?, labelOverride: String?, reason: String) {
        when (state()) {
            TrackingState.IDLE -> {
                shutDown()
                return
            }
            TrackingState.FINISHING -> return
            else -> Unit
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        triggerMachine.onFinishing(nowNs)
        if (destination != null) destinationPlaceId = destination.id
        if (labelOverride != null) autoWalkLabel = labelOverride
        TrackingStateHolder.update { it.copy(state = TrackingState.FINISHING) }
        publish(forceNotify = true)
        stopInputs()
        val s = session
        val ts = treadmillSession
        val id = walkId
        val routeSnapshot = route.toList()
        val wasManual = manualStart
        val brokenRecordTitles = recordDetector?.brokenRecords?.map { it.description }.orEmpty()
        scope.launch {
            var completedWalkId: Long? = null
            var discardedMsg: String? = null
            withContext(NonCancellable) {
                if (ts != null && id != 0L) {
                    val endWall = System.currentTimeMillis()
                    notifications.cancelTreadmillDetected()
                    val existing = container.walkRepository.getWalk(id)
                    val moveS = ts.movingTimeS.roundToLong()
                    val segSummary = ts.segmentTracker.buildSummary(id, endWall)
                    val finalWalk = Walk(
                        id = id,
                        startTime = walkStartWallMs,
                        endTime = endWall,
                        distanceM = ts.distanceM,
                        movingTimeS = moveS,
                        pausedTimeS = ts.pausedTimeS.roundToLong(),
                        avgSpeed = ts.avgSpeedMps,
                        maxSpeed = ts.maxSpeedMps,
                        steps = ts.steps,
                        caloriesTotal = ts.calories.totalKcal,
                        caloriesActive = ts.calories.activeKcal,
                        label = existing?.label?.takeIf { it.isNotBlank() } ?: if (segSummary.activity == WalkActivity.RUN) "Treadmill Run" else "Treadmill",
                        batteryStartPct = batteryStartPct,
                        batteryEndPct = readBatteryPercentage(),
                        isManualStart = wasManual,
                        tags = existing?.tags?.takeIf { it.isNotBlank() } ?: "exercise",
                        isSuspect = false,
                        isApproximateDistance = true,
                        mode = WalkMode.TREADMILL.name,
                        treadmillInclinePct = ts.avgInclinePct,
                        treadmillSpeedSource = ts.speedSource.name,
                        activity = segSummary.activity.name,
                        walkDistanceM = segSummary.walkDistanceM,
                        runDistanceM = segSummary.runDistanceM,
                        walkTimeS = segSummary.walkTimeS,
                        runTimeS = segSummary.runTimeS,
                    )
                    container.walkRepository.updateWalk(finalWalk)
                    container.walkRepository.saveSegments(id, segSummary.segments)
                    completedWalkId = id
                    container.triggerLogRepository.log(
                        source = "TREADMILL",
                        decision = TriggerStateMachine.DEC_ENDED,
                        reason = "Saved treadmill #$id (~${ts.distanceM.roundToInt()} m, ${ts.steps} steps, ${moveS}s): $reason",
                        timeMs = endWall,
                    )
                } else if (s != null && id != 0L) {
                    val endWall = System.currentTimeMillis()
                    container.flightRecorder.closeSession(nowNs, endWall)
                    notifications.cancelWalkEndedPrompt()
                    val finalStop = s.finish(nowNs, endWall)
                    val durationS = maxOf(
                        (s.movingTimeS + s.pausedTimeS + s.waitingTimeS).roundToLong(),
                        (endWall - walkStartWallMs) / 1000L,
                    )
                    val pts = container.walkRepository.points(id)
                    val smoothedResult = RtsTrackSmoother.smoothTrackPoints(pts)
                    val effectiveRoute = if (smoothedResult != null && smoothedResult.smoothedPoints.size >= 2) {
                        smoothedResult.smoothedPoints
                    } else {
                        routeSnapshot
                    }
                    // v5 Part 1 (7): Saved distance and simplified route come from the smoothed track
                    // (unless pre-roll/dead-reckoning accrued more verified step distance than the sparse track points).
                    val effectiveDistanceM = if (smoothedResult != null && !s.isApproximateDistance && s.distanceM > 0.0) {
                        minOf(s.distanceM, smoothedResult.smoothedDistanceM.coerceAtLeast(s.distanceM * 0.75))
                    } else {
                        s.distanceM
                    }
                    val integrityVerdict = WalkIntegrityValidator.evaluate(
                        distanceM = effectiveDistanceM,
                        movingTimeS = s.movingTimeS.roundToLong(),
                        steps = s.steps,
                        points = effectiveRoute,
                        vehicleTestMode = vehicleTestMode,
                    )
                    val shouldDiscard = TinyWalkPolicy.shouldDiscard(
                        distanceM = effectiveDistanceM,
                        durationS = durationS,
                        isManualStart = wasManual,
                        discardEnabled = discardTinyWalks,
                    ) || (discardTinyWalks && !wasManual && integrityVerdict.shouldDiscardOnFinish)
                    if (shouldDiscard) {
                        container.walkRepository.deleteWalk(id)
                        val reasonSuffix = integrityVerdict.reasons.firstOrNull()?.let { " · $it" } ?: ""
                        val detail = "Discarded tiny/jitter walk (${effectiveDistanceM.roundToInt()} m, ${durationS}s$reasonSuffix)"
                        discardedMsg = detail
                        notifications.postDiscardedTinyWalk(detail)
                        container.triggerLogRepository.log(
                            source = TriggerStateMachine.SRC_SERVICE,
                            decision = TriggerStateMachine.DEC_DISCARDED,
                            reason = "$detail [$reason]",
                            timeMs = endWall,
                        )
                    } else {
                        if (finalStop != null) {
                            container.stopRepository.recordStop(id, finalStop)
                        }
                        val existing = container.walkRepository.getWalk(id)
                        val pairMap = container.placeRepository.getAllPairNamesMap()
                        val origPlace = cachedPlaces.firstOrNull { it.id == originPlaceId }
                        val destPlace = cachedPlaces.firstOrNull { it.id == destinationPlaceId }
                        val netDispM = if (effectiveRoute.size >= 2) {
                            Geo.distanceM(
                                effectiveRoute.first().lat,
                                effectiveRoute.first().lon,
                                effectiveRoute.last().lat,
                                effectiveRoute.last().lon,
                            )
                        } else {
                            0.0
                        }
                        val smartPairName = PlacePairNamer.autoName(origPlace, destPlace, pairMap)
                        if (smartPairName != null) {
                            autoWalkLabel = smartPairName
                        }
                        autoWalkLabel = WalkDisplayRules.normalizePlaceLabel(
                            originName = origPlace?.name,
                            destinationName = destPlace?.name,
                            existingLabel = autoWalkLabel ?: existing?.label,
                            netDisplacementM = netDispM,
                        )
                        val autoTag = PlacePairNamer.defaultTagForPair(origPlace, destPlace) ?: ""
                        val segSummary = s.segmentTracker.buildSummary(id, endWall)
                        val bestEfforts = BestEffortCalculator.computeFromSmoothedTrack(smoothedResult.points, segSummary.segments)
                        val gapMps = GradeAdjustedPace.computeWalkGapSpeedMps(pts, s.avgSpeed)
                        val candidateForValidation = buildWalk(
                            s = s,
                            endWallMs = endWall,
                            existingLabel = existing?.label,
                            batteryEndPct = readBatteryPercentage(),
                            gapSpeedMps = gapMps,
                            isSuspect = false,
                            autoTag = existing?.tags?.takeIf { it.isNotBlank() } ?: autoTag,
                            newRecords = "",
                            distanceOverrideM = effectiveDistanceM,
                            activitySummary = segSummary,
                            bestEfforts = bestEfforts,
                        )
                        val avgCadSpm = if (candidateForValidation.movingTimeS > 0L) {
                            (candidateForValidation.steps.toDouble() / candidateForValidation.movingTimeS.toDouble()) * 60.0
                        } else {
                            0.0
                        }
                        val activityVerdict = WalkIntegrityValidator.evaluate(
                            walk = candidateForValidation,
                            points = pts,
                            vehicleTestMode = vehicleTestMode,
                            avgCadenceSpm = avgCadSpm,
                            hasImpactSignals = s.runDetector.sawImpactSignal,
                            runDetectionEnabled = currentSettings.runDetectionEnabled,
                        )
                        val isSuspect = !vehicleTestMode && (pts.any { it.isVehicle } || activityVerdict.isSuspect)
                        val finalWalk = candidateForValidation.copy(
                            activity = activityVerdict.relabeledActivity?.name ?: candidateForValidation.activity,
                            isSuspect = isSuspect,
                            newRecords = if (isSuspect) "" else brokenRecordTitles.joinToString("|"),
                        )
                        container.walkRepository.updateWalk(finalWalk)
                        container.walkRepository.saveSegments(id, segSummary.segments)
                        container.walkRepository.saveSimplifiedGeometryForWalk(id, walkStartWallMs, effectiveRoute)
                        if (container.streetGraphProvider.isAvailable && !isSuspect) {
                            container.coverageRepository.processWalk(
                                walk = finalWalk,
                                points = pts,
                                graph = container.streetGraphProvider,
                                dormantPlaces = cachedPlaces,
                                includeRuns = currentSettings.includeRunsInHeatmapAndCoverage,
                            )
                        }
                        completedWalkId = id
                        container.triggerLogRepository.log(
                            source = TriggerStateMachine.SRC_SERVICE,
                            decision = TriggerStateMachine.DEC_ENDED,
                            reason = "Saved walk #$id (${effectiveDistanceM.roundToInt()} m, ${durationS}s, suspect=$isSuspect): $reason",
                            timeMs = endWall,
                        )
                    }
                }
            }
            session = null
            treadmillSession = null
            fusion = null
            activeWalkMode = WalkMode.OUTDOOR
            triggerMachine.onIdle(SystemClock.elapsedRealtimeNanos())
            TrackingStateHolder.update {
                LiveSnapshot(
                    state = TrackingState.IDLE,
                    lastCompletedWalkId = completedWalkId,
                    lastDiscardedMessage = discardedMsg,
                )
            }
            floatingOverlay.update(TrackingStateHolder.current, currentSettings)
            WidgetUpdater.requestUpdate(this@TrackingService, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this@TrackingService)
            shutDown()
        }
    }

    private fun shutDown() {
        stopInputs()
        floatingOverlay.update(TrackingStateHolder.current, currentSettings)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates(intervalMs: Long, priority: Int = Priority.PRIORITY_HIGH_ACCURACY) {
        if (!Permissions.hasFineLocation(this)) return
        if (locationUpdatesOn && currentGpsIntervalMs == intervalMs && currentGpsPriority == priority) return
        if (locationUpdatesOn) {
            fused.removeLocationUpdates(locationCallback)
            locationUpdatesOn = false
        }
        currentGpsIntervalMs = intervalMs
        currentGpsPriority = priority
        val request = LocationRequest.Builder(priority, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            locationUpdatesOn = true
        } catch (e: SecurityException) {
            Log.w(TAG, "Location permission lost", e)
            notifications.postPermissionsNeeded(listOf("Location"))
        }
    }

    private fun updateLocationIntervalIfNeeded(isPaused: Boolean) {
        val now = SystemClock.elapsedRealtimeNanos()
        val f = fusion
        val desired = adaptiveGps.update(
            nowNs = now,
            isPaused = isPaused,
            speedMps = f?.speedMps ?: 0.0,
            speedVariance = f?.filter?.variance ?: 1.0,
            cadenceHz = f?.currentCadenceHz(now) ?: 0.0,
        )
        if (desired != currentGpsIntervalMs || currentGpsPriority != Priority.PRIORITY_HIGH_ACCURACY) {
            startLocationUpdates(desired, Priority.PRIORITY_HIGH_ACCURACY)
        }
    }

    private fun startSensors() {
        if (!stepDetectorOn && Permissions.hasActivityRecognition(this)) {
            val detector = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_DETECTOR)
            if (detector != null) {
                stepDetectorOn = sensorManager.registerListener(sensorListener, detector, SensorManager.SENSOR_DELAY_FASTEST, 0)
            }
        }
        if (!pressureSensorOn) {
            val pressure = sensorManager.getDefaultSensor(Sensor.TYPE_PRESSURE)
            if (pressure != null) {
                pressureSensorOn = sensorManager.registerListener(sensorListener, pressure, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        if (!accelSensorOn) {
            val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            if (accel != null) {
                accelSensorOn = sensorManager.registerListener(sensorListener, accel, SensorManager.SENSOR_DELAY_NORMAL, 500_000)
            }
        }
        if (!rotationSensorOn) {
            val rot = sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
            if (rot != null) {
                rotationSensorOn = sensorManager.registerListener(sensorListener, rot, SensorManager.SENSOR_DELAY_NORMAL, 500_000)
            }
        }
        cancelSignificantMotionWake()
    }

    private fun requestSignificantMotionWake() {
        if (sigMotionRequested) return
        val sig = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        sigMotionRequested = runCatching {
            sensorManager.requestTriggerSensor(sigMotionListener, sig)
        }.getOrDefault(false)
    }

    private fun cancelSignificantMotionWake() {
        if (!sigMotionRequested) return
        val sig = sensorManager.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        runCatching { sensorManager.cancelTriggerSensor(sigMotionListener, sig) }
        sigMotionRequested = false
    }

    private fun stopInputs() {
        tickJob?.cancel()
        tickJob = null
        if (locationUpdatesOn) {
            fused.removeLocationUpdates(locationCallback)
            locationUpdatesOn = false
        }
        if (stepDetectorOn || pressureSensorOn || accelSensorOn || rotationSensorOn) {
            sensorManager.unregisterListener(sensorListener)
            stepDetectorOn = false
            pressureSensorOn = false
            accelSensorOn = false
            rotationSensorOn = false
        }
        stepCounter.stop()
        requestSignificantMotionWake()
    }

    private fun startTicker() {
        tickJob?.cancel()
        tickJob = scope.launch {
            while (isActive) {
                onTick()
                delay(1_000L)
            }
        }
    }

    private fun onLocation(location: Location) {
        if (location.hasBearing()) {
            lastBearingDeg = location.bearing
        }
        val fix = LocationFix(
            elapsedNs = location.elapsedRealtimeNanos,
            wallTimeMs = location.time,
            lat = location.latitude,
            lon = location.longitude,
            accuracyM = if (location.hasAccuracy()) location.accuracy else Float.MAX_VALUE,
            hasSpeed = location.hasSpeed(),
            speedMps = location.speed,
            hasSpeedAccuracy = location.hasSpeedAccuracy(),
            speedAccuracyMps = if (location.hasSpeedAccuracy()) location.speedAccuracyMetersPerSecond else Float.MAX_VALUE,
            hasAltitude = location.hasAltitude(),
            altitudeM = location.altitude,
            verticalAccuracyM = if (location.hasVerticalAccuracy()) location.verticalAccuracyMeters else Float.MAX_VALUE,
        )
        lastFix = fix
        val st = state()
        if (st == TrackingState.FINISHING || st == TrackingState.IDLE) return
        val s = session
        if (s == null) {
            val f = fusion ?: return
            if (triggerMachine.isProbing) {
                val strideM = f.strideModel.strideFor(f.currentCadenceHz(fix.elapsedNs).coerceAtLeast(1.5))
                when (val probeAct = triggerMachine.onProbeFix(fix.elapsedNs, fix.lat, fix.lon, fix.accuracyM, strideM)) {
                    is TriggerStateMachine.Action.PromoteFromProbe -> {
                        originPlaceId = probeAct.originPlace.id
                        pendingPreRollDistanceM = probeAct.preRollDistanceM
                        pendingPreRollSteps = probeAct.preRollSteps
                        pendingPreRollStartCenter = probeAct.startCenter
                        startLocationUpdates(AdaptiveGpsController.INTERVAL_FAST_MS, Priority.PRIORITY_HIGH_ACCURACY)
                        beginRecording()
                    }
                    is TriggerStateMachine.Action.ReturnToDormant -> {
                        TrackingStateHolder.update { LiveSnapshot(state = TrackingState.IDLE) }
                        WidgetUpdater.requestUpdate(this, force = true)
                        WalkQuickSettingsTileService.requestTileUpdate(this)
                        shutDown()
                        return
                    }
                    else -> Unit
                }
                publish()
                return
            }
            if (fix.accuracyM <= MAX_ACCURACY_M) {
                f.onGps(fix.toGpsSample())
                val act = triggerMachine.onLocationFix(
                    nowNs = fix.elapsedNs,
                    lat = fix.lat,
                    lon = fix.lon,
                    accuracyM = fix.accuracyM,
                    places = cachedPlaces,
                )
                if (act is TriggerStateMachine.Action.PromoteToRecording) {
                    if (act.originPlace != null) originPlaceId = act.originPlace.id
                    beginRecording()
                }
            }
            publish()
            return
        }
        if (currentSettings.flightRecorderEnabled) {
            container.flightRecorder.recordGpsFix(fix)
        }
        outdoorToTreadmillMonitor.onLocation(fix.elapsedNs, fix.lat, fix.lon, fix.accuracyM)
        val out = s.onLocation(fix)
        out.point?.let { p ->
            route += RoutePoint(p.lat, p.lon)
            val id = walkId
            scope.launch(Dispatchers.IO) {
                if (container.streetGraphProvider.isAvailable) {
                    container.streetGraphProvider.ensureTilesLoadedNear(p.lat, p.lon, 300.0)
                    val candidates = container.streetGraphProvider.queryCandidatesWithinM(p.lat, p.lon, 20.0)
                    val nearest = candidates.minByOrNull { seg ->
                        MapMatcher.projectOntoPolyline(p.lat, p.lon, seg.points).first
                    }
                    currentLiveSegmentId = nearest?.id
                }
                container.walkRepository.addPoint(
                    TrackPoint(
                        walkId = id,
                        time = p.wallTimeMs,
                        lat = p.lat,
                        lon = p.lon,
                        accuracy = p.accuracyM,
                        gpsSpeed = p.gpsSpeed,
                        fusedSpeed = p.fusedSpeed,
                        cadence = p.cadenceHz,
                        relAltitude = p.relAltitude,
                        isVehicle = p.isVehicle,
                    ),
                )
            }
        }
        publish()
    }

    private fun beginRecording() {
        if (beginning || session != null) return
        val f = fusion ?: return
        beginning = true
        scope.launch {
            val wall = System.currentTimeMillis()
            if (originPlaceId == null) {
                originPlaceId = triggerMachine.originPlace?.id
            }
            val origPlace = cachedPlaces.firstOrNull { it.id == originPlaceId }
            val initialLabel = TriggerStateMachine.formatPlaceLabel(origPlace, null)
            autoWalkLabel = initialLabel
            batteryStartPct = readBatteryPercentage()
            currentLiveSegmentId = null

            // Load prior fingerprints + simplified polylines for Ghost Stickman
            val ghostCandidates = if (originPlaceId != null) {
                container.coverageRepository.getFingerprintsForOrigin(originPlaceId!!)
            } else {
                container.coverageRepository.getAllFingerprints()
            }
            val routeGeoms = container.database.routeGeometryDao().getAll()
                .associate { it.walkId to RouteSimplifier.decode(it.encodedPoints) }
            ghostSession = GhostSession(
                candidatesForOrigin = ghostCandidates,
                routePolylinesByWalkId = routeGeoms,
                ghostSource = currentSettings.ghostSource,
            )

            // Initialize LiveSplitTracker (1000 m metric, 1609.344 m imperial) & LiveRecordDetector
            val splitUnitM = if (units == Units.METRIC) 1000.0 else 1609.344
            splitTracker = LiveSplitTracker(splitUnitM)
            val priorWalks = container.walkRepository.getAllWalks()
            recordDetector = LiveRecordDetector(priorCleanWalks = priorWalks)

            // v5 Part 2 (2): Offer overlay permission on the first walk after engine starts
            val shouldOfferOverlay = !currentSettings.overlayPromptShown &&
                !AndroidSettings.canDrawOverlays(this@TrackingService)
            if (shouldOfferOverlay) {
                container.settings.setOverlayPromptShown(true)
            }

            walkId = container.walkRepository.startWalk(
                startTimeMs = wall,
                originPlaceId = originPlaceId,
                label = initialLabel,
                batteryStartPct = batteryStartPct,
                isManualStart = manualStart,
            )
            walkStartWallMs = wall
            val preRollCenter = pendingPreRollStartCenter
            if (preRollCenter != null) {
                route += preRollCenter
                container.walkRepository.addPoint(
                    TrackPoint(
                        walkId = walkId,
                        time = wall,
                        lat = preRollCenter.lat,
                        lon = preRollCenter.lon,
                        accuracy = 15f,
                        gpsSpeed = null,
                        fusedSpeed = 1.1f,
                        cadence = 1.6f,
                        relAltitude = 0f,
                        isVehicle = false,
                    ),
                )
            }
            if (currentSettings.flightRecorderEnabled) {
                container.flightRecorder.startSession(walkId, wall, enabled = true)
            }
            session = WalkSession(
                fusion = f,
                startNs = SystemClock.elapsedRealtimeNanos(),
                weightKg = weightKg.toDouble(),
                vehicleTestMode = vehicleTestMode,
                enableSmartWaiting = true,
                v5StrictIntegrity = true,
                preRollDistanceM = pendingPreRollDistanceM,
                preRollSteps = pendingPreRollSteps,
            ).also {
                it.runDetector.enabled = currentSettings.runDetectionEnabled
                it.runDetector.cadenceThresholdSpm = currentSettings.runCadenceThresholdSpm.toDouble()
                it.segmentTracker.recoveryWalksStayInRun = currentSettings.recoveryWalksStayInRun
                it.segmentTracker.recoveryWalkLimitS = currentSettings.recoveryWalkLimitS.toLong()
            }
            pendingPreRollDistanceM = 0.0
            pendingPreRollSteps = 0
            pendingPreRollStartCenter = null
            floatingOverlay.onNewWalkStarted(currentSettings)
            TrackingStateHolder.update {
                it.copy(
                    state = TrackingState.RECORDING,
                    walkId = walkId,
                    startWallMs = wall,
                    vehicleTestMode = vehicleTestMode,
                    batteryPct = batteryStartPct,
                    offerOverlayPermissionPrompt = shouldOfferOverlay,
                )
            }
            publish(forceNotify = true)
            WidgetUpdater.requestUpdate(this@TrackingService, force = true)
            WalkQuickSettingsTileService.requestTileUpdate(this@TrackingService)
        }
    }

    private fun onTick() {
        val now = SystemClock.elapsedRealtimeNanos()
        val wall = System.currentTimeMillis()
        val ts = treadmillSession
        if (ts != null) {
            val out = ts.tick(now)
            if (out.autoPausedChanged && !ts.manualPaused) {
                TrackingStateHolder.update {
                    it.copy(
                        state = if (out.isAutoPaused) TrackingState.PAUSED else TrackingState.RECORDING,
                        isAutoPaused = out.isAutoPaused,
                    )
                }
                publish(forceNotify = true)
            }
            if (out.shouldAutoFinish) {
                handleStop(null, "Treadmill", "Auto-finished after cadence < 20 spm for 60 s")
                return
            }
            // Occasional passive lastLocation check to prompt "Outdoors?" if GPS displacement > 60 m while stepping
            if (++tickCount % 15 == 0 && Permissions.hasFineLocation(this)) {
                runCatching {
                    fused.lastLocation.addOnSuccessListener { loc ->
                        if (loc != null && ts.onOptionalLocationCheck(loc.latitude, loc.longitude, loc.accuracy, now)) {
                            TrackingStateHolder.update { it.copy(promptSwitchToOutdoor = true) }
                        }
                    }
                }
            }
            if (tickCount % CHECKPOINT_EVERY_TICKS == 0 && walkId != 0L) {
                val snap = Walk(
                    id = walkId,
                    startTime = walkStartWallMs,
                    endTime = null,
                    distanceM = ts.distanceM,
                    movingTimeS = ts.movingTimeS.roundToLong(),
                    pausedTimeS = ts.pausedTimeS.roundToLong(),
                    avgSpeed = ts.avgSpeedMps,
                    maxSpeed = ts.maxSpeedMps,
                    steps = ts.steps,
                    caloriesTotal = ts.calories.totalKcal,
                    caloriesActive = ts.calories.activeKcal,
                    label = "Treadmill",
                    batteryStartPct = batteryStartPct,
                    isManualStart = manualStart,
                    tags = "exercise",
                    isApproximateDistance = true,
                    mode = WalkMode.TREADMILL.name,
                    treadmillInclinePct = ts.avgInclinePct,
                    treadmillSpeedSource = ts.speedSource.name,
                )
                scope.launch { container.walkRepository.updateWalk(snap) }
            }
            publish()
            if (tickCount % 15 == 0) WidgetUpdater.requestUpdate(this, force = false)
            return
        }
        val f = fusion ?: return
        val s = session
        val calibrations: List<CalibrationSample>

        if (activeFlashBanner != null && now >= flashExpiresAtNs) {
            activeFlashBanner = null
            activeFlashIsGold = false
            activeFlashIsArrival = false
        }

        if (s == null) {
            calibrations = f.tick(now).calibrations
            if (state() == TrackingState.ARMED) {
                if (triggerMachine.isProbing) {
                    if (triggerMachine.checkProbeTimeout(now) is TriggerStateMachine.Action.ReturnToDormant) {
                        TrackingStateHolder.update { LiveSnapshot(state = TrackingState.IDLE) }
                        WidgetUpdater.requestUpdate(this, force = true)
                        WalkQuickSettingsTileService.requestTileUpdate(this)
                        shutDown()
                        return
                    }
                } else if (manualStart && now - armedSinceNs >= MANUAL_ARMED_TIMEOUT_NS) {
                    beginRecording()
                } else if (!manualStart && now - armedSinceNs >= AUTO_ARMED_TIMEOUT_NS) {
                    val reason = "Disarmed after 3m timeout without leaving place radius"
                    // v5 Part 2 (9): Missed-walk alert when a zone EXIT or AR WALKING was seen
                    // but no recording started within 3 min!
                    if (armedByAutoTrigger) {
                        notifications.postMissedWalkAlert("Movement detected earlier, but GPS did not confirm a walk within 3 min.")
                    }
                    container.appScope.launch {
                        container.triggerLogRepository.log(
                            TriggerStateMachine.SRC_SERVICE,
                            TriggerStateMachine.DEC_IGNORED,
                            reason,
                            wall,
                        )
                    }
                    triggerMachine.onIdle()
                    TrackingStateHolder.update { LiveSnapshot(state = TrackingState.IDLE) }
                    WidgetUpdater.requestUpdate(this, force = true)
                    WalkQuickSettingsTileService.requestTileUpdate(this)
                    shutDown()
                    return
                }
            }
        } else {
            val out = s.tick(now, wall)
            calibrations = out.calibrations
            out.vehicleSinceWallMs?.let { since ->
                val id = walkId
                scope.launch { container.walkRepository.markVehicleSince(id, since) }
            }
            out.completedStop?.let { stopEv ->
                val id = walkId
                scope.launch { container.stopRepository.recordStop(id, stopEv) }
            }
            out.completedCrossingWait?.let { waitEv ->
                val id = walkId
                scope.launch { container.stopRepository.recordCrossingWait(id, waitEv) }
            }
            if (out.autoPausedChanged && !s.manualPaused) {
                if (out.isAutoPaused) {
                    triggerMachine.onPaused()
                    TrackingStateHolder.update { it.copy(state = TrackingState.PAUSED, isAutoPaused = true) }
                } else {
                    triggerMachine.onResumed(now)
                    TrackingStateHolder.update { it.copy(state = TrackingState.RECORDING, isAutoPaused = false) }
                }
                publish(forceNotify = true)
                WalkQuickSettingsTileService.requestTileUpdate(this)
            }
            updateLocationIntervalIfNeeded(isPaused = s.paused)

            val isRecordingAndMoving = state() == TrackingState.RECORDING && !s.paused && !s.isWaiting
            if (paceMonitor.update(now, isRecordingAndMoving, f.speedMps)) {
                vibrateGentlePaceAlert()
                voiceAnnouncer.announcePaceAlert(f.speedMps, paceMonitor.targetSpeedMps, units)
            }

            if (!s.paused && !s.isWaiting) {
                val movingS = s.movingTimeS.roundToLong()
                val distM = s.distanceM

                // 1. Live Km Splits (v5 Part 2 item 4)
                val newSplit = splitTracker?.update(distM, movingS)
                if (newSplit != null) {
                    vibrateDoubleSplitTick()
                    setFlashBanner("⚡ ${newSplit.formatBanner(units)}", isGold = true, isArrival = false, nowNs = now)
                    voiceAnnouncer.announceSplit(newSplit, units)
                }

                // 2. Voice every 10 minutes (v5 Part 2 item 5)
                voiceAnnouncer.checkTenMinuteAnnouncement(movingS, distM, units)

                // 3. Live Record Celebration (v5 Part 2 item 7)
                if (!vehicleTestMode && s.vehicle.mode == VehicleDetector.Mode.WALK) {
                    val rec = recordDetector?.checkProgress(
                        currentDistanceM = distM,
                        currentMovingTimeS = movingS,
                        latestKmSplitS = newSplit?.splitDurationS,
                        units = units,
                    )
                    if (rec != null) {
                        vibrateRecordCelebration()
                        setFlashBanner(rec.description, isGold = true, isArrival = false, nowNs = now)
                    }
                }

                // 4. Ghost Stickman & Comparison (v5 Part 2 item 8)
                ghostSession?.onLiveProgress(
                    elapsedMovingS = movingS,
                    cumulativeDistanceM = distM,
                    currentSegmentId = currentLiveSegmentId,
                    currentPosition = lastFix?.let { RoutePoint(it.lat, it.lon) },
                )
            }

            // Check v5 Part 1 (2): 60s dormant-zone arrival auto-finish & 90s/10m "Walk ended?" prompt + 15-min no-movement auto-end
            val isMoving = !s.paused && !s.isWaiting && f.isMovingAt(now)
            while (recentStepTimestampsNs.isNotEmpty() && now - recentStepTimestampsNs.first() > 60 * NS) {
                recentStepTimestampsNs.removeFirst()
            }
            val stepsInLast60s = recentStepTimestampsNs.size
            when (val v5Act = triggerMachine.onV5ArrivalAndStillnessTick(now, isMoving, stepsInLast60s, lastFix?.lat, lastFix?.lon, cachedPlaces)) {
                is TriggerStateMachine.Action.AutoEndWalk -> {
                    v5Act.destinationPlace?.let { dest ->
                        setFlashBanner("✓ Arrived at ${dest.name}", isGold = false, isArrival = true, nowNs = now)
                    }
                    handleStop(
                        destination = v5Act.destinationPlace,
                        labelOverride = v5Act.label,
                        reason = "Auto-ended on arrival / stillness timeout",
                    )
                    return
                }
                is TriggerStateMachine.Action.PromptWalkEnded -> {
                    notifications.postWalkEndedPrompt(v5Act.reason)
                }
                else -> Unit
            }
            val tickAct = triggerMachine.onTick(now, isMoving, lastFix?.lat, lastFix?.lon, cachedPlaces)
            if (tickAct is TriggerStateMachine.Action.AutoEndWalk) {
                handleStop(
                    destination = tickAct.destinationPlace,
                    labelOverride = tickAct.label,
                    reason = "Auto-ended after 15 minutes with no movement",
                )
                return
            }

            // Check v5 Part 4 (3): Outdoor walk with >= 150 steps and displacement < 15 m over 3 min -> prompt "Treadmill?"
            if (!vehicleTestMode && currentSettings.treadmillDetectionEnabled &&
                outdoorToTreadmillMonitor.shouldPromptTreadmill(now, lastFix?.lat, lastFix?.lon, cachedPlaces)
            ) {
                TrackingStateHolder.update { it.copy(promptSwitchToTreadmill = true) }
            }

            if (++tickCount % CHECKPOINT_EVERY_TICKS == 0 && walkId != 0L) {
                val snapshotWalk = buildWalk(s, endWallMs = null, existingLabel = autoWalkLabel, batteryEndPct = null)
                scope.launch { container.walkRepository.updateWalk(snapshotWalk) }
            }
        }
        if (calibrations.isNotEmpty()) {
            val model = f.strideModel
            scope.launch {
                calibrations.forEach { c ->
                    container.strideRepository.save(
                        model,
                        StrideSample(cadence = c.cadenceHz, speed = c.speedMps, stride = c.strideM, time = wall),
                    )
                }
            }
        }
        publish()
        if (tickCount % 15 == 0) WidgetUpdater.requestUpdate(this, force = false)
    }

    private fun setFlashBanner(text: String, isGold: Boolean, isArrival: Boolean, nowNs: Long) {
        activeFlashBanner = text
        activeFlashIsGold = isGold
        activeFlashIsArrival = isArrival
        flashExpiresAtNs = nowNs + FLASH_BANNER_DURATION_NS
    }

    private fun getVibrator(): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Vibrator::class.java)
        }
    }.getOrNull()

    private fun vibrateGentlePaceAlert() {
        runCatching {
            val v = getVibrator()
            if (v?.hasVibrator() == true) {
                v.vibrate(VibrationEffect.createOneShot(180L, 110))
            }
        }
    }

    /** v5 Part 2 (4): Double haptic tick at each km split. */
    private fun vibrateDoubleSplitTick() {
        runCatching {
            val v = getVibrator()
            if (v?.hasVibrator() == true) {
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 55, 90, 75), intArrayOf(0, 180, 0, 220), -1))
            }
        }
    }

    /** v5 Part 2 (7): Celebratory haptic pattern when breaking a personal record mid-walk. */
    private fun vibrateRecordCelebration() {
        runCatching {
            val v = getVibrator()
            if (v?.hasVibrator() == true) {
                v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 60, 70, 60, 70, 130), intArrayOf(0, 170, 0, 200, 0, 255), -1))
            }
        }
    }

    private var cachedBatteryPct: Int? = null
    private var lastBatteryReadNs: Long = 0L

    private fun readBatteryPercentage(): Int? {
        val now = SystemClock.elapsedRealtimeNanos()
        if (cachedBatteryPct != null && now - lastBatteryReadNs < 30 * NS) {
            return cachedBatteryPct
        }
        val pct = runCatching {
            val bm = getSystemService(BatteryManager::class.java)
            bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        }.getOrNull()
        cachedBatteryPct = pct
        lastBatteryReadNs = now
        return pct
    }

    private fun publish(forceNotify: Boolean = false) {
        val now = SystemClock.elapsedRealtimeNanos()
        val ts = treadmillSession
        if (ts != null) {
            if (currentSettings.flightRecorderEnabled) {
                val rd = ts.runDetector
                container.flightRecorder.recordRunMetrics(
                    timeNs = now,
                    wallMs = System.currentTimeMillis(),
                    impactPeakMps2 = rd.lastImpactPeakMps2,
                    cadenceSpm = rd.lastCadenceSpm,
                    flightGap = rd.lastFlightGap,
                    activity = rd.currentActivity.name,
                    signalCount = rd.lastSignalCount,
                )
            }
            val bat = readBatteryPercentage()
            TrackingStateHolder.update {
                it.copy(
                    walkMode = WalkMode.TREADMILL,
                    distanceM = ts.distanceM,
                    movingTimeS = ts.movingTimeS.roundToLong(),
                    avgSpeed = ts.avgSpeedMps,
                    speedMps = ts.speedMps,
                    cadenceHz = ts.cadenceHz10s(now),
                    steps = ts.steps,
                    caloriesTotal = ts.calories.totalKcal,
                    caloriesActive = ts.calories.activeKcal,
                    isAutoPaused = ts.isAutoPaused && !ts.manualPaused,
                    batteryPct = bat,
                    treadmillInclinePct = ts.inclinePct,
                    treadmillEnteredSpeedKmh = ts.enteredSpeedKmh,
                    treadmillSpeedSource = ts.speedSource,
                    currentActivity = ts.currentActivity,
                    activityOverride = ts.runDetector.override,
                    runPaceTargetMps = currentSettings.runPaceTargetMps,
                )
            }
            val latestSnapshot = TrackingStateHolder.current
            floatingOverlay.update(latestSnapshot, currentSettings)
            val st = state()
            if (st != TrackingState.IDLE && (forceNotify || now - lastNotifyNs >= NOTIFY_EVERY_NS)) {
                lastNotifyNs = now
                notifications.updateTracking(
                    latestSnapshot,
                    units,
                    experimentalHyperOsIsland = currentSettings.experimentalHyperOsIsland,
                    showPaceInChip = currentSettings.showLivePace,
                )
            }
            return
        }
        val f = fusion
        val s = session
        if (s != null && currentSettings.flightRecorderEnabled) {
            val rd = s.runDetector
            container.flightRecorder.recordRunMetrics(
                timeNs = now,
                wallMs = System.currentTimeMillis(),
                impactPeakMps2 = rd.lastImpactPeakMps2,
                cadenceSpm = rd.lastCadenceSpm,
                flightGap = rd.lastFlightGap,
                activity = rd.currentActivity.name,
                signalCount = rd.lastSignalCount,
            )
        }
        val fix = lastFix
        val fixAge = fix?.let { now - it.elapsedNs }
        val accuracy = when {
            fix == null || fixAge == null || fixAge > 10 * NS || fix.accuracyM > MAX_ACCURACY_M -> AccuracyLevel.POOR
            fix.accuracyM <= 10f && f?.gpsAvailable(now) == true -> AccuracyLevel.GOOD
            else -> AccuracyLevel.FAIR
        }
        val routeCopy = if (route.size != TrackingStateHolder.current.route.size) route.toList() else TrackingStateHolder.current.route
        val cals = s?.calories?.totals()
        val bat = readBatteryPercentage()
        val curSpeed = f?.speedMps?.let { v -> if (v < 0.1) 0.0 else v } ?: 0.0
        val ghostSt = ghostSession?.currentStatus
        val belowTarget = currentSettings.paceTargetEnabled &&
            state() == TrackingState.RECORDING &&
            s?.paused == false &&
            s.isWaiting == false &&
            curSpeed < currentSettings.paceTargetMps

        TrackingStateHolder.update {
            it.copy(
                distanceM = s?.distanceM ?: 0.0,
                movingTimeS = s?.movingTimeS?.toLong() ?: 0L,
                avgSpeed = s?.avgSpeed ?: 0.0,
                speedMps = curSpeed,
                gpsSpeedMps = f?.lastGpsDopplerSpeedMps,
                cadenceHz = f?.currentCadenceHz(now) ?: 0.0,
                steps = s?.steps ?: 0,
                accuracy = accuracy,
                accuracyM = fix?.accuracyM?.takeIf { a -> a < Float.MAX_VALUE },
                position = fix?.takeIf { x -> x.accuracyM <= MAX_ACCURACY_M }?.let { x -> RoutePoint(x.lat, x.lon) } ?: it.position,
                bearingDeg = lastBearingDeg,
                route = routeCopy,
                inVehicle = s?.vehicle?.mode == VehicleDetector.Mode.VEHICLE,
                vehicleTestMode = vehicleTestMode,
                isAutoPaused = s?.stopDetector?.isAutoPaused == true && !s.manualPaused,
                isWaiting = s?.isWaiting == true,
                currentWaitS = s?.currentWaitS ?: 0L,
                totalWaitingTimeS = s?.waitingTimeS?.roundToLong() ?: 0L,
                caloriesTotal = cals?.totalKcal ?: 0.0,
                caloriesActive = cals?.activeKcal ?: 0.0,
                elevationGainM = s?.elevation?.elevationGainM ?: 0.0,
                floors = s?.elevation?.floors ?: 0,
                gpsIntervalMs = currentGpsIntervalMs,
                strideCalibration = f?.strideModel?.calibration ?: 0.0,
                batteryPct = bat,
                lastFixElapsedNs = fix?.elapsedNs ?: it.lastFixElapsedNs,
                ghostBanner = ghostSt?.bannerText,
                ghostPosition = ghostSt?.ghostPosition,
                ghostGapDistanceM = ghostSt?.gapDistanceM ?: 0.0,
                ghostDeltaS = ghostSt?.deltaVsSelectedS,
                ghostRouteCounterSummary = ghostSt?.routeCounterSummary,
                completedSplits = splitTracker?.completedSplits.orEmpty(),
                activeFlashBanner = activeFlashBanner,
                activeFlashIsGold = activeFlashIsGold,
                activeFlashIsArrival = activeFlashIsArrival,
                paceTargetEnabled = currentSettings.paceTargetEnabled,
                paceTargetMps = if (s?.currentActivity == SegmentType.RUN) currentSettings.runPaceTargetMps else currentSettings.paceTargetMps,
                isBelowPaceTarget = belowTarget,
                currentActivity = s?.currentActivity ?: SegmentType.WALK,
                activityOverride = s?.runDetector?.override ?: ActivityOverride.AUTO,
                runPaceTargetMps = currentSettings.runPaceTargetMps,
            )
        }
        val latestSnapshot = TrackingStateHolder.current
        floatingOverlay.update(latestSnapshot, currentSettings)

        val st = state()
        if (st != TrackingState.IDLE && (forceNotify || now - lastNotifyNs >= NOTIFY_EVERY_NS)) {
            lastNotifyNs = now
            notifications.updateTracking(
                latestSnapshot,
                units,
                experimentalHyperOsIsland = currentSettings.experimentalHyperOsIsland,
                showPaceInChip = currentSettings.showLivePace,
            )
        }
    }

    private fun buildWalk(
        s: WalkSession,
        endWallMs: Long?,
        existingLabel: String?,
        batteryEndPct: Int?,
        gapSpeedMps: Double = s.avgSpeed,
        isSuspect: Boolean = false,
        autoTag: String = "",
        newRecords: String = "",
        distanceOverrideM: Double = s.distanceM,
        activitySummary: SessionSegmentTracker.SessionActivitySummary? = null,
        bestEfforts: BestEffortCalculator.BestEfforts? = null,
    ): Walk {
        val cals = s.calories.totals()
        val label = autoWalkLabel ?: existingLabel
        val avgSpd = if (s.movingTimeS > 1.0) distanceOverrideM / s.movingTimeS else 0.0
        return Walk(
            id = walkId,
            startTime = walkStartWallMs,
            endTime = endWallMs,
            distanceM = distanceOverrideM,
            movingTimeS = s.movingTimeS.roundToLong(),
            pausedTimeS = s.pausedTimeS.roundToLong(),
            avgSpeed = avgSpd,
            maxSpeed = s.maxSpeed,
            steps = s.steps,
            caloriesTotal = cals.totalKcal,
            caloriesActive = cals.activeKcal,
            elevationGainM = s.elevation.elevationGainM,
            floors = s.elevation.floors,
            label = label,
            originPlaceId = originPlaceId,
            destinationPlaceId = destinationPlaceId,
            batteryStartPct = batteryStartPct,
            batteryEndPct = batteryEndPct,
            isManualStart = manualStart,
            tags = autoTag,
            isSuspect = isSuspect,
            gapSpeedMps = gapMpsOrDefault(gapSpeedMps, avgSpd),
            waitingTimeS = s.waitingTimeS.roundToLong(),
            newRecords = newRecords,
            isApproximateDistance = s.isApproximateDistance,
            isLowQualityStride = s.isLowQualityStride,
            activity = activitySummary?.activity?.name ?: WalkActivity.WALK.name,
            walkDistanceM = activitySummary?.walkDistanceM ?: distanceOverrideM,
            runDistanceM = activitySummary?.runDistanceM ?: 0.0,
            walkTimeS = activitySummary?.walkTimeS ?: s.movingTimeS.roundToLong(),
            runTimeS = activitySummary?.runTimeS ?: 0L,
            best1kS = bestEfforts?.best1kS,
            best1MiS = bestEfforts?.best1MiS,
            best5kS = bestEfforts?.best5kS,
            best10kS = bestEfforts?.best10kS,
        )
    }

    private fun gapMpsOrDefault(gap: Double, avg: Double): Double = if (gap > 0.0) gap else avg

    override fun onDestroy() {
        settingsJob?.cancel()
        stopInputs()
        floatingOverlay.destroy()
        voiceAnnouncer.shutdown()
        val s = session
        if (s != null && walkId != 0L) {
            val w = buildWalk(s, System.currentTimeMillis(), autoWalkLabel, readBatteryPercentage())
            container.appScope.launch { container.walkRepository.updateWalk(w) }
        }
        session = null
        fusion = null
        TrackingStateHolder.update { it.copy(state = TrackingState.IDLE) }
        scope.cancel()
        super.onDestroy()
    }
}
