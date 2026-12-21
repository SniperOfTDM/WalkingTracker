package com.you.walkingtracker.tracking

import androidx.sqlite.db.SupportSQLiteDatabase
import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.data.db.TreadmillSpeedSource
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkMode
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
 * Unit tests for WALKINGTRACKER v5 PART 4: TREADMILL MODE (Section 10):
 * 1. Steady 120 spm for 150 s with no displacement is detected; irregular steps with gaps are not;
 *    outdoor walking with displacement (> 15 m) is not.
 * 2. Steady session inside a `treadmillExcluded = true` place does not trigger or prompt;
 *    manual start (`TreadmillSession`) there still works.
 * 3. Conversions in both directions (Outdoor -> Treadmill & Treadmill -> Outdoor).
 * 4. Distance maths for both speed sources (`STEPS` and `ENTERED`).
 * 5. Stride calibration from entered display distance (EMA + fallback chain).
 * 6. ACSM calories (70 kg at 5 km/h flat, incline, and running > 6.5 km/h).
 * 7. Stats exclusions & separate Treadmill records.
 * 8. JSON Backup round-trip (new fields + legacy backup imports as OUTDOOR).
 * 9. Room MIGRATION_5_6 verification.
 */
class TreadmillModeTest {
    private val ns = 1_000_000_000L

    private val homeExcluded = Place(
        id = 1L,
        name = "Home",
        lat = 41.0000,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Home.name,
        dormant = true,
        dormantRadiusM = 120f,
        treadmillExcluded = true,
    )

    private val gymIncluded = Place(
        id = 2L,
        name = "Gym",
        lat = 41.0100,
        lon = 29.0000,
        radiusM = 100f,
        type = PlaceType.Gym.name,
        dormant = true,
        dormantRadiusM = 120f,
        treadmillExcluded = false,
    )

    @Test
    fun detection_steady120SpmFor150sDetected_irregularAndOutdoorRejected() {
        val places = listOf(homeExcluded, gymIncluded)

        // 1. Steady 120 spm (2 steps/sec = 500 ms interval) for 150 s at Gym with no displacement -> detected
        val steadyDetector = TreadmillDetector()
        var detected: TreadmillDetector.DetectionEvent? = null
        val totalSteps = 300 // 150 s * 2 steps/s
        for (i in 0 until totalSteps) {
            val tNs = i * 500_000_000L
            val wallMs = 1_700_000_000_000L + i * 500L
            val ev = steadyDetector.onStep(tNs, wallMs, enabled = true, currentLat = gymIncluded.lat, currentLon = gymIncluded.lon, places = places)
            if (ev != null) {
                detected = ev
                break
            }
        }
        assertNotNull("Expected steady 120 spm for 150 s to trigger treadmill detection", detected)
        assertTrue(detected!!.backfilledSteps >= 200)
        assertTrue(detected.avgCadenceSpm in 110.0..130.0)

        // 2. Irregular steps with > 5 s gaps (cooking / pacing) -> NOT detected
        val irregularDetector = TreadmillDetector()
        var irregularDetected: TreadmillDetector.DetectionEvent? = null
        var curNs = 0L
        for (i in 0 until 320) {
            // Every 35 steps, pause for 7 seconds (> 5 s gap)
            curNs += if (i > 0 && i % 35 == 0) 7 * ns else 500_000_000L
            val ev = irregularDetector.onStep(curNs, 1_700_000_000_000L + curNs / 1_000_000L, true, gymIncluded.lat, gymIncluded.lon, places)
            if (ev != null) irregularDetected = ev
        }
        assertNull("Irregular steps with >5s gaps must not trigger treadmill detection", irregularDetected)

        // 3. Outdoor walking with GPS displacement > 15 m -> NOT detected
        val outdoorDetector = TreadmillDetector()
        var outdoorDetected: TreadmillDetector.DetectionEvent? = null
        val degPerM = 1.0 / 111_320.0
        for (i in 0 until 300) {
            val tNs = i * 500_000_000L
            val lat = 41.0200 + (i * 0.65) * degPerM // Moving north ~195 m
            if (i % 4 == 0) {
                outdoorDetector.onLocation(lat, 29.0000, accuracyM = 6f)
            }
            val ev = outdoorDetector.onStep(tNs, 1_700_000_000_000L + i * 500L, true, lat, 29.0000, places)
            if (ev != null) outdoorDetected = ev
        }
        assertNull("Outdoor walk with >15m GPS displacement must not trigger treadmill detection", outdoorDetected)
    }

