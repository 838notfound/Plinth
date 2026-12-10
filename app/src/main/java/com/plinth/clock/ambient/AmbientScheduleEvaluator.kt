package com.plinth.clock.ambient

import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmTimeCalculator
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class AmbientScheduleConfig(
    val enabled: Boolean,
    val startMinuteOfDay: Int,
    val endMinuteOfDay: Int,
    val activeDaysMask: Int = AlarmItem.ALL_DAYS
)

object AmbientScheduleEvaluator {

    /**
     * Evaluates whether [nowMillis] falls inside the configured ambient schedule window.
     * Supports same-day windows (e.g. 13:00-15:00) and midnight-crossing windows (e.g. 23:00-06:30).
     * End minute is exclusive so 23:00-06:30 becomes inactive precisely at 06:30.
     */
    fun isWithinSchedule(
        config: AmbientScheduleConfig,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (!config.enabled) return false
        val mask = config.activeDaysMask and AlarmItem.ALL_DAYS
        if (mask == 0) return false

        val start = config.startMinuteOfDay.coerceIn(0, 1439)
        val end = config.endMinuteOfDay.coerceIn(0, 1439)
        if (start == end) return false

        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val currentMinute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        val todayBit = AlarmTimeCalculator.calendarDayToBit(cal.get(Calendar.DAY_OF_WEEK))

        return if (start < end) {
            (mask and todayBit) != 0 && currentMinute in start until end
        } else {
            // Midnight-crossing schedule:
            // - From [start..23:59] belongs to today's active day bit.
            // - From [00:00..end) belongs to yesterday's active day bit.
            if (currentMinute >= start) {
                (mask and todayBit) != 0
            } else if (currentMinute < end) {
                val yesterday = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
                val yesterdayBit = AlarmTimeCalculator.calendarDayToBit(yesterday.get(Calendar.DAY_OF_WEEK))
                (mask and yesterdayBit) != 0
            } else {
                false
            }
        }
    }

    fun formatMinuteOfDay(totalMinutes: Int, use24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        val clamped = totalMinutes.coerceIn(0, 1439)
        val hour = clamped / 60
        val minute = clamped % 60
        return AlarmTimeCalculator.formatTime(hour, minute, use24Hour, locale)
    }
}
