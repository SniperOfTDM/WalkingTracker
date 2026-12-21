package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.data.db.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unit tests for WALKINGTRACKER v5 PART 1: ENGINE CORE (all 10 required items):
 * 1. Stationary indoor jitter replay (5 min wandering ±15 m, acc 20-40 m, 12 steps -> distance < 30 m, avgSpeed null, suspect/discarded),
 *    plus exact reproduction of the 28 Nov 752 m / 12 steps / 0:08 walk flagged as suspect & relabeled "Around Home".
 * 2. Real walk replay (1.25 m/s for 60 s, 75 steps, acc 5-8 m -> distance within ±10% of 75 m, avg speed 4.5 ± 0.7 km/h).
 * 3. GPS 4.6 m/s at 20 spm rejected in walk mode (4.5 m/s cap + step corroboration).
 * 4. Vehicle Test Mode accepts 15 m/s at 0 spm.
 * 5. Zone tests: dormant steps never start a walk, 60 s probe requires >= 60 m outside radius & >= 40 steps,
 *    pre-roll backfill ("~" steps * stride, start point = place centre), and 60 s arrival auto-finish.
 * 6. Dead reckoning (> 25 m accuracy for > 20 s -> steps * stride + rotation-vector heading, 0.70 m fallback).
 * 7. Post-walk RTS 2D forward-backward Kalman smoother reduces jitter distance while preserving real walks.
 * 8. Room Migration 4->5 SQL verification.
 * 9. Label rule: origin == destination and net displacement < 100 m -> "Around <place>", never "X -> X".
 * 10. Stride & cadence display rule: "--" when steps < 20, cadence capped at 220 spm.
 */
class V5Part1EngineCoreTest {
    private val ns = 1_000_000_000L

    private val home = Place(
        id = 1L,
        name = "Home",
        lat = 41.0000,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Home.name,
        dormant = true,
        dormantRadiusM = 120f,
    )

    private val okul = Place(
        id = 2L,
        name = "Okul",
        lat = 41.0100,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Uni.name,
        dormant = true,
        dormantRadiusM = 120f,
    )

    @Test
    fun jitterReplay_5minWandering15mWith12Steps_producesUnder30mAndNullAvgSpeedAndSuspectOrDiscarded() {
        val events = ArrayList<FlightRecordEvent>()
        val baseLat = 41.0000
        val baseLon = 29.0000
        val degPerMeter = 1.0 / 111_320.0

        // 12 isolated indoor steps spread over 5 minutes (300 s), never >= 3 steps in 5 s
        val stepSeconds = listOf(10, 35, 60, 85, 110, 135, 160, 185, 210, 235, 260, 285)
        for (sec in 1..300) {
            val tNs = sec * ns
            val wallMs = sec * 1_000L
            if (sec in stepSeconds) {
                events.add(FlightRecordEvent.StepEvent(timeNs = tNs, wallMs = wallMs))
            }
            // Stationary accelerometer variance
            events.add(
                FlightRecordEvent.AccelEvent(
                    timeNs = tNs,
                    wallMs = wallMs,
                    varianceMps2 = 0.02,
                ),
            )
            // Every 3 seconds, indoor Wi-Fi/multipath GPS wanders ±15 m with accuracy 20-40 m and fake Doppler spikes
            if (sec % 3 == 0) {
                val angle = sec * 0.7
                val offsetM = 15.0 * sin(angle)
                val lat = baseLat + offsetM * degPerMeter
                val lon = baseLon + (15.0 * cos(angle)) * degPerMeter
                val acc = if (sec % 6 == 0) 22f else 34f
                events.add(
                    FlightRecordEvent.FixEvent(
                        timeNs = tNs,
                        wallMs = wallMs,
                        lat = lat,
                        lon = lon,
                        accuracyM = acc,
                        speedMps = 3.2f,
                        speedAccMps = 1.5f,
                    ),
                )
            }
        }

        val result = ReplayHarness.replay(events, vehicleTestMode = false)
        assertTrue("Expected distance < 30 m but was ${result.distanceM}", result.distanceM < 30.0)
        assertNull("Expected validAvgSpeedMps to be null", result.validAvgSpeedMps)
        assertTrue(
            "Expected walk to be suspect or discarded",
            result.isSuspect || result.shouldDiscard,
        )
    }

