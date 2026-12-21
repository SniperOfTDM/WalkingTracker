package com.you.walkingtracker.ui.live

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.OverlayMode
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.map.MapInfo
import com.you.walkingtracker.tracking.LiveSnapshot
import com.you.walkingtracker.tracking.RoutePoint
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.tracking.TrackingStateHolder
import com.you.walkingtracker.ways.GhostSource
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class LiveUiState(
    val live: LiveSnapshot = LiveSnapshot(),
    val settings: Settings = Settings(),
    val mapInfo: MapInfo? = null,
    val usualStops: List<RoutePoint> = emptyList(),
)

class LiveWalkViewModel(private val container: AppContainer) : ViewModel() {
    val state: StateFlow<LiveUiState> = combine(
        TrackingStateHolder.snapshot,
        container.settings.settings,
        container.mapFileManager.mapInfo,
        container.stopRepository.observeUsualStops(),
    ) { live, settings, map, stops: List<Stop> ->
        LiveUiState(
            live = live,
            settings = settings,
            mapInfo = map,
            usualStops = stops.map { RoutePoint(it.lat, it.lon) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), LiveUiState(live = TrackingStateHolder.current))

    fun pause(context: Context) = TrackingService.send(context, TrackingService.ACTION_PAUSE)
    fun resume(context: Context) = TrackingService.send(context, TrackingService.ACTION_RESUME)
    fun stop(context: Context) = TrackingService.send(context, TrackingService.ACTION_STOP)
    fun setTreadmillIncline(context: Context, inclinePct: Float) = TrackingService.setTreadmillIncline(context, inclinePct)
    fun setTreadmillSpeedKmh(context: Context, speedKmh: Double?) = TrackingService.setTreadmillSpeedKmh(context, speedKmh)
    fun convertToTreadmill(context: Context) = TrackingService.send(context, TrackingService.ACTION_CONVERT_TO_TREADMILL)
    fun convertToOutdoor(context: Context) = TrackingService.send(context, TrackingService.ACTION_CONVERT_TO_OUTDOOR)
    fun setActivityOverride(context: Context, ov: com.you.walkingtracker.tracking.ActivityOverride) =
        TrackingService.setActivityOverride(context, ov)
    fun dismissSwitchPrompts() = TrackingStateHolder.dismissSwitchPrompts()
    suspend fun markTreadmillHintShown() = container.settings.setTreadmillHintShown(true)
    suspend fun setSpeedUnitOption(opt: SpeedUnitOption) = container.settings.setSpeedUnitOption(opt)
    suspend fun setShowLivePace(showPace: Boolean) = container.settings.setShowLivePace(showPace)
    suspend fun setPaceTargetEnabled(enabled: Boolean) = container.settings.setPaceTargetEnabled(enabled)
    suspend fun setPaceTargetMps(mps: Float) = container.settings.setPaceTargetMps(mps)
    suspend fun setVehicleTestMode(enabled: Boolean) = container.settings.setVehicleTestMode(enabled)
    suspend fun setThemeMode(mode: com.you.walkingtracker.data.ThemeMode) = container.settings.setThemeMode(mode)
    suspend fun setOverlayEnabled(enabled: Boolean) = container.settings.setOverlayEnabled(enabled)
    suspend fun setOverlayMode(mode: OverlayMode) = container.settings.setOverlayMode(mode)
    suspend fun setVoiceEnabled(enabled: Boolean) = container.settings.setVoiceEnabled(enabled)
    suspend fun setVoiceEveryKm(enabled: Boolean) = container.settings.setVoiceEveryKm(enabled)
    suspend fun setVoiceEvery10Min(enabled: Boolean) = container.settings.setVoiceEvery10Min(enabled)
    suspend fun setVoicePaceAlerts(enabled: Boolean) = container.settings.setVoicePaceAlerts(enabled)
    suspend fun setVoiceHeadphonesOnly(enabled: Boolean) = container.settings.setVoiceHeadphonesOnly(enabled)
    suspend fun setGhostSource(source: GhostSource) = container.settings.setGhostSource(source)
    fun dismissOverlayPrompt() = TrackingStateHolder.dismissOverlayPermissionPrompt()
    fun consumeCompletedWalkId(): Long? = TrackingStateHolder.consumeLastCompletedWalkId()
}
