package com.plinth.clock.ambient

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class AmbientLightReading(
    val sensorAvailable: Boolean,
    val sensorName: String,
    val maxRange: Float,
    val lux: Float?,
    val timestampMillis: Long
)

object AmbientLightState {

    private val lock = Any()
    private var latestLux: Float? = null
    private var latestTimestampMs: Long = 0L
    private var isDarkState: Boolean = false

    fun getSensor(context: Context): Sensor? {
        val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        return sm?.getDefaultSensor(Sensor.TYPE_LIGHT)
    }

    fun isSensorAvailable(context: Context): Boolean = getSensor(context) != null

    fun recordReading(lux: Float, timestampMs: Long = System.currentTimeMillis()) {
        val safeLux = lux.coerceAtLeast(0f)
        synchronized(lock) {
            latestLux = safeLux
            latestTimestampMs = timestampMs
        }
    }

    fun setDarkState(isDark: Boolean) {
        synchronized(lock) {
            isDarkState = isDark
        }
    }

    fun isDark(): Boolean = synchronized(lock) { isDarkState }

    fun getCachedReading(context: Context): AmbientLightReading {
        val sensor = getSensor(context)
        synchronized(lock) {
            return AmbientLightReading(
                sensorAvailable = sensor != null,
                sensorName = sensor?.name.orEmpty(),
                maxRange = sensor?.maximumRange ?: 0f,
                lux = if (sensor != null) latestLux else null,
                timestampMillis = latestTimestampMs
            )
        }
    }

    /**
     * Returns a recent cached lux reading (<= [maxAgeMs]), or briefly registers a one-shot
     * TYPE_LIGHT listener to sample the current room light level from a background thread.
     */
    fun sampleOnceBlocking(
        context: Context,
        maxAgeMs: Long = 2_500L,
        timeoutMs: Long = 1_200L
    ): AmbientLightReading {
        val sensor = getSensor(context) ?: return AmbientLightReading(
            sensorAvailable = false,
            sensorName = "",
            maxRange = 0f,
            lux = null,
            timestampMillis = 0L
        )
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val cached = latestLux
            if (cached != null && latestTimestampMs > 0L && (now - latestTimestampMs) <= maxAgeMs) {
                return AmbientLightReading(
                    sensorAvailable = true,
                    sensorName = sensor.name.orEmpty(),
                    maxRange = sensor.maximumRange,
                    lux = cached,
                    timestampMillis = latestTimestampMs
                )
            }
        }

        val sm = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val latch = CountDownLatch(1)
        val handler = Handler(Looper.getMainLooper())
        var sampledLux: Float? = null
        var sampledTs = 0L

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val ev = event ?: return
                if (ev.sensor.type != Sensor.TYPE_LIGHT || ev.values.isEmpty()) return
                sampledLux = ev.values[0].coerceAtLeast(0f)
                sampledTs = System.currentTimeMillis()
                latch.countDown()
            }

            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {
                // Not needed for one-shot reading.
            }
        }

        var registered = false
        try {
            registered = sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_FASTEST, handler)
            if (registered) {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            if (registered) {
                sm.unregisterListener(listener)
            }
        }

        val finalLux = sampledLux
        return if (finalLux != null) {
            recordReading(finalLux, sampledTs)
            AmbientLightReading(
                sensorAvailable = true,
                sensorName = sensor.name.orEmpty(),
                maxRange = sensor.maximumRange,
                lux = finalLux,
                timestampMillis = sampledTs
            )
        } else {
            getCachedReading(context)
        }
    }
}

/**
 * Monitors Sensor.TYPE_LIGHT while active and drives [AmbientLightEvaluator] with a Handler timer
 * so hysteresis + debounce transitions complete reliably even on on-change light sensors.
 */
class AmbientLightMonitor(
    context: Context,
    private val configProvider: () -> AmbientLightConfig,
    private val onLightStateChanged: (isDark: Boolean, lux: Float) -> Unit,
    private val onReadingUpdated: ((Float) -> Unit)? = null
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lightSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val handler = Handler(Looper.getMainLooper())
    private val evaluator = AmbientLightEvaluator()

    private var isListening = false

    private val debounceRunnable = Runnable {
        if (!isListening) return@Runnable
        val cfg = configProvider()
        val step = evaluator.onTimerTick(cfg, System.currentTimeMillis())
        handleStep(step)
    }

    fun isSensorAvailable(): Boolean = lightSensor != null

    fun isCurrentlyDark(): Boolean = evaluator.isCurrentlyDark

    fun syncState(isDark: Boolean) {
        handler.removeCallbacks(debounceRunnable)
        evaluator.reset(currentDark = isDark)
        AmbientLightState.setDarkState(isDark)
    }

    fun startListening(initialDark: Boolean = false) {
        val sensor = lightSensor ?: return
        if (isListening) return
        evaluator.reset(currentDark = initialDark)
        AmbientLightState.setDarkState(initialDark)
        isListening = sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
    }

    fun reevaluateNow() {
        if (!isListening) return
        val last = evaluator.lastLux ?: return
        handler.removeCallbacks(debounceRunnable)
        val step = evaluator.onReading(configProvider(), last, System.currentTimeMillis())
        handleStep(step)
    }

    fun stopListening() {
        handler.removeCallbacks(debounceRunnable)
        if (isListening) {
            sensorManager.unregisterListener(this)
            isListening = false
        }
        evaluator.reset(currentDark = false)
        AmbientLightState.setDarkState(false)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val ev = event ?: return
        if (ev.sensor.type != Sensor.TYPE_LIGHT || ev.values.isEmpty()) return
        val lux = ev.values[0].coerceAtLeast(0f)
        val now = System.currentTimeMillis()
        AmbientLightState.recordReading(lux, now)
        onReadingUpdated?.invoke(lux)

        val step = evaluator.onReading(configProvider(), lux, now)
        handleStep(step)
    }

    private fun handleStep(step: LightEvaluationStep) {
        handler.removeCallbacks(debounceRunnable)
        when (step.transition) {
            LightTransition.ENTER_DARK -> {
                AmbientLightState.setDarkState(true)
                onLightStateChanged(true, evaluator.lastLux ?: 0f)
            }
            LightTransition.EXIT_DARK -> {
                AmbientLightState.setDarkState(false)
                onLightStateChanged(false, evaluator.lastLux ?: 0f)
            }
            LightTransition.NONE -> {
                if (step.pendingDark != null && step.delayMs > 0L) {
                    handler.postDelayed(debounceRunnable, step.delayMs)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not needed for threshold comparisons.
    }
}
