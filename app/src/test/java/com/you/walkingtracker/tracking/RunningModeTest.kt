package com.you.walkingtracker.tracking

import androidx.sqlite.db.SupportSQLiteDatabase
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.SegmentType
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkActivity
import com.you.walkingtracker.data.db.WalkMode
import com.you.walkingtracker.data.db.WalkSegment
import com.you.walkingtracker.util.BackupManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.reflect.Proxy

/**
 * Unit tests for WALKINGTRACKER v5 PART 5 (RUNNING MODE) + PART 5 ADDON (RECOVERY WALKS & SEGMENT MERGING).
 */
class RunningModeTest {
    private val ns = 1_000_000_000L

    @Test
    fun runDetector_switchesAt170SpmHighImpact_rejects120SpmAndFlicker_overrideWins() {
        val det = RunDetector()
        // 1. 120 spm walking stays WALK
        for (sec in 0..35) {
            val res = det.update(
                dtS = 1.0,
                cadenceSpm = 120.0,
                accelPeakMps2 = 12.0,
                gpsSpeedMps = 1.4,
                isOutdoor = true,
                arRunning = false,
            )
            assertEquals(SegmentType.WALK, res)
        }

        // 2. 170 spm + high impact (18.5 m/s^2) switches to RUN after >= 20 s
        var switchedAtSec = -1
        for (sec in 1..35) {
            val res = det.update(
                dtS = 1.0,
                cadenceSpm = 170.0,
                accelPeakMps2 = 18.5,
                gpsSpeedMps = 3.0,
                isOutdoor = true,
                arRunning = false,
            )
            if (res == SegmentType.RUN && switchedAtSec < 0) {
                switchedAtSec = sec
            }
        }
        assertTrue("Expected switch to RUN after ~20 s, got $switchedAtSec", switchedAtSec in 19..21)
        assertEquals(SegmentType.RUN, det.currentActivity)

        // 3. Alternating flicker does not switch to RUN
        val detFlicker = RunDetector()
        for (sec in 0..40) {
            val runTick = (sec % 2 == 0)
            val res = detFlicker.update(
                dtS = 1.0,
                cadenceSpm = if (runTick) 170.0 else 115.0,
                accelPeakMps2 = if (runTick) 18.0 else 11.0,
                gpsSpeedMps = if (runTick) 2.8 else 1.2,
                isOutdoor = true,
                arRunning = false,
            )
            assertEquals("Flickering signals must not trigger RUN", SegmentType.WALK, res)
        }

        // 4. Manual override wins immediately
        detFlicker.setOverride(ActivityOverride.FORCE_RUN)
        assertEquals(
            SegmentType.RUN,
            detFlicker.update(1.0, cadenceSpm = 100.0, accelPeakMps2 = 10.0, gpsSpeedMps = 1.0, isOutdoor = true, arRunning = false),
        )
        detFlicker.setOverride(ActivityOverride.FORCE_WALK)
        assertEquals(
            SegmentType.WALK,
            detFlicker.update(1.0, cadenceSpm = 180.0, accelPeakMps2 = 20.0, gpsSpeedMps = 4.0, isOutdoor = true, arRunning = true),
        )
    }

    @Test
    fun vehicleDetector_cadenceAware_runningNotFlagged_vehicleStillFlagged() {
        val vdRun = VehicleDetector(cadenceAware = true)
        for (sec in 0..45) {
            vdRun.update(
                speed = 3.5,
                nowNs = sec * ns,
                wallMs = 1_700_000_000_000L + sec * 1000L,
                stepsRecent = true,
                cadenceSpm = 165.0,
                arInVehicleOrBicycle = false,
            )
        }
        assertFalse("Running at 3.5 m/s and 165 spm must NOT be flagged as vehicle", vdRun.mode == VehicleDetector.Mode.VEHICLE)

        val vdCar = VehicleDetector(cadenceAware = true)
        for (sec in 0..40) {
            vdCar.update(
                speed = 8.0,
                nowNs = sec * ns,
                wallMs = 1_700_000_000_000L + sec * 1000L,
                stepsRecent = false,
                cadenceSpm = 0.0,
                arInVehicleOrBicycle = false,
            )
        }
        assertTrue("Driving at 8.0 m/s and 0 spm for >30 s MUST be flagged as vehicle", vdCar.mode == VehicleDetector.Mode.VEHICLE)
    }

