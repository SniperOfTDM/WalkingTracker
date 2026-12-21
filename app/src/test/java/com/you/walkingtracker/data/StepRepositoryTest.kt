package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.StepDay
import org.junit.Assert.assertEquals
import org.junit.Test

class StepRepositoryTest {
    @Test
    fun firstReading_setsBaseline() {
        val d = StepRepository.reduce(null, "2026-11-28", 12_000)
        assertEquals(0, d.steps)
        assertEquals(12_000, d.baseline)
    }

    @Test
    fun normalReading_countsFromBaseline() {
        val d0 = StepDay("2026-11-28", baseline = 12_000, lastRaw = 12_000, steps = 0)
        val d1 = StepRepository.reduce(d0, d0.date, 13_500)
        assertEquals(1_500, d1.steps)
    }

    @Test
    fun reboot_includesStepsBetweenBootAndFirstRead_andContinues() {
        // Task 0a: 3_000 steps before reboot. After boot, user walks 40 steps before the first
        // sensor read arrives (raw = 40). Those 40 steps must NOT be lost: total becomes 3_040.
        val before = StepDay("2026-11-28", baseline = 12_000, lastRaw = 15_000, steps = 3_000)
        val afterReboot = StepRepository.reduce(before, before.date, 40) // 40 steps since boot
        assertEquals(3_040, afterReboot.steps)

        // 500 more steps taken after the first post-boot read (raw = 540): 3_040 + 500 = 3_540.
        val later = StepRepository.reduce(afterReboot, before.date, 540)
        assertEquals(3_540, later.steps)
    }
}
