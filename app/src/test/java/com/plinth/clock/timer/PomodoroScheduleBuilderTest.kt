package com.plinth.clock.timer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PomodoroScheduleBuilderTest {

    @Test
    fun allTotalsFrom1To360_sumExactlyToRequestedMinutes() {
        for (total in 1..360) {
            val segments = PomodoroScheduleBuilder.buildFromTotalMinutes(total)
            assertTrue("Expected non-empty segments for $total", segments.isNotEmpty())
            val sum = segments.sumOf { it.durationMinutes }
            assertEquals("Exact total mismatch for $total: $segments", total, sum)
            assertTrue(
                "All segment durations must be >= 1 for $total: $segments",
                segments.all { it.durationMinutes >= 1 }
            )
        }
    }

    @Test
    fun classicTotalsProduceExpectedFormulas() {
        assertEquals(
            "25",
            TimerTimeFormatter.formatPomodoroFormula(PomodoroScheduleBuilder.buildFromTotalMinutes(25))
        )
        assertEquals(
            "25-(5)",
            TimerTimeFormatter.formatPomodoroFormula(PomodoroScheduleBuilder.buildFromTotalMinutes(30))
        )
        assertEquals(
            "25-(5)-25-(10)-25",
            TimerTimeFormatter.formatPomodoroFormula(PomodoroScheduleBuilder.buildFromTotalMinutes(90))
        )
        assertEquals(
            "25-(5)-25-(5)-25-(10)-25",
            TimerTimeFormatter.formatPomodoroFormula(PomodoroScheduleBuilder.buildFromTotalMinutes(120))
        )
        assertEquals(
            "25-(5)-25-(5)-30-(10)-30",
            TimerTimeFormatter.formatPomodoroFormula(PomodoroScheduleBuilder.buildFromTotalMinutes(130))
        )
    }

    @Test
    fun timerApiCodec_validatesStandardPomodoroSettingsAndPagePayloads() {
        val std = TimerApiCodec.parseStandardStart("""{"hours":1,"minutes":2,"seconds":3,"label":"Tea","autoSwitchPage":true}""").getOrThrow()
        assertEquals(3723_000L, std.durationMillis)
        assertEquals("Tea", std.label)
        assertEquals(true, std.autoSwitchPage)
        assertTrue(TimerApiCodec.parseStandardStart("""{"hours":0,"minutes":0,"seconds":0}""").isFailure)

        val pomo = TimerApiCodec.parsePomodoroStart(
            """{"segments":[{"phase":"focus","durationMinutes":25,"label":"Math"},{"phase":"break","durationMinutes":5,"label":"Walk"}]}"""
        ).getOrThrow()
        assertEquals(2, pomo.segments!!.size)
        assertTrue(TimerApiCodec.parsePomodoroStart("""{"segments":[{"phase":"nap","durationMinutes":5}]}""").isFailure)

        val settings = TimerApiCodec.parseSettingsPatch(
            """{"timerVolumePercent":60,"pomodoroVolumePercent":25,"pauseOnAlarm":true}""",
            TimerSettings()
        ).getOrThrow()
        assertEquals(60, settings.timerVolumePercent)
        assertEquals(25, settings.pomodoroVolumePercent)
        assertTrue(settings.pauseOnAlarm)
        assertTrue(TimerApiCodec.parseSettingsPatch("""{"pomodoroVolumePercent":0}""", TimerSettings()).isFailure)

        val page = TimerApiCodec.parsePageRequest("""{"page":"timer","wake":true}""").getOrThrow()
        assertEquals("timer", page.first)
        assertTrue(page.second)
        assertTrue(TimerApiCodec.parsePageRequest("""{"page":"unknown"}""").isFailure)
    }

    @Test
    fun timerTimeFormatter_formatsHmsAndMmSs() {
        assertEquals("00:00", TimerTimeFormatter.formatCountdownMillis(0L))
        assertEquals("05:00", TimerTimeFormatter.formatCountdownMillis(300_000L))
        assertEquals("1:00:01", TimerTimeFormatter.formatCountdownMillis(3_601_000L))
        assertEquals("2h", TimerTimeFormatter.formatDurationMinutes(120))
        assertEquals("1h 30m", TimerTimeFormatter.formatDurationMinutes(90))
    }

    @Test
    fun sessionLogger_writesUnifiedSchemaV2WithPausesAndSkipDetails() {
        val pausedSkipped = TimerSessionRecord(
            id = "s1",
            kind = "pomodoro",
            phase = "focus",
            label = "Focus 1",
            plannedDurationSeconds = 1500,
            actualDurationSeconds = 600,
            elapsedWallSeconds = 720,
            startedAtMillis = 1_000_000L,
            endedAtMillis = 1_720_000L,
            outcome = "skipped",
            skipped = true,
            skippedAtSeconds = 600,
            remainingSecondsAtEnd = 900,
            pauseCount = 2,
            totalPausedSeconds = 120,
            pauses = listOf(
                PauseInterval(1_100_000L, 1_160_000L, 60),
                PauseInterval(1_660_000L, null, 60)
            ),
            scheduleId = "sched1",
            segmentIndex = 0,
            totalSegments = 4
        )
        val raw = TimerSessionLogger.buildWrapperJsonString(listOf(pausedSkipped), 2_000_000L)
        val root = org.json.JSONObject(raw)
        assertEquals(2, root.getInt("schemaVersion"))
        assertEquals(1, root.getInt("count"))
        val item = root.getJSONArray("sessions").getJSONObject(0)
        assertEquals(true, item.getBoolean("skipped"))
        assertEquals(600, item.getInt("skippedAtSeconds"))
        assertEquals(900, item.getInt("remainingSecondsAtEnd"))
        assertEquals(720, item.getInt("elapsedWallSeconds"))
        assertEquals(2, item.getInt("pauseCount"))
        assertEquals(120, item.getInt("totalPausedSeconds"))
        val pauses = item.getJSONArray("pauses")
        assertEquals(2, pauses.length())
        assertEquals(1_160_000L, pauses.getJSONObject(0).getLong("resumedAtMillis"))
        assertTrue(pauses.getJSONObject(1).isNull("resumedAtMillis"))
    }
}