    @Test
    fun integrityValidator_runSpeedAllowed_walkSpeedFlagged() {
        val runWalk = Walk(
            startTime = 0L,
            endTime = 300_000L,
            distanceM = 1000.0,
            movingTimeS = 300L,
            steps = 850,
            avgSpeed = 1000.0 / 300.0,
            activity = WalkActivity.RUN.name,
        )
        val runResult = WalkIntegrityValidator.evaluate(runWalk)
        assertFalse("12 km/h RUN must not be flagged as suspect: ${runResult.reasons}", runResult.isSuspect)

        val walkWalk = runWalk.copy(activity = WalkActivity.WALK.name)
        val walkResult = WalkIntegrityValidator.evaluate(walkWalk)
        assertTrue("12 km/h WALK must be flagged as suspect", walkResult.isSuspect)
    }

    @Test
    fun runStrideModel_fallbackAndVerifiedCalibration() {
        val model = RunStrideModel()
        assertEquals(1.0, model.strideFor(2.8), 1e-6)

        // Unverified (bad accuracy >= 15 m) should not update
        val bad = model.calibrateFromVerifiedSegment(segmentSteps = 32, segmentDistanceM = 40.0, segmentDurationS = 11.5, maxAccuracyM = 22.0f)
        assertNull(bad)
        assertEquals(0, model.validSamples)

        // Verified windows (40 m / 32 steps = 1.25 m/step, acc = 8 m)
        repeat(4) {
            val ok = model.calibrateFromVerifiedSegment(segmentSteps = 32, segmentDistanceM = 40.0, segmentDurationS = 11.5, maxAccuracyM = 8.0f)
            assertNotNull(ok)
        }
        assertEquals(4, model.validSamples)
        assertEquals(1.25, model.strideFor(2.78), 0.02)
    }

    @Test
    fun acsmRunningCalories_70kgAt10KmhFlat() {
        val rate = ActivityAcsmCalories.kcalPerMinute(
            speedMps = 10.0 / 3.6,
            gradeFraction = 0.0,
            weightKg = 70.0,
            activity = SegmentType.RUN,
        )
        assertEquals(12.89, rate.totalKcalPerMin, 0.15)
        assertEquals(11.67, rate.activeKcalPerMin, 0.15)
    }

