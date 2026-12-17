package com.plinth.clock.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ClockFontOptionTest {

    @Test
    fun defaultFontLeavesSystemResourcesUnset() {
        assertNull(ClockFontOption.DEFAULT.displayFontRes)
        assertNull(ClockFontOption.DEFAULT.labelFontRes)
        assertEquals(ClockFontOption.DEFAULT, ClockFontOption.fromKey(null))
        assertEquals(ClockFontOption.DEFAULT, ClockFontOption.fromKey("unknown_font"))
    }

    @Test
    fun allSixNewFontsResolveWithDistinctDisplayAndLabelResources() {
        val expectedKeys = listOf(
            "barlow_condensed",
            "roboto_mono",
            "rubik",
            "roboto_slab",
            "space_grotesk",
            "inter"
        )
        for (key in expectedKeys) {
            val opt = ClockFontOption.fromKey(key)
            assertEquals(key, opt.key)
            assertNotNull("Expected display font for $key", opt.displayFontRes)
            assertNotNull("Expected label font for $key", opt.labelFontRes)
            assertNotEquals(opt.displayFontRes, opt.labelFontRes)
        }
    }
}
