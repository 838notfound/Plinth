package com.plinth.clock.calendar

enum class CalendarAgendaItemType {
    EVENT,
    BIRTHDAY,
    TASK
}

data class CalendarSourceInfo(
    val id: String,
    val summary: String,
    val colorHex: String,
    val isPrimary: Boolean
)

data class CalendarAgendaItem(
    val id: String,
    val type: CalendarAgendaItemType,
    val title: String,
    val sourceLabel: String,
    val startMillis: Long,
    val endMillis: Long,
    val allDay: Boolean,
    // YYYYMMDD integer in local calendar coordinates (0 if undated task)
    val startDateKey: Int,
    // YYYYMMDD inclusive end in local calendar coordinates (0 if undated task)
    val endDateKeyInclusive: Int,
    val colorHex: String,
    val location: String = "",
    val notes: String = "",
    val dedupKey: String = ""
) {
    val isUndatedTask: Boolean
        get() = type == CalendarAgendaItemType.TASK && startDateKey == 0
}

data class CalendarDayMarkerSet(
    val hasEvent: Boolean = false,
    val hasBirthday: Boolean = false,
    val hasTask: Boolean = false
)

data class CalendarSyncResult(
    val success: Boolean,
    val itemCount: Int,
    val calendarCount: Int,
    val warningMessage: String? = null,
    val errorMessage: String? = null
)
