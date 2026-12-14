package com.plinth.clock.calendar

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Summary of items scheduled for today relative to [nowMillis], prioritized for the desk clock.
 */
data class TodayUpcomingSummary(
    val upcomingItems: List<CalendarAgendaItem>,
    val totalTodayCount: Int
)

/**
 * Pure API-24-compatible date/time utilities and agenda query helpers (no java.time).
 */
object CalendarDateHelper {

    fun toDateKey(year: Int, monthOneBased: Int, dayOfMonth: Int): Int =
        year * 10_000 + monthOneBased * 100 + dayOfMonth

    fun toDateKey(cal: Calendar): Int =
        toDateKey(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )

    fun dateKeyToStartMillis(dateKey: Int, timeZone: TimeZone = TimeZone.getDefault()): Long {
        val year = dateKey / 10_000
        val month = (dateKey / 100) % 100 - 1
        val day = dateKey % 100
        return Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    fun addDaysToDateKey(dateKey: Int, days: Int, timeZone: TimeZone = TimeZone.getDefault()): Int {
        val year = dateKey / 10_000
        val month = (dateKey / 100) % 100 - 1
        val day = dateKey % 100
        val cal = Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, days)
        }
        return toDateKey(cal)
    }

    /**
     * Parses "YYYY-MM-DD" (or first 10 chars of an RFC3339 date) into YYYYMMDD int.
     */
    fun parseYyyyMmDdToDateKey(raw: String?): Int? {
        if (raw.isNullOrBlank() || raw.length < 10) return null
        val y = raw.substring(0, 4).toIntOrNull() ?: return null
        if (raw[4] != '-' || raw[7] != '-') return null
        val m = raw.substring(5, 7).toIntOrNull() ?: return null
        val d = raw.substring(8, 10).toIntOrNull() ?: return null
        if (m !in 1..12 || d !in 1..31) return null
        return toDateKey(y, m, d)
    }

    /**
     * Parses RFC 3339 timestamps like "2026-12-10T09:30:00+05:30" or "2026-12-10T04:00:00.000Z"
     * cleanly on API 24 without relying on java.time.
     */
    fun parseRfc3339ToMillis(raw: String?): Long? {
        if (raw.isNullOrBlank() || raw.length < 19) return null
        return try {
            val year = raw.substring(0, 4).toInt()
            val month = raw.substring(5, 7).toInt()
            val day = raw.substring(8, 10).toInt()
            val hour = raw.substring(11, 13).toInt()
            val minute = raw.substring(14, 16).toInt()
            val second = raw.substring(17, 19).toInt()

            var idx = 19
            var millisPart = 0
            if (idx < raw.length && raw[idx] == '.') {
                idx++
                val fracStart = idx
                while (idx < raw.length && raw[idx].isDigit()) idx++
                val fracStr = raw.substring(fracStart, idx).padEnd(3, '0').take(3)
                millisPart = fracStr.toIntOrNull() ?: 0
            }

            val offsetMinutes = when {
                idx >= raw.length || raw[idx] == 'Z' || raw[idx] == 'z' -> 0
                raw[idx] == '+' || raw[idx] == '-' -> {
                    val sign = if (raw[idx] == '-') -1 else 1
                    val tzRest = raw.substring(idx + 1).replace(":", "")
                    val tzH = tzRest.take(2).toInt()
                    val tzM = if (tzRest.length >= 4) tzRest.substring(2, 4).toInt() else 0
                    sign * (tzH * 60 + tzM)
                }
                else -> return null
            }

            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                set(Calendar.YEAR, year)
                set(Calendar.MONTH, month - 1)
                set(Calendar.DAY_OF_MONTH, day)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, second)
                set(Calendar.MILLISECOND, millisPart)
            }
            cal.timeInMillis - offsetMinutes * 60_000L
        } catch (_: Exception) {
            null
        }
    }

    fun formatRfc3339Utc(millis: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(millis))
    }

    fun computeLookaheadEndDateKey(
        todayKey: Int,
        lookaheadOption: String,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Int {
        return when (lookaheadOption) {
            "7" -> addDaysToDateKey(todayKey, 7, timeZone)
            "14" -> addDaysToDateKey(todayKey, 14, timeZone)
            "30" -> addDaysToDateKey(todayKey, 30, timeZone)
            "60" -> addDaysToDateKey(todayKey, 60, timeZone)
            "month_end" -> {
                val year = todayKey / 10_000
                val month = (todayKey / 100) % 100 - 1
                val cal = Calendar.getInstance(timeZone).apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, 1)
                }
                val lastDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
                toDateKey(year, month + 1, lastDay)
            }
            else -> addDaysToDateKey(todayKey, 14, timeZone)
        }
    }

    /**
     * Projects a contact birthday (month 1..12, day 1..31) onto every year spanned by
     * [rangeStartDateKey]..[rangeEndDateKey], handling Feb 29 gracefully in non-leap years.
     */
    fun projectBirthdayDateKeys(
        monthOneBased: Int,
        dayOfMonth: Int,
        rangeStartDateKey: Int,
        rangeEndDateKey: Int
    ): List<Pair<Int, Int>> {
        if (monthOneBased !in 1..12 || dayOfMonth !in 1..31) return emptyList()
        val startYear = rangeStartDateKey / 10_000
        val endYear = rangeEndDateKey / 10_000
        val results = ArrayList<Pair<Int, Int>>()
        for (year in startYear..endYear) {
            val effectiveDay = if (monthOneBased == 2 && dayOfMonth == 29 && !isLeapYear(year)) {
                28
            } else {
                val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, monthOneBased - 1)
                    set(Calendar.DAY_OF_MONTH, 1)
                }
                dayOfMonth.coerceAtMost(cal.getActualMaximum(Calendar.DAY_OF_MONTH))
            }
            val key = toDateKey(year, monthOneBased, effectiveDay)
            if (key in rangeStartDateKey..rangeEndDateKey) {
                results.add(key to year)
            }
        }
        return results
    }

    fun isLeapYear(year: Int): Boolean =
        (year % 4 == 0 && year % 100 != 0) || (year % 400 == 0)

    fun normalizeBirthdayKey(name: String, monthOneBased: Int, dayOfMonth: Int): String {
        val cleaned = name.lowercase(Locale.US)
            .replace("'s birthday", "")
            .replace("’s birthday", "")
            .replace("birthday", "")
            .replace(Regex("[^a-z0-9]"), "")
        return "$cleaned|$monthOneBased|$dayOfMonth"
    }

    fun filterForRange(
        items: List<CalendarAgendaItem>,
        startDateKey: Int,
        endDateKey: Int,
        includeUndatedTasks: Boolean
    ): List<CalendarAgendaItem> {
        return items.filter { item ->
            if (item.isUndatedTask) {
                includeUndatedTasks
            } else {
                item.endDateKeyInclusive >= startDateKey && item.startDateKey <= endDateKey
            }
        }.sortedWith(
            compareBy<CalendarAgendaItem> { if (it.isUndatedTask) Int.MAX_VALUE else it.startDateKey }
                .thenBy { if (it.allDay) 0 else 1 }
                .thenBy { it.startMillis }
                .thenBy { it.title.lowercase(Locale.US) }
        )
    }

    fun filterForSpecificDay(
        items: List<CalendarAgendaItem>,
        dateKey: Int
    ): List<CalendarAgendaItem> {
        return items.filter { item ->
            !item.isUndatedTask && dateKey in item.startDateKey..item.endDateKeyInclusive
        }.sortedWith(
            compareBy<CalendarAgendaItem> { if (it.allDay) 0 else 1 }
                .thenBy { it.startMillis }
                .thenBy { it.title.lowercase(Locale.US) }
        )
    }

    /**
     * Filters today's items to active/upcoming ones relative to [nowMillis], placing timed events
     * before all-day entries, birthdays, and tasks for the bedside clock summary.
     */
    fun summarizeTodayUpcoming(
        items: List<CalendarAgendaItem>,
        nowMillis: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): TodayUpcomingSummary {
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val todayKey = toDateKey(nowCal)
        val todayItems = filterForSpecificDay(items, todayKey)
        val remaining = todayItems.filter { item ->
            if (!item.allDay && item.type == CalendarAgendaItemType.EVENT) {
                val cutoff = maxOf(item.endMillis, item.startMillis + 60_000L)
                cutoff > nowMillis
            } else {
                true
            }
        }.sortedWith(
            compareBy<CalendarAgendaItem> { if (!it.allDay && it.type == CalendarAgendaItemType.EVENT) 0 else 1 }
                .thenBy {
                    when {
                        !it.allDay -> 0
                        it.type == CalendarAgendaItemType.EVENT -> 1
                        it.type == CalendarAgendaItemType.BIRTHDAY -> 2
                        else -> 3
                    }
                }
                .thenBy { it.startMillis }
                .thenBy { it.title.lowercase(Locale.US) }
        )
        return TodayUpcomingSummary(upcomingItems = remaining, totalTodayCount = todayItems.size)
    }

    fun buildMarkersForMonth(
        items: List<CalendarAgendaItem>,
        year: Int,
        monthOneBased: Int,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Map<Int, CalendarDayMarkerSet> {
        val cal = Calendar.getInstance(timeZone).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthOneBased - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val maxDay = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val monthStartKey = toDateKey(year, monthOneBased, 1)
        val monthEndKey = toDateKey(year, monthOneBased, maxDay)

        val map = HashMap<Int, CalendarDayMarkerSet>()
        for (item in items) {
            if (item.isUndatedTask) continue
            if (item.endDateKeyInclusive < monthStartKey || item.startDateKey > monthEndKey) continue

            val clampedStart = maxOf(item.startDateKey, monthStartKey)
            val clampedEnd = minOf(item.endDateKeyInclusive, monthEndKey)
            var cursor = clampedStart
            var guard = 0
            while (cursor <= clampedEnd && guard < 32) {
                val prev = map[cursor] ?: CalendarDayMarkerSet()
                map[cursor] = when (item.type) {
                    CalendarAgendaItemType.EVENT -> prev.copy(hasEvent = true)
                    CalendarAgendaItemType.BIRTHDAY -> prev.copy(hasBirthday = true)
                    CalendarAgendaItemType.TASK -> prev.copy(hasTask = true)
                }
                if (cursor == clampedEnd) break
                cursor = addDaysToDateKey(cursor, 1, timeZone)
                guard++
            }
        }
        return map
    }
}