    @Test
    fun sessionSegmentTracker_walkRunWalkProducesMixedWithThreeSegments() {
        val t0 = 1_700_000_000_000L
        val tracker = SessionSegmentTracker(t0, initialType = SegmentType.WALK, recoveryWalksStayInRun = false)
        // 60 s WALK (70 m, 100 steps)
        for (i in 1..60) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 70.0 / 60.0, stepsDelta = 2, isMoving = true)
        }
        // 120 s RUN (360 m, 360 steps)
        for (i in 61..180) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 360.0 / 120.0, stepsDelta = 3, isMoving = true)
        }
        // 60 s WALK (70 m, 100 steps)
        for (i in 181..240) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 70.0 / 60.0, stepsDelta = 2, isMoving = true)
        }
        val summary = tracker.buildSummary(walkId = 42L, endWallMs = t0 + 240_000L)
        assertEquals(WalkActivity.MIXED, summary.activity)
        assertEquals(3, summary.segments.size)
        assertEquals(SegmentType.WALK, summary.segments[0].segmentType)
        assertEquals(SegmentType.RUN, summary.segments[1].segmentType)
        assertEquals(SegmentType.WALK, summary.segments[2].segmentType)
        assertEquals(140.0, summary.walkDistanceM, 1.0)
        assertEquals(360.0, summary.runDistanceM, 1.0)
        assertEquals(120L, summary.walkTimeS)
        assertEquals(120L, summary.runTimeS)
    }

    // ==================== PART 5 ADDON TESTS ====================

    @Test
    fun addon_short10sSlowdownInsideRunIsMergedIntoRun() {
        val t0 = 1_700_000_000_000L
        // Even with recoveryWalksStayInRun = false, a 10 s (< 20 s) slow-down must merge into its neighbour
        val tracker = SessionSegmentTracker(t0, initialType = SegmentType.RUN, recoveryWalksStayInRun = false)
        // 120 s RUN (360 m)
        for (i in 1..120) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true)
        }
        // 10 s WALK slow-down at a crossing (12 m)
        for (i in 121..130) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true)
        }
        // 120 s RUN (360 m)
        for (i in 131..250) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true)
        }
        val summary = tracker.buildSummary(walkId = 10L, endWallMs = t0 + 250_000L)
        assertEquals("10 s slow-down must be merged leaving 1 RUN segment", 1, summary.segments.size)
        assertEquals(SegmentType.RUN, summary.segments.single().segmentType)
        assertEquals(WalkActivity.RUN, summary.activity)
        assertEquals(732.0, summary.segments.single().distanceM, 1.0)
        assertEquals(250L, summary.runTimeS)
    }

    @Test
    fun addon_90sWalkBetweenTwoRuns_staysInRunWhenOn_splitsWhenOff() {
        val t0 = 1_700_000_000_000L

        fun runScenario(recoveryEnabled: Boolean): SessionSegmentTracker.SessionActivitySummary {
            val tracker = SessionSegmentTracker(
                startWallMs = t0,
                initialType = SegmentType.RUN,
                recoveryWalksStayInRun = recoveryEnabled,
                recoveryWalkLimitS = 120L,
            )
            // 150 s RUN at 3.333 m/s (500 m, 5:00 /km)
            for (i in 1..150) {
                tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 500.0 / 150.0, stepsDelta = 3, isMoving = true)
            }
            // 90 s WALK recovery at 1.2 m/s (108 m)
            for (i in 151..240) {
                tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true)
            }
            // 150 s RUN at 3.333 m/s (500 m, 5:00 /km)
            for (i in 241..390) {
                tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 500.0 / 150.0, stepsDelta = 3, isMoving = true)
            }
            return tracker.buildSummary(walkId = 11L, endWallMs = t0 + 390_000L)
        }

        // Setting ON -> 1 RUN segment with recoveryTimeS = 90
        val onSummary = runScenario(recoveryEnabled = true)
        assertEquals(1, onSummary.segments.size)
        val seg = onSummary.segments.single()
        assertEquals(SegmentType.RUN, seg.segmentType)
        assertEquals(90L, seg.recoveryTimeS)
        assertEquals(90L, onSummary.totalRecoveryTimeS)
        assertEquals(108.0, seg.recoveryDistanceM, 0.5)
        assertEquals(1108.0, seg.distanceM, 1.0)
        assertEquals(WalkActivity.RUN, onSummary.activity)
        // Run pace = (runDistance - recoveryDistance) / (runMovingTime - recoveryTimeS) = 1000 m / 300 s = 300 s/km (5:00 /km)
        val pureRunDist = seg.distanceM - seg.recoveryDistanceM
        val pureRunTime = seg.durationS - seg.recoveryTimeS
        assertEquals(300.0, pureRunTime / (pureRunDist / 1000.0), 1.5)
        assertEquals(300.0, seg.avgPaceSecPerKm, 2.0)
        assertEquals(300.0, onSummary.runPaceSecPerKm, 2.0)

        // Setting OFF -> 3 segments: RUN, WALK, RUN
        val offSummary = runScenario(recoveryEnabled = false)
        assertEquals(3, offSummary.segments.size)
        assertEquals(SegmentType.RUN, offSummary.segments[0].segmentType)
        assertEquals(SegmentType.WALK, offSummary.segments[1].segmentType)
        assertEquals(SegmentType.RUN, offSummary.segments[2].segmentType)
        assertEquals(0L, offSummary.totalRecoveryTimeS)
    }

    @Test
    fun addon_3MinWalkBetweenTwoRuns_alwaysSplitsIntoRunWalkRun() {
        val t0 = 1_700_000_000_000L
        val tracker = SessionSegmentTracker(
            startWallMs = t0,
            initialType = SegmentType.RUN,
            recoveryWalksStayInRun = true,
            recoveryWalkLimitS = 120L,
        )
        for (i in 1..120) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true)
        }
        // 180 s (3 min) WALK > 120 s limit
        for (i in 121..300) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true)
        }
        for (i in 301..420) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true)
        }
        val summary = tracker.buildSummary(walkId = 12L, endWallMs = t0 + 420_000L)
        assertEquals(3, summary.segments.size)
        assertEquals(SegmentType.RUN, summary.segments[0].segmentType)
        assertEquals(SegmentType.WALK, summary.segments[1].segmentType)
        assertEquals(SegmentType.RUN, summary.segments[2].segmentType)
        assertEquals(WalkActivity.MIXED, summary.activity)
    }

    @Test
    fun addon_manualWalkOverrideInsideRun_ignoresRecoveryLogic() {
        val t0 = 1_700_000_000_000L
        val tracker = SessionSegmentTracker(
            startWallMs = t0,
            initialType = SegmentType.RUN,
            recoveryWalksStayInRun = true,
            recoveryWalkLimitS = 120L,
        )
        for (i in 1..120) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true, isManualOverride = false)
        }
        // 60 s WALK forced manually via activity chip -> must NOT be absorbed as recovery
        for (i in 121..180) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.WALK, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true, isManualOverride = true)
        }
        for (i in 181..300) {
            tracker.onInterval(t0 + i * 1000L, SegmentType.RUN, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true, isManualOverride = false)
        }
        val summary = tracker.buildSummary(walkId = 13L, endWallMs = t0 + 300_000L)
        assertEquals("Manual WALK override must not be absorbed by recovery logic", 3, summary.segments.size)
        assertEquals(SegmentType.RUN, summary.segments[0].segmentType)
        assertEquals(SegmentType.WALK, summary.segments[1].segmentType)
        assertEquals(SegmentType.RUN, summary.segments[2].segmentType)
        assertEquals(0L, summary.totalRecoveryTimeS)
    }

    @Test
    fun bestEffortCalculator_findsFastest1KmWindow_andIncludesRecoveryElapsedTime() {
        val t0 = 1_700_000_000_000L
        val degPerM = 1.0 / 111_320.0
        val points = ArrayList<RtsTrackSmoother.SmoothedPoint>()
        var distM = 0.0
        var timeMs = t0
        // 500 m fast run (4.0 m/s -> 125 s)
        for (s in 0 until 125) {
            points.add(RtsTrackSmoother.SmoothedPoint(timeMs = timeMs, lat = 41.0 + distM * degPerM, lon = 29.0))
            distM += 4.0
            timeMs += 1000L
        }
        // 60 s recovery walk in the middle (1.0 m/s -> 60 m)
        for (s in 0 until 60) {
            points.add(RtsTrackSmoother.SmoothedPoint(timeMs = timeMs, lat = 41.0 + distM * degPerM, lon = 29.0))
            distM += 1.0
            timeMs += 1000L
        }
        // 500 m fast run (4.0 m/s -> 125 s)
        for (s in 0..125) {
            points.add(RtsTrackSmoother.SmoothedPoint(timeMs = timeMs, lat = 41.0 + distM * degPerM, lon = 29.0))
            distM += 4.0
            timeMs += 1000L
        }

        // Total distance ~1060 m over 310 s elapsed, including 60 s recovery inside the single RUN segment
        val runSeg = WalkSegment(
            walkId = 1L,
            type = SegmentType.RUN.name,
            startMs = t0,
            endMs = timeMs,
            distanceM = distM,
            steps = 950,
            avgPaceSecPerKm = 250.0,
            recoveryTimeS = 60L,
        )
        val efforts = BestEffortCalculator.computeFromSmoothedTrack(points, listOf(runSeg))
        assertNotNull("Expected 1 km best effort to be computed", efforts.best1kS)
        // Best 1 km must include the 60 s recovery elapsed time (~295 s, NOT 250 s)
        assertTrue("Expected best 1 km to include recovery elapsed time (~290..305 s), got ${efforts.best1kS}", efforts.best1kS!! in 285L..305L)
        assertNull("1.06 km run must not have a 5 km best effort", efforts.best5kS)
    }

    @Test
    fun runStatsRules_filtersAndSeparatesWalkAndRunRecords() {
        val walkOnly = Walk(id = 1, startTime = 1000, endTime = 2000, distanceM = 1200.0, movingTimeS = 900, avgSpeed = 1.33, steps = 1600, activity = WalkActivity.WALK.name)
        val outdoorRun = Walk(id = 2, startTime = 3000, endTime = 4000, distanceM = 3000.0, runDistanceM = 3000.0, movingTimeS = 900, avgSpeed = 3.33, steps = 2500, activity = WalkActivity.RUN.name, best1kS = 285L)
        val mixed = Walk(id = 3, startTime = 5000, endTime = 6000, distanceM = 2000.0, walkDistanceM = 800.0, runDistanceM = 1200.0, movingTimeS = 700, avgSpeed = 2.85, steps = 2000, activity = WalkActivity.MIXED.name, best1kS = 310L)
        val treadmillRun = Walk(id = 4, startTime = 7000, endTime = 8000, distanceM = 2500.0, runDistanceM = 2500.0, movingTimeS = 800, avgSpeed = 3.12, steps = 2100, mode = WalkMode.TREADMILL.name, activity = WalkActivity.RUN.name)
        val all = listOf(walkOnly, outdoorRun, mixed, treadmillRun)

        assertEquals(4, RunStatsRules.filterWalks(all, ActivityModeFilter.ALL).size)
        assertEquals(listOf(1L), RunStatsRules.filterWalks(all, ActivityModeFilter.WALK).map { it.id })
        assertEquals(listOf(2L, 3L, 4L), RunStatsRules.filterWalks(all, ActivityModeFilter.RUN).map { it.id })
        assertEquals(listOf(4L), RunStatsRules.filterWalks(all, ActivityModeFilter.TREADMILL).map { it.id })
        assertEquals(listOf(1L), RunStatsRules.walkOnlyForWalkRecords(all).map { it.id })

        val rr = RunStatsRules.runRecords(all)
        assertEquals(285L, rr.best1kS)
        assertEquals(2L, rr.longestRunWalk?.id)
        assertEquals(2L, rr.fastestAvgRunWalk?.id)
    }

    @Test
    fun backupJson_roundTripsRunFieldsSegmentsAndRecoveryTimeS_legacyImportsDefaults() {
        val runWalk = Walk(
            id = 55L,
            startTime = 1_700_000_000_000L,
            endTime = 1_700_001_000_000L,
            distanceM = 2400.0,
            movingTimeS = 900L,
            avgSpeed = 2.67,
            steps = 2200,
            activity = WalkActivity.MIXED.name,
            walkDistanceM = 600.0,
            runDistanceM = 1800.0,
            walkTimeS = 400L,
            runTimeS = 500L,
            best1kS = 275L,
            best1MiS = 450L,
        )
        val segs = listOf(
            WalkSegment(id = 1L, walkId = 55L, type = SegmentType.WALK.name, startMs = 1_700_000_000_000L, endMs = 1_700_000_400_000L, distanceM = 600.0, steps = 800, avgPaceSecPerKm = 666.7, recoveryTimeS = 0L, recoveryDistanceM = 0.0),
            WalkSegment(id = 2L, walkId = 55L, type = SegmentType.RUN.name, startMs = 1_700_000_400_000L, endMs = 1_700_000_900_000L, distanceM = 1800.0, steps = 1400, avgPaceSecPerKm = 277.8, recoveryTimeS = 90L, recoveryDistanceM = 108.0),
        )
        val baos = ByteArrayOutputStream()
        BackupManager.streamWriteJson(
            out = baos,
            snapshot = BackupManager.BackupSnapshot(
                schemaVersion = AppDatabase.SCHEMA_VERSION,
                exportedAtMs = 1_700_002_000_000L,
                settingsJson = "{}",
                places = emptyList(),
                placePairNames = emptyList(),
                walks = listOf(runWalk),
                trackPoints = emptyList(),
                stepDays = emptyList(),
                stops = emptyList(),
                coveredSegments = emptyList(),
                routeFingerprints = emptyList(),
                routeGeometries = emptyList(),
                walkSegments = segs,
            ),
        )
        val parsed = BackupManager.parseJsonBackup(baos.toString(Charsets.UTF_8.name()))
        val w = parsed.walks.single()
        assertEquals(WalkActivity.MIXED, w.walkActivity)
        assertEquals(600.0, w.walkDistanceM, 1e-3)
        assertEquals(1800.0, w.runDistanceM, 1e-3)
        assertEquals(400L, w.walkTimeS)
        assertEquals(500L, w.runTimeS)
        assertEquals(275L, w.best1kS)
        assertEquals(450L, w.best1MiS)
        assertEquals(2, parsed.walkSegments.size)
        assertEquals(SegmentType.RUN, parsed.walkSegments[1].segmentType)
        assertEquals(90L, parsed.walkSegments[1].recoveryTimeS)
        assertEquals(108.0, parsed.walkSegments[1].recoveryDistanceM, 1e-3)

        // Legacy backup without recoveryTimeS/recoveryDistanceM imports as 0, and without activity imports as WALK
        val legacyJson = """
            {"schemaVersion":7,"exportedAtMs":1700000000000,"settings":"{}","places":[],"placePairNames":[],"walks":[{"id":1,"startTime":1000,"endTime":2000,"distanceM":500.0,"movingTimeS":300,"steps":650}],"trackPoints":[],"stepDays":[],"stops":[],"coveredSegments":[],"routeFingerprints":[],"routeGeometries":[],"walkSegments":[{"id":1,"walkId":1,"type":"RUN","startMs":1000,"endMs":2000,"distanceM":500.0,"steps":650,"avgPaceSecPerKm":300.0}]}
        """.trimIndent()
        val legacyParsed = BackupManager.parseJsonBackup(legacyJson)
        assertEquals(WalkActivity.WALK, legacyParsed.walks.first().walkActivity)
        assertEquals(1, legacyParsed.walkSegments.size)
        assertEquals(0L, legacyParsed.walkSegments.first().recoveryTimeS)
        assertEquals(0.0, legacyParsed.walkSegments.first().recoveryDistanceM, 1e-6)
    }

    // ==================== PART 5 AUDIT TESTS ====================

    @Test
    fun audit2_segmentBoundariesBackdateOnWalkToRunAndRunToWalk() {
        val t0 = 1_700_000_000_000L
        val det = RunDetector()
        val tracker = SessionSegmentTracker(t0, initialType = SegmentType.WALK, recoveryWalksStayInRun = false)

        // 0..60 s: WALK (1.2 m/s, 2 steps/s -> 72 m, 120 steps)
        for (sec in 1..60) {
            val act = det.update(1.0, cadenceSpm = 115.0, accelPeakMps2 = 11.5, gpsSpeedMps = 1.2, isOutdoor = true)
            tracker.onInterval(t0 + sec * 1000L, act, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true, backdateS = det.lastTransitionBackdateS)
        }
        // 61..120 s: RUN starts at sec=60! Switches at sec=80 and backdates 20 s to sec=60 (60 s total, 180 m, 180 steps)
        for (sec in 61..120) {
            val act = det.update(1.0, cadenceSpm = 170.0, accelPeakMps2 = 18.5, gpsSpeedMps = 3.0, isOutdoor = true)
            tracker.onInterval(t0 + sec * 1000L, act, dtS = 1.0, distanceDeltaM = 3.0, stepsDelta = 3, isMoving = true, backdateS = det.lastTransitionBackdateS)
        }
        // 121..180 s: WALK resumes at sec=120! Switches at sec=150 and backdates 30 s to sec=120 (60 s total, 72 m, 120 steps)
        for (sec in 121..180) {
            val act = det.update(1.0, cadenceSpm = 115.0, accelPeakMps2 = 11.5, gpsSpeedMps = 1.2, isOutdoor = true)
            tracker.onInterval(t0 + sec * 1000L, act, dtS = 1.0, distanceDeltaM = 1.2, stepsDelta = 2, isMoving = true, backdateS = det.lastTransitionBackdateS)
        }

        val summary = tracker.buildSummary(walkId = 77L, endWallMs = t0 + 180_000L)
        assertEquals(3, summary.segments.size)
        val w1 = summary.segments[0]
        val r1 = summary.segments[1]
        val w2 = summary.segments[2]

        assertEquals(SegmentType.WALK, w1.segmentType)
        assertEquals(t0 + 60_000L, w1.endMs)
        assertEquals(72.0, w1.distanceM, 0.5)
        assertEquals(120, w1.steps)

        assertEquals(SegmentType.RUN, r1.segmentType)
        assertEquals(t0 + 60_000L, r1.startMs)
        assertEquals(t0 + 120_000L, r1.endMs)
        assertEquals(180.0, r1.distanceM, 0.5)
        assertEquals(180, r1.steps)

        assertEquals(SegmentType.WALK, w2.segmentType)
        assertEquals(t0 + 120_000L, w2.startMs)
        assertEquals(72.0, w2.distanceM, 0.5)
        assertEquals(120, w2.steps)
    }

    @Test
    fun audit3_suspectRule_relabelsFastHighCadenceWalkAsRun_andMixedUses22Kmh() {
        // 11 km/h (~3.06 m/s) labeled WALK with cadence ~165 spm (825 steps / 300 s) + impact signals -> relabeled RUN, NOT suspect
        val fastWalk = Walk(
            startTime = 0L,
            endTime = 300_000L,
            distanceM = 918.0,
            movingTimeS = 300L,
            steps = 825,
            avgSpeed = 918.0 / 300.0,
            activity = WalkActivity.WALK.name,
        )
        val verdictWithSignals = WalkIntegrityValidator.evaluate(
            walk = fastWalk,
            hasImpactSignals = true,
            runDetectionEnabled = true,
        )
        assertFalse("Fast WALK with cadence >= 150 + impact must NOT be suspect", verdictWithSignals.isSuspect)
        assertEquals(WalkActivity.RUN, verdictWithSignals.relabeledActivity)

        // Same fast WALK when run detection was OFF -> relabeled RUN, NOT suspect
        val verdictDetOff = WalkIntegrityValidator.evaluate(
            walk = fastWalk,
            hasImpactSignals = false,
            runDetectionEnabled = false,
        )
        assertFalse("Fast WALK with runDetection OFF must NOT be suspect", verdictDetOff.isSuspect)
        assertEquals(WalkActivity.RUN, verdictDetOff.relabeledActivity)

        // MIXED walk at 14 km/h uses RUN limit (22 km/h) -> NOT suspect
        val mixedWalk = fastWalk.copy(
            distanceM = 1166.0,
            avgSpeed = 1166.0 / 300.0,
            activity = WalkActivity.MIXED.name,
        )
        val verdictMixed = WalkIntegrityValidator.evaluate(walk = mixedWalk)
        assertFalse("MIXED walk at 14 km/h must use 22 km/h limit and NOT be suspect", verdictMixed.isSuspect)
    }

    @Test
    fun audit4_fastRunner18mStrideBefore20sSwitch_doesNotDropGpsDistance() {
        val t0Ns = 10_000_000_000L
        val t0Wall = 1_700_000_000_000L
        val fusion = SpeedFusion().apply {
            repeat(5) { runStrideModel.addSample(2.75, 1.80) }
        }
        val session = WalkSession(
            fusion = fusion,
            startNs = t0Ns,
            v5StrictIntegrity = true,
        )
        val degPerM = 1.0 / 111_320.0
        // Fast runner: 165 spm (2.75 steps/s), stride 1.8 m -> speed 4.95 m/s.
        // Run for 15 s (still WALK because < 20 s switch!), feeding GPS fixes + steps + impact.
        session.latestAccelPeakMps2 = 18.5
        var cumDistM = 0.0
        var distAtSec5 = 0.0
        var stepsAtSec5 = 0
        for (sec in 1..15) {
            val nowNs = t0Ns + sec * ns
            val wallMs = t0Wall + sec * 1000L
            val speedMps = when (sec) {
                1 -> 2.5
                2 -> 3.8
                else -> 4.95
            }
            cumDistM += speedMps
            val stepsThisSec = if (sec % 4 == 0) 2 else 3
            for (k in 0 until stepsThisSec) {
                session.onStep(nowNs - (stepsThisSec - 1 - k) * 340_000_000L, wallMs)
            }
            session.onLocation(
                LocationFix(
                    lat = 41.0 + cumDistM * degPerM,
                    lon = 29.0,
                    accuracyM = 5.0f,
                    speedMps = speedMps.toFloat(),
                    hasSpeed = true,
                    speedAccuracyMps = 0.2f,
                    hasSpeedAccuracy = true,
                    elapsedNs = nowNs,
                    wallTimeMs = wallMs,
                ),
            )
            session.tick(nowNs, wallMs)
            if (sec == 5) {
                distAtSec5 = session.distanceM
                stepsAtSec5 = session.steps
            }
        }
        assertEquals("Should still be WALK before 20 s switch", SegmentType.WALK, session.currentActivity)
        assertTrue("Expected at least 1 active RUN signal", session.runDetector.hasAnyRunSignal)
        val steadyDist = session.distanceM - distAtSec5
        val steadySteps = (session.steps - stepsAtSec5).coerceAtLeast(1)
        val strideMeasured = steadyDist / steadySteps.toDouble()
        assertTrue(
            "Fast runner (1.8 m stride) before 20 s switch must NOT be clipped to 1.6 m/step; got ${String.format("%.2f", strideMeasured)} m/step",
            strideMeasured > 1.70,
        )
    }

    @Test
    fun audit5_calories_75KmhTreadmillWalkUsesWalkingEquation() {
        // 7.5 km/h = 2.0833 m/s = 125.0 m/min
        // Walking equation: VO2 = 0.1 * 125 + 3.5 = 16.0 ml/kg/min -> 16.0 * 70 / 200 = 5.60 kcal/min total
        // (Running equation would give VO2 = 0.2 * 125 + 3.5 = 28.5 -> 9.975 kcal/min)
        val walkRate = ActivityAcsmCalories.kcalPerMinute(
            speedMps = 7.5 / 3.6,
            gradeFraction = 0.0,
            weightKg = 70.0,
            activity = SegmentType.WALK,
        )
        assertEquals(5.60, walkRate.totalKcalPerMin, 0.10)

        val runRate = ActivityAcsmCalories.kcalPerMinute(
            speedMps = 7.5 / 3.6,
            gradeFraction = 0.0,
            weightKg = 70.0,
            activity = SegmentType.RUN,
        )
        assertEquals(9.98, runRate.totalKcalPerMin, 0.10)
    }

    @Test
    fun audit6_flightRecorderLogsPerSecondRunMetrics() {
        val tmpDir = kotlin.io.path.createTempDirectory("wt_fr_test").toFile()
        try {
            val recorder = FlightRecorder(tmpDir)
            recorder.startSession(walkId = 99L, startWallMs = 1_700_000_000_000L, enabled = true)
            recorder.recordRunMetrics(
                timeNs = 1_000_000_000L,
                wallMs = 1_700_000_001_000L,
                impactPeakMps2 = 18.4,
                cadenceSpm = 168.5,
                flightGap = true,
                activity = SegmentType.RUN.name,
                signalCount = 3,
            )
            recorder.closeSession()
            val json = recorder.exportLatestOrAllAsJson()
            assertTrue(json.contains("\"type\":\"run_metrics\""))
            assertTrue(json.contains("\"impactPeak\":18.40"))
            assertTrue(json.contains("\"cadence\":168.5"))
            assertTrue(json.contains("\"flightGap\":true"))
            assertTrue(json.contains("\"activity\":\"RUN\""))
            assertTrue(json.contains("\"signals\":3"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun roomMigration6To7And7To8And8To9_executesExpectedSqlStatements() {
        assertEquals(9, AppDatabase.SCHEMA_VERSION)
        assertEquals(6, AppDatabase.MIGRATION_6_7.startVersion)
        assertEquals(7, AppDatabase.MIGRATION_6_7.endVersion)
        assertEquals(7, AppDatabase.MIGRATION_7_8.startVersion)
        assertEquals(8, AppDatabase.MIGRATION_7_8.endVersion)
        assertEquals(8, AppDatabase.MIGRATION_8_9.startVersion)
        assertEquals(9, AppDatabase.MIGRATION_8_9.endVersion)

        fun runMigration(migration: androidx.room.migration.Migration): List<String> {
            val sql = ArrayList<String>()
            val fakeDb = Proxy.newProxyInstance(
                SupportSQLiteDatabase::class.java.classLoader,
                arrayOf(SupportSQLiteDatabase::class.java),
            ) { _, method, args ->
                if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                    sql.add(args[0] as String)
                }
                null
            } as SupportSQLiteDatabase
            migration.migrate(fakeDb)
            return sql
        }

        val sql67 = runMigration(AppDatabase.MIGRATION_6_7)
        assertTrue(sql67.any { it.contains("`walk`") && it.contains("`activity`") && it.contains("'WALK'") })
        assertTrue(sql67.any { it.contains("CREATE TABLE IF NOT EXISTS `walk_segment`") })
        assertTrue(sql67.any { it.contains("index_walk_segment_walkId") })

        val sql78 = runMigration(AppDatabase.MIGRATION_7_8)
        assertEquals(1, sql78.size)
        assertTrue(sql78[0].contains("`walk_segment`") && sql78[0].contains("`recoveryTimeS`") && sql78[0].contains("DEFAULT 0"))

        val sql89 = runMigration(AppDatabase.MIGRATION_8_9)
        assertEquals(1, sql89.size)
        assertTrue(sql89[0].contains("`walk_segment`") && sql89[0].contains("`recoveryDistanceM`") && sql89[0].contains("DEFAULT 0.0"))
    }
}
