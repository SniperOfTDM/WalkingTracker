package com.you.walkingtracker.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.you.walkingtracker.ways.GhostSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONObject

enum class Units { METRIC, IMPERIAL }

enum class SpeedUnitOption { FOLLOW_UNITS, KMH, MPH, MPS }

enum class ThemeMode { LIGHT, DARK, AUTO }

enum class BiometricTimeout(val label: String, val seconds: Long) {
    IMMEDIATE("Immediate (0 s)", 0L),
    S30("After 30 s", 30L),
    M5("After 5 min", 300L),
}

enum class OverlayMode(val label: String) {
    ISLAND("Island (Top Cutout Pill)"),
    BUBBLE("Bubble (Edge Snap)"),
}

data class Settings(
    val stepGoal: Int = 8000,
    val weightKg: Float = 70f,
    val units: Units = Units.METRIC,
    val onboardingDone: Boolean = false,
    val adaptiveGps: Boolean = true,
    val vehicleTestMode: Boolean = false,
    val speedUnitOption: SpeedUnitOption = SpeedUnitOption.KMH,
    val discardTinyWalks: Boolean = true,
    /** v5 Part 3 (10): Dark-first default — never use light mode by default. */
    val themeMode: ThemeMode = ThemeMode.DARK,
    val paceTargetEnabled: Boolean = false,
    /** Target speed in m/s (default ~1.25 m/s = 4.5 km/h). */
    val paceTargetMps: Float = 1.25f,
    val dailySummaryEnabled: Boolean = false,
    val dailySummaryHour: Int = 21,
    val dailySummaryMinute: Int = 0,
    val lastBootTimeMs: Long = 0L,
    val lastBootResult: String = "Never run",
    val reimportWaysHint: Boolean = false,
    val useSystemColors: Boolean = false,
    /** v5 Part 3 (10): Glow effects toggle (default ON). */
    val glowEffects: Boolean = true,
    /** v5 Part 3 (4): Weekly report Sunday 20:00 notification toggle (default ON). */
    val weeklyReportEnabled: Boolean = true,
    /** v5 Part 3 (5): Configurable streak min walk distance (default 500 m) & step % (default 50%). */
    val streakMinWalkDistanceM: Int = 500,
    val streakMinGoalPct: Int = 50,
    /** v5 Part 3 (6): SAF folder URI for weekly automatic JSON backups. */
    val backupFolderUri: String = "",
    /** v5 Part 3 (9): Optional Biometric Lock (default OFF) + timeout + hide in Recents (FLAG_SECURE). */
    val biometricLockEnabled: Boolean = false,
    val biometricTimeout: BiometricTimeout = BiometricTimeout.S30,
    val hideInRecents: Boolean = false,
    /** v5 Part 2 (2): Floating Overlay (Island / Bubble), default OFF until permission is granted. */
    val overlayEnabled: Boolean = false,
    val overlayMode: OverlayMode = OverlayMode.ISLAND,
    val overlaySizeScale: Float = 1.0f,
    val overlayOpacity: Float = 0.90f,
    val overlayPromptShown: Boolean = false,
    /** Floating Island Addon: Remember tucked state across walks (default OFF), expand hint counter, saved positions. */
    val overlayRememberTucked: Boolean = false,
    val overlayTucked: Boolean = false,
    val overlayExpandHintCount: Int = 0,
    val overlayIslandX: Int = 0,
    val overlayIslandY: Int = -1,
    val overlayBubbleX: Int = Int.MIN_VALUE,
    val overlayBubbleY: Int = -1,
    /** v5 Part 2 (3): Experimental HyperOS focus notification flag (default OFF). */
    val experimentalHyperOsIsland: Boolean = false,
    /** v5 Part 2 (4): Toggle speed vs pace (min/km) readout in Live Walk sheet & Floating Overlay. */
    val showLivePace: Boolean = false,
    /** v5 Part 2 (5): Offline Voice Announcements (default OFF). */
    val voiceEnabled: Boolean = false,
    val voiceEveryKm: Boolean = true,
    val voiceEvery10Min: Boolean = false,
    val voicePaceAlerts: Boolean = true,
    val voiceHeadphonesOnly: Boolean = true,
    /** v5 Part 2 (8): Selectable Ghost Stickman comparison source (Best / Last / Average). */
    val ghostSource: GhostSource = GhostSource.BEST,
    /** v5 Part 2 (9): Last ISO date (yyyy-MM-dd) a daily health check alert was posted. */
    val lastHealthAlertDate: String = "",
    /** v5 Part 2 (10): Step Goal Nudge at 18:00 (configurable hour, toggleable). */
    val stepGoalNudgeEnabled: Boolean = true,
    val stepGoalNudgeHour: Int = 18,
    /** v5 Part 1 (8): Per-walk raw Flight Recorder (.ndjson.gz), default ON, auto-deleted after 60 days. */
    val flightRecorderEnabled: Boolean = true,
    /** v5 Part 4 (2 & 9): Automatic treadmill detection (default ON) & "Ask before starting" (default OFF). */
    val treadmillDetectionEnabled: Boolean = true,
    val treadmillAskBeforeStarting: Boolean = false,
    /** v5 Part 4 (4): Separate calibrated treadmill stride in meters (<= 0 means uncalibrated -> fallback outdoor, then 0.70 m). */
    val treadmillStrideM: Float = 0f,
    val treadmillStrideSamples: Int = 0,
    /** v5 Part 4 (6): One-time hint on the Live Treadmill screen. */
    val treadmillHintShown: Boolean = false,
    /** v5 Part 5 (2, 6, 8): Running Mode settings (default ON, 155 spm, separate run pace target, include runs in heatmap/coverage). */
    val runDetectionEnabled: Boolean = true,
    val runCadenceThresholdSpm: Int = 155,
    /** Separate run pace target in m/s (default 2.78 m/s = 10.0 km/h = 6:00 /km). */
    val runPaceTargetMps: Float = 2.78f,
    val includeRunsInHeatmapAndCoverage: Boolean = true,
    /** Separate calibrated run stride in meters (<= 0 means uncalibrated -> fallback 1.0 m). */
    val runStrideM: Float = 0f,
    val runStrideSamples: Int = 0,
    /** v5 Part 5 Addon: Recovery walks stay part of the run (default ON) & limit in seconds (default 120, range 30..300). */
    val recoveryWalksStayInRun: Boolean = true,
    val recoveryWalkLimitS: Int = 120,
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    private object Keys {
        val STEP_GOAL = intPreferencesKey("step_goal")
        val WEIGHT_KG = floatPreferencesKey("weight_kg")
        val UNITS = stringPreferencesKey("units")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val ADAPTIVE_GPS = booleanPreferencesKey("adaptive_gps")
        val VEHICLE_TEST_MODE = booleanPreferencesKey("vehicle_test_mode")
        val SPEED_UNIT_OPTION = stringPreferencesKey("speed_unit_option")
        val DISCARD_TINY_WALKS = booleanPreferencesKey("discard_tiny_walks")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val PACE_TARGET_ENABLED = booleanPreferencesKey("pace_target_enabled")
        val PACE_TARGET_MPS = floatPreferencesKey("pace_target_mps")
        val DAILY_SUMMARY_ENABLED = booleanPreferencesKey("daily_summary_enabled")
        val DAILY_SUMMARY_HOUR = intPreferencesKey("daily_summary_hour")
        val DAILY_SUMMARY_MINUTE = intPreferencesKey("daily_summary_minute")
        val LAST_BOOT_TIME_MS = longPreferencesKey("last_boot_time_ms")
        val LAST_BOOT_RESULT = stringPreferencesKey("last_boot_result")
        val REIMPORT_WAYS_HINT = booleanPreferencesKey("reimport_ways_hint")
        val USE_SYSTEM_COLORS = booleanPreferencesKey("use_system_colors")
        val GLOW_EFFECTS = booleanPreferencesKey("glow_effects")
        val WEEKLY_REPORT_ENABLED = booleanPreferencesKey("weekly_report_enabled")
        val STREAK_MIN_WALK_M = intPreferencesKey("streak_min_walk_m")
        val STREAK_MIN_GOAL_PCT = intPreferencesKey("streak_min_goal_pct")
        val BACKUP_FOLDER_URI = stringPreferencesKey("backup_folder_uri")
        val BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val BIOMETRIC_TIMEOUT = stringPreferencesKey("biometric_timeout")
        val HIDE_IN_RECENTS = booleanPreferencesKey("hide_in_recents")

        // v5 Part 2 keys
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val OVERLAY_MODE = stringPreferencesKey("overlay_mode")
        val OVERLAY_SIZE_SCALE = floatPreferencesKey("overlay_size_scale")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")
        val OVERLAY_PROMPT_SHOWN = booleanPreferencesKey("overlay_prompt_shown")
        val OVERLAY_REMEMBER_TUCKED = booleanPreferencesKey("overlay_remember_tucked")
        val OVERLAY_TUCKED = booleanPreferencesKey("overlay_tucked")
        val OVERLAY_EXPAND_HINT_COUNT = intPreferencesKey("overlay_expand_hint_count")
        val OVERLAY_ISLAND_X = intPreferencesKey("overlay_island_x")
        val OVERLAY_ISLAND_Y = intPreferencesKey("overlay_island_y")
        val OVERLAY_BUBBLE_X = intPreferencesKey("overlay_bubble_x")
        val OVERLAY_BUBBLE_Y = intPreferencesKey("overlay_bubble_y")
        val EXPERIMENTAL_HYPEROS_ISLAND = booleanPreferencesKey("experimental_hyperos_island")
        val SHOW_LIVE_PACE = booleanPreferencesKey("show_live_pace")
        val VOICE_ENABLED = booleanPreferencesKey("voice_enabled")
        val VOICE_EVERY_KM = booleanPreferencesKey("voice_every_km")
        val VOICE_EVERY_10_MIN = booleanPreferencesKey("voice_every_10_min")
        val VOICE_PACE_ALERTS = booleanPreferencesKey("voice_pace_alerts")
        val VOICE_HEADPHONES_ONLY = booleanPreferencesKey("voice_headphones_only")
        val GHOST_SOURCE = stringPreferencesKey("ghost_source")
        val LAST_HEALTH_ALERT_DATE = stringPreferencesKey("last_health_alert_date")
        val STEP_GOAL_NUDGE_ENABLED = booleanPreferencesKey("step_goal_nudge_enabled")
        val STEP_GOAL_NUDGE_HOUR = intPreferencesKey("step_goal_nudge_hour")
        val FLIGHT_RECORDER_ENABLED = booleanPreferencesKey("flight_recorder_enabled")
        // v5 Part 4 Treadmill keys
        val TREADMILL_DETECTION_ENABLED = booleanPreferencesKey("treadmill_detection_enabled")
        val TREADMILL_ASK_BEFORE_STARTING = booleanPreferencesKey("treadmill_ask_before_starting")
        val TREADMILL_STRIDE_M = floatPreferencesKey("treadmill_stride_m")
        val TREADMILL_STRIDE_SAMPLES = intPreferencesKey("treadmill_stride_samples")
        val TREADMILL_HINT_SHOWN = booleanPreferencesKey("treadmill_hint_shown")
        // v5 Part 5 Running keys
        val RUN_DETECTION_ENABLED = booleanPreferencesKey("run_detection_enabled")
        val RUN_CADENCE_THRESHOLD_SPM = intPreferencesKey("run_cadence_threshold_spm")
        val RUN_PACE_TARGET_MPS = floatPreferencesKey("run_pace_target_mps")
        val INCLUDE_RUNS_IN_HEATMAP_COVERAGE = booleanPreferencesKey("include_runs_in_heatmap_coverage")
        val RUN_STRIDE_M = floatPreferencesKey("run_stride_m")
        val RUN_STRIDE_SAMPLES = intPreferencesKey("run_stride_samples")
        val RECOVERY_WALKS_STAY_IN_RUN = booleanPreferencesKey("recovery_walks_stay_in_run")
        val RECOVERY_WALK_LIMIT_S = intPreferencesKey("recovery_walk_limit_s")
    }

    val settings: Flow<Settings> = context.dataStore.data.map { p ->
        Settings(
            stepGoal = p[Keys.STEP_GOAL] ?: 8000,
            weightKg = p[Keys.WEIGHT_KG] ?: 70f,
            units = p[Keys.UNITS]?.let { runCatching { Units.valueOf(it) }.getOrNull() } ?: Units.METRIC,
            onboardingDone = p[Keys.ONBOARDING_DONE] ?: false,
            adaptiveGps = p[Keys.ADAPTIVE_GPS] ?: true,
            vehicleTestMode = p[Keys.VEHICLE_TEST_MODE] ?: false,
            speedUnitOption = p[Keys.SPEED_UNIT_OPTION]?.let { runCatching { SpeedUnitOption.valueOf(it) }.getOrNull() }
                ?: SpeedUnitOption.KMH,
            discardTinyWalks = p[Keys.DISCARD_TINY_WALKS] ?: true,
            themeMode = p[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            paceTargetEnabled = p[Keys.PACE_TARGET_ENABLED] ?: false,
            paceTargetMps = p[Keys.PACE_TARGET_MPS] ?: 1.25f,
            dailySummaryEnabled = p[Keys.DAILY_SUMMARY_ENABLED] ?: false,
            dailySummaryHour = p[Keys.DAILY_SUMMARY_HOUR] ?: 21,
            dailySummaryMinute = p[Keys.DAILY_SUMMARY_MINUTE] ?: 0,
            lastBootTimeMs = p[Keys.LAST_BOOT_TIME_MS] ?: 0L,
            lastBootResult = p[Keys.LAST_BOOT_RESULT] ?: "Never run",
            reimportWaysHint = p[Keys.REIMPORT_WAYS_HINT] ?: false,
            useSystemColors = p[Keys.USE_SYSTEM_COLORS] ?: false,
            glowEffects = p[Keys.GLOW_EFFECTS] ?: true,
            weeklyReportEnabled = p[Keys.WEEKLY_REPORT_ENABLED] ?: true,
            streakMinWalkDistanceM = p[Keys.STREAK_MIN_WALK_M] ?: 500,
            streakMinGoalPct = p[Keys.STREAK_MIN_GOAL_PCT] ?: 50,
            backupFolderUri = p[Keys.BACKUP_FOLDER_URI] ?: "",
            biometricLockEnabled = p[Keys.BIOMETRIC_LOCK_ENABLED] ?: false,
            biometricTimeout = p[Keys.BIOMETRIC_TIMEOUT]?.let { runCatching { BiometricTimeout.valueOf(it) }.getOrNull() }
                ?: BiometricTimeout.S30,
            hideInRecents = p[Keys.HIDE_IN_RECENTS] ?: false,
            overlayEnabled = p[Keys.OVERLAY_ENABLED] ?: false,
            overlayMode = p[Keys.OVERLAY_MODE]?.let { runCatching { OverlayMode.valueOf(it) }.getOrNull() }
                ?: OverlayMode.ISLAND,
            overlaySizeScale = p[Keys.OVERLAY_SIZE_SCALE] ?: 1.0f,
            overlayOpacity = p[Keys.OVERLAY_OPACITY] ?: 0.90f,
            overlayPromptShown = p[Keys.OVERLAY_PROMPT_SHOWN] ?: false,
            overlayRememberTucked = p[Keys.OVERLAY_REMEMBER_TUCKED] ?: false,
            overlayTucked = p[Keys.OVERLAY_TUCKED] ?: false,
            overlayExpandHintCount = p[Keys.OVERLAY_EXPAND_HINT_COUNT] ?: 0,
            overlayIslandX = p[Keys.OVERLAY_ISLAND_X] ?: 0,
            overlayIslandY = p[Keys.OVERLAY_ISLAND_Y] ?: -1,
            overlayBubbleX = p[Keys.OVERLAY_BUBBLE_X] ?: Int.MIN_VALUE,
            overlayBubbleY = p[Keys.OVERLAY_BUBBLE_Y] ?: -1,
            experimentalHyperOsIsland = p[Keys.EXPERIMENTAL_HYPEROS_ISLAND] ?: false,
            showLivePace = p[Keys.SHOW_LIVE_PACE] ?: false,
            voiceEnabled = p[Keys.VOICE_ENABLED] ?: false,
            voiceEveryKm = p[Keys.VOICE_EVERY_KM] ?: true,
            voiceEvery10Min = p[Keys.VOICE_EVERY_10_MIN] ?: false,
            voicePaceAlerts = p[Keys.VOICE_PACE_ALERTS] ?: true,
            voiceHeadphonesOnly = p[Keys.VOICE_HEADPHONES_ONLY] ?: true,
            ghostSource = p[Keys.GHOST_SOURCE]?.let { runCatching { GhostSource.valueOf(it) }.getOrNull() }
                ?: GhostSource.BEST,
            lastHealthAlertDate = p[Keys.LAST_HEALTH_ALERT_DATE] ?: "",
            stepGoalNudgeEnabled = p[Keys.STEP_GOAL_NUDGE_ENABLED] ?: true,
            stepGoalNudgeHour = p[Keys.STEP_GOAL_NUDGE_HOUR] ?: 18,
            flightRecorderEnabled = p[Keys.FLIGHT_RECORDER_ENABLED] ?: true,
            treadmillDetectionEnabled = p[Keys.TREADMILL_DETECTION_ENABLED] ?: true,
            treadmillAskBeforeStarting = p[Keys.TREADMILL_ASK_BEFORE_STARTING] ?: false,
            treadmillStrideM = p[Keys.TREADMILL_STRIDE_M] ?: 0f,
            treadmillStrideSamples = p[Keys.TREADMILL_STRIDE_SAMPLES] ?: 0,
            treadmillHintShown = p[Keys.TREADMILL_HINT_SHOWN] ?: false,
            runDetectionEnabled = p[Keys.RUN_DETECTION_ENABLED] ?: true,
            runCadenceThresholdSpm = p[Keys.RUN_CADENCE_THRESHOLD_SPM] ?: 155,
            runPaceTargetMps = p[Keys.RUN_PACE_TARGET_MPS] ?: 2.78f,
            includeRunsInHeatmapAndCoverage = p[Keys.INCLUDE_RUNS_IN_HEATMAP_COVERAGE] ?: true,
            runStrideM = p[Keys.RUN_STRIDE_M] ?: 0f,
            runStrideSamples = p[Keys.RUN_STRIDE_SAMPLES] ?: 0,
            recoveryWalksStayInRun = p[Keys.RECOVERY_WALKS_STAY_IN_RUN] ?: true,
            recoveryWalkLimitS = p[Keys.RECOVERY_WALK_LIMIT_S] ?: 120,
        )
    }

    suspend fun current(): Settings = settings.first()

    suspend fun setStepGoal(goal: Int) = context.dataStore.edit { it[Keys.STEP_GOAL] = goal.coerceIn(100, 100_000) }
    suspend fun setWeightKg(kg: Float) = context.dataStore.edit { it[Keys.WEIGHT_KG] = kg.coerceIn(20f, 300f) }
    suspend fun setUnits(units: Units) = context.dataStore.edit { it[Keys.UNITS] = units.name }
    suspend fun setOnboardingDone() = context.dataStore.edit { it[Keys.ONBOARDING_DONE] = true }
    suspend fun setAdaptiveGps(enabled: Boolean) = context.dataStore.edit { it[Keys.ADAPTIVE_GPS] = enabled }
    suspend fun setVehicleTestMode(enabled: Boolean) = context.dataStore.edit { it[Keys.VEHICLE_TEST_MODE] = enabled }
    suspend fun setSpeedUnitOption(opt: SpeedUnitOption) = context.dataStore.edit { it[Keys.SPEED_UNIT_OPTION] = opt.name }
    suspend fun setDiscardTinyWalks(enabled: Boolean) = context.dataStore.edit { it[Keys.DISCARD_TINY_WALKS] = enabled }
    suspend fun setThemeMode(mode: ThemeMode) = context.dataStore.edit { it[Keys.THEME_MODE] = mode.name }
    suspend fun setPaceTargetEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.PACE_TARGET_ENABLED] = enabled }
    suspend fun setPaceTargetMps(mps: Float) = context.dataStore.edit { it[Keys.PACE_TARGET_MPS] = mps.coerceIn(0.4f, 4.5f) }
    suspend fun setDailySummaryEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.DAILY_SUMMARY_ENABLED] = enabled }
    suspend fun setDailySummaryTime(hour: Int, minute: Int) = context.dataStore.edit {
        it[Keys.DAILY_SUMMARY_HOUR] = hour.coerceIn(0, 23)
        it[Keys.DAILY_SUMMARY_MINUTE] = minute.coerceIn(0, 59)
    }

    suspend fun recordBootRun(timeMs: Long, result: String) = context.dataStore.edit {
        it[Keys.LAST_BOOT_TIME_MS] = timeMs
        it[Keys.LAST_BOOT_RESULT] = result
    }

    suspend fun setReimportWaysHint(show: Boolean) = context.dataStore.edit { it[Keys.REIMPORT_WAYS_HINT] = show }
    suspend fun setUseSystemColors(enabled: Boolean) = context.dataStore.edit { it[Keys.USE_SYSTEM_COLORS] = enabled }
    suspend fun setGlowEffects(enabled: Boolean) = context.dataStore.edit { it[Keys.GLOW_EFFECTS] = enabled }
    suspend fun setWeeklyReportEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.WEEKLY_REPORT_ENABLED] = enabled }
    suspend fun setStreakThresholds(minWalkM: Int, minGoalPct: Int) = context.dataStore.edit {
        it[Keys.STREAK_MIN_WALK_M] = minWalkM.coerceIn(100, 10_000)
        it[Keys.STREAK_MIN_GOAL_PCT] = minGoalPct.coerceIn(10, 100)
    }
    suspend fun setBackupFolderUri(uri: String) = context.dataStore.edit { it[Keys.BACKUP_FOLDER_URI] = uri }
    suspend fun setBiometricLockEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.BIOMETRIC_LOCK_ENABLED] = enabled }
    suspend fun setBiometricTimeout(timeout: BiometricTimeout) = context.dataStore.edit { it[Keys.BIOMETRIC_TIMEOUT] = timeout.name }
    suspend fun setHideInRecents(enabled: Boolean) = context.dataStore.edit { it[Keys.HIDE_IN_RECENTS] = enabled }

    // v5 Part 2 setters
    suspend fun setOverlayEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.OVERLAY_ENABLED] = enabled }
    suspend fun setOverlayMode(mode: OverlayMode) = context.dataStore.edit { it[Keys.OVERLAY_MODE] = mode.name }
    suspend fun setOverlaySizeScale(scale: Float) = context.dataStore.edit { it[Keys.OVERLAY_SIZE_SCALE] = scale.coerceIn(0.85f, 1.25f) }
    suspend fun setOverlayOpacity(opacity: Float) = context.dataStore.edit { it[Keys.OVERLAY_OPACITY] = opacity.coerceIn(0.65f, 1.0f) }
    suspend fun setOverlayPromptShown(shown: Boolean) = context.dataStore.edit { it[Keys.OVERLAY_PROMPT_SHOWN] = shown }
    suspend fun setOverlayRememberTucked(remember: Boolean) = context.dataStore.edit { it[Keys.OVERLAY_REMEMBER_TUCKED] = remember }
    suspend fun setOverlayTucked(tucked: Boolean) = context.dataStore.edit { it[Keys.OVERLAY_TUCKED] = tucked }
    suspend fun incrementOverlayExpandHintCount() = context.dataStore.edit {
        val cur = it[Keys.OVERLAY_EXPAND_HINT_COUNT] ?: 0
        if (cur < 10) it[Keys.OVERLAY_EXPAND_HINT_COUNT] = cur + 1
    }
    suspend fun saveOverlayPosition(mode: OverlayMode, x: Int, y: Int) = context.dataStore.edit {
        if (mode == OverlayMode.ISLAND) {
            it[Keys.OVERLAY_ISLAND_X] = x
            it[Keys.OVERLAY_ISLAND_Y] = y
        } else {
            it[Keys.OVERLAY_BUBBLE_X] = x
            it[Keys.OVERLAY_BUBBLE_Y] = y
        }
    }
    suspend fun setExperimentalHyperOsIsland(enabled: Boolean) = context.dataStore.edit { it[Keys.EXPERIMENTAL_HYPEROS_ISLAND] = enabled }
    suspend fun setShowLivePace(showPace: Boolean) = context.dataStore.edit { it[Keys.SHOW_LIVE_PACE] = showPace }
    suspend fun setVoiceEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.VOICE_ENABLED] = enabled }
    suspend fun setVoiceEveryKm(enabled: Boolean) = context.dataStore.edit { it[Keys.VOICE_EVERY_KM] = enabled }
    suspend fun setVoiceEvery10Min(enabled: Boolean) = context.dataStore.edit { it[Keys.VOICE_EVERY_10_MIN] = enabled }
    suspend fun setVoicePaceAlerts(enabled: Boolean) = context.dataStore.edit { it[Keys.VOICE_PACE_ALERTS] = enabled }
    suspend fun setVoiceHeadphonesOnly(enabled: Boolean) = context.dataStore.edit { it[Keys.VOICE_HEADPHONES_ONLY] = enabled }
    suspend fun setGhostSource(source: GhostSource) = context.dataStore.edit { it[Keys.GHOST_SOURCE] = source.name }
    suspend fun setLastHealthAlertDate(isoDate: String) = context.dataStore.edit { it[Keys.LAST_HEALTH_ALERT_DATE] = isoDate }
    suspend fun setStepGoalNudgeEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.STEP_GOAL_NUDGE_ENABLED] = enabled }
    suspend fun setStepGoalNudgeHour(hour: Int) = context.dataStore.edit { it[Keys.STEP_GOAL_NUDGE_HOUR] = hour.coerceIn(0, 23) }
    suspend fun setFlightRecorderEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.FLIGHT_RECORDER_ENABLED] = enabled }

    // v5 Part 4 Treadmill setters
    suspend fun setTreadmillDetectionEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.TREADMILL_DETECTION_ENABLED] = enabled }
    suspend fun setTreadmillAskBeforeStarting(ask: Boolean) = context.dataStore.edit { it[Keys.TREADMILL_ASK_BEFORE_STARTING] = ask }
    suspend fun setTreadmillHintShown(shown: Boolean) = context.dataStore.edit { it[Keys.TREADMILL_HINT_SHOWN] = shown }

    /**
     * Updates treadmill stride with an exponential moving average (EMA, alpha = 0.30) from
     * `displayDistanceM / steps` (clamped to 0.35..1.60 m).
     */
    suspend fun updateTreadmillStrideFromDisplay(displayDistanceM: Double, steps: Int): Double? {
        if (steps < 20 || displayDistanceM < 20.0) return null
        val sample = (displayDistanceM / steps.toDouble()).coerceIn(0.35, 1.60)
        var updatedStride = sample
        context.dataStore.edit { p ->
            val old = p[Keys.TREADMILL_STRIDE_M]?.toDouble() ?: 0.0
            val count = p[Keys.TREADMILL_STRIDE_SAMPLES] ?: 0
            val next = if (old <= 0.0 || count <= 0) {
                sample
            } else {
                val alpha = 0.30
                old + alpha * (sample - old)
            }
            updatedStride = next.coerceIn(0.35, 1.60)
            p[Keys.TREADMILL_STRIDE_M] = updatedStride.toFloat()
            p[Keys.TREADMILL_STRIDE_SAMPLES] = count + 1
        }
        return updatedStride
    }

    suspend fun resetTreadmillStride() = context.dataStore.edit { p ->
        p[Keys.TREADMILL_STRIDE_M] = 0f
        p[Keys.TREADMILL_STRIDE_SAMPLES] = 0
    }

    // v5 Part 5 Running setters
    suspend fun setRunDetectionEnabled(enabled: Boolean) = context.dataStore.edit { it[Keys.RUN_DETECTION_ENABLED] = enabled }
    suspend fun setRunCadenceThresholdSpm(spm: Int) = context.dataStore.edit { it[Keys.RUN_CADENCE_THRESHOLD_SPM] = spm.coerceIn(130, 185) }
    suspend fun setRunPaceTargetMps(mps: Float) = context.dataStore.edit { it[Keys.RUN_PACE_TARGET_MPS] = mps.coerceIn(1.8f, 6.0f) }
    suspend fun setIncludeRunsInHeatmapAndCoverage(include: Boolean) = context.dataStore.edit { it[Keys.INCLUDE_RUNS_IN_HEATMAP_COVERAGE] = include }

    suspend fun updateRunStrideFromDisplay(displayDistanceM: Double, steps: Int): Double? {
        if (steps < 20 || displayDistanceM < 30.0) return null
        val sample = (displayDistanceM / steps.toDouble()).coerceIn(0.80, 2.00)
        var updated = sample
        context.dataStore.edit { p ->
            val old = p[Keys.RUN_STRIDE_M]?.toDouble() ?: 0.0
            val count = p[Keys.RUN_STRIDE_SAMPLES] ?: 0
            val next = if (old <= 0.0 || count <= 0) sample else old + 0.30 * (sample - old)
            updated = next.coerceIn(0.80, 2.00)
            p[Keys.RUN_STRIDE_M] = updated.toFloat()
            p[Keys.RUN_STRIDE_SAMPLES] = count + 1
        }
        return updated
    }

    suspend fun resetRunStride() = context.dataStore.edit { p ->
        p[Keys.RUN_STRIDE_M] = 0f
        p[Keys.RUN_STRIDE_SAMPLES] = 0
    }

    suspend fun setRecoveryWalksStayInRun(enabled: Boolean) =
        context.dataStore.edit { it[Keys.RECOVERY_WALKS_STAY_IN_RUN] = enabled }

    suspend fun setRecoveryWalkLimitS(limitS: Int) =
        context.dataStore.edit { it[Keys.RECOVERY_WALK_LIMIT_S] = limitS.coerceIn(30, 300) }

    suspend fun exportToJson(): String {
        val s = current()
        return JSONObject().apply {
            put("stepGoal", s.stepGoal)
            put("weightKg", s.weightKg.toDouble())
            put("units", s.units.name)
            put("onboardingDone", s.onboardingDone)
            put("adaptiveGps", s.adaptiveGps)
            put("vehicleTestMode", s.vehicleTestMode)
            put("speedUnitOption", s.speedUnitOption.name)
            put("discardTinyWalks", s.discardTinyWalks)
            put("themeMode", s.themeMode.name)
            put("paceTargetEnabled", s.paceTargetEnabled)
            put("paceTargetMps", s.paceTargetMps.toDouble())
            put("dailySummaryEnabled", s.dailySummaryEnabled)
            put("dailySummaryHour", s.dailySummaryHour)
            put("dailySummaryMinute", s.dailySummaryMinute)
            put("useSystemColors", s.useSystemColors)
            put("glowEffects", s.glowEffects)
            put("weeklyReportEnabled", s.weeklyReportEnabled)
            put("streakMinWalkDistanceM", s.streakMinWalkDistanceM)
            put("streakMinGoalPct", s.streakMinGoalPct)
            put("biometricLockEnabled", s.biometricLockEnabled)
            put("biometricTimeout", s.biometricTimeout.name)
            put("hideInRecents", s.hideInRecents)
            put("overlayEnabled", s.overlayEnabled)
            put("overlayMode", s.overlayMode.name)
            put("overlaySizeScale", s.overlaySizeScale.toDouble())
            put("overlayOpacity", s.overlayOpacity.toDouble())
            put("showLivePace", s.showLivePace)
            put("voiceEnabled", s.voiceEnabled)
            put("voiceEveryKm", s.voiceEveryKm)
            put("voiceEvery10Min", s.voiceEvery10Min)
            put("voicePaceAlerts", s.voicePaceAlerts)
            put("voiceHeadphonesOnly", s.voiceHeadphonesOnly)
            put("ghostSource", s.ghostSource.name)
            put("stepGoalNudgeEnabled", s.stepGoalNudgeEnabled)
            put("stepGoalNudgeHour", s.stepGoalNudgeHour)
            put("treadmillDetectionEnabled", s.treadmillDetectionEnabled)
            put("treadmillAskBeforeStarting", s.treadmillAskBeforeStarting)
            put("treadmillStrideM", s.treadmillStrideM.toDouble())
            put("treadmillStrideSamples", s.treadmillStrideSamples)
        }.toString(2)
    }

    suspend fun importFromJson(jsonStr: String) {
        val obj = JSONObject(jsonStr)
        context.dataStore.edit { p ->
            if (obj.has("stepGoal")) p[Keys.STEP_GOAL] = obj.optInt("stepGoal", 8000)
            if (obj.has("weightKg")) p[Keys.WEIGHT_KG] = obj.optDouble("weightKg", 70.0).toFloat()
            if (obj.has("units")) p[Keys.UNITS] = obj.optString("units", Units.METRIC.name)
            if (obj.has("onboardingDone")) p[Keys.ONBOARDING_DONE] = obj.optBoolean("onboardingDone", true)
            if (obj.has("adaptiveGps")) p[Keys.ADAPTIVE_GPS] = obj.optBoolean("adaptiveGps", true)
            if (obj.has("vehicleTestMode")) p[Keys.VEHICLE_TEST_MODE] = obj.optBoolean("vehicleTestMode", false)
            if (obj.has("speedUnitOption")) p[Keys.SPEED_UNIT_OPTION] = obj.optString("speedUnitOption", SpeedUnitOption.KMH.name)
            if (obj.has("discardTinyWalks")) p[Keys.DISCARD_TINY_WALKS] = obj.optBoolean("discardTinyWalks", true)
            if (obj.has("themeMode")) p[Keys.THEME_MODE] = obj.optString("themeMode", ThemeMode.DARK.name)
            if (obj.has("paceTargetEnabled")) p[Keys.PACE_TARGET_ENABLED] = obj.optBoolean("paceTargetEnabled", false)
            if (obj.has("paceTargetMps")) p[Keys.PACE_TARGET_MPS] = obj.optDouble("paceTargetMps", 1.25).toFloat()
            if (obj.has("dailySummaryEnabled")) p[Keys.DAILY_SUMMARY_ENABLED] = obj.optBoolean("dailySummaryEnabled", false)
            if (obj.has("dailySummaryHour")) p[Keys.DAILY_SUMMARY_HOUR] = obj.optInt("dailySummaryHour", 21)
            if (obj.has("dailySummaryMinute")) p[Keys.DAILY_SUMMARY_MINUTE] = obj.optInt("dailySummaryMinute", 0)
            if (obj.has("useSystemColors")) p[Keys.USE_SYSTEM_COLORS] = obj.optBoolean("useSystemColors", false)
            if (obj.has("glowEffects")) p[Keys.GLOW_EFFECTS] = obj.optBoolean("glowEffects", true)
            if (obj.has("weeklyReportEnabled")) p[Keys.WEEKLY_REPORT_ENABLED] = obj.optBoolean("weeklyReportEnabled", true)
            if (obj.has("streakMinWalkDistanceM")) p[Keys.STREAK_MIN_WALK_M] = obj.optInt("streakMinWalkDistanceM", 500)
            if (obj.has("streakMinGoalPct")) p[Keys.STREAK_MIN_GOAL_PCT] = obj.optInt("streakMinGoalPct", 50)
            if (obj.has("biometricLockEnabled")) p[Keys.BIOMETRIC_LOCK_ENABLED] = obj.optBoolean("biometricLockEnabled", false)
            if (obj.has("biometricTimeout")) p[Keys.BIOMETRIC_TIMEOUT] = obj.optString("biometricTimeout", BiometricTimeout.S30.name)
            if (obj.has("hideInRecents")) p[Keys.HIDE_IN_RECENTS] = obj.optBoolean("hideInRecents", false)
            if (obj.has("overlayEnabled")) p[Keys.OVERLAY_ENABLED] = obj.optBoolean("overlayEnabled", false)
            if (obj.has("overlayMode")) p[Keys.OVERLAY_MODE] = obj.optString("overlayMode", OverlayMode.ISLAND.name)
            if (obj.has("overlaySizeScale")) p[Keys.OVERLAY_SIZE_SCALE] = obj.optDouble("overlaySizeScale", 1.0).toFloat()
            if (obj.has("overlayOpacity")) p[Keys.OVERLAY_OPACITY] = obj.optDouble("overlayOpacity", 0.90).toFloat()
            if (obj.has("showLivePace")) p[Keys.SHOW_LIVE_PACE] = obj.optBoolean("showLivePace", false)
            if (obj.has("voiceEnabled")) p[Keys.VOICE_ENABLED] = obj.optBoolean("voiceEnabled", false)
            if (obj.has("voiceEveryKm")) p[Keys.VOICE_EVERY_KM] = obj.optBoolean("voiceEveryKm", true)
            if (obj.has("voiceEvery10Min")) p[Keys.VOICE_EVERY_10_MIN] = obj.optBoolean("voiceEvery10Min", false)
            if (obj.has("voicePaceAlerts")) p[Keys.VOICE_PACE_ALERTS] = obj.optBoolean("voicePaceAlerts", true)
            if (obj.has("voiceHeadphonesOnly")) p[Keys.VOICE_HEADPHONES_ONLY] = obj.optBoolean("voiceHeadphonesOnly", true)
            if (obj.has("ghostSource")) p[Keys.GHOST_SOURCE] = obj.optString("ghostSource", GhostSource.BEST.name)
            if (obj.has("stepGoalNudgeEnabled")) p[Keys.STEP_GOAL_NUDGE_ENABLED] = obj.optBoolean("stepGoalNudgeEnabled", true)
            if (obj.has("stepGoalNudgeHour")) p[Keys.STEP_GOAL_NUDGE_HOUR] = obj.optInt("stepGoalNudgeHour", 18)
            if (obj.has("treadmillDetectionEnabled")) p[Keys.TREADMILL_DETECTION_ENABLED] = obj.optBoolean("treadmillDetectionEnabled", true)
            if (obj.has("treadmillAskBeforeStarting")) p[Keys.TREADMILL_ASK_BEFORE_STARTING] = obj.optBoolean("treadmillAskBeforeStarting", false)
            if (obj.has("treadmillStrideM")) p[Keys.TREADMILL_STRIDE_M] = obj.optDouble("treadmillStrideM", 0.0).toFloat()
            if (obj.has("treadmillStrideSamples")) p[Keys.TREADMILL_STRIDE_SAMPLES] = obj.optInt("treadmillStrideSamples", 0)
        }
    }
}
