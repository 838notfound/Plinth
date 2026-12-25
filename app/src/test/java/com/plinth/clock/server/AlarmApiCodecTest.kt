package com.plinth.clock.server

import com.plinth.clock.alarm.AlarmItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmApiCodecTest {

    @Test
    fun alarmToJson_serializesFieldsAndDayNames() {
        val now = 1_700_000_000_000L
        val alarm = AlarmItem(
            id = 7,
            hour = 6,
            minute = 45,
            enabled = true,
            daysMask = AlarmItem.WEEKDAYS,
            label = "Work",
            ringtoneUri = null,
            vibrate = false,
            snoozeMinutes = 10,
            volumeRamp = false
        )

        val obj = AlarmApiCodec.alarmToJson(alarm, now)
        assertEquals(7, obj.getInt("id"))
        assertEquals(6, obj.getInt("hour"))
        assertEquals(45, obj.getInt("minute"))
        assertTrue(obj.getBoolean("enabled"))
        assertEquals(AlarmItem.WEEKDAYS, obj.getInt("daysMask"))
        assertEquals("Work", obj.getString("label"))
        assertFalse(obj.getBoolean("vibrate"))
        assertEquals(10, obj.getInt("snoozeMinutes"))
        assertFalse(obj.getBoolean("volumeRamp"))

        val days = obj.getJSONArray("days")
        assertEquals(listOf("MON", "TUE", "WED", "THU", "FRI"), (0 until days.length()).map { days.getString(it) })
        assertTrue(obj.has("nextTriggerMillis") && !obj.isNull("nextTriggerMillis"))
        assertTrue(obj.getLong("nextTriggerMillis") > now)
    }

    @Test
    fun parseCreateAlarm_acceptsDaysArrayAndDefaults() {
        val raw = """
            {
              "hour": 8,
              "minute": 15,
              "days": ["mon", "SAT"],
              "label": "  Morning  "
            }
        """.trimIndent()

        val result = AlarmApiCodec.parseCreateAlarm(
            rawBody = raw,
            defaultSnoozeMinutes = 9,
            defaultVolumeRamp = true
        )
        assertTrue(result.isSuccess)
        val alarm = result.getOrNull()
        assertNotNull(alarm)
        assertEquals(8, alarm!!.hour)
        assertEquals(15, alarm.minute)
        assertEquals(AlarmItem.DAY_MON or AlarmItem.DAY_SAT, alarm.daysMask)
        assertEquals("Morning", alarm.label)
        assertTrue(alarm.enabled)
        assertTrue(alarm.vibrate)
        assertEquals(9, alarm.snoozeMinutes)
        assertTrue(alarm.volumeRamp)
    }

    @Test
    fun parseCreateAlarm_acceptsDaysMaskAndExplicitFields() {
        val raw = """
            {
              "hour": 22,
              "minute": 5,
              "enabled": false,
              "daysMask": 96,
              "vibrate": false,
              "snoozeMinutes": 15,
              "volumeRamp": false
            }
        """.trimIndent()

        val result = AlarmApiCodec.parseCreateAlarm(raw, defaultSnoozeMinutes = 9, defaultVolumeRamp = true)
        assertTrue(result.isSuccess)
        val alarm = result.getOrNull()!!
        assertEquals(AlarmItem.WEEKENDS, alarm.daysMask)
        assertFalse(alarm.enabled)
        assertFalse(alarm.vibrate)
        assertEquals(15, alarm.snoozeMinutes)
        assertFalse(alarm.volumeRamp)
    }

    @Test
    fun parseCreateAlarm_rejectsInvalidPayloads() {
        val badPayloads = listOf(
            "not json",
            """{"hour": 7}""",
            """{"hour": 24, "minute": 0}""",
            """{"hour": 7, "minute": 60}""",
            """{"hour": 7, "minute": 0, "snoozeMinutes": 0}""",
            """{"hour": 7, "minute": 0, "daysMask": 200}""",
            """{"hour": 7, "minute": 0, "days": ["FUNDAY"]}"""
        )
        for (payload in badPayloads) {
            val result = AlarmApiCodec.parseCreateAlarm(payload, 9, true)
            assertTrue("Expected failure for $payload", result.isFailure)
        }
    }

    @Test
    fun applyPatchAlarm_updatesOnlySpecifiedFields() {
        val existing = AlarmItem(
            id = 3,
            hour = 7,
            minute = 0,
            enabled = true,
            daysMask = AlarmItem.WEEKDAYS,
            label = "Wake",
            vibrate = true,
            snoozeMinutes = 9,
            volumeRamp = true
        )
        val patch = """{"minute": 30, "days": ["SUN"], "enabled": false}"""

        val result = AlarmApiCodec.applyPatchAlarm(existing, patch)
        assertTrue(result.isSuccess)
        val updated = result.getOrNull()!!
        assertEquals(3, updated.id)
        assertEquals(7, updated.hour)
        assertEquals(30, updated.minute)
        assertFalse(updated.enabled)
        assertEquals(AlarmItem.DAY_SUN, updated.daysMask)
        assertEquals("Wake", updated.label)
        assertEquals(9, updated.snoozeMinutes)
        assertTrue(updated.volumeRamp)
    }

    @Test
    fun parseCreateAndPatchAlarm_handlesRingtoneUriAndTitle() {
        val created = AlarmApiCodec.parseCreateAlarm(
            rawBody = """{"hour":6,"minute":0,"ringtoneUri":"file:///storage/emulated/0/Plinth/Alarms/wake.mp3"}""",
            defaultSnoozeMinutes = 9,
            defaultVolumeRamp = true
        ).getOrThrow()
        assertEquals("file:///storage/emulated/0/Plinth/Alarms/wake.mp3", created.ringtoneUri)

        val json = AlarmApiCodec.alarmToJson(created, ringtoneTitle = "wake.mp3")
        assertEquals("wake.mp3", json.getString("ringtoneTitle"))

        val silentPatched = AlarmApiCodec.applyPatchAlarm(created, """{"ringtoneUri":""}""").getOrThrow()
        assertEquals("", silentPatched.ringtoneUri)

        val invalidScheme = AlarmApiCodec.applyPatchAlarm(created, """{"ringtoneUri":"https://evil.example/sound.mp3"}""")
        assertTrue(invalidScheme.isFailure)
    }

    @Test
    fun parseCreateAndPatchAlarm_handlesSkippedDatesValidationAndSerialization() {
        val now = 1_796_882_400_000L // Dec 10, 2026 UTC
        val created = AlarmApiCodec.parseCreateAlarm(
            rawBody = """{"hour":7,"minute":0,"days":["MON","TUE","WED","THU","FRI"],"skippedDates":["2026-12-11","2026-12-10"]}""",
            defaultSnoozeMinutes = 9,
            defaultVolumeRamp = true
        ).getOrThrow()
        assertEquals(setOf("2026-12-10", "2026-12-11"), created.skippedDates)

        val json = AlarmApiCodec.alarmToJson(created, nowMillis = now)
        val arr = json.getJSONArray("skippedDates")
        assertEquals(listOf("2026-12-10", "2026-12-11"), (0 until arr.length()).map { arr.getString(it) })
        assertTrue(json.getString("skippedSummary").isNotBlank())

        val cleared = AlarmApiCodec.applyPatchAlarm(created, """{"skippedDates":[]}""").getOrThrow()
        assertTrue(cleared.skippedDates.isEmpty())

        val clearedByNull = AlarmApiCodec.applyPatchAlarm(created, """{"skippedDates":null}""").getOrThrow()
        assertTrue(clearedByNull.skippedDates.isEmpty())

        val badDate = AlarmApiCodec.applyPatchAlarm(created, """{"skippedDates":["2026-02-31"]}""")
        assertTrue(badDate.isFailure)
    }
}
