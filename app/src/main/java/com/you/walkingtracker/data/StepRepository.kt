package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.StepDayDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Daily step total from TYPE_STEP_COUNTER (cumulative since boot).
 *
 * steps = raw - baseline.
 * Task 0a: On reboot (raw < lastRaw), steps taken between boot and the first sensor read must
 * not be lost. Since the hardware counter starts at 0 on boot, `raw` on the first post-boot
 * reading equals all steps taken since boot! So:
 *   newSteps = existing.steps + raw
 *   newBaseline = raw - newSteps = -existing.steps
 * Future readings `raw2` then yield `raw2 - newBaseline = existing.steps + raw2`, which equals
 * `existing.steps + firstPostBootRaw + (raw2 - firstPostBootRaw)`.
 */
class StepRepository(private val dao: StepDayDao) {
    private val mutex = Mutex()

    fun observe(date: LocalDate): Flow<StepDay?> = dao.observe(date.toString())

    fun observeAll(): Flow<List<StepDay>> = dao.observeAll()

    suspend fun onCounterReading(raw: Long, date: LocalDate = LocalDate.now()): StepDay = mutex.withLock {
        val key = date.toString()
        val existing = dao.get(key)
        val updated = reduce(existing, key, raw)
        if (updated != existing) dao.upsert(updated)
        updated
    }

    suspend fun resetTodayBaseline(date: LocalDate = LocalDate.now()) = mutex.withLock {
        val key = date.toString()
        val existing = dao.get(key)
        if (existing != null) {
            dao.upsert(existing.copy(baseline = existing.lastRaw, steps = 0))
        } else {
            dao.deleteDate(key)
        }
    }

    companion object {
        /** Pure reducer, unit-testable. */
        fun reduce(existing: StepDay?, date: String, raw: Long): StepDay = when {
            existing == null -> StepDay(date = date, baseline = raw, lastRaw = raw, steps = 0)
            raw < existing.lastRaw -> {
                // Reboot: counter restarted at 0 on boot, so `raw` steps were already taken since boot.
                // Keep existing total PLUS steps since boot (`raw`), and set baseline so future reads add on top.
                val newSteps = existing.steps + raw
                existing.copy(baseline = raw - newSteps, lastRaw = raw, steps = newSteps)
            }
            else -> existing.copy(lastRaw = raw, steps = raw - existing.baseline)
        }
    }
}
