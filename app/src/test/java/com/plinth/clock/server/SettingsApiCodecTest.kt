package com.plinth.clock.server

import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.prefs.PlinthPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsApiCodecTest {

    private fun baseSnapshot() = PlinthSettingsSnapshot(
        use24Hour = false,
        showSeconds = false,
        accentColor = "teal",
        clockFont = "default",
        applyFontToDate = false,
        burnInShift = true,
        deskBrightness = 50,
        lookahead = "14",
        syncBirthdays = true,
        syncTasks = true,
        includeUndatedTasks = true,
        weekStartMonday = true,
        syncIntervalMinutes = 60,
        hiddenCalendarIds = listOf("cal_hidden"),
        ambientEnabled = false,
        ambientStartMinutes = 23 * 60,
        ambientEndMinutes = 6 * 60 + 30,
        ambientDaysMask = AlarmItem.ALL_DAYS,
        ambientWakeSeconds = 7,
        ambientWakeBrightness = 15,
        nonRootBehavior = PlinthPrefs.NON_ROOT_BLACK_SCREEN,
        lightBlackoutEnabled = false,
        lightOffLux = 5,
        lightOnLux = 15,
        lightDebounceSeconds = 3,
        lightSensorAvailable = true,
        rootEnabled = false,
        rootSysfsPathOverride = "",
        detectedSysfsPath = "/sys/class/leds/lcd-backlight/brightness",
        maxBrightness = 255,
        defaultSnoozeMinutes = 9,
        autoDismissMinutes = 10,
        defaultVolumeRamp = true,
        webServerEnabled = true,
        preferredWebPort = 8420,
        activeWebPort = 8420,
        webPinSet = true,
        allFilesGranted = true,
        soundsFolder = "/storage/emulated/0/Plinth/Alarms"
    )

    @Test
    fun snapshotToJson_includesEverySettingsCategory() {
        val obj = SettingsApiCodec.snapshotToJson(baseSnapshot())
        assertEquals("teal", obj.getJSONObject("clock").getString("accentColor"))
        assertEquals("default", obj.getJSONObject("clock").getString("clockFont"))
        assertFalse(obj.getJSONObject("clock").getBoolean("applyFontToDate"))
        assertFalse(obj.getJSONObject("clock").getBoolean("autoBrightness"))
        assertTrue(obj.getJSONObject("clock").getBoolean("mediaPrioritizePage"))
        assertTrue(obj.getJSONObject("clock").getBoolean("roundedCorners"))
        assertEquals(6, obj.getJSONObject("clock").getInt("cornerRadiusDp"))
        assertTrue(obj.getJSONObject("clock").has("fontAxes"))
        assertTrue(obj.getJSONObject("clock").getJSONObject("supportedFontAxes").has("google_sans_flex"))
        assertEquals("14", obj.getJSONObject("calendar").getString("lookahead"))
        assertTrue(obj.getJSONObject("calendar").getBoolean("idleTimeoutEnabled"))
        assertEquals(15, obj.getJSONObject("calendar").getInt("idleTimeoutSeconds"))
        assertEquals("23:00", obj.getJSONObject("ambient").getString("startTime"))
        assertEquals("06:30", obj.getJSONObject("ambient").getString("endTime"))
        assertEquals(5, obj.getJSONObject("lightBlackout").getInt("turnOffLux"))
        assertEquals(15, obj.getJSONObject("lightBlackout").getInt("turnOnLux"))
        assertEquals(3, obj.getJSONObject("lightBlackout").getInt("debounceSeconds"))
        assertTrue(obj.getJSONObject("lightBlackout").getBoolean("sensorAvailable"))
        assertEquals(255, obj.getJSONObject("root").getInt("maxBrightness"))
        assertEquals(9, obj.getJSONObject("alarms").getInt("defaultSnoozeMinutes"))
        assertEquals(10, obj.getJSONObject("alarms").getInt("autoDismissMinutes"))
        assertTrue(obj.getJSONObject("webServer").getBoolean("pinSet"))
        assertTrue(obj.getJSONObject("storage").getBoolean("allFilesGranted"))
    }

    @Test
    fun parseSettingsPatch_updatesNestedFieldsAndPreservesOmittedPin() {
        val patch = """
            {
              "clock": { "use24Hour": true, "accentColor": "amber", "clockFont": "google_sans_flex", "applyFontToDate": true, "fontAxes": { "google_sans_flex": { "wght": 350, "ROND": 75, "slnt": -2.5 } }, "autoBrightness": true, "deskBrightness": 80, "mediaPrioritizePage": false, "roundedCorners": false, "cornerRadiusDp": 8 },
              "calendar": { "lookahead": "30", "syncIntervalMinutes": 180, "syncBirthdays": false, "idleTimeoutEnabled": false, "idleTimeoutSeconds": 45 },
              "ambient": { "enabled": true, "startTime": "22:45", "endMinutes": 420, "days": ["MON", "FRI"], "wakeSeconds": 12 },
              "lightBlackout": { "enabled": true, "turnOffLux": 4, "turnOnLux": 20, "debounceSeconds": 5 },
              "alarms": { "defaultSnoozeMinutes": 15, "autoDismissMinutes": 5, "defaultVolumeRamp": false },
              "webServer": { "preferredPort": 9001 }
            }
        """.trimIndent()

        val res = SettingsApiCodec.parseSettingsPatch(patch, baseSnapshot()).getOrThrow()
        assertTrue(res.updated.use24Hour)
        assertEquals("amber", res.updated.accentColor)
        assertEquals("google_sans_flex", res.updated.clockFont)
        assertTrue(res.updated.applyFontToDate)
        assertEquals(350f, res.updated.clockFontAxes["google_sans_flex"]?.get("wght"))
        assertEquals(75f, res.updated.clockFontAxes["google_sans_flex"]?.get("ROND"))
        assertEquals(-2.5f, res.updated.clockFontAxes["google_sans_flex"]?.get("slnt"))
        assertTrue(res.updated.autoBrightness)
        assertEquals(80, res.updated.deskBrightness)
        assertFalse(res.updated.mediaPrioritizePage)
        assertFalse(res.updated.roundedCorners)
        assertEquals(8, res.updated.cornerRadiusDp)
        assertEquals("30", res.updated.lookahead)
        assertEquals(180, res.updated.syncIntervalMinutes)
        assertFalse(res.updated.syncBirthdays)
        assertFalse(res.updated.calendarIdleTimeoutEnabled)
        assertEquals(45, res.updated.calendarIdleTimeoutSeconds)
        assertTrue(res.updated.ambientEnabled)
        assertEquals(22 * 60 + 45, res.updated.ambientStartMinutes)
        assertEquals(420, res.updated.ambientEndMinutes)
        assertEquals(AlarmItem.DAY_MON or AlarmItem.DAY_FRI, res.updated.ambientDaysMask)
        assertEquals(12, res.updated.ambientWakeSeconds)
        assertTrue(res.updated.lightBlackoutEnabled)
        assertEquals(4, res.updated.lightOffLux)
        assertEquals(20, res.updated.lightOnLux)
        assertEquals(5, res.updated.lightDebounceSeconds)
        assertEquals(15, res.updated.defaultSnoozeMinutes)
        assertEquals(5, res.updated.autoDismissMinutes)
        assertFalse(res.updated.defaultVolumeRamp)
        assertEquals(9001, res.updated.preferredWebPort)
        assertNull(res.newWebPin)
        assertTrue(res.updated.webPinSet)
        assertTrue(res.calendarConfigChanged)
        assertTrue(res.webServerConfigChanged)
        assertTrue(res.alarmScheduleConfigChanged)
        assertFalse(res.rootEnablingRequested)
    }

    @Test
    fun parseSettingsPatch_rejectsOutOfRangeValues() {
        val base = baseSnapshot()
        val badBodies = listOf(
            """{"clock":{"accentColor":"neon_pink"}}""",
            """{"clock":{"clockFont":"comic_sans"}}""",
            """{"clock":{"deskBrightness":101}}""",
            """{"clock":{"cornerRadiusDp":1}}""",
            """{"clock":{"cornerRadiusDp":13}}""",
            """{"calendar":{"lookahead":"999"}}""",
            """{"calendar":{"syncIntervalMinutes":12}}""",
            """{"calendar":{"idleTimeoutSeconds":4}}""",
            """{"calendar":{"idleTimeoutSeconds":121}}""",
            """{"ambient":{"startTime":"25:00"}}""",
            """{"ambient":{"wakeSeconds":2}}""",
            """{"ambient":{"wakeBrightness":80}}""",
            """{"lightBlackout":{"turnOffLux":2500}}""",
            """{"lightBlackout":{"turnOffLux":30,"turnOnLux":10}}""",
            """{"lightBlackout":{"debounceSeconds":0}}""",
            """{"alarms":{"defaultSnoozeMinutes":7}}""",
            """{"alarms":{"autoDismissMinutes":7}}""",
            """{"webServer":{"preferredPort":80}}"""
        )
        for (body in badBodies) {
            assertTrue("Expected failure for $body", SettingsApiCodec.parseSettingsPatch(body, base).isFailure)
        }
    }
}
