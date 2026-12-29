package com.plinth.clock.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun variableFontsExposeExactAxisCountsAndAssets() {
        val gsf = ClockFontOption.fromKey("google_sans_flex")
        assertEquals("google_sans_flex", gsf.key)
        assertTrue(gsf.supportsVariableAxes)
        assertEquals("fonts/google_sans_flex_vf.ttf", gsf.variableFontAsset)
        assertEquals(
            listOf("wght", "wdth", "opsz", "ROND", "slnt"),
            ClockVariableFontSpec.axesFor(gsf.key).map { it.tag }
        )

        val roboto = ClockFontOption.DEFAULT
        assertTrue(roboto.supportsVariableAxes)
        assertEquals(listOf("wght", "wdth", "ital"), ClockVariableFontSpec.axesFor(roboto.key).map { it.tag })
        assertNotNull(roboto.italicVariableFontAsset)

        val inter = ClockFontOption.INTER
        assertTrue(inter.supportsVariableAxes)
        assertEquals(listOf("wght", "opsz", "ital"), ClockVariableFontSpec.axesFor(inter.key).map { it.tag })
        assertNotNull(inter.italicVariableFontAsset)

        val mont = ClockFontOption.fromKey("montserrat")
        assertEquals("montserrat", mont.key)
        assertTrue(mont.supportsVariableAxes)
        assertEquals(listOf("wght", "ital"), ClockVariableFontSpec.axesFor(mont.key).map { it.tag })
        assertNotNull(mont.italicVariableFontAsset)

        assertFalse(ClockFontOption.RUBIK.supportsVariableAxes)
        assertTrue(ClockVariableFontSpec.axesFor("rubik").isEmpty())
    }

    @Test
    fun buildVariationSettingsAndJsonRoundTripPreserveAxesAndRejectInvalid() {
        val variation = ClockVariableFontSpec.buildVariationSettings(
            fontKey = "google_sans_flex",
            overrides = mapOf("wght" to 520f, "wdth" to 125f, "opsz" to 144f, "ROND" to 65f, "slnt" to -3.5f),
            weightOffset = 0f
        )
        assertEquals("'wght' 520, 'wdth' 125, 'opsz' 144, 'ROND' 65, 'slnt' -3.5", variation)

        val labelVar = ClockVariableFontSpec.buildVariationSettings(
            fontKey = "montserrat",
            overrides = mapOf("wght" to 800f, "ital" to 1f),
            weightOffset = 150f
        )
        assertEquals("'wght' 900", labelVar)
        assertTrue(ClockVariableFontSpec.isItalicEnabled("montserrat", mapOf("ital" to 1f)))

        val all = mapOf(
            "google_sans_flex" to mapOf("wght" to 400f, "ROND" to 50f),
            "default" to mapOf("wdth" to 85f, "ital" to 1f)
        )
        val serialized = ClockVariableFontSpec.serializeAllAxes(all)
        val reparsed = ClockVariableFontSpec.parseAllAxesJson(serialized)
        assertEquals(400f, reparsed["google_sans_flex"]?.get("wght"))
        assertEquals(50f, reparsed["google_sans_flex"]?.get("ROND"))
        assertEquals(85f, reparsed["default"]?.get("wdth"))
        assertEquals(1f, reparsed["default"]?.get("ital"))

        val badFont = ClockVariableFontSpec.parseAxesPatchObject(org.json.JSONObject("""{"rubik":{"wght":400}}"""), emptyMap())
        assertTrue(badFont.isFailure)
        val badAxis = ClockVariableFontSpec.parseAxesPatchObject(org.json.JSONObject("""{"montserrat":{"wdth":80}}"""), emptyMap())
        assertTrue(badAxis.isFailure)
        val outOfRange = ClockVariableFontSpec.parseAxesPatchObject(org.json.JSONObject("""{"default":{"wdth":200}}"""), emptyMap())
        assertTrue(outOfRange.isFailure)
    }
}
