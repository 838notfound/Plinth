package com.plinth.clock.config

import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.calendar.CalendarSourceInfo
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.server.PlinthSettingsSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlinthConfigCodecTest {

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
        hiddenCalendarIds = emptyList(),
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
        webPinSet = false,
        allFilesGranted = true,
        soundsFolder = "/storage/emulated/0/Plinth/Alarms"
    )

    @Test
    fun exportAndParse_roundTripsSettingsAlarmsAndCalendarSession() {
        val customized = baseSnapshot().copy(
            use24Hour = true,
            showSeconds = true,
            accentColor = "red",
            clockFont = "roboto_mono",
            applyFontToDate = true,
            burnInShift = false,
            deskBrightness = 35,
            lookahead = "30",
            syncBirthdays = false,
            syncTasks = true,
            includeUndatedTasks = false,
            weekStartMonday = false,
            syncIntervalMinutes = 180,
            hiddenCalendarIds = listOf("cal_work"),
            ambientEnabled = true,
            ambientStartMinutes = 22 * 60,
            ambientEndMinutes = 7 * 60,
            ambientDaysMask = AlarmItem.DAY_MON or AlarmItem.DAY_WED,
            ambientWakeSeconds = 12,
            ambientWakeBrightness = 25,
            nonRootBehavior = PlinthPrefs.NON_ROOT_DISPLAY_SLEEP,
            lightBlackoutEnabled = true,
            lightOffLux = 3,
            lightOnLux = 18,
            lightDebounceSeconds = 6,
            rootEnabled = true,
            rootSysfsPathOverride = "/sys/class/backlight/panel/brightness",
            defaultSnoozeMinutes = 15,
            autoDismissMinutes = 5,
            defaultVolumeRamp = false,
            webServerEnabled = true,
            preferredWebPort = 9090,
            webPinSet = true
        )

        val alarms = listOf(
            AlarmItem(
                id = 4,
                hour = 6,
                minute = 45,
                enabled = true,
                daysMask = AlarmItem.WEEKDAYS,
                label = "Morning",
                ringtoneUri = null,
                vibrate = true,
                snoozeMinutes = 10,
                volumeRamp = true,
                skippedDates = setOf("2026-12-25", "2026-12-26")
            ),
            AlarmItem(
                id = 7,
                hour = 9,
                minute = 15,
                enabled = false,
                daysMask = AlarmItem.WEEKENDS,
                label = "Late",
                ringtoneUri = "",
                vibrate = false,
                snoozeMinutes = 20,
                volumeRamp = false
            )
        )

        val calSession = PlinthCalendarSessionBackup(
            oauthClientId = "123.apps.googleusercontent.com",
            oauthClientSecret = "secret-xyz",
            refreshToken = "refresh-tok",
            accessToken = "access-tok",
            accessTokenExpiresAtMillis = 1766230800000L,
            accountEmail = "user@example.com",
            calendars = listOf(
                CalendarSourceInfo("primary", "Personal", "#80CBC4", isPrimary = true),
                CalendarSourceInfo("cal_work", "Work", "#FFD54F", isPrimary = false)
            )
        )

        val exported = PlinthConfigCodec.exportToJson(
            PlinthConfigExportData(
                appVersion = "1.2.0",
                exportedAtMillis = 1766227200000L,
                settings = customized,
                webPin = "2468",
                alarms = alarms,
                calendarSession = calSession
            )
        )

        assertEquals(PlinthConfigCodec.FORMAT_ID, exported.getString("format"))
        assertEquals(PlinthConfigCodec.FORMAT_VERSION, exported.getInt("formatVersion"))
        // Runtime-only fields stripped for portability
        assertFalse(exported.getJSONObject("settings").has("storage"))
        assertFalse(exported.getJSONObject("settings").getJSONObject("webServer").has("activePort"))
        assertFalse(exported.getJSONObject("settings").getJSONObject("lightBlackout").has("sensorAvailable"))
        assertEquals("2468", exported.getJSONObject("settings").getJSONObject("webServer").getString("pin"))

        val parsed = PlinthConfigCodec.parseConfig(exported.toString(2), baseSnapshot()).getOrThrow()
        assertNotNull(parsed.settingsPatch)
        val restored = parsed.settingsPatch!!.updated
        assertTrue(restored.use24Hour)
        assertTrue(restored.showSeconds)
        assertEquals("red", restored.accentColor)
        assertEquals("roboto_mono", restored.clockFont)
        assertTrue(restored.applyFontToDate)
        assertFalse(restored.burnInShift)
        assertEquals(35, restored.deskBrightness)
        assertEquals("30", restored.lookahead)
        assertEquals(listOf("cal_work"), restored.hiddenCalendarIds)
        assertTrue(restored.lightBlackoutEnabled)
        assertEquals(3, restored.lightOffLux)
        assertEquals(18, restored.lightOnLux)
        assertEquals(6, restored.lightDebounceSeconds)
        assertTrue(restored.rootEnabled)
        assertEquals("/sys/class/backlight/panel/brightness", restored.rootSysfsPathOverride)
        assertEquals(15, restored.defaultSnoozeMinutes)
        assertEquals(5, restored.autoDismissMinutes)
        assertEquals(9090, restored.preferredWebPort)
        assertEquals("2468", parsed.settingsPatch!!.newWebPin)

        assertNotNull(parsed.alarms)
        assertEquals(2, parsed.alarms!!.size)
        assertEquals(4, parsed.alarms!![0].id)
        assertEquals("Morning", parsed.alarms!![0].label)
        assertNull(parsed.alarms!![0].ringtoneUri)
        assertEquals(setOf("2026-12-25", "2026-12-26"), parsed.alarms!![0].skippedDates)
        assertEquals("", parsed.alarms!![1].ringtoneUri)
        assertTrue(parsed.alarms!![1].skippedDates.isEmpty())
        assertEquals(AlarmItem.WEEKENDS, parsed.alarms!![1].daysMask)

        assertNotNull(parsed.calendarSession)
        assertEquals("123.apps.googleusercontent.com", parsed.calendarSession!!.oauthClientId)
        assertEquals("secret-xyz", parsed.calendarSession!!.oauthClientSecret)
        assertEquals("refresh-tok", parsed.calendarSession!!.refreshToken)
        assertEquals("access-tok", parsed.calendarSession!!.accessToken)
        assertEquals("user@example.com", parsed.calendarSession!!.accountEmail)
        assertEquals(2, parsed.calendarSession!!.calendars.size)
    }

    @Test
    fun parseConfig_rejectsInvalidFormatOrEmptyPayload() {
        val base = baseSnapshot()
        assertTrue(PlinthConfigCodec.parseConfig("not-json", base).isFailure)
        assertTrue(PlinthConfigCodec.parseConfig("""{"format":"other-app"}""", base).isFailure)
        assertTrue(PlinthConfigCodec.parseConfig("""{"format":"plinth-config","formatVersion":99}""", base).isFailure)
        assertTrue(PlinthConfigCodec.parseConfig("""{"format":"plinth-config"}""", base).isFailure)
        assertTrue(
            PlinthConfigCodec.parseConfig(
                """{"format":"plinth-config","alarms":[{"hour":25,"minute":0}]}""",
                base
            ).isFailure
        )
        assertTrue(
            PlinthConfigCodec.parseConfig(
                """{"format":"plinth-config","importMode":"overwrite"}""",
                base
            ).isFailure
        )
    }

    @Test
    fun parseConfig_acceptsPartialBackupWithAlarmsOnly() {
        val raw = """
            {
              "format": "plinth-config",
              "formatVersion": 1,
              "importMode": "merge",
              "alarms": [
                { "hour": 7, "minute": 0, "days": ["MON", "FRI"], "label": "Gym" }
              ]
            }
        """.trimIndent()
        val parsed = PlinthConfigCodec.parseConfig(raw, baseSnapshot()).getOrThrow()
        assertNull(parsed.settingsPatch)
        assertNull(parsed.calendarSession)
        assertEquals("merge", parsed.requestedImportMode)
        assertEquals(1, parsed.alarms!!.size)
        assertEquals("Gym", parsed.alarms!![0].label)
        assertEquals(AlarmItem.DAY_MON or AlarmItem.DAY_FRI, parsed.alarms!![0].daysMask)
    }
}