    @Test
    fun excludedPlace_blocksAutoDetectionAndSwitchPrompt_butManualSessionStillWorks() {
        val places = listOf(homeExcluded, gymIncluded)
        val detector = TreadmillDetector()

        // Steady 120 spm for 150 s inside homeExcluded -> must NOT trigger
        var detected: TreadmillDetector.DetectionEvent? = null
        for (i in 0 until 300) {
            val ev = detector.onStep(
                timeNs = i * 500_000_000L,
                wallMs = 1_700_000_000_000L + i * 500L,
                enabled = true,
                currentLat = homeExcluded.lat,
                currentLon = homeExcluded.lon,
                places = places,
            )
            if (ev != null) detected = ev
        }
        assertNull("Auto treadmill detection must never trigger inside a treadmillExcluded place", detected)

        // Outdoor->Treadmill switch monitor must also NOT prompt inside an excluded place
        val switchMon = OutdoorToTreadmillSwitchMonitor()
        for (i in 0 until 200) {
            switchMon.onStep(i * 950_000_000L)
        }
        assertFalse(
            switchMon.shouldPromptTreadmill(200 * 950_000_000L, homeExcluded.lat, homeExcluded.lon, places),
        )

        // Manual TreadmillSession works everywhere, including inside an excluded place
        val manualSession = TreadmillSession(startNs = 0L, strideM = 0.75, weightKg = 70.0)
        for (sec in 1..10) {
            manualSession.onStep(sec * ns - 500_000_000L)
            manualSession.onStep(sec * ns)
            manualSession.tick(sec * ns)
        }
        assertEquals(20, manualSession.steps)
        assertEquals(15.0, manualSession.distanceM, 1e-3)
    }

    @Test
    fun bidirectionalConversions_outdoorToTreadmill_and_treadmillToOutdoor() {
        val places = listOf(gymIncluded)

        // 1. Outdoor -> Treadmill: >= 150 steps and < 15 m displacement over 3 min
        val switchMon = OutdoorToTreadmillSwitchMonitor()
        for (sec in 0..180) {
            val tNs = sec * ns
            switchMon.onStep(tNs) // 181 steps over 180 s
            if (sec % 10 == 0) {
                switchMon.onLocation(tNs, gymIncluded.lat, gymIncluded.lon, accuracyM = 6f)
            }
        }
        assertTrue(switchMon.shouldPromptTreadmill(180 * ns, gymIncluded.lat, gymIncluded.lon, places))

        // 2. Treadmill -> Outdoor: GPS displacement > 60 m while steps continue
        val tmSession = TreadmillSession(startNs = 0L, strideM = 0.75)
        for (i in 1..20) {
            tmSession.onStep(i * 500_000_000L)
        }
        // Anchor fix at gym
        assertFalse(tmSession.onOptionalLocationCheck(41.0100, 29.0000, accuracyM = 6f, nowNs = 10 * ns))
        // Move ~100 m north while still stepping
        assertTrue(tmSession.onOptionalLocationCheck(41.0109, 29.0000, accuracyM = 6f, nowNs = 10 * ns))
    }

