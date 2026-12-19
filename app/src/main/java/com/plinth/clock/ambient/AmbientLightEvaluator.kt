package com.plinth.clock.ambient

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class AmbientLightConfig(
    val enabled: Boolean,
    val turnOffLux: Float,
    val turnOnLux: Float,
    val debounceMillis: Long = 3_000L
)

enum class LightTransition {
    NONE,
    ENTER_DARK,
    EXIT_DARK
}

data class LightEvaluationStep(
    val transition: LightTransition,
    val pendingDark: Boolean?,
    val delayMs: Long
)

object AmbientLightScale {

    // Non-linear lux ticks giving 1 lx precision in dark bedrooms while still reaching 2000 lx.
    val LUX_STEPS: IntArray = buildList {
        for (v in 0..20) add(v)
        for (v in 22..50 step 2) add(v)
        for (v in 55..100 step 5) add(v)
        for (v in 110..200 step 10) add(v)
        for (v in 225..500 step 25) add(v)
        for (v in 550..1000 step 50) add(v)
        for (v in 1100..2000 step 100) add(v)
    }.toIntArray()

    val MAX_SLIDER_INDEX: Int get() = LUX_STEPS.lastIndex

    fun sliderIndexToLux(index: Int): Int {
        val safe = index.coerceIn(0, LUX_STEPS.lastIndex)
        return LUX_STEPS[safe]
    }

    fun luxToSliderIndex(lux: Float): Int {
        val safe = lux.coerceAtLeast(0f)
        var bestIdx = 0
        var bestDiff = abs(LUX_STEPS[0] - safe)
        for (i in 1 until LUX_STEPS.size) {
            val diff = abs(LUX_STEPS[i] - safe)
            if (diff < bestDiff) {
                bestDiff = diff
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun luxToFraction(lux: Float): Float {
        if (lux <= 0f) return 0f
        if (lux >= LUX_STEPS.last()) return 1f
        val lastIdx = LUX_STEPS.lastIndex
        for (i in 0 until lastIdx) {
            val lo = LUX_STEPS[i].toFloat()
            val hi = LUX_STEPS[i + 1].toFloat()
            if (lux in lo..hi) {
                val fracWithin = if (hi > lo) (lux - lo) / (hi - lo) else 0f
                return ((i + fracWithin) / lastIdx.toFloat()).coerceIn(0f, 1f)
            }
        }
        return 1f
    }

    fun formatLux(lux: Float): String {
        val safe = lux.coerceAtLeast(0f)
        return if (safe < 10f && abs(safe - safe.roundToInt()) >= 0.05f) {
            String.format(Locale.US, "%.1f lx", safe)
        } else {
            String.format(Locale.US, "%d lx", safe.roundToInt())
        }
    }

    fun describeLux(lux: Float): String = when {
        lux < 1f -> "Pitch dark"
        lux < 5f -> "Very dark"
        lux < 20f -> "Dim bedroom"
        lux < 60f -> "Low lamp"
        lux < 200f -> "Indoor lighting"
        lux < 1000f -> "Bright room"
        else -> "Very bright"
    }
}

/**
 * Pure hysteresis + debounce evaluator for ambient light auto-blackout.
 *
 * Uses [onTimerTick] in addition to [onReading] because Android light sensors are
 * typically on-change and emit only a single event when room lights switch off.
 */
class AmbientLightEvaluator(initialDark: Boolean = false) {

    var isCurrentlyDark: Boolean = initialDark
        private set

    var lastLux: Float? = null
        private set

    private var pendingDark: Boolean? = null
    private var pendingSinceMs: Long = 0L

    fun reset(currentDark: Boolean = false) {
        isCurrentlyDark = currentDark
        pendingDark = null
        pendingSinceMs = 0L
    }

    fun onReading(config: AmbientLightConfig, lux: Float, nowMs: Long): LightEvaluationStep {
        val safeLux = lux.coerceAtLeast(0f)
        lastLux = safeLux
        if (!config.enabled) {
            pendingDark = null
            pendingSinceMs = 0L
            return LightEvaluationStep(LightTransition.NONE, null, 0L)
        }

        val offLux = config.turnOffLux.coerceAtLeast(0f)
        val onLux = config.turnOnLux.coerceAtLeast(offLux)
        val debounceMs = config.debounceMillis.coerceAtLeast(0L)

        val desiredDark: Boolean? = when {
            !isCurrentlyDark && safeLux < offLux -> true
            isCurrentlyDark && safeLux >= onLux -> false
            else -> null
        }

        if (desiredDark == null) {
            pendingDark = null
            pendingSinceMs = 0L
            return LightEvaluationStep(LightTransition.NONE, null, 0L)
        }

        if (pendingDark != desiredDark) {
            pendingDark = desiredDark
            pendingSinceMs = nowMs
        }

        return evaluatePending(nowMs, debounceMs)
    }

    fun onTimerTick(config: AmbientLightConfig, nowMs: Long): LightEvaluationStep {
        if (!config.enabled || pendingDark == null) {
            pendingDark = null
            pendingSinceMs = 0L
            return LightEvaluationStep(LightTransition.NONE, null, 0L)
        }
        return evaluatePending(nowMs, config.debounceMillis.coerceAtLeast(0L))
    }

    private fun evaluatePending(nowMs: Long, debounceMs: Long): LightEvaluationStep {
        val targetDark = pendingDark ?: return LightEvaluationStep(LightTransition.NONE, null, 0L)
        val elapsed = (nowMs - pendingSinceMs).coerceAtLeast(0L)
        val remaining = debounceMs - elapsed
        if (remaining > 0L) {
            return LightEvaluationStep(LightTransition.NONE, targetDark, remaining)
        }
        pendingDark = null
        pendingSinceMs = 0L
        isCurrentlyDark = targetDark
        val transition = if (targetDark) LightTransition.ENTER_DARK else LightTransition.EXIT_DARK
        return LightEvaluationStep(transition, null, 0L)
    }
}
