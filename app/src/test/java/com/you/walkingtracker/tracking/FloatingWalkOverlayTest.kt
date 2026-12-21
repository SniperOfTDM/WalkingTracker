package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.Units
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for FLOATING ISLAND FIX + POLISH + ADDENDUM:
 * 1. Long-press tucks the overlay and NEVER stops/pauses/discards the walk.
 * 2. Drag-to-hide hides for the current walk and NEVER stops/pauses/discards the walk.
 * 3. Overlay teardown (screen off / permission lost / foregrounded) NEVER stops the service.
 * 4. Tuck & restore state logic + "Remember tucked state" toggle across walks.
 * 5. Position clamping within screen bounds and camera cutout safe inset + bubble edge snapping.
 * 6. Pace-target warning is hidden when speed == 0 or movingTimeS < 20 s or waiting/paused.
 * 7. Pace displays "--:--" whenever speed < 0.5 m/s.
 */
class FloatingWalkOverlayTest {

    @Test
    fun longPress_dragHide_andTeardown_neverStopOrPauseWalk() {
        val ctrl = OverlayControllerState()
        assertEquals(OverlayDisplayState.COMPACT, ctrl.displayState)

        // Long-press -> TUCKED, returns NONE (never STOP/PAUSE)
        assertEquals(OverlayServiceCommand.NONE, ctrl.onLongPress())
        assertEquals(OverlayDisplayState.TUCKED, ctrl.displayState)

        // Tap tucked dot -> restores to COMPACT, returns NONE
        assertEquals(OverlayServiceCommand.NONE, ctrl.onTapTucked())
        assertEquals(OverlayDisplayState.COMPACT, ctrl.displayState)

        // Drag-to-hide -> HIDDEN for current walk, returns NONE
        assertEquals(OverlayServiceCommand.NONE, ctrl.onDragToHide())
        assertEquals(OverlayDisplayState.HIDDEN, ctrl.displayState)

        // Overlay teardown -> NEVER triggers STOP or PAUSE
        assertEquals(OverlayServiceCommand.NONE, ctrl.onOverlayTeardown())
    }

    @Test
    fun rememberTuckedState_controlsResetOnNewWalk() {
        val ctrl = OverlayControllerState()
        ctrl.onLongPress()
        assertEquals(OverlayDisplayState.TUCKED, ctrl.displayState)

        // Default OFF: resets to COMPACT on next walk
        ctrl.onNewWalkStarted(rememberTucked = false, persistedTucked = true)
        assertEquals(OverlayDisplayState.COMPACT, ctrl.displayState)

        // ON: stays TUCKED on next walk when persistedTucked == true
        ctrl.onNewWalkStarted(rememberTucked = true, persistedTucked = true)
        assertEquals(OverlayDisplayState.TUCKED, ctrl.displayState)
    }

    @Test
    fun positionClamping_respectsCutoutAndScreenBounds_andBubbleSnap() {
        val screenW = 1080
        val screenH = 2400
        val safeTop = 112

        // Dragging above cutout / status bar clamps to safeTop
        val (x1, y1) = FloatingOverlayLogic.clampPosition(
            x = -9999,
            y = -50,
            viewWidthPx = 220,
            viewHeightPx = 90,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            safeInsetTopPx = safeTop,
        )
        assertEquals(safeTop, y1)
        assertTrue("Clamped X ($x1) must stay within left screen edge", x1 >= -((screenW - 220) / 2))

        // Dragging past right/bottom clamps inside bounds
        val (x2, y2) = FloatingOverlayLogic.clampPosition(
            x = 9999,
            y = 3000,
            viewWidthPx = 220,
            viewHeightPx = 90,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            safeInsetTopPx = safeTop,
            safeInsetBottomPx = 48,
        )
        assertTrue("Clamped X ($x2) must stay within right screen edge", x2 <= (screenW - 220) / 2)
        assertEquals(screenH - 90 - 48, y2)

        // Bubble edge snapping
        assertTrue(FloatingOverlayLogic.snapBubbleX(20, 120, screenW) > 0)
        assertTrue(FloatingOverlayLogic.snapBubbleX(-20, 120, screenW) < 0)
    }

    @Test
    fun paceTargetWarning_hiddenAtZeroSpeedOrUnder20s_shownOnlyWhenMovingOver20sBelowTarget() {
        // 1. At walk start (0:00, 0.0 km/h): MUST be hidden
        val atStart = LiveSnapshot(
            state = TrackingState.RECORDING,
            movingTimeS = 0L,
            speedMps = 0.0,
            paceTargetEnabled = true,
            paceTargetMps = 1.25f,
            isBelowPaceTarget = true,
        )
        assertFalse(FloatingOverlayLogic.shouldShowPaceTargetWarning(atStart))

        // 2. Under 20 s even while moving slowly: MUST be hidden
        val under20s = atStart.copy(movingTimeS = 15L, speedMps = 0.9)
        assertFalse(FloatingOverlayLogic.shouldShowPaceTargetWarning(under20s))

        // 3. >= 20 s but speed == 0.0 or waiting/paused: MUST be hidden
        assertFalse(FloatingOverlayLogic.shouldShowPaceTargetWarning(atStart.copy(movingTimeS = 35L, speedMps = 0.0)))
        assertFalse(FloatingOverlayLogic.shouldShowPaceTargetWarning(atStart.copy(movingTimeS = 35L, speedMps = 0.9, isWaiting = true)))
        assertFalse(FloatingOverlayLogic.shouldShowPaceTargetWarning(atStart.copy(state = TrackingState.PAUSED, movingTimeS = 35L, speedMps = 0.9)))

        // 4. >= 20 s, recording, moving > 0, below target: MUST be shown
        val validBelow = atStart.copy(movingTimeS = 25L, speedMps = 0.95, isBelowPaceTarget = true)
        assertTrue(FloatingOverlayLogic.shouldShowPaceTargetWarning(validBelow))
    }

    @Test
    fun unifiedPaceFormatting_displaysDashBelow05Mps_andValidPaceAbove() {
        // Below 0.5 m/s -> "--:-- /km" (or /mi), never bogus pace like "4:07 /km"
        assertEquals(
            "--:-- /km",
            FloatingOverlayLogic.formatSpeedOrPace(0.0, Units.METRIC, SpeedUnitOption.KMH, showLivePace = true),
        )
        assertEquals(
            "--:-- /km",
            FloatingOverlayLogic.formatSpeedOrPace(0.49, Units.METRIC, SpeedUnitOption.KMH, showLivePace = true),
        )
        assertEquals(
            "--:-- /mi",
            FloatingOverlayLogic.formatSpeedOrPace(0.3, Units.IMPERIAL, SpeedUnitOption.MPH, showLivePace = true),
        )

        // At 1.25 m/s (4.5 km/h -> 13:20 /km) -> valid pace
        assertEquals(
            "13:20 /km",
            FloatingOverlayLogic.formatSpeedOrPace(1.25, Units.METRIC, SpeedUnitOption.KMH, showLivePace = true),
        )

        // Speed mode at 0.0 m/s -> "0.0 km/h"
        assertEquals(
            "0.0 km/h",
            FloatingOverlayLogic.formatSpeedOrPace(0.0, Units.METRIC, SpeedUnitOption.KMH, showLivePace = false),
        )
    }
}