    @Test
    fun distanceMaths_forStepsAndEnteredSources_and_strideCalibrationEma() {
        // 1. STEPS source: distance = steps * stride
        val stepSession = TreadmillSession(startNs = 0L, strideM = 0.80)
        for (sec in 1..10) {
            stepSession.onStep(sec * ns - 500_000_000L)
            stepSession.onStep(sec * ns)
            stepSession.tick(sec * ns)
        }
        assertEquals(TreadmillSpeedSource.STEPS, stepSession.speedSource)
        assertEquals(20, stepSession.steps)
        assertEquals(16.0, stepSession.distanceM, 1e-3)

        // 2. ENTERED source: set 7.2 km/h (2.0 m/s) for 10 s -> +20.0 m
        stepSession.setEnteredSpeedKmh(7.2)
        assertEquals(TreadmillSpeedSource.ENTERED, stepSession.speedSource)
        for (sec in 11..20) {
            stepSession.onStep(sec * ns - 500_000_000L)
            stepSession.onStep(sec * ns)
            stepSession.tick(sec * ns)
        }
        assertEquals(36.0, stepSession.distanceM, 1e-2)

        // 3. Stride calibration fallback chain & EMA update from entered display distance
        assertEquals(0.70, TreadmillStrideCalibrator.resolveStrideM(0.0, null), 1e-4)
        assertEquals(0.76, TreadmillStrideCalibrator.resolveStrideM(0.0, 0.76), 1e-4)
        assertEquals(0.82, TreadmillStrideCalibrator.resolveStrideM(0.82, 0.76), 1e-4)

        val firstCalib = TreadmillStrideCalibrator.updateStrideEma(0.0, 0, displayDistanceM = 800.0, steps = 1000)
        assertEquals(0.80, firstCalib!!, 1e-4)
        val secondCalib = TreadmillStrideCalibrator.updateStrideEma(0.80, 1, displayDistanceM = 900.0, steps = 1000, alpha = 0.30)
        // 0.80 + 0.30 * (0.90 - 0.80) = 0.83
        assertEquals(0.83, secondCalib!!, 1e-4)
    }

    @Test
    fun acsmCalories_70kgAt5KmhFlat_incline_andRunning() {
        // Example from spec: 70 kg at 5 km/h flat (0% incline)
        // S = 5000 / 60 = 83.3333 m/min; VO2 = 0.1 * S + 3.5 = 11.8333 mL/kg/min
        // total kcal/min = 11.8333 * 70 / 1000 * 5 = 4.1417 kcal/min (~248.5 kcal/hr)
        // active kcal/min = 8.3333 * 70 / 1000 * 5 = 2.9167 kcal/min (~175.0 kcal/hr)
        val flatWalk = TreadmillAcsmCalories.kcalPerMinute(speedMps = 5.0 / 3.6, inclinePct = 0f, weightKg = 70.0)
        assertEquals(4.1417, flatWalk.totalKcalPerMin, 0.01)
        assertEquals(2.9167, flatWalk.activeKcalPerMin, 0.01)

        // With 10% incline at 5 km/h: VO2 = 0.1*S + 1.8*S*0.10 + 3.5 = 26.8333 -> total ~9.39 kcal/min
        val inclineWalk = TreadmillAcsmCalories.kcalPerMinute(speedMps = 5.0 / 3.6, inclinePct = 10f, weightKg = 70.0)
        assertTrue("Incline must burn significantly more kcal/min", inclineWalk.activeKcalPerMin > flatWalk.activeKcalPerMin * 2.5)

        // Running (> 6.5 km/h, e.g. 9.0 km/h = 150 m/min flat): VO2 = 0.2*150 + 3.5 = 33.5 -> total = 11.725 kcal/min
        val flatRun = TreadmillAcsmCalories.kcalPerMinute(speedMps = 9.0 / 3.6, inclinePct = 0f, weightKg = 70.0)
        assertEquals(11.725, flatRun.totalKcalPerMin, 0.01)
    }

    @Test
    fun statsExclusions_and_separateTreadmillRecords() {
        val outdoorWalk = Walk(
            id = 1L,
            startTime = 1_000L,
            endTime = 601_000L,
            distanceM = 1000.0,
            movingTimeS = 600L,
            avgSpeed = 1000.0 / 600.0,
            steps = 1300,
            mode = WalkMode.OUTDOOR.name,
        )
        val treadmillWalk = Walk(
            id = 2L,
            startTime = 2_000L,
            endTime = 1_802_000L,
            distanceM = 3500.0,
            movingTimeS = 1800L,
            avgSpeed = 3500.0 / 1800.0,
            steps = 4500,
            mode = WalkMode.TREADMILL.name,
            treadmillInclinePct = 5f,
        )
        val all = listOf(outdoorWalk, treadmillWalk)

        // Outdoor-only records & route trends exclude treadmill
        val outdoorOnly = TreadmillStatsRules.outdoorOnlyForRecordsAndTrends(all)
        assertEquals(1, outdoorOnly.size)
        assertEquals(1L, outdoorOnly.first().id)

        // Separate treadmill records
        val tmRecs = TreadmillStatsRules.treadmillRecords(all)
        assertEquals(2L, tmRecs.longestTimeWalk?.id)
        assertEquals(2L, tmRecs.mostStepsWalk?.id)
        assertEquals(2L, tmRecs.bestAvgSpeedWalk?.id)

        // Mode filters
        assertEquals(2, TreadmillStatsRules.filterWalks(all, WalkModeFilter.ALL).size)
        assertEquals(1, TreadmillStatsRules.filterWalks(all, WalkModeFilter.OUTDOOR).size)
        assertEquals(1, TreadmillStatsRules.filterWalks(all, WalkModeFilter.TREADMILL).size)
    }

