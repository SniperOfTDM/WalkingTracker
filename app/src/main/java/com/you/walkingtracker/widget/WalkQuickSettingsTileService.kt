package com.you.walkingtracker.widget

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.TrackingStateHolder

/**
 * Task 7: Quick Settings tile (TileService) to start/stop a walk and show its current state.
 */
class WalkQuickSettingsTileService : TileService() {
    companion object {
        fun requestTileUpdate(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, WalkQuickSettingsTileService::class.java))
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        TrackingService.toggle(applicationContext)
        refreshTile()
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val live = TrackingStateHolder.current
        when (live.state) {
            TrackingState.IDLE -> {
                tile.state = Tile.STATE_INACTIVE
                tile.label = "Start Walk"
                tile.subtitle = "Idle"
            }
            TrackingState.ARMED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Walk Armed"
                tile.subtitle = "Tap to stop"
            }
            TrackingState.RECORDING -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Recording Walk"
                tile.subtitle = "Tap to stop"
            }
            TrackingState.PAUSED -> {
                tile.state = Tile.STATE_ACTIVE
                tile.label = "Walk Paused"
                tile.subtitle = "Tap to stop"
            }
            TrackingState.FINISHING -> {
                tile.state = Tile.STATE_UNAVAILABLE
                tile.label = "Saving Walk…"
                tile.subtitle = ""
            }
        }
        tile.updateTile()
    }
}
