package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.AppDatabase
import com.you.walkingtracker.data.db.CoveredSegment
import com.you.walkingtracker.data.db.Place
import com.you.walkingtracker.data.db.PlacePairName
import com.you.walkingtracker.data.db.PlaceType
import com.you.walkingtracker.data.db.RouteFingerprint
import com.you.walkingtracker.data.db.RouteGeometry
import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.data.db.WalkTags
import com.you.walkingtracker.util.BackupManager
import com.you.walkingtracker.ways.PmtilesStreetDecoder
import com.you.walkingtracker.ways.WaySegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

class V5Part3LogicTest {

    // --- 1. PlacePairNamer: Auto-names & default tags ---

    @Test
    fun placePairNamer_resolvesExpectedLabelsAndCustomOverride() {
        val home = Place(id = 1L, name = "Home", lat = 39.90, lon = 32.85, type = PlaceType.Home.name)
        val okul = Place(id = 2L, name = "Okul", lat = 39.92, lon = 32.86, type = PlaceType.Uni.name)
        val gym = Place(id = 3L, name = "Gym", lat = 39.91, lon = 32.87, type = PlaceType.Gym.name)

        assertEquals("Going to school", PlacePairNamer.resolvePairLabel(home, okul))
        assertEquals("Leaving school", PlacePairNamer.resolvePairLabel(okul, home))
        assertEquals("School to gym", PlacePairNamer.resolvePairLabel(okul, gym))
        assertEquals("Gym to school", PlacePairNamer.resolvePairLabel(gym, okul))
        assertEquals("Home to gym", PlacePairNamer.resolvePairLabel(home, gym))
        assertEquals("Gym to home", PlacePairNamer.resolvePairLabel(gym, home))
        assertEquals("Around Home", PlacePairNamer.resolvePairLabel(home, home))
        assertEquals("Around Okul", PlacePairNamer.resolvePairLabel(okul, okul))
        assertEquals(
            "Morning campus walk",
            PlacePairNamer.resolvePairLabel(home, okul, customPairName = "Morning campus walk"),
        )

        assertEquals(listOf(WalkTags.COMMUTE), PlacePairNamer.defaultTagsForPair(home, okul))
        assertEquals(listOf(WalkTags.EXERCISE), PlacePairNamer.defaultTagsForPair(home, gym))
        assertEquals(listOf(WalkTags.EXERCISE), PlacePairNamer.defaultTagsForPair(home, home))
    }

    // --- 2. GraceDayStreakCalculator: 50% step goal OR 500 m walk + 1 grace day per ISO week + suspect exclusion ---

    @Test
    fun graceDayStreak_preservesStreakAcrossOneMissedDayPerIsoWeek() {
        // 2026-11-30 is Monday. Test preceding week Mon Nov 23 .. Sun Nov 29 where Wed Nov 25 is missed.
        val sun = LocalDate.of(2026, 11, 29)
        val dates = (0..6).map { sun.minusDays(it.toLong()) }.sorted() // Mon 23 .. Sun 29
        val missedWed = LocalDate.of(2026, 11, 25)

        val stepDays = dates.filter { it != missedWed }.map { d ->
            StepDay(date = d.toString(), baseline = 0, lastRaw = 4500, steps = 4500) // >= 50% of 8000
        }

        val res = GraceDayStreakCalculator.evaluate(
            today = sun,
            stepDays = stepDays,
            walks = emptyList(),
            stepGoal = 8000,
            minGoalPct = 50,
            minWalkDistanceM = 500.0,
        )

        // 6 qualified days in the week count toward the streak because 1 grace day bridges Wednesday without resetting
        assertEquals(6, res.currentStreakDays)
        assertEquals(6, res.bestStreakDays)
        assertTrue(res.graceUsedThisWeek)
        assertTrue(res.last7Days.any { it.date == missedWed && it.isGraceDay })
    }

    @Test
    fun graceDayStreak_breaksWhenTwoDaysMissedInSameIsoWeek_andExcludesSuspectWalks() {
        val sun = LocalDate.of(2026, 11, 29)
        val fri = LocalDate.of(2026, 11, 27)
        val thu = LocalDate.of(2026, 11, 26)
        val wed = LocalDate.of(2026, 11, 25)
        val tue = LocalDate.of(2026, 11, 24)

        // Qualify Sun, Sat & Thu by steps; put a SUSPECT walk on Fri (so Fri is missed -> 1st grace day);
        // miss Wed (2nd miss in same ISO week -> breaks streak); qualify Tue with a normal walk.
        val stepDays = listOf(
            StepDay(date = sun.toString(), baseline = 0, lastRaw = 5000, steps = 5000),
            StepDay(date = sun.minusDays(1).toString(), baseline = 0, lastRaw = 5000, steps = 5000),
            StepDay(date = thu.toString(), baseline = 0, lastRaw = 5000, steps = 5000),
        )
        val suspectFriWalk = Walk(
            id = 10L,
            startTime = fri.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() + 3600_000L,
            endTime = fri.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() + 4200_000L,
            distanceM = 2000.0,
            movingTimeS = 600,
            pausedTimeS = 0,
            avgSpeed = 3.3,
            maxSpeed = 9.0,
            steps = 2500,
            caloriesTotal = 100.0,
            caloriesActive = 80.0,
            elevationGainM = 0.0,
            floors = 0,
            label = "Suspect",
            isSuspect = true,
        )
        val validTueWalk = suspectFriWalk.copy(
            id = 11L,
            startTime = tue.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() + 3600_000L,
            isSuspect = false,
        )

        val res = GraceDayStreakCalculator.evaluate(
            today = sun,
            stepDays = stepDays,
            walks = listOf(suspectFriWalk, validTueWalk),
            stepGoal = 8000,
            minGoalPct = 50,
            minWalkDistanceM = 500.0,
            zone = ZoneOffset.UTC,
        )

        // Sun (1) + Sat (2) + Fri (grace day, suspect walk ignored) + Thu (3); Wed is 2nd miss in same week -> breaks before Tue
        assertEquals(3, res.currentStreakDays)
    }

