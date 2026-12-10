package com.plinth.clock.alarm

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object AlarmTimeCalculator {

    private val DAY_BITS_IN_ORDER = intArrayOf(
        AlarmItem.DAY_MON,
        AlarmItem.DAY_TUE,
        AlarmItem.DAY_WED,
        AlarmItem.DAY_THU,
        AlarmItem.DAY_FRI,
        AlarmItem.DAY_SAT,
        AlarmItem.DAY_SUN
    )

    private val DAY_LABELS_SHORT = arrayOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun calendarDayToBit(calendarDayOfWeek: Int): Int = when (calendarDayOfWeek) {
        Calendar.MONDAY -> AlarmItem.DAY_MON
        Calendar.TUESDAY -> AlarmItem.DAY_TUE
        Calendar.WEDNESDAY -> AlarmItem.DAY_WED
        Calendar.THURSDAY -> AlarmItem.DAY_THU
        Calendar.FRIDAY -> AlarmItem.DAY_FRI
        Calendar.SATURDAY -> AlarmItem.DAY_SAT
        Calendar.SUNDAY -> AlarmItem.DAY_SUN
        else -> 0
    }

    /**
     * Computes the exact next trigger epoch milliseconds for [alarm] strictly after [nowMillis].
     */
    fun nextTriggerTimeMillis(
        alarm: AlarmItem,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val candidate = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, alarm.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, alarm.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val effectiveMask = alarm.daysMask and AlarmItem.ALL_DAYS
        if (effectiveMask == 0) {
            if (candidate.timeInMillis <= nowMillis) {
                candidate.add(Calendar.DAY_OF_YEAR, 1)
            }
            return candidate.timeInMillis
        }

        // Repeating schedule: check up to 8 days ahead to find the earliest matching weekday.
        for (offset in 0..7) {
            if (offset > 0) {
                candidate.add(Calendar.DAY_OF_YEAR, 1)
            }
            val dayBit = calendarDayToBit(candidate.get(Calendar.DAY_OF_WEEK))
            if ((effectiveMask and dayBit) != 0 && candidate.timeInMillis > nowMillis) {
                return candidate.timeInMillis
            }
        }
        return candidate.timeInMillis
    }

    fun formatDaysSummary(daysMask: Int): String {
        val mask = daysMask and AlarmItem.ALL_DAYS
        return when (mask) {
            0 -> "Once"
            AlarmItem.ALL_DAYS -> "Every day"
            AlarmItem.WEEKDAYS -> "Weekdays"
            AlarmItem.WEEKENDS -> "Weekends"
            else -> {
                val parts = ArrayList<String>(7)
                for (i in DAY_BITS_IN_ORDER.indices) {
                    if ((mask and DAY_BITS_IN_ORDER[i]) != 0) {
                        parts.add(DAY_LABELS_SHORT[i])
                    }
                }
                parts.joinToString(", ")
            }
        }
    }

    fun formatTime(hour: Int, minute: Int, use24Hour: Boolean, locale: Locale = Locale.getDefault()): String {
        val cal = Calendar.getInstance(locale).apply {
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
        }
        val pattern = if (use24Hour) "HH:mm" else "h:mm a"
        return SimpleDateFormat(pattern, locale).format(cal.time).uppercase(locale)
    }

    fun formatNextAlarmSummary(
        triggerMillis: Long,
        use24Hour: Boolean,
        isSnooze: Boolean = false,
        locale: Locale = Locale.getDefault()
    ): String {
        val date = Date(triggerMillis)
        val dayStr = SimpleDateFormat("EEE", locale).format(date).uppercase(locale)
        val timePattern = if (use24Hour) "HH:mm" else "h:mm a"
        val timeStr = SimpleDateFormat(timePattern, locale).format(date).uppercase(locale)
        return if (isSnooze) {
            "SNOOZE $timeStr"
        } else {
            "$dayStr $timeStr"
        }
    }
}