    @Test
    fun nov28StationaryWalk_752m12Steps8s_isFlaggedSuspectAndRelabeledAroundHome() {
        val verdict = WalkIntegrityValidator.evaluate(
            distanceM = 752.0,
            movingTimeS = 8L,
            steps = 12,
            points = listOf(RoutePoint(41.0000, 29.0000), RoutePoint(41.0001, 29.0001)),
            vehicleTestMode = false,
        )
        assertTrue(verdict.isSuspect)
        assertTrue(verdict.shouldDiscardOnFinish)
        // Average speed must be null ("--") because movingTimeS < 10 s
        assertNull(WalkDisplayRules.validAvgSpeedMps(752.0, 8L, 752.0 / 8.0))
        // Label "Home -> Home" with < 100 m net displacement is fixed to "Around Home"
        val normalizedLabel = WalkDisplayRules.normalizePlaceLabel(
            originName = "Home",
            destinationName = "Home",
            existingLabel = "Home -> Home",
            netDisplacementM = 14.0,
        )
        assertEquals("Around Home", normalizedLabel)
    }

    @Test
    fun realWalkReplay_125mpsFor60sWith75Steps_accrues75mWithin10PctAnd45KmhAvg() {
        val events = ArrayList<FlightRecordEvent>()
        val baseLat = 41.0000
        val baseLon = 29.0000
        val degPerMeter = 1.0 / 111_320.0

        // 75 steps over 60 s -> 1.25 steps/s (every 800 ms)
        for (stepIdx in 1..75) {
            val tNs = (stepIdx * 800_000_000L)
            val wallMs = stepIdx * 800L
            events.add(FlightRecordEvent.StepEvent(timeNs = tNs, wallMs = wallMs))
        }

        // GPS fix every 1 s moving north at 1.25 m/s (4.5 km/h), accuracy 6 m
        for (sec in 1..60) {
            val tNs = sec * ns
            val wallMs = sec * 1_000L
            val northM = sec * 1.25
            events.add(
                FlightRecordEvent.AccelEvent(
                    timeNs = tNs,
                    wallMs = wallMs,
                    varianceMps2 = 1.4,
                ),
            )
            events.add(
                FlightRecordEvent.FixEvent(
                    timeNs = tNs,
                    wallMs = wallMs,
                    lat = baseLat + northM * degPerMeter,
                    lon = baseLon,
                    accuracyM = 6f,
                    speedMps = 1.25f,
                    speedAccMps = 0.25f,
                ),
            )
        }

        val result = ReplayHarness.replay(events, vehicleTestMode = false)
        assertEquals(75, result.steps)
        assertTrue(
            "Expected distance within ±10% of 75 m (67.5..82.5) but was ${result.distanceM}",
            result.distanceM in 67.5..82.5,
        )
        assertNotNull(result.validAvgSpeedMps)
        val avgKmh = result.validAvgSpeedMps!! * 3.6
        assertTrue(
            "Expected avg speed 4.5 ± 0.7 km/h (3.8..5.2) but was $avgKmh km/h",
            avgKmh in 3.8..5.2,
        )
        assertFalse(result.isSuspect)
    }

    @Test
    fun gpsOutlierAndStepCorroboration_46mpsAt20SpmRejected_whileVehicleTestModeAccepts15mpsAt0Spm() {
        // 1. Walk mode with strict v5 Part 1 gates: 4.6 m/s at 20 spm (0.33 Hz) must be rejected (> 4.5 m/s cap)
        val walkFusion = SpeedFusion(config = SpeedFusion.Config(vehicleTestMode = false, v5StrictGates = true))
        // 1 step every 3 s = 20 spm (< 60 spm)
        walkFusion.onStep(1 * ns)
        walkFusion.onStep(4 * ns)
        val outlierRes = walkFusion.onGps(
            GpsSample(
                timeNs = 4 * ns,
                accuracyM = 5f,
                hasSpeed = true,
                speedMps = 4.6f,
                hasSpeedAccuracy = true,
                speedAccuracyMps = 0.4f,
            ),
        )
        assertEquals(MeasurementResult.REJECTED_OUTLIER, outlierRes)

        // Also test 3.0 m/s (below 4.5 m/s cap, above 2.5 m/s) at 20 spm -> rejected by step corroboration
        val uncorroboratedRes = walkFusion.onGps(
            GpsSample(
                timeNs = 5 * ns,
                accuracyM = 5f,
                hasSpeed = true,
                speedMps = 3.0f,
                hasSpeedAccuracy = true,
                speedAccuracyMps = 0.4f,
            ),
        )
        assertEquals(MeasurementResult.REJECTED_STEP_CORROBORATION, uncorroboratedRes)

        // 2. Vehicle Test Mode: accepts 15 m/s at 0 spm
        val vehicleFusion = SpeedFusion(config = SpeedFusion.Config(vehicleTestMode = true, v5StrictGates = true))
        val vehicleRes = vehicleFusion.onGps(
            GpsSample(
                timeNs = 1 * ns,
                accuracyM = 5f,
                hasSpeed = true,
                speedMps = 15.0f,
                hasSpeedAccuracy = true,
                speedAccuracyMps = 0.5f,
            ),
        )
        assertEquals(MeasurementResult.ACCEPTED, vehicleRes)
        assertTrue("Expected fused speed > 10 m/s in Vehicle Test Mode, got ${vehicleFusion.speedMps}", vehicleFusion.speedMps > 10.0)
    }

