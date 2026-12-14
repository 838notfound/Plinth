package com.plinth.clock.calendar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class CalendarDateHelperTest {

    private val utc = TimeZone.getTimeZone("UTC")

    @Test
    fun parseYyyyMmDdToDateKey_handlesAllDayAndTasksDue() {
        assertEquals(20261210, CalendarDateHelper.parseYyyyMmDdToDateKey("2026-12-10"))
        assertEquals(20261215, CalendarDateHelper.parseYyyyMmDdToDateKey("2026-12-15T00:00:00.000Z"))
        assertEquals(null, CalendarDateHelper.parseYyyyMmDdToDateKey("invalid"))
    }

    @Test
    fun parseRfc3339ToMillis_parsesZuluAndOffsetCorrectly() {
        val zulu = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T10:00:00Z")
        val ist = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T15:30:00+05:30")
        assertNotNull(zulu)
        assertEquals(zulu, ist)
    }

    @Test
    fun projectBirthdayDateKeys_handlesLeapYearFeb29Gracefully() {
        // Non-leap 2026 -> Feb 28; leap 2028 -> Feb 29
        val occ = CalendarDateHelper.projectBirthdayDateKeys(
            monthOneBased = 2,
            dayOfMonth = 29,
            rangeStartDateKey = 20260101,
            rangeEndDateKey = 20281231
        )
        assertEquals(
            listOf(20260228 to 2026, 20270228 to 2027, 20280229 to 2028),
            occ
        )
    }

    @Test
    fun normalizeBirthdayKey_matchesCalendarAndContactsFormats() {
        val fromCal = CalendarDateHelper.normalizeBirthdayKey("Jane Doe's birthday", 5, 14)
        val fromContacts = CalendarDateHelper.normalizeBirthdayKey("Jane Doe", 5, 14)
        assertEquals(fromContacts, fromCal)
    }

    @Test
    fun filterAndMarkers_handleMultiDayEventsBirthdaysAndUndatedTasks() {
        val multiDayEvent = CalendarAgendaItem(
            id = "e1",
            type = CalendarAgendaItemType.EVENT,
            title = "Conference",
            sourceLabel = "Work",
            startMillis = CalendarDateHelper.dateKeyToStartMillis(20261209, utc),
            endMillis = CalendarDateHelper.dateKeyToStartMillis(20261212, utc) - 1,
            allDay = true,
            startDateKey = 20261209,
            endDateKeyInclusive = 20261211,
            colorHex = "#80CBC4"
        )
        val birthday = CalendarAgendaItem(
            id = "b1",
            type = CalendarAgendaItemType.BIRTHDAY,
            title = "Alex's Birthday",
            sourceLabel = "Contacts Birthday",
            startMillis = CalendarDateHelper.dateKeyToStartMillis(20261210, utc),
            endMillis = CalendarDateHelper.dateKeyToStartMillis(20261211, utc) - 1,
            allDay = true,
            startDateKey = 20261210,
            endDateKeyInclusive = 20261210,
            colorHex = "#FFD54F"
        )
        val undatedTask = CalendarAgendaItem(
            id = "t1",
            type = CalendarAgendaItemType.TASK,
            title = "Buy coffee",
            sourceLabel = "My Tasks",
            startMillis = Long.MAX_VALUE,
            endMillis = Long.MAX_VALUE,
            allDay = true,
            startDateKey = 0,
            endDateKeyInclusive = 0,
            colorHex = "#90A4AE"
        )

        val day10 = CalendarDateHelper.filterForSpecificDay(listOf(multiDayEvent, birthday, undatedTask), 20261210)
        assertEquals(listOf("b1", "e1"), day10.map { it.id }.sorted())

        val rangeWithUndated = CalendarDateHelper.filterForRange(
            listOf(multiDayEvent, birthday, undatedTask),
            startDateKey = 20261210,
            endDateKey = 20261224,
            includeUndatedTasks = true
        )
        assertEquals(3, rangeWithUndated.size)
        assertEquals("t1", rangeWithUndated.last().id)

        val markers = CalendarDateHelper.buildMarkersForMonth(listOf(multiDayEvent, birthday), 2026, 12, utc)
        assertTrue(markers[20261210]?.hasEvent == true)
        assertTrue(markers[20261210]?.hasBirthday == true)
        assertFalse(markers[20261212]?.hasEvent == true)
    }

    @Test
    fun computeLookaheadEndDateKey_supportsMonthEndAndDays() {
        assertEquals(20261217, CalendarDateHelper.computeLookaheadEndDateKey(20261210, "7", utc))
        assertEquals(20261224, CalendarDateHelper.computeLookaheadEndDateKey(20261210, "14", utc))
        assertEquals(20261231, CalendarDateHelper.computeLookaheadEndDateKey(20261210, "month_end", utc))
    }

    @Test
    fun summarizeTodayUpcoming_prioritizesUpcomingTimedEventsAndDropsFinishedOnes() {
        val t09 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T09:00:00Z")!!
        val t10 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T10:00:00Z")!!
        val t14 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T14:00:00Z")!!
        val t15 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T15:00:00Z")!!
        val t1230 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T12:30:00Z")!!
        val t19 = CalendarDateHelper.parseRfc3339ToMillis("2026-12-10T19:00:00Z")!!

        val finished = CalendarAgendaItem(
            id = "e_past",
            type = CalendarAgendaItemType.EVENT,
            title = "Morning Standup",
            sourceLabel = "Work",
            startMillis = t09,
            endMillis = t10,
            allDay = false,
            startDateKey = 20261210,
            endDateKeyInclusive = 20261210,
            colorHex = "#80CBC4"
        )
        val upcoming = CalendarAgendaItem(
            id = "e_next",
            type = CalendarAgendaItemType.EVENT,
            title = "Design Review",
            sourceLabel = "Work",
            startMillis = t14,
            endMillis = t15,
            allDay = false,
            startDateKey = 20261210,
            endDateKeyInclusive = 20261210,
            colorHex = "#80CBC4"
        )
        val birthday = CalendarAgendaItem(
            id = "b_today",
            type = CalendarAgendaItemType.BIRTHDAY,
            title = "Alex's Birthday",
            sourceLabel = "Birthday",
            startMillis = CalendarDateHelper.dateKeyToStartMillis(20261210, utc),
            endMillis = CalendarDateHelper.dateKeyToStartMillis(20261211, utc) - 1,
            allDay = true,
            startDateKey = 20261210,
            endDateKeyInclusive = 20261210,
            colorHex = "#FFD54F"
        )

        val midDay = CalendarDateHelper.summarizeTodayUpcoming(listOf(birthday, finished, upcoming), t1230, utc)
        assertEquals(3, midDay.totalTodayCount)
        assertEquals(listOf("e_next", "b_today"), midDay.upcomingItems.map { it.id })

        val eveningOnlyTimed = CalendarDateHelper.summarizeTodayUpcoming(listOf(finished, upcoming), t19, utc)
        assertEquals(2, eveningOnlyTimed.totalTodayCount)
        assertTrue(eveningOnlyTimed.upcomingItems.isEmpty())

        val emptyDay = CalendarDateHelper.summarizeTodayUpcoming(emptyList(), t19, utc)
        assertEquals(0, emptyDay.totalTodayCount)
        assertTrue(emptyDay.upcomingItems.isEmpty())
    }
}
