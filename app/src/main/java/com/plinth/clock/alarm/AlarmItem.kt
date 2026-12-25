package com.plinth.clock.alarm

data class AlarmItem(
    val id: Int,
    val hour: Int,
    val minute: Int,
    val enabled: Boolean = true,
    val daysMask: Int = 0,
    val label: String = "",
    // null = system default alarm ringtone; "" = silent; otherwise content:// URI
    val ringtoneUri: String? = null,
    val vibrate: Boolean = true,
    val snoozeMinutes: Int = 9,
    val volumeRamp: Boolean = true,
    // Sorted ISO local date keys ("YYYY-MM-DD") on which this alarm is skipped/delayed.
    val skippedDates: Set<String> = emptySet()
) {
    val isRepeating: Boolean
        get() = (daysMask and ALL_DAYS) != 0

    val hasSkippedDates: Boolean
        get() = skippedDates.isNotEmpty()

    fun isDayEnabled(dayBit: Int): Boolean = (daysMask and dayBit) != 0

    fun isDateSkipped(dateKey: String): Boolean = dateKey in skippedDates

    companion object {
        const val MAX_SKIPPED_DATES = 365
        const val DAY_MON = 1 shl 0
        const val DAY_TUE = 1 shl 1
        const val DAY_WED = 1 shl 2
        const val DAY_THU = 1 shl 3
        const val DAY_FRI = 1 shl 4
        const val DAY_SAT = 1 shl 5
        const val DAY_SUN = 1 shl 6
        const val ALL_DAYS = DAY_MON or DAY_TUE or DAY_WED or DAY_THU or DAY_FRI or DAY_SAT or DAY_SUN
        const val WEEKDAYS = DAY_MON or DAY_TUE or DAY_WED or DAY_THU or DAY_FRI
        const val WEEKENDS = DAY_SAT or DAY_SUN
    }
}
