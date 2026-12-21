package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.StopRepository
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.data.db.RouteFingerprint
import com.you.walkingtracker.data.db.Stop
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.ways.GhostCodec
import com.you.walkingtracker.ways.GhostSession
import com.you.walkingtracker.ways.GhostSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V5Part2LiveLogicTest {

    private val nsPerS = 1_000_000_000L

    // --- 1. Smart Waiting Pause (3-90 s traffic lights) & Crossing Wait Clustering ---

    @Test
    fun smartWaiting_entersWaitingAt3s_resumesInstantlyOnStep_andTransitionsToPauseOver90s() {
        val detector = StopDetector(enableSmartWaiting = true)
        val lat = 39.92553
        val lon = 32.86628

        // t=0..2s still: not yet waiting
        var res = detector.update(0L, 1000L, 1.0, speedMps = 0.0, stepsRecent = false, lat = lat, lon = lon)
        assertFalse(res.isWaiting)
        assertFalse(res.isAutoPaused)

        res = detector.update(2 * nsPerS, 3000L, 2.0, speedMps = 0.0, stepsRecent = false, lat = lat, lon = lon)
        assertFalse(res.isWaiting)

        // t=3s still: enters WAITING (not PAUSED) and retroactively shifts the initial 3s from moving to waiting
        res = detector.update(3 * nsPerS, 4000L, 1.0, speedMps = 0.0, stepsRecent = false, lat = lat, lon = lon)
        assertTrue(res.isWaiting)
        assertFalse(res.isAutoPaused)
        assertEquals(3L, res.currentWaitS)
        assertTrue(res.retroSubtractMovingS >= 3.0)
        assertEquals(res.retroSubtractMovingS, res.retroAddWaitingS, 1e-6)

        // t=23s still: "Waiting 0:23"
        res = detector.update(23 * nsPerS, 24000L, 20.0, speedMps = 0.0, stepsRecent = false, lat = lat, lon = lon)
        assertTrue(res.isWaiting)
        assertFalse(res.isAutoPaused)
        assertEquals(23L, res.currentWaitS)

        // Instant resume on step at t=25s -> emits 25s crossing wait event
        val crossingEv = detector.onImmediateStep(25 * nsPerS, 26000L)
        assertFalse(detector.isWaiting)
        assertEquals(0L, detector.currentWaitS)
        assertNotNull(crossingEv)
        assertEquals(25L, crossingEv!!.dwellS)
        assertTrue(crossingEv.isCrossingWait)

        // Stop cluster running average wait time
        val (stop1, isNew1) = StopRepository.matchOrCreate(emptyList(), lat, lon, waitS = 20L)
        assertTrue(isNew1)
        assertEquals(20L, stop1.avgWaitS)
        val (stop2, isNew2) = StopRepository.matchOrCreate(listOf(stop1.copy(id = 1L)), lat, lon, waitS = 40L)
        assertFalse(isNew2)
        assertEquals(2, stop2.visitCount)
        assertEquals(30L, stop2.avgWaitS)
    }

    @Test
    fun smartWaiting_transitionsFromWaitingToAutoPausedAt90s() {
        val detector = StopDetector(enableSmartWaiting = true)
        detector.update(0L, 1000L, 0.0, speedMps = 0.0, stepsRecent = false, lat = 39.9, lon = 32.8)
        val at30 = detector.update(30 * nsPerS, 31000L, 30.0, speedMps = 0.0, stepsRecent = false, lat = 39.9, lon = 32.8)
        assertTrue(at30.isWaiting)
        assertFalse(at30.isAutoPaused)

        val at90 = detector.update(90 * nsPerS, 91000L, 60.0, speedMps = 0.0, stepsRecent = false, lat = 39.9, lon = 32.8)
        assertFalse("Should leave WAITING at 90s", at90.isWaiting)
        assertTrue("Should enter auto-pause at 90s", at90.isAutoPaused)
        assertTrue(at90.autoPausedChanged)
    }

    // --- 2. Live Km Splits (LiveSplitTracker) ---

    @Test
    fun liveSplitTracker_triggersOncePerKilometerWithSplitPace() {
        val tracker = LiveSplitTracker(splitUnitDistanceM = 1000.0)
        assertNull(tracker.update(450.0, 320L))
        assertNull(tracker.update(999.9, 710L))

        val split1 = tracker.update(1002.0, 720L)
        assertNotNull(split1)
        assertEquals(1, split1!!.splitNumber)
        assertEquals(720L, split1.splitDurationS)
        assertTrue(split1.formatBanner(Units.METRIC).contains("km #1"))

        // Still in 1st km
        assertNull(tracker.update(1500.0, 1050L))

        // Cross 2nd km at 1400s (split2 = 680s)
        val split2 = tracker.update(2005.0, 1400L)
        assertNotNull(split2)
        assertEquals(2, split2!!.splitNumber)
        assertEquals(680L, split2.splitDurationS)
        assertEquals(2, tracker.completedSplits.size)
    }

    // --- 3. Live Record Celebration (LiveRecordDetector) ---

    @Test
    fun liveRecordDetector_excludesSuspectWalks_andFiresEachRecordOncePerWalk() {
        val cleanPrior = Walk(
            id = 1L,
            startTime = 1000L,
            endTime = 2000L,
            distanceM = 2000.0,
            movingTimeS = 1500L, // 750 s/km
            pausedTimeS = 0L,
            avgSpeed = 2000.0 / 1500.0,
            maxSpeed = 1.8,
            steps = 2600,
            caloriesTotal = 110.0,
            caloriesActive = 90.0,
            elevationGainM = 10.0,
            floors = 3,
            isSuspect = false,
        )
        val suspectPrior = cleanPrior.copy(
            id = 2L,
            distanceM = 9000.0,
            movingTimeS = 5000L,
            avgSpeed = 4.5,
            isSuspect = true,
        )

        val detector = LiveRecordDetector(priorCleanWalks = listOf(cleanPrior, suspectPrior))
        assertEquals(2000.0, detector.baselineLongestDistanceM!!, 1e-3)
        assertEquals(1500L, detector.baselineLongestTimeS)
        assertEquals(750L, detector.baselineFastestKmS)

        // 1. Break Fastest 1 km with a 690s split
        val r1 = detector.checkProgress(currentDistanceM = 1000.0, currentMovingTimeS = 690L, latestKmSplitS = 690L)
        assertNotNull(r1)
        assertEquals(LiveRecordType.FASTEST_KM, r1!!.type)

        // Does NOT fire a second time for fastest km in the same walk
        assertNull(detector.checkProgress(currentDistanceM = 2000.0, currentMovingTimeS = 1360L, latestKmSplitS = 670L))

        // 2. Break Longest Distance (> 2000 m)
        val r2 = detector.checkProgress(currentDistanceM = 2050.0, currentMovingTimeS = 1400L)
        assertNotNull(r2)
        assertEquals(LiveRecordType.LONGEST_DISTANCE, r2!!.type)
        assertNull(detector.checkProgress(currentDistanceM = 2200.0, currentMovingTimeS = 1450L))

        // 3. Break Longest Time (> 1500 s)
        val r3 = detector.checkProgress(currentDistanceM = 2300.0, currentMovingTimeS = 1510L)
        assertNotNull(r3)
        assertEquals(LiveRecordType.LONGEST_TIME, r3!!.type)
        assertEquals(3, detector.brokenRecords.size)
    }

    // --- 4. Step Goal Nudge Maths (StepGoalNudgeCalculator) ---

    @Test
    fun stepGoalNudge_calculatesRemainingStepsAndMinutesBelow60Percent() {
        // 5,100 of 8,000 steps = 63.75% (>= 60%) -> no nudge
        val above = StepGoalNudgeCalculator.evaluate(currentSteps = 5100L, stepGoal = 8000)
        assertFalse(above.shouldNudge)

        // 5,100 of 8,000 with threshold 0.70 -> 2,900 steps left, ~28 min at 103.5 spm
        val nudge = StepGoalNudgeCalculator.evaluate(
            currentSteps = 5100L,
            stepGoal = 8000,
            thresholdFraction = 0.70,
            cadenceStepsPerMin = 103.57,
        )
        assertTrue(nudge.shouldNudge)
        assertEquals(2900L, nudge.stepsRemaining)
        assertEquals(28, nudge.estimatedMinutes)
        assertEquals("2,900 steps left, about 28 min of walking", nudge.body)
    }

    // --- 5. Ghost Stickman Position & Label ---

    @Test
    fun ghostStickman_interpolatesPositionAndFormatsLabel() {
        assertEquals("Ghost: +14 s ahead", GhostCodec.formatStickmanLabel(14L))
        assertEquals("Ghost: -22 s behind", GhostCodec.formatStickmanLabel(-22L))

        val fp = RouteFingerprint(
            walkId = 10L,
            routeKey = "1->2",
            originPlaceId = 1L,
            destinationPlaceId = 2L,
            startTime = 1000L,
            orderedSegmentIds = "101,102,103",
            timeAtDistanceSamples = "100.0,80;200.0,160;300.0,240",
            totalDistanceM = 300.0,
            totalTimeS = 240L,
        )
        val poly = listOf(
            RoutePoint(39.92500, 32.86500),
            RoutePoint(39.92770, 32.86500), // ~300 m north
        )
        val session = GhostSession(
            candidatesForOrigin = listOf(fp),
            routePolylinesByWalkId = mapOf(10L to poly),
            ghostSource = GhostSource.BEST,
        )

        val status = session.onLiveProgress(
            elapsedMovingS = 146L, // 14 s faster than ghost's 160 s at 200 m
            cumulativeDistanceM = 200.0,
            currentSegmentId = 101L,
            currentPosition = RoutePoint(39.92680, 32.86500),
        )
        assertNotNull(status)
        assertEquals(14L, status!!.deltaVsSelectedS)
        assertEquals("Ghost: +14 s ahead", status.stickmanLabel)
        assertNotNull(status.ghostPosition)
        assertTrue(status.routeCounterSummary!!.contains("Walk #2 on this route"))
    }
}
