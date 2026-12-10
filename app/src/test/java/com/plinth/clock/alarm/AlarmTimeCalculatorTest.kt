package com.plinth.clock.alarm

import org.junit.Assert.assertEquals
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
}
