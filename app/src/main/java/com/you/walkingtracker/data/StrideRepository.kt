package com.you.walkingtracker.data

import com.you.walkingtracker.data.db.StrideDao
import com.you.walkingtracker.data.db.StrideModelEntity
import com.you.walkingtracker.data.db.StrideSample
import com.you.walkingtracker.tracking.StrideModel
import com.you.walkingtracker.tracking.StrideModelState
import kotlinx.coroutines.flow.Flow

/** Persists the stride model so calibration survives app/service restarts. */
class StrideRepository(private val dao: StrideDao) {

    fun observeSampleCount(): Flow<Int> = dao.observeSampleCount()

    fun observeModel(): Flow<StrideModelEntity?> = dao.observeModel()

    suspend fun sampleCount(): Int = dao.sampleCount()

    suspend fun loadModel(): StrideModel {
        val e = dao.getModel() ?: return StrideModel()
        return StrideModel(
            StrideModelState(
                samples = e.samples,
                meanCadence = e.meanCadence,
                meanStride = e.meanStride,
                meanCadenceSq = e.meanCadenceSq,
                meanCadenceStride = e.meanCadenceStride,
            ),
        )
    }

    suspend fun save(model: StrideModel, sample: StrideSample) {
        dao.insertSample(sample)
        val s = model.state
        dao.saveModel(
            StrideModelEntity(
                samples = s.samples,
                meanCadence = s.meanCadence,
                meanStride = s.meanStride,
                meanCadenceSq = s.meanCadenceSq,
                meanCadenceStride = s.meanCadenceStride,
                updatedAt = sample.time,
            ),
        )
    }

    suspend fun reset() {
        dao.clearSamples()
        dao.clearModel()
    }
}