    // --- 3. GradeAdjustedPace: Minetti polynomial & 20 m window ---

    @Test
    fun gradeAdjustedPace_minettiMultiplierAndWindowCalculation() {
        assertEquals(2.5, GradeAdjustedPace.minettiCost(0.0), 1e-6)
        assertEquals(1.0, GradeAdjustedPace.effortMultiplier(0.0), 1e-6)

        // +10% uphill costs significantly more than flat walking (> 1.5x)
        val uphillMult = GradeAdjustedPace.effortMultiplier(0.10)
        assertTrue("Expected uphill multiplier > 1.5, got $uphillMult", uphillMult > 1.5)

        // Clamping beyond +/- 15%
        assertEquals(
            GradeAdjustedPace.effortMultiplier(0.15),
            GradeAdjustedPace.effortMultiplier(0.35),
            1e-9,
        )

        // Construct a 100 m uphill track climbing 10 m (+10% grade) at 1.20 m/s
        val pts = (0..10).map { i ->
            TrackPoint(
                id = i.toLong(),
                walkId = 1L,
                time = i * 8_333L,
                lat = 39.9000 + i * 0.00009, // ~10 m per step
                lon = 32.8500,
                accuracy = 4f,
                gpsSpeed = 1.2f,
                fusedSpeed = 1.2f,
                cadence = 1.8f,
                relAltitude = (i * 1.0f), // +1 m per ~10 m = +10% grade
                isVehicle = false,
            )
        }
        val gap = GradeAdjustedPace.computeWalkGapSpeedMps(pts, fallbackAvgSpeedMps = 1.2)
        assertTrue("Expected uphill GAP ($gap) > raw 1.2 m/s", gap > 1.8)
    }

    // --- 4. BackupManager: Pure-Kotlin Streaming JSON Round-Trip ---