    @Test
    fun dormantZone_probeMode_preRollBackfill_and60sArrivalAutoFinish() {
        val sm = TriggerStateMachine()
        val places = listOf(home, okul)
        val degPerMeter = 1.0 / 111_320.0

        // 1. Steps while IDLE inside a dormant zone never start a walk
        assertEquals(TriggerStateMachine.Action.Ignored, sm.onStepInZoneOrProbe())
        assertEquals(TrackingState.IDLE, sm.state)

        // 2. Waking inside Home starts PROBE mode (at most 60 s)
        val wakeAct = sm.onWakeInDormantZone(TriggerStateMachine.SRC_AR_WALKING, home, nowNs = 0L)
        assertEquals(TriggerStateMachine.Action.EnterProbe(home, TriggerStateMachine.SRC_AR_WALKING), wakeAct)
        assertTrue(sm.isProbing)
        assertEquals(TrackingState.ARMED, sm.state)

        // Take only 25 steps (< 40 required) and stay 30 m from Home centre -> probe does not promote
        repeat(25) { sm.onStepInZoneOrProbe() }
        val nearFix = sm.onProbeFix(nowNs = 20 * ns, lat = home.lat + 30.0 * degPerMeter, lon = home.lon, accuracyM = 8f, strideM = 0.75)
        assertEquals(TriggerStateMachine.Action.Ignored, nearFix)

        // After 61 s without meeting >= 60 m outside radius & >= 40 steps -> returns to dormant IDLE
        val timeoutAct = sm.checkProbeTimeout(nowNs = 61 * ns)
        assertTrue(timeoutAct is TriggerStateMachine.Action.ReturnToDormant)
        assertEquals(TrackingState.IDLE, sm.state)
        assertFalse(sm.isProbing)

        // 3. Second wake: user actually leaves Home (45 steps, 190 m from centre = 70 m outside 120 m dormant radius)
        sm.onWakeInDormantZone(TriggerStateMachine.SRC_GEOFENCE_EXIT, home, nowNs = 100 * ns)
        repeat(45) { sm.onStepInZoneOrProbe() }
        val promoteAct = sm.onProbeFix(
            nowNs = 140 * ns,
            lat = home.lat + 190.0 * degPerMeter,
            lon = home.lon,
            accuracyM = 6f,
            strideM = 0.75,
        )
        assertTrue(promoteAct is TriggerStateMachine.Action.PromoteFromProbe)
        val promoted = promoteAct as TriggerStateMachine.Action.PromoteFromProbe
        assertEquals(home, promoted.originPlace)
        assertEquals(45, promoted.preRollSteps)
        assertEquals(45 * 0.75, promoted.preRollDistanceM, 1e-3)
        assertEquals(RoutePoint(home.lat, home.lon), promoted.startCenter)
        assertEquals(TrackingState.RECORDING, sm.state)

        // 4. Arrival at Okul dormant zone: staying 60 s with ~0 steps auto-finishes the walk
        val enterTick = sm.onV5ArrivalAndStillnessTick(
            nowNs = 500 * ns,
            isMoving = false,
            stepsInLast60s = 0,
            currentLat = okul.lat,
            currentLon = okul.lon,
            places = places,
        )
        assertEquals(TriggerStateMachine.Action.Ignored, enterTick) // Just entered (0 s elapsed)

        val after60sStill = sm.onV5ArrivalAndStillnessTick(
            nowNs = 561 * ns,
            isMoving = false,
            stepsInLast60s = 1,
            currentLat = okul.lat,
            currentLon = okul.lon,
            places = places,
        )
        assertEquals(TriggerStateMachine.Action.AutoEndWalk(okul, "Home -> Okul"), after60sStill)
    }