    @Test
    fun backupRoundTrip_preservesTreadmillFields_andOldBackupImportsAsOutdoor() {
        val snapshot = BackupManager.BackupSnapshot(
            schemaVersion = AppDatabase.SCHEMA_VERSION,
            exportedAtMs = 1_700_000_000_000L,
            settingsJson = "{}",
            places = listOf(homeExcluded),
            placePairNames = emptyList(),
            walks = listOf(
                Walk(
                    id = 10L,
                    startTime = 1_700_000_000_000L,
                    endTime = 1_700_001_200_000L,
                    distanceM = 2100.0,
                    movingTimeS = 1200L,
                    avgSpeed = 1.75,
                    steps = 2600,
                    mode = WalkMode.TREADMILL.name,
                    treadmillInclinePct = 4.5f,
                    treadmillSpeedSource = TreadmillSpeedSource.ENTERED.name,
                    treadmillDisplayDistanceM = 2150.0,
                ),
            ),
            trackPoints = emptyList(),
            stepDays = emptyList(),
            stops = emptyList(),
            coveredSegments = emptyList(),
            routeFingerprints = emptyList(),
            routeGeometries = emptyList(),
        )
        val baos = ByteArrayOutputStream()
        BackupManager.streamWriteJson(baos, snapshot)
        val parsed = BackupManager.parseJsonBackup(baos.toString(Charsets.UTF_8.name()))

        assertEquals(1, parsed.places.size)
        assertTrue(parsed.places.first().treadmillExcluded)
        val w = parsed.walks.first()
        assertEquals(WalkMode.TREADMILL, w.walkMode)
        assertEquals(4.5f, w.treadmillInclinePct, 1e-4f)
        assertEquals(TreadmillSpeedSource.ENTERED, w.speedSource)
        assertEquals(2150.0, w.treadmillDisplayDistanceM!!, 1e-3)

        // Legacy backup without `mode` field imports as OUTDOOR
        val legacyJson = """
            {"schemaVersion":5,"exportedAtMs":1700000000000,"settings":"{}","places":[],"placePairNames":[],"walks":[{"id":1,"startTime":1000,"endTime":2000,"distanceM":500.0,"movingTimeS":300,"steps":650}],"trackPoints":[],"stepDays":[],"stops":[],"coveredSegments":[],"routeFingerprints":[],"routeGeometries":[]}
        """.trimIndent()
        val legacyParsed = BackupManager.parseJsonBackup(legacyJson)
        assertEquals(WalkMode.OUTDOOR, legacyParsed.walks.first().walkMode)
        assertFalse(legacyParsed.walks.first().isTreadmill)
    }

    @Test
    fun roomMigration5To6_executesExpectedAlterTableStatements() {
        assertTrue(AppDatabase.SCHEMA_VERSION >= 6)
        assertEquals(5, AppDatabase.MIGRATION_5_6.startVersion)
        assertEquals(6, AppDatabase.MIGRATION_5_6.endVersion)

        val executedSql = ArrayList<String>()
        val fakeDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executedSql.add(args[0] as String)
            }
            null
        } as SupportSQLiteDatabase

        AppDatabase.MIGRATION_5_6.migrate(fakeDb)
        assertEquals(5, executedSql.size)
        assertTrue(executedSql.any { it.contains("`walk`") && it.contains("`mode`") && it.contains("'OUTDOOR'") })
        assertTrue(executedSql.any { it.contains("`walk`") && it.contains("`treadmillInclinePct`") })
        assertTrue(executedSql.any { it.contains("`walk`") && it.contains("`treadmillSpeedSource`") && it.contains("'STEPS'") })
        assertTrue(executedSql.any { it.contains("`walk`") && it.contains("`treadmillDisplayDistanceM`") })
        assertTrue(executedSql.any { it.contains("`place`") && it.contains("`treadmillExcluded`") })
    }
}
