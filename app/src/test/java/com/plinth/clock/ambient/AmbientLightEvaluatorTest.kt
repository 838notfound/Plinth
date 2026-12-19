package com.plinth.clock.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientLightEvaluatorTest {

    private fun cfg(
        enabled: Boolean = true,
        offLux: Float = 5f,
        onLux: Float = 15f,
        debounceMs: Long = 3_000L
    ) = AmbientLightConfig(
        enabled = enabled,
        turnOffLux = offLux,
        turnOnLux = onLux,
        debounceMillis = debounceMs
    )

    @Test
    fun disabledConfig_neverTransitions() {
        val ev = AmbientLightEvaluator()
        val step = ev.onReading(cfg(enabled = false), 0f, 1_000L)
        assertEquals(LightTransition.NONE, step.transition)
        assertNull(step.pendingDark)
        assertFalse(ev.isCurrentlyDark)
    }

    @Test
    fun singleDarkEvent_triggersEnterDarkViaTimerTick() {
        val ev = AmbientLightEvaluator()
        val config = cfg(offLux = 5f, onLux = 15f, debounceMs = 3_000L)

        // Single on-change reading below threshold starts timer.
        val s1 = ev.onReading(config, 2f, 1_000L)
        assertEquals(LightTransition.NONE, s1.transition)
        assertEquals(true, s1.pendingDark)
        assertEquals(3_000L, s1.delayMs)
        assertFalse(ev.isCurrentlyDark)

        // Continued dark reading must NOT reset timer start.
        val s2 = ev.onReading(config, 1f, 2_500L)
        assertEquals(LightTransition.NONE, s2.transition)
        assertEquals(1_500L, s2.delayMs)

        // Timer firing at 4_000ms completes transition with no new sensor event.
        val s3 = ev.onTimerTick(config, 4_000L)
        assertEquals(LightTransition.ENTER_DARK, s3.transition)
        assertNull(s3.pendingDark)
        assertTrue(ev.isCurrentlyDark)
    }

    @Test
    fun briefShadowRecovery_cancelsPendingBlackout() {
        val ev = AmbientLightEvaluator()
        val config = cfg(offLux = 5f, onLux = 15f, debounceMs = 3_000L)

        ev.onReading(config, 2f, 0L)
        val recover = ev.onReading(config, 8f, 1_500L)
        assertEquals(LightTransition.NONE, recover.transition)
        assertNull(recover.pendingDark)

        val tick = ev.onTimerTick(config, 5_000L)
        assertEquals(LightTransition.NONE, tick.transition)
        assertFalse(ev.isCurrentlyDark)
    }

    @Test
    fun hysteresisDeadband_holdsCurrentStateUntilOppositeThreshold() {
        val ev = AmbientLightEvaluator(initialDark = true)
        val config = cfg(offLux = 5f, onLux = 15f, debounceMs = 2_000L)

        // Light rises into deadband (10 lx is between 5 and 15) -> stays dark.
        val dead = ev.onReading(config, 10f, 0L)
        assertEquals(LightTransition.NONE, dead.transition)
        assertNull(dead.pendingDark)
        assertTrue(ev.isCurrentlyDark)

        // Light rises to turn-on threshold -> starts bright timer.
        val rising = ev.onReading(config, 15f, 1_000L)
        assertEquals(LightTransition.NONE, rising.transition)
        assertEquals(false, rising.pendingDark)
        assertEquals(2_000L, rising.delayMs)

        val wake = ev.onTimerTick(config, 3_000L)
        assertEquals(LightTransition.EXIT_DARK, wake.transition)
        assertFalse(ev.isCurrentlyDark)

        // Light drops back into deadband (10 lx) -> stays bright.
        val stillBright = ev.onReading(config, 10f, 4_000L)
        assertEquals(LightTransition.NONE, stillBright.transition)
        assertNull(stillBright.pendingDark)
        assertFalse(ev.isCurrentlyDark)
    }

    @Test
    fun lightScale_roundTripsDarkAndBrightValuesAndFormatsCleanly() {
        assertEquals(0, AmbientLightScale.sliderIndexToLux(AmbientLightScale.luxToSliderIndex(0f)))
        assertEquals(5, AmbientLightScale.sliderIndexToLux(AmbientLightScale.luxToSliderIndex(5f)))
        assertEquals(15, AmbientLightScale.sliderIndexToLux(AmbientLightScale.luxToSliderIndex(15f)))
        assertEquals(2000, AmbientLightScale.sliderIndexToLux(AmbientLightScale.MAX_SLIDER_INDEX))
        assertEquals(0f, AmbientLightScale.luxToFraction(-1f), 0.001f)
        assertEquals(1f, AmbientLightScale.luxToFraction(5000f), 0.001f)
        assertEquals("2.4 lx", AmbientLightScale.formatLux(2.4f))
        assertEquals("5 lx", AmbientLightScale.formatLux(5.0f))
        assertEquals("142 lx", AmbientLightScale.formatLux(142.3f))
        assertEquals("Pitch dark", AmbientLightScale.describeLux(0.2f))
        assertEquals("Dim bedroom", AmbientLightScale.describeLux(12f))
        assertEquals("Bright room", AmbientLightScale.describeLux(350f))
    }
}
