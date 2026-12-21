package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.TriggerLog
import com.you.walkingtracker.data.db.TriggerLogDao
import kotlinx.coroutines.flow.Flow

class TriggerLogRepository(private val dao: TriggerLogDao) {
    fun observeRecent(): Flow<List<TriggerLog>> = dao.observeRecent()

    suspend fun getRecent(): List<TriggerLog> = dao.getRecent()

    suspend fun log(source: String, decision: String, reason: String, timeMs: Long = System.currentTimeMillis()) {
        dao.insert(
            TriggerLog(
                time = timeMs,
                source = source,
                decision = decision,
                reason = reason,
            ),
        )
        dao.trimTo200()
    }

    suspend fun clear() = dao.clear()
}
