package com.you.walkingtracker.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedFusionTest {
    private val s = 1_000_000_000L

    /** Simulated clock driving fusion like the service does (1 Hz ticks, async GPS and steps). */
    private class Sim(val fusion: SpeedFusion, var nowNs: Long = 1_000L * 1_000_000_000L) {
        private var nextStepNs = nowNs

        fun run(
            seconds: Double,
            cadenceHz: Double?,
            gps: ((Long) -> GpsSample?)?,
        ) {
            val end = nowNs + (seconds * 1e9).toLong()
            if (cadenceHz == null) nextStepNs = Long.MAX_VALUE else if (nextStepNs == Long.MAX_VALUE || nextStepNs < nowNs) nextStepNs = nowNs
            while (nowNs < end) {
                val nextTick = nowNs + 1_000_000_000L
                if (cadenceHz != null) {
                    while (nextStepNs <= nextTick) {
                        fusion.onStep(nextStepNs)
                        nextStepNs += (1e9 / cadenceHz).toLong()
                    }
                }
                nowNs = nextTick
                gps?.invoke(nowNs)?.let { fusion.onGps(it) }
                fusion.tick(nowNs)
            }
        }
    }

    private fun doppler(t: Long, speed: Float, sAcc: Float = 0.3f, acc: Float = 5f) =
        GpsSample(timeNs = t, accuracyM = acc, hasSpeed = true, speedMps = speed, hasSpeedAccuracy = true, speedAccuracyMps = sAcc)

    @Test
    fun gpsDropout_stepSpeedCarriesEstimate() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        // 90 s of walking with good GPS: converges and calibrates stride (1.4 / 1.8 = 0.78 m).
        sim.run(90.0, cadenceHz = 1.8) { t -> doppler(t, 1.4f) }
        assertEquals(1.4, fusion.speedMps, 0.1)
        assertTrue("stride should calibrate", fusion.strideModel.validSamples >= 10)
        // Under cover: no GPS for 60 s, still walking.
        sim.run(60.0, cadenceHz = 1.8, gps = null)
        assertEquals(1.4, fusion.speedMps, 0.15)
    }

    @Test
    fun wifiFixWithoutDoppler_isIgnored() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        sim.run(30.0, cadenceHz = 1.8) { t -> doppler(t, 1.4f) }
        val before = fusion.speedMps
        val wifi = GpsSample(sim.nowNs, accuracyM = 20f, hasSpeed = false, speedMps = 0f, hasSpeedAccuracy = false, speedAccuracyMps = 0f)
        assertEquals(MeasurementResult.IGNORED_NO_DOPPLER, fusion.onGps(wifi))
        // Speed present but no speed accuracy: still ignored.
        val noAcc = wifi.copy(hasSpeed = true, speedMps = 0f)
        assertEquals(MeasurementResult.IGNORED_NO_DOPPLER, fusion.onGps(noAcc))
        assertEquals(before, fusion.speedMps, 1e-9)
    }

    @Test
    fun stop_speedDecaysToZero_withGpsAgreeing() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        sim.run(60.0, cadenceHz = 1.8) { t -> doppler(t, 1.4f) }
        // Stop: no more steps, GPS reports ~0.
        sim.run(15.0, cadenceHz = null) { t -> doppler(t, 0.05f, sAcc = 0.2f) }
        assertTrue("speed ${fusion.speedMps} should decay", fusion.speedMps < 0.2)
    }

    @Test
    fun stop_speedDecaysToZero_withoutGps() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        sim.run(60.0, cadenceHz = 1.8, gps = null)
        assertTrue(fusion.speedMps > 0.8)
        // No steps, no GPS: after the 5 s timeout zero-speed measurements decay the estimate.
        sim.run(4.0, cadenceHz = null, gps = null)
        assertTrue("must not drop to zero before 5 s", fusion.speedMps > 0.5)
        sim.run(12.0, cadenceHz = null, gps = null)
        assertTrue("speed ${fusion.speedMps} should decay", fusion.speedMps < 0.2)
    }

    @Test
    fun gpsSpike_rejectedByInnovationGate() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        sim.run(60.0, cadenceHz = 1.8) { t -> doppler(t, 1.4f, sAcc = 0.15f) }
        val before = fusion.speedMps
        val spike = doppler(sim.nowNs + s / 2, 5.5f, sAcc = 0.15f)
        assertEquals(MeasurementResult.REJECTED_GATE, fusion.onGps(spike))
        assertEquals(before, fusion.speedMps, 1e-9)
    }

    @Test
    fun persistentDisagreement_resetsFilter() {
        val fusion = SpeedFusion()
        val sim = Sim(fusion)
        sim.run(30.0, cadenceHz = 1.8) { t -> doppler(t, 1.4f, sAcc = 0.15f) }
        // Got into a car: GPS 15 m/s (clamped to the 6 m/s sanity cap), no steps.
        val results = (1..3).map { fusion.onGps(doppler(sim.nowNs + it * s, 15f, sAcc = 0.15f)) }
        assertEquals(MeasurementResult.RESET, results.last())
        assertEquals(6.0, fusion.speedMps, 1e-9)
    }

    @Test
    fun cadence_usesEventTimestamps_evenWhenBatched() {
        val tracker = CadenceTracker()
        val t0 = 500L * s
        // 10 s of steps at 2 Hz, delivered all at once (late) - timestamps are what count.
        val stamps = (0 until 20).map { t0 + it * s / 2 }
        stamps.forEach { tracker.onStep(it) }
        assertEquals(2.0, tracker.cadenceHz(), 0.01)
        assertTrue(tracker.isSteady(stamps.last()))
    }

    @Test
    fun strideModel_isClampedAndCalibrates() {
        val model = StrideModel()
        assertEquals(0.0, model.calibration, 1e-9)
        repeat(40) { model.addSample(1.8 + (it % 3) * 0.1, 0.80) }
        assertEquals(1.0, model.calibration, 1e-9)
        assertEquals(0.80, model.strideFor(1.9), 0.02)
        assertTrue(model.strideFor(10.0) <= StrideModel.MAX_STRIDE)
        assertTrue(model.strideFor(0.0) >= StrideModel.MIN_STRIDE)
    }

    @Test
    fun stepR_lerpsWithCalibration() {
        val fusion = SpeedFusion()
        assertEquals(0.20, fusion.stepR, 1e-9)
        repeat(30) { fusion.strideModel.addSample(1.8, 0.78) }
        assertEquals(0.032, fusion.stepR, 1e-9)
    }
}
