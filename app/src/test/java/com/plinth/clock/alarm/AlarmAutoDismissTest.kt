package com.plinth.clock.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlarmAutoDismissTest {

    @Test
    fun computeAutoDismissTimeoutMs_handlesNeverNormalAndBounds() {
        assertNull(AlarmService.computeAutoDismissTimeoutMs(0))
        assertNull(AlarmService.computeAutoDismissTimeoutMs(-5))
        assertEquals(60_000L, AlarmService.computeAutoDismissTimeoutMs(1))
        assertEquals(10 * 60_000L, AlarmService.computeAutoDismissTimeoutMs(10))
        assertEquals(30 * 60_000L, AlarmService.computeAutoDismissTimeoutMs(30))
        assertEquals(60 * 60_000L, AlarmService.computeAutoDismissTimeoutMs(120))
    }
}
