package com.you.walkingtracker.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.you.walkingtracker.data.StepRepository
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Listens to TYPE_STEP_COUNTER and folds readings into today's StepDay row. */
class StepCounterMonitor(
    context: Context,
    private val repository: StepRepository,
    private val scope: CoroutineScope,
) : SensorEventListener {
    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(SensorManager::class.java)
    private var registered = false

    val available: Boolean get() = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null

    fun start(): Boolean {
        if (registered) return true
        if (!Permissions.hasActivityRecognition(appContext)) return false
        val sensor = sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return false
        registered = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        return registered
    }

    fun stop() {
        if (!registered) return
        sensorManager?.unregisterListener(this)
        registered = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_STEP_COUNTER) return
        val raw = event.values[0].toLong()
        scope.launch { repository.onCounterReading(raw) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
