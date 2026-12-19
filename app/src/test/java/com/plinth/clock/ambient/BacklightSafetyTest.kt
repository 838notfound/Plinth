package com.plinth.clock.ambient

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BacklightSafetyTest {

    @Test
    fun safeRestoreValue_neverRestoresZeroOrBelowTwentyPercentWhenCachedMissing() {
        val restoredFromNull = BacklightController.safeRestoreValue(null, 255)
        assertTrue(restoredFromNull >= (255 * 0.20).toInt())

        val restoredFromZero = BacklightController.safeRestoreValue(0, 255)
        assertTrue(restoredFromZero >= (255 * 0.20).toInt())

        val restored4095 = BacklightController.safeRestoreValue(0, 4095)
        assertTrue(restored4095 >= (4095 * 0.20).toInt())
    }

    @Test
    fun safeRestoreValue_preservesValidCachedBrightnessClampedToMax() {
        assertEquals(128, BacklightController.safeRestoreValue(128, 255))
        assertEquals(255, BacklightController.safeRestoreValue(400, 255))
    }

    @Test
    fun computeWakeBrightnessValue_scalesWithinMaxAndClamps() {
        assertEquals(38, BacklightController.computeWakeBrightnessValue(15, 255))
        assertEquals(3, BacklightController.computeWakeBrightnessValue(1, 255))
        assertEquals(128, BacklightController.computeWakeBrightnessValue(50, 255))
        assertEquals(1, BacklightController.computeWakeBrightnessValue(1, 10))
    }

    @Test
    fun parseSentinelLines_parsesOutputAndExitCodeCleanly() {
        val ok = BacklightController.parseSentinelLines(
            lines = listOf("PATH:/sys/class/leds/lcd-backlight/brightness", "MAX:255", "CUR:128", "__PLINTH_END_4__:0"),
            sentinelPrefix = "__PLINTH_END_4__:"
        )
        assertTrue(ok.success)
        assertEquals("PATH:/sys/class/leds/lcd-backlight/brightness\nMAX:255\nCUR:128", ok.output)

        val fail = BacklightController.parseSentinelLines(
            lines = listOf("sh: permission denied", "__PLINTH_END_5__:1"),
            sentinelPrefix = "__PLINTH_END_5__:"
        )
        assertFalse(fail.success)
        assertEquals("sh: permission denied", fail.output)
    }

    @Test
    fun computeFadeSteps_isMonotonicDeduplicatedAndLandsOnTarget() {
        val down = BacklightController.computeFadeSteps(180, 0, stepCount = 12)
        assertEquals(0, down.last())
        assertTrue(down.size in 2..12)
        for (i in 1 until down.size) {
            assertTrue("Expected descending fade steps at $i: $down", down[i] < down[i - 1])
        }

        val up = BacklightController.computeFadeSteps(0, 128, stepCount = 12)
        assertEquals(128, up.last())
        assertTrue(up.size in 2..12)
        for (i in 1 until up.size) {
            assertTrue("Expected ascending fade steps at $i: $up", up[i] > up[i - 1])
        }

        assertEquals(listOf(42), BacklightController.computeFadeSteps(42, 42, stepCount = 12))
    }
}
