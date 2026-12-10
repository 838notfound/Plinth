package com.plinth.clock.ambient

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager

/**
 * Monitors Sensor.TYPE_PROXIMITY exclusively while Ambient Blackout Mode is active.
 * Debounces initial/continuous covered state (e.g. face-down phone) and triggers on wave transitions.
 */
class ProximityWakeManager(
    context: Context,
    private val onWakeWaveDetected: () -> Unit
) : SensorEventListener {

    private val sensorManager =
        context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val proximitySensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_PROXIMITY)

    private var isListening = false
    private var hasInitialReading = false
    private var wasNear = false
    private var lastTriggerTimeMs = 0L

    fun isSensorAvailable(): Boolean = proximitySensor != null

    fun startListening() {
        val sensor = proximitySensor ?: return
        if (isListening) return
        hasInitialReading = false
        wasNear = false
        isListening = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    fun stopListening() {
        if (!isListening) return
        sensorManager.unregisterListener(this)
        isListening = false
        hasInitialReading = false
        wasNear = false
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        val sensor = proximitySensor ?: return
        if (ev.sensor.type != Sensor.TYPE_PROXIMITY || ev.values.isEmpty()) return

        val distance = ev.values[0]
        val isNear = distance < sensor.maximumRange

        if (!hasInitialReading) {
            hasInitialReading = true
            wasNear = isNear
            return
        }

        // Trigger wake on far -> near transition (hand wave over sensor) with debounce.
        val now = System.currentTimeMillis()
        if (!wasNear && isNear && (now - lastTriggerTimeMs) >= WAKE_DEBOUNCE_MS) {
            lastTriggerTimeMs = now
            onWakeWaveDetected()
        }
        wasNear = isNear
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed for proximity threshold checks.
    }

    companion object {
        private const val WAKE_DEBOUNCE_MS = 1000L
    }
}
