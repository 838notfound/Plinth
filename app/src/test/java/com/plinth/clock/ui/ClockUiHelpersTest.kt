package com.plinth.clock.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockUiHelpersTest {

    @Test
    fun computeOrder_defaultsToCalendarBeforeMedia() {
        val expected = listOf(
            ClockPagerPage.TIMER,
            ClockPagerPage.CLOCK,
            ClockPagerPage.CALENDAR,
            ClockPagerPage.MEDIA
        )
        assertEquals(expected, ClockPageOrderHelper.computeOrder(prioritizeMedia = true, mediaActive = false))
        assertEquals(expected, ClockPageOrderHelper.computeOrder(prioritizeMedia = false, mediaActive = true))
        assertEquals(expected, ClockPageOrderHelper.computeOrder(prioritizeMedia = false, mediaActive = false))
    }

    @Test
    fun computeOrder_movesMediaBesideClockWhenEnabledAndActive() {
        val expected = listOf(
            ClockPagerPage.TIMER,
            ClockPagerPage.CLOCK,
            ClockPagerPage.MEDIA,
            ClockPagerPage.CALENDAR
        )
        assertEquals(expected, ClockPageOrderHelper.computeOrder(prioritizeMedia = true, mediaActive = true))
    }

    @Test
    fun clockPagerPage_fromKeyMatchesCaseInsensitively() {
        assertEquals(ClockPagerPage.TIMER, ClockPagerPage.fromKey("timer"))
        assertEquals(ClockPagerPage.CLOCK, ClockPagerPage.fromKey("CLOCK"))
        assertEquals(ClockPagerPage.CALENDAR, ClockPagerPage.fromKey("Calendar"))
        assertEquals(ClockPagerPage.MEDIA, ClockPagerPage.fromKey("media"))
        assertNull(ClockPagerPage.fromKey("unknown"))
        assertNull(ClockPagerPage.fromKey(null))
    }

    @Test
    fun resolveRadiusDp_returnsSharpWhenDisabledAndClampsWhenEnabled() {
        assertEquals(2, PlinthCornerStyle.resolveRadiusDp(enabled = false, configuredDp = 8))
        assertEquals(2, PlinthCornerStyle.resolveRadiusDp(enabled = true, configuredDp = 0))
        assertEquals(6, PlinthCornerStyle.resolveRadiusDp(enabled = true, configuredDp = 6))
        assertEquals(12, PlinthCornerStyle.resolveRadiusDp(enabled = true, configuredDp = 24))
    }

    @Test
    fun mediaDismissPolicy_staysDismissedAcrossTrackChangesAndPauseResumeUntilStopped() {
        var state = ClockMediaDismissPolicy.State(userDismissed = true, pausedCollapsed = false)
        // Song change while playing stays dismissed.
        state = ClockMediaDismissPolicy.onMediaChanged(state, active = true, isPlaying = true)
        assertEquals(false, state.shouldShowCompactMedia(active = true))
        assertEquals(true, state.shouldPrioritizeMediaPage(active = true, isPlaying = true))

        // Pause and resume stay dismissed.
        state = ClockMediaDismissPolicy.onMediaChanged(state, active = true, isPlaying = false)
        assertEquals(false, state.shouldShowCompactMedia(active = true))
        state = ClockMediaDismissPolicy.onMediaChanged(state, active = true, isPlaying = true)
        assertEquals(false, state.shouldShowCompactMedia(active = true))

        // Stopping clears dismiss so the next playback session shows the miniplayer.
        state = ClockMediaDismissPolicy.onMediaChanged(state, active = false, isPlaying = false)
        assertEquals(true, state.shouldShowCompactMedia(active = true))
    }

    @Test
    fun mediaDismissPolicy_reopensAfterPauseTimeoutOnResume() {
        var state = ClockMediaDismissPolicy.State(userDismissed = false, pausedCollapsed = true)
        state = ClockMediaDismissPolicy.onMediaChanged(state, active = true, isPlaying = false)
        assertEquals(false, state.shouldShowCompactMedia(active = true))

        state = ClockMediaDismissPolicy.onMediaChanged(state, active = true, isPlaying = true)
        assertEquals(true, state.shouldShowCompactMedia(active = true))
    }
}