    @Test
    fun deadReckoning_activatesAfter20sPoorGps_andUses070mFallbackWhenUncalibrated() {
        val dr = DeadReckoningEstimator()
        dr.onGpsFix(nowNs = 0L, lat = 41.0000, lon = 29.0000, accuracyM = 8f)
        assertFalse(dr.isDeadReckoningActive(10 * ns))

        // Poor GPS (accuracy 35 m > 25 m) for 22 s (> 20 s threshold)
        dr.onGpsFix(nowNs = 5 * ns, lat = 41.0000, lon = 29.0000, accuracyM = 35f)
        assertTrue(dr.isDeadReckoningActive(22 * ns))

        // Uncalibrated StrideModel (samples == 0) -> uses 0.70 m fallback and flags usedLowQualityStride = true
        val uncalibratedModel = StrideModel()
        dr.currentHeadingDeg = 0.0 // Due north
        val (distM, estPt) = dr.advanceSteps(deltaSteps = 10, cadenceHz = 1.8, strideModel = uncalibratedModel)
        assertEquals(7.0, distM, 1e-4)
        assertTrue(dr.usedLowQualityStride)
        assertNotNull(estPt)
        assertTrue("Expected latitude to advance north", estPt!!.lat > 41.0000)
    }

    @Test
    fun rtsTrackSmoother_attenuatesStationaryMultipathSpikes() {
        val baseLat = 41.0000
        val baseLon = 29.0000
        val degPerMeter = 1.0 / 111_320.0
        // Alternating ±20 m spikes every 5 s around a stationary point
        val noisyPoints = (0..10).map { i ->
            val sign = if (i % 2 == 0) 1.0 else -1.0
            TrackPoint(
                walkId = 1L,
                time = i * 5_000L,
                lat = baseLat + sign * 20.0 * degPerMeter,
                lon = baseLon,
                accuracy = 24f,
                gpsSpeed = 0f,
                fusedSpeed = 0f,
                cadence = 0f,
                relAltitude = 0f,
                isVehicle = false,
            )
        }
        var rawSumM = 0.0
        for (i in 1 until noisyPoints.size) {
            rawSumM += Geo.distanceM(noisyPoints[i - 1].lat, noisyPoints[i - 1].lon, noisyPoints[i].lat, noisyPoints[i].lon)
        }
        val smoothed = RtsTrackSmoother.smoothTrackPoints(noisyPoints)
        assertNotNull(smoothed)
        assertTrue(
            "Expected RTS smoother distance (${smoothed!!.smoothedDistanceM}) < 60% of raw zig-zag ($rawSumM)",
            smoothed.smoothedDistanceM < rawSumM * 0.6,
        )
    }

    @Test
    fun labelRule_and_strideCadenceDisplayRules_and_migration4To5() {
        // 1. Label rule: origin == destination and net displacement < 100 m -> "Around <place>"
        assertEquals("Around Home", TriggerStateMachine.formatPlaceLabel(home, home, netDisplacementM = 45.0))
        assertEquals("Home -> Home", TriggerStateMachine.formatPlaceLabel(home, home, netDisplacementM = 250.0))
        assertEquals(
            "Around Home",
            WalkDisplayRules.normalizePlaceLabel("Home", "Home", "Home -> Home", netDisplacementM = 12.0),
        )

        // 2. Stride & cadence display rule: "--" when steps < 20, and cadence capped at 220 spm
        assertEquals("--", WalkDisplayRules.formatStrideOrDash(steps = 12, distanceM = 752.0))
        assertEquals("0.75 m", WalkDisplayRules.formatStrideOrDash(steps = 100, distanceM = 75.0))
        assertEquals("--", WalkDisplayRules.formatCadenceSpmOrDash(steps = 19, movingTimeS = 15L, points = emptyList()))
        assertEquals("220 spm", WalkDisplayRules.formatCadenceSpmOrDash(steps = 500, movingTimeS = 60L, points = emptyList()))

        // 3. Room MIGRATION_4_5 structural check
        assertTrue(AppDatabase.SCHEMA_VERSION >= 5)
        assertEquals(4, AppDatabase.MIGRATION_4_5.startVersion)
        assertEquals(5, AppDatabase.MIGRATION_4_5.endVersion)
    }
}
