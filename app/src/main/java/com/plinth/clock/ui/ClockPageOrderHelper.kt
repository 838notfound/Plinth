package com.plinth.clock.ui

import java.util.Locale

enum class ClockPagerPage(val key: String) {
    TIMER("timer"),
    CLOCK("clock"),
    CALENDAR("calendar"),
    MEDIA("media");

    companion object {
        fun fromKey(key: String?): ClockPagerPage? =
            values().firstOrNull { it.key == key?.lowercase(Locale.US) }
    }
}

object ClockPageOrderHelper {
    val DEFAULT_ORDER: List<ClockPagerPage> = listOf(
        ClockPagerPage.TIMER,
        ClockPagerPage.CLOCK,
        ClockPagerPage.CALENDAR,
        ClockPagerPage.MEDIA
    )

    val MEDIA_FIRST_ORDER: List<ClockPagerPage> = listOf(
        ClockPagerPage.TIMER,
        ClockPagerPage.CLOCK,
        ClockPagerPage.MEDIA,
        ClockPagerPage.CALENDAR
    )

    fun computeOrder(prioritizeMedia: Boolean, mediaActive: Boolean): List<ClockPagerPage> =
        if (prioritizeMedia && mediaActive) MEDIA_FIRST_ORDER else DEFAULT_ORDER
}

object ClockMediaDismissPolicy {
    data class State(
        val userDismissed: Boolean = false,
        val pausedCollapsed: Boolean = false
    ) {
        fun shouldShowCompactMedia(active: Boolean): Boolean =
            active && !userDismissed && !pausedCollapsed

        fun shouldPrioritizeMediaPage(active: Boolean, isPlaying: Boolean): Boolean =
            active && (isPlaying || (!userDismissed && !pausedCollapsed))
    }

    fun onMediaChanged(current: State, active: Boolean, isPlaying: Boolean): State = when {
        !active -> State(userDismissed = false, pausedCollapsed = false)
        isPlaying -> current.copy(pausedCollapsed = false)
        else -> current
    }
}
