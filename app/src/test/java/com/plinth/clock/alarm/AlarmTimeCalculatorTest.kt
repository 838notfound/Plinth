package com.plinth.clock.alarm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AlarmTimeCalculatorTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
        return Calendar.getInstance(utc).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, second)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun oneShotAlarmLaterSameDay_schedulesToday() {
        // Thursday Dec 10, 2026 at 06:00 UTC -> alarm 07:30
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 6, 0)
        val alarm = AlarmItem(id = 1, hour = 7, minute = 30, daysMask = 0)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 10, 7, 30)
        assertEquals(expected, actual)
    }

    @Test
    fun oneShotAlarmPastTimeSameDay_rollsToTomorrow() {
        // Thursday Dec 10, 2026 at 08:00 UTC -> alarm 07:30 -> Dec 11 07:30
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 8, 0)
        val alarm = AlarmItem(id = 1, hour = 7, minute = 30, daysMask = 0)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 11, 7, 30)
        assertEquals(expected, actual)
    }

    @Test
    fun oneShotAlarmExactSameMinute_rollsToTomorrow() {
        // Exact match at 07:30:00 should advance rather than re-firing immediately.
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 7, 30, 0)
        val alarm = AlarmItem(id = 1, hour = 7, minute = 30, daysMask = 0)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 11, 7, 30)
        assertEquals(expected, actual)
    }

    @Test
    fun midnightRolloverCrossingMonthAndYear() {
        // Dec 31, 2026 at 23:55 UTC -> alarm 00:05 -> Jan 1, 2027 00:05
        val now = utcMillis(2026, Calendar.DECEMBER, 31, 23, 55)
        val alarm = AlarmItem(id = 1, hour = 0, minute = 5, daysMask = 0)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2027, Calendar.JANUARY, 1, 0, 5)
        assertEquals(expected, actual)
    }

    @Test
    fun repeatingWeekdays_skipsWeekendFromFridayEveningToMonday() {
        // Friday Dec 11, 2026 at 09:00 UTC, weekday alarm at 06:30 -> Monday Dec 14 06:30
        val now = utcMillis(2026, Calendar.DECEMBER, 11, 9, 0)
        val alarm = AlarmItem(id = 2, hour = 6, minute = 30, daysMask = AlarmItem.WEEKDAYS)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 14, 6, 30)
        assertEquals(expected, actual)
    }

    @Test
    fun repeatingSingleDayPassedToday_schedulesSevenDaysLater() {
        // Thursday Dec 10, 2026 at 07:00 UTC, Thursday-only alarm at 06:45 -> Dec 17 06:45
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 7, 0)
        val alarm = AlarmItem(id = 3, hour = 6, minute = 45, daysMask = AlarmItem.DAY_THU)

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 17, 6, 45)
        assertEquals(expected, actual)
    }

    @Test
    fun repeatingCustomDays_picksNextMatchingDayTodayWhenBeforeTime() {
        // Thursday Dec 10, 2026 at 06:15 UTC, Tue+Thu alarm at 06:45 -> Dec 10 06:45
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 6, 15)
        val alarm = AlarmItem(
            id = 4,
            hour = 6,
            minute = 45,
            daysMask = AlarmItem.DAY_TUE or AlarmItem.DAY_THU
        )

        val actual = AlarmTimeCalculator.nextTriggerTimeMillis(alarm, now, utc)
        val expected = utcMillis(2026, Calendar.DECEMBER, 10, 6, 45)
        assertEquals(expected, actual)
    }

    @Test
    fun formatDaysSummary_formatsCommonMasks() {
        assertEquals("Once", AlarmTimeCalculator.formatDaysSummary(0))
        assertEquals("Every day", AlarmTimeCalculator.formatDaysSummary(AlarmItem.ALL_DAYS))
        assertEquals("Weekdays", AlarmTimeCalculator.formatDaysSummary(AlarmItem.WEEKDAYS))
        assertEquals("Weekends", AlarmTimeCalculator.formatDaysSummary(AlarmItem.WEEKENDS))
        assertEquals(
            "Mon, Wed, Fri",
            AlarmTimeCalculator.formatDaysSummary(
                AlarmItem.DAY_MON or AlarmItem.DAY_WED or AlarmItem.DAY_FRI
            )
        )
    }

    @Test
    fun skippedDates_oneShotAndRepeatingSkipSingleAndConsecutiveDays() {
        // Thursday Dec 10, 2026 at 06:00 UTC -> one-shot 07:30 skipping Dec 10 & Dec 11 -> Dec 12 07:30
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 6, 0)
        val oneShot = AlarmItem(
            id = 1,
            hour = 7,
            minute = 30,
            daysMask = 0,
            skippedDates = setOf("2026-12-10", "2026-12-11")
        )
        assertEquals(
            utcMillis(2026, Calendar.DECEMBER, 12, 7, 30),
            AlarmTimeCalculator.nextTriggerTimeMillis(oneShot, now, utc)
        )

        // Weekday alarm at 07:30 skipping Thu Dec 10 & Fri Dec 11 -> skips weekend too -> Mon Dec 14 07:30
        val weekday = AlarmItem(
            id = 2,
            hour = 7,
            minute = 30,
            daysMask = AlarmItem.WEEKDAYS,
            skippedDates = setOf("2026-12-10", "2026-12-11")
        )
        assertEquals(
            utcMillis(2026, Calendar.DECEMBER, 14, 7, 30),
            AlarmTimeCalculator.nextTriggerTimeMillis(weekday, now, utc)
        )
    }

    @Test
    fun skippedDates_longerThanSevenDaysAdvancesBeyondWeek() {
        // Skip 14 consecutive days starting Dec 10 -> fires Dec 24 07:00
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 6, 0)
        val skipped = (10..23).map { day -> "2026-12-%02d".format(day) }.toSet()
        val daily = AlarmItem(
            id = 5,
            hour = 7,
            minute = 0,
            daysMask = AlarmItem.ALL_DAYS,
            skippedDates = skipped
        )
        assertEquals(
            utcMillis(2026, Calendar.DECEMBER, 24, 7, 0),
            AlarmTimeCalculator.nextTriggerTimeMillis(daily, now, utc)
        )
    }

    @Test
    fun skippedDates_arbitraryNonConsecutiveDates() {
        // Daily alarm skipping Dec 10 and Dec 12 (not Dec 11): fires Dec 11 first, then after Dec 11 fires Dec 13
        val alarm = AlarmItem(
            id = 6,
            hour = 7,
            minute = 0,
            daysMask = AlarmItem.ALL_DAYS,
            skippedDates = setOf("2026-12-10", "2026-12-12")
        )
        assertEquals(
            utcMillis(2026, Calendar.DECEMBER, 11, 7, 0),
            AlarmTimeCalculator.nextTriggerTimeMillis(alarm, utcMillis(2026, Calendar.DECEMBER, 10, 6, 0), utc)
        )
        assertEquals(
            utcMillis(2026, Calendar.DECEMBER, 13, 7, 0),
            AlarmTimeCalculator.nextTriggerTimeMillis(alarm, utcMillis(2026, Calendar.DECEMBER, 11, 7, 1), utc)
        )
    }

    @Test
    fun skippedDates_normalizePruneAndPresetsWork() {
        assertEquals("2026-12-25", AlarmTimeCalculator.normalizeDateKey(" 2026-12-25 "))
        assertNull(AlarmTimeCalculator.normalizeDateKey("2026-02-31"))
        assertNull(AlarmTimeCalculator.normalizeDateKey("2026-13-01"))
        assertNull(AlarmTimeCalculator.normalizeDateKey("not-a-date"))

        val now = utcMillis(2026, Calendar.DECEMBER, 11, 13, 0) // Friday afternoon
        val pruned = AlarmTimeCalculator.pruneExpiredSkippedDates(
            setOf("2026-12-09", "2026-12-10", "2026-12-11", "2026-12-14", "bad"),
            now,
            utc
        )
        assertEquals(setOf("2026-12-11", "2026-12-14"), pruned)

        val weekday = AlarmItem(id = 7, hour = 7, minute = 0, daysMask = AlarmItem.WEEKDAYS)
        assertEquals(
            listOf("2026-12-14", "2026-12-15"),
            AlarmTimeCalculator.nextOccurrenceDateKeys(weekday, 2, now, utc)
        )
        assertEquals(
            listOf("2026-12-12", "2026-12-13", "2026-12-14"),
            AlarmTimeCalculator.nextCalendarDateKeys(weekday, 3, now, utc)
        )
        assertTrue(AlarmTimeCalculator.isDateSkipped(weekday.copy(skippedDates = setOf("2026-12-11")), now, utc))
        assertFalse(AlarmTimeCalculator.isDateSkipped(weekday.copy(skippedDates = setOf("2026-12-12")), now, utc))
    }

    @Test
    fun formatSkippedDatesSummary_collapsesRangesAndCapsOutput() {
        val now = utcMillis(2026, Calendar.DECEMBER, 10, 6, 0)
        assertEquals("", AlarmTimeCalculator.formatSkippedDatesSummary(emptySet(), now, utc, java.util.Locale.US))
        assertEquals(
            "Dec 10",
            AlarmTimeCalculator.formatSkippedDatesSummary(setOf("2026-12-08", "2026-12-10"), now, utc, java.util.Locale.US)
        )
        assertEquals(
            "Dec 10–Dec 12, Dec 15",
            AlarmTimeCalculator.formatSkippedDatesSummary(
                setOf("2026-12-10", "2026-12-11", "2026-12-12", "2026-12-15"),
                now,
                utc,
                java.util.Locale.US
            )
        )
        assertEquals(
            "Dec 10, Dec 12, Dec 14 +1 more",
            AlarmTimeCalculator.formatSkippedDatesSummary(
                setOf("2026-12-10", "2026-12-12", "2026-12-14", "2026-12-16"),
                now,
                utc,
                java.util.Locale.US
            )
        )
    }
}
