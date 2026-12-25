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
    private val DATE_KEY_REGEX = Regex("^(\\d{4})-(\\d{2})-(\\d{2})$")
    private const val MAX_SEARCH_DAYS = 730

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

    fun formatDateKey(calendar: Calendar): String = String.format(
        Locale.US,
        "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH)
    )

    fun formatDateKey(epochMillis: Long, timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = epochMillis }
        return formatDateKey(cal)
    }

    fun normalizeDateKey(raw: String): String? {
        val trimmed = raw.trim()
        val match = DATE_KEY_REGEX.matchEntire(trimmed) ?: return null
        val year = match.groupValues[1].toIntOrNull() ?: return null
        val month = match.groupValues[2].toIntOrNull() ?: return null
        val day = match.groupValues[3].toIntOrNull() ?: return null
        if (year !in 2000..2199 || month !in 1..12 || day !in 1..31) return null
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            isLenient = false
            clear()
            set(year, month - 1, day, 12, 0, 0)
        }
        return try {
            if (cal.get(Calendar.YEAR) == year &&
                cal.get(Calendar.MONTH) == month - 1 &&
                cal.get(Calendar.DAY_OF_MONTH) == day
            ) {
                String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseDateKeyToCalendar(dateKey: String, timeZone: TimeZone = TimeZone.getDefault()): Calendar? {
        val normalized = normalizeDateKey(dateKey) ?: return null
        val parts = normalized.split("-")
        return Calendar.getInstance(timeZone).apply {
            clear()
            set(parts[0].toInt(), parts[1].toInt() - 1, parts[2].toInt(), 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }

    fun pruneExpiredSkippedDates(
        skippedDates: Set<String>,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Set<String> {
        if (skippedDates.isEmpty()) return emptySet()
        val todayKey = formatDateKey(nowMillis, timeZone)
        return skippedDates.mapNotNull { normalizeDateKey(it) }
            .filter { it >= todayKey }
            .toSortedSet()
    }

    fun isDateSkipped(
        alarm: AlarmItem,
        epochMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (alarm.skippedDates.isEmpty()) return false
        return formatDateKey(epochMillis, timeZone) in alarm.skippedDates
    }

    /**
     * Returns the next [count] scheduled occurrence date keys ("YYYY-MM-DD") for [alarm]
     * strictly after [nowMillis], ignoring any currently skipped dates (so "Next 2 alarms"
     * always selects the next 2 days on which the alarm would normally fire).
     */
    fun nextOccurrenceDateKeys(
        alarm: AlarmItem,
        count: Int,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> {
        val safeCount = count.coerceIn(0, AlarmItem.MAX_SKIPPED_DATES)
        if (safeCount == 0) return emptyList()
        val result = ArrayList<String>(safeCount)
        val candidate = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, alarm.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, alarm.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val effectiveMask = alarm.daysMask and AlarmItem.ALL_DAYS
        for (offset in 0..MAX_SEARCH_DAYS) {
            if (offset > 0) candidate.add(Calendar.DAY_OF_YEAR, 1)
            if (candidate.timeInMillis <= nowMillis) continue
            val dayBit = calendarDayToBit(candidate.get(Calendar.DAY_OF_WEEK))
            if (effectiveMask == 0 || (effectiveMask and dayBit) != 0) {
                result.add(formatDateKey(candidate))
                if (result.size >= safeCount) break
            }
        }
        return result
    }

    /**
     * Returns [count] consecutive calendar days ("YYYY-MM-DD") starting with the first day
     * on which [alarm]'s time has not yet passed (today if still upcoming, otherwise tomorrow).
     */
    fun nextCalendarDateKeys(
        alarm: AlarmItem,
        count: Int,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<String> {
        val safeCount = count.coerceIn(0, AlarmItem.MAX_SKIPPED_DATES)
        if (safeCount == 0) return emptyList()
        val candidate = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, alarm.hour.coerceIn(0, 23))
            set(Calendar.MINUTE, alarm.minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (candidate.timeInMillis <= nowMillis) {
            candidate.add(Calendar.DAY_OF_YEAR, 1)
        }
        val result = ArrayList<String>(safeCount)
        for (i in 0 until safeCount) {
            if (i > 0) candidate.add(Calendar.DAY_OF_YEAR, 1)
            result.add(formatDateKey(candidate))
        }
        return result
    }

    /**
     * Computes the exact next trigger epoch milliseconds for [alarm] strictly after [nowMillis],
     * skipping over any date keys in [AlarmItem.skippedDates].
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
        val skipped = alarm.skippedDates
        for (offset in 0..MAX_SEARCH_DAYS) {
            if (offset > 0) {
                candidate.add(Calendar.DAY_OF_YEAR, 1)
            }
            if (candidate.timeInMillis <= nowMillis) continue
            val dayBit = calendarDayToBit(candidate.get(Calendar.DAY_OF_WEEK))
            val matchesSchedule = effectiveMask == 0 || (effectiveMask and dayBit) != 0
            if (matchesSchedule && formatDateKey(candidate) !in skipped) {
                return candidate.timeInMillis
            }
        }
        return candidate.timeInMillis
    }

    /**
     * Formats active skipped dates (>= today) into a compact human-readable summary,
     * collapsing consecutive runs (e.g., "Dec 25–27" or "Dec 25, Dec 28").
     */
    fun formatSkippedDatesSummary(
        skippedDates: Set<String>,
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
        locale: Locale = Locale.getDefault()
    ): String {
        val active = pruneExpiredSkippedDates(skippedDates, nowMillis, timeZone).toList()
        if (active.isEmpty()) return ""

        val shortFmt = SimpleDateFormat("MMM d", locale).apply { this.timeZone = timeZone }
        val runs = ArrayList<String>()
        var i = 0
        while (i < active.size) {
            val startCal = parseDateKeyToCalendar(active[i], timeZone)
            if (startCal == null) {
                i++
                continue
            }
            var endIdx = i
            val probe = startCal.clone() as Calendar
            while (endIdx + 1 < active.size) {
                probe.add(Calendar.DAY_OF_YEAR, 1)
                if (formatDateKey(probe) == active[endIdx + 1]) {
                    endIdx++
                } else {
                    break
                }
            }
            if (endIdx == i) {
                runs.add(shortFmt.format(startCal.time))
            } else {
                val endCal = parseDateKeyToCalendar(active[endIdx], timeZone)
                val endStr = if (endCal != null) shortFmt.format(endCal.time) else active[endIdx]
                runs.add("${shortFmt.format(startCal.time)}–$endStr")
            }
            i = endIdx + 1
        }
        return if (runs.size <= 3) {
            runs.joinToString(", ")
        } else {
            "${runs.take(3).joinToString(", ")} +${runs.size - 3} more"
        }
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
