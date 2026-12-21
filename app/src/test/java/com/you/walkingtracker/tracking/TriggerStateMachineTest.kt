package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerStateMachineTest {
    private val ns = 1_000_000_000L

    private val home = Place(
        id = 1L,
        name = "Home",
        lat = 41.0000,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Home.name,
    )

    private val uni = Place(
        id = 2L,
        name = "Uni",
        lat = 41.0100,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Uni.name,
    )

    private val places = listOf(home, uni)

    @Test
    fun ruleA_and_ruleC_duplicateStartTriggersAreIgnored_andExitSetsOriginPlace() {
        val sm = TriggerStateMachine()

        // 1. Activity Recognition WALKING fires first with unknown location -> enters ARMED
        val a1 = sm.onWalkingTransition(nowNs = 10 * ns, currentLat = null, currentLon = null, places = places)
        assertTrue(a1 is TriggerStateMachine.Action.EnterArmed)
        assertEquals(TrackingState.ARMED, sm.state)

        // Rule (a): A second WALKING trigger while ARMED is ignored
        val a2 = sm.onWalkingTransition(nowNs = 15 * ns, currentLat = null, currentLon = null, places = places)
        assertEquals(TriggerStateMachine.Action.Ignored, a2)

        // Rule (c): Geofence EXIT from Home arrives 2 min later while already ARMED/RECORDING:
        // does not restart, just sets originPlace = Home
        val a3 = sm.onGeofenceExit(home, nowNs = 20 * ns)
        assertEquals(TriggerStateMachine.Action.SetOriginPlace(home), a3)
        assertEquals(home, sm.originPlace)
    }

    @Test
    fun ruleB_walkingInsideSavedPlace_staysArmedUntilOutsideRadiusOrDisplaced60m() {
        val sm = TriggerStateMachine()

        // WALKING fires while inside Home (41.0000, 29.0000) -> enters ARMED
        val start = sm.onWalkingTransition(nowNs = 0L, currentLat = home.lat, currentLon = home.lon, places = places)
        assertEquals(TriggerStateMachine.Action.EnterArmed(home), start)
        assertEquals(TrackingState.ARMED, sm.state)

        // Pacing around indoors (~15 m from center): must NOT promote to RECORDING
        val indoorFix = sm.onLocationFix(nowNs = 10 * ns, lat = 41.00013, lon = 29.0000, accuracyM = 8f, places = places)
        assertEquals(TriggerStateMachine.Action.Ignored, indoorFix)
        assertEquals(TrackingState.ARMED, sm.state)

        // Displaced ~75 m from anchor (>= 60 m threshold): promotes to RECORDING
        val outdoorFix = sm.onLocationFix(nowNs = 30 * ns, lat = 41.00070, lon = 29.0000, accuracyM = 6f, places = places)
        assertEquals(TriggerStateMachine.Action.PromoteToRecording(home), outdoorFix)
        assertEquals(TrackingState.RECORDING, sm.state)
    }

    @Test
    fun ruleD_twoMinuteCooldownAfterFinishing_ignoresStartTriggers() {
        val sm = TriggerStateMachine()
        sm.onManualStart(0L)
        sm.onLocationFix(1 * ns, 41.005, 29.0, 5f, places)
        assertEquals(TrackingState.RECORDING, sm.state)

        // Finish at t = 100 s
        sm.onFinishing(100 * ns)
        sm.onIdle(100 * ns)
        assertEquals(TrackingState.IDLE, sm.state)

        // At t = 150 s (50 s after finish, inside 120 s cooldown): both Geofence EXIT and WALKING are ignored
        assertEquals(TriggerStateMachine.Action.Ignored, sm.onGeofenceExit(home, 150 * ns))
        assertEquals(TriggerStateMachine.Action.Ignored, sm.onWalkingTransition(150 * ns, 41.005, 29.0, places))

        // At t = 230 s (> 120 s after finish): cooldown expired, trigger succeeds
        val afterCooldown = sm.onGeofenceExit(home, 230 * ns)
        assertEquals(TriggerStateMachine.Action.EnterArmed(home), afterCooldown)
    }

    @Test
    fun ruleE_geofenceExitDebounce_waits20sAndRequiresTwoFixesOutsideRadius() {
        val sm = TriggerStateMachine()
        sm.onGeofenceExit(home, nowNs = 0L)
        assertEquals(TrackingState.ARMED, sm.state)

        // 1st fix outside Home (~150 m north) at t = 10 s (< 20 s): stays ARMED
        val f1 = sm.onLocationFix(10 * ns, lat = 41.0014, lon = 29.0, accuracyM = 6f, places = places)
        assertEquals(TriggerStateMachine.Action.Ignored, f1)
        assertEquals(TrackingState.ARMED, sm.state)

        // 2nd fix outside Home at t = 22 s (>= 20 s and >= 2 outside fixes): promotes to RECORDING
        val f2 = sm.onLocationFix(22 * ns, lat = 41.0016, lon = 29.0, accuracyM = 6f, places = places)
        assertEquals(TriggerStateMachine.Action.PromoteToRecording(home), f2)
        assertEquals(TrackingState.RECORDING, sm.state)
    }

    @Test
    fun autoEnd_onPlaceEnterLabelsOriginToDestination_andOn15MinNoMovement() {
        val sm = TriggerStateMachine()
        sm.onGeofenceExit(home, 0L)
        sm.onLocationFix(10 * ns, 41.0014, 29.0, 5f, places)
        sm.onLocationFix(25 * ns, 41.0018, 29.0, 5f, places)
        assertEquals(TrackingState.RECORDING, sm.state)

        // Arrive at Uni at t = 600 s -> auto-ends with label "Home -> Uni"
        val enterUni = sm.onGeofenceEnter(uni, 600 * ns)
        assertEquals(TriggerStateMachine.Action.AutoEndWalk(uni, "Home -> Uni"), enterUni)

        // Also verify 15-minute (900 s) no-movement auto-end
        val idleTimeout = sm.onTick(nowNs = (25 + 901) * ns, isMoving = false, currentLat = 41.005, currentLon = 29.0, places = places)
        assertEquals(TriggerStateMachine.Action.AutoEndWalk(null, "Home -> Walk"), idleTimeout)
    }
}