    @Test
    fun backupManager_streamingJsonRoundTripPreservesAllEntities() {
        val original = BackupManager.BackupSnapshot(
            schemaVersion = AppDatabase.SCHEMA_VERSION,
            exportedAtMs = 1764518400000L,
            settingsJson = "{\"stepGoal\":8500,\"themeMode\":\"DARK\"}",
            places = listOf(
                Place(id = 1L, name = "Home", lat = 39.92553, lon = 32.86628, radiusM = 110f, type = "Home"),
            ),
            placePairNames = listOf(
                PlacePairName(pairKey = "1->2", originPlaceId = 1L, destinationPlaceId = 2L, customName = "Going to school"),
            ),
            walks = listOf(
                Walk(
                    id = 42L,
                    startTime = 1764500000000L,
                    endTime = 1764501800000L,
                    distanceM = 2450.5,
                    movingTimeS = 1750L,
                    pausedTimeS = 50L,
                    avgSpeed = 1.40,
                    maxSpeed = 2.15,
                    steps = 3120,
                    caloriesTotal = 145.0,
                    caloriesActive = 112.5,
                    elevationGainM = 28.0,
                    floors = 9,
                    label = "Going to school",
                    originPlaceId = 1L,
                    destinationPlaceId = 2L,
                    batteryStartPct = 88,
                    batteryEndPct = 86,
                    isManualStart = false,
                    tags = "commute,exercise",
                    isSuspect = false,
                    gapSpeedMps = 1.52,
                ),
            ),
            trackPoints = listOf(
                TrackPoint(
                    id = 101L,
                    walkId = 42L,
                    time = 1764500001000L,
                    lat = 39.92553,
                    lon = 32.86628,
                    accuracy = 4.5f,
                    gpsSpeed = 1.38f,
                    fusedSpeed = 1.41f,
                    cadence = 1.85f,
                    relAltitude = 3.2f,
                    isVehicle = false,
                ),
            ),
            stepDays = listOf(
                StepDay(date = "2026-11-30", baseline = 1000L, lastRaw = 6500L, steps = 5500L),
            ),
            stops = listOf(
                Stop(id = 7L, lat = 39.9260, lon = 32.8670, visitCount = 4),
            ),
            coveredSegments = listOf(
                CoveredSegment(segmentId = 999L, coveredFraction = 0.92f, firstWalked = 100L, lastWalked = 200L, timesWalked = 3),
            ),
            routeFingerprints = listOf(
                RouteFingerprint(
                    walkId = 42L,
                    routeKey = "1->2",
                    originPlaceId = 1L,
                    destinationPlaceId = 2L,
                    startTime = 1764500000000L,
                    orderedSegmentIds = "10,11,12",
                    timeAtDistanceSamples = "0,35,70",
                    totalDistanceM = 2450.5,
                    totalTimeS = 1750L,
                ),
            ),
            routeGeometries = listOf(
                RouteGeometry(
                    walkId = 42L,
                    startTime = 1764500000000L,
                    pointCount = 2,
                    minLat = 39.92,
                    maxLat = 39.93,
                    minLon = 32.86,
                    maxLon = 32.87,
                    encodedPoints = "39.92553,32.86628;39.92600,32.86700",
                ),
            ),
        )

        val baos = ByteArrayOutputStream()
        BackupManager.streamWriteJson(baos, original)
        val jsonText = baos.toString(Charsets.UTF_8.name())

        val parsed = BackupManager.parseJsonBackup(jsonText)
        assertEquals(original.schemaVersion, parsed.schemaVersion)
        assertEquals(original.exportedAtMs, parsed.exportedAtMs)
        assertEquals(original.settingsJson, parsed.settingsJson)
        assertEquals(original.places, parsed.places)
        assertEquals(original.placePairNames, parsed.placePairNames)
        assertEquals(original.walks, parsed.walks)
        assertEquals(original.trackPoints.size, parsed.trackPoints.size)
        assertEquals(original.stepDays, parsed.stepDays)
        assertEquals(original.stops, parsed.stops)
        assertEquals(original.coveredSegments, parsed.coveredSegments)
        assertEquals(original.routeFingerprints, parsed.routeFingerprints)
        assertEquals(original.routeGeometries, parsed.routeGeometries)
    }

    // --- 5. PmtilesStreetDecoder: Border segment merging & real turkey.pmtiles zoom-14 tile extraction ---

    @Test
    fun pmtilesStreetDecoder_mergesSegmentsAcrossTileBorderAndComputesNamedBreakdown() {
        val borderLat = 39.92500
        val borderLon = 32.86500
        val borderNode = PmtilesStreetDecoder.quantizedNodeId(borderLat, borderLon)

        val segA = WaySegment(
            id = 1001L,
            wayId = 10L,
            name = "Atatürk Bulvarı",
            highway = "secondary",
            lengthM = 120.0,
            bearingDeg = 90.0,
            points = listOf(RoutePoint(39.92500, 32.86350), RoutePoint(borderLat, borderLon)),
            startNode = PmtilesStreetDecoder.quantizedNodeId(39.92500, 32.86350),
            endNode = borderNode,
        )
        val segB = WaySegment(
            id = 1002L,
            wayId = 11L,
            name = "Atatürk Bulvarı",
            highway = "secondary",
            lengthM = 130.0,
            bearingDeg = 90.0,
            points = listOf(RoutePoint(borderLat, borderLon), RoutePoint(39.92500, 32.86650)),
            startNode = borderNode,
            endNode = PmtilesStreetDecoder.quantizedNodeId(39.92500, 32.86650),
        )

        val merged = PmtilesStreetDecoder.mergeSegmentsAcrossTileBorders(listOf(segA, segB))
        assertEquals("Expected two border-split segments of same street to merge into 1", 1, merged.size)
        assertEquals(250.0, merged.first().lengthM, 1e-3)
        assertEquals(3, merged.first().points.size)

        val breakdown = PmtilesStreetDecoder.computeNamedStreetBreakdown(
            segments = merged,
            coveredIds = setOf(merged.first().id),
        )
        assertEquals(1, breakdown.size)
        assertEquals("Atatürk Bulvarı", breakdown.first().streetName)
        assertEquals(100.0, breakdown.first().percent, 1e-3)
    }

    @Test
    fun pmtilesStreetDecoder_decodesRealZoom14TileFromTurkeyPmtilesIfPresent() {
        val pmtilesFile = File("../map/turkey.pmtiles").takeIf { it.exists() }
            ?: File("map/turkey.pmtiles").takeIf { it.exists() }
            ?: return // skip if local turkey.pmtiles is not in workspace

        val tile = PmtilesStreetDecoder.latLonToTileZ14(39.92553, 32.86628) // Ankara Kızılay
        val segments = PmtilesStreetDecoder.extractTileSegments(pmtilesFile, tile)
        assertFalse("Expected non-empty walkable street segments from turkey.pmtiles zoom-14 tile", segments.isEmpty())
        assertTrue("Expected > 50 walkable segments in central Ankara tile, got ${segments.size}", segments.size > 50)
    }
}
