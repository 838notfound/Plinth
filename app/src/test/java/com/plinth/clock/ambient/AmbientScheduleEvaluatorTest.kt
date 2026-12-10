package com.plinth.clock.ambient

import com.plinth.clock.alarm.AlarmItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AmbientScheduleEvaluatorTest {

    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return Calendar.getInstance(utc).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun disabledSchedule_alwaysInactive() {
        val config = AmbientScheduleConfig(
            enabled = false,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 6 * 60 + 30
        )
        assertFalse(
            AmbientScheduleEvaluator.isWithinSchedule(
                config,
                utcMillis(2026, Calendar.DECEMBER, 11, 2, 0),
                utc
            )
        )
    }

    @Test
    fun sameDayWindow_respectsInclusiveStartAndExclusiveEnd() {
        val config = AmbientScheduleConfig(
            enabled = true,
            startMinuteOfDay = 13 * 60,
            endMinuteOfDay = 15 * 60
        )
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 12, 59), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 13, 0), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 14, 59), utc))
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 15, 0), utc))
    }

    @Test
    fun midnightCrossingWindow_handlesRolloverAndBoundaries() {
        val config = AmbientScheduleConfig(
            enabled = true,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 6 * 60 + 30
        )
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 22, 59), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 23, 0), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 10, 23, 59), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 11, 0, 0), utc))
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 11, 6, 29), utc))
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 11, 6, 30), utc))
    }

    @Test
    fun midnightCrossingWithDayBitmask_checksYesterdayAfterMidnight() {
        // Active only on Friday nights (Dec 11, 2026 is Friday).
        val config = AmbientScheduleConfig(
            enabled = true,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 6 * 60 + 30,
            activeDaysMask = AlarmItem.DAY_FRI
        )

        // Friday 23:30 -> active
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 11, 23, 30), utc))
        // Saturday 02:00 (continuation of Friday night) -> active
        assertTrue(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 12, 2, 0), utc))
        // Saturday 06:30 -> inactive
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 12, 6, 30), utc))
        // Saturday 23:30 -> inactive (Saturday not selected)
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 12, 23, 30), utc))
        // Sunday 02:00 -> inactive
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(config, utcMillis(2026, Calendar.DECEMBER, 13, 2, 0), utc))
    }

    @Test
    fun equalStartAndEndOrEmptyDays_isInactive() {
        val equalTimes = AmbientScheduleConfig(
            enabled = true,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 23 * 60
        )
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(equalTimes, utcMillis(2026, Calendar.DECEMBER, 10, 23, 0), utc))

        val noDays = AmbientScheduleConfig(
            enabled = true,
            startMinuteOfDay = 23 * 60,
            endMinuteOfDay = 6 * 60,
            activeDaysMask = 0
        )
        assertFalse(AmbientScheduleEvaluator.isWithinSchedule(noDays, utcMillis(2026, Calendar.DECEMBER, 10, 23, 30), utc))
    }
}
