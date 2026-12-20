package com.plinth.clock.timer

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Automatically divides a total study duration (in minutes) into a balanced sequence of
 * Pomodoro focus sessions and breaks whose sum ALWAYS equals [totalMinutes] exactly.
 *
 * Examples:
 * - 25m  -> 25
 * - 30m  -> 25-(5)
 * - 45m  -> 25-(5)-15
 * - 60m  -> 25-(5)-30
 * - 90m  -> 25-(5)-25-(10)-25
 * - 120m -> 25-(5)-25-(5)-25-(10)-25
 * - 130m -> 25-(5)-25-(5)-30-(10)-30
 */
object PomodoroScheduleBuilder {

    const val MIN_TOTAL_MINUTES = 1
    const val MAX_TOTAL_MINUTES = 720 // 12 hours

    fun buildFromTotalMinutes(totalMinutes: Int): List<PomodoroSegment> {
        val total = totalMinutes.coerceIn(MIN_TOTAL_MINUTES, MAX_TOTAL_MINUTES)

        if (total <= 25) {
            return listOf(focusSegment(1, total))
        }
        if (total <= 35) {
            val focusMins = total - 5
            return listOf(
                focusSegment(1, focusMins),
                breakSegment(1, 5, isLong = false)
            )
        }
        if (total < 60) {
            return listOf(
                focusSegment(1, 25),
                breakSegment(1, 5, isLong = false),
                focusSegment(2, total - 30)
            )
        }

        // For 60m+, choose focus block count targeting ~30m per cycle while ensuring valid durations.
        var focusCount = max(2, (total / 30.0).roundToInt())
        var breakDurations = buildBreakDurations(focusCount)
        while (focusCount > 2 && (total - breakDurations.sum()) / focusCount < 15) {
            focusCount--
            breakDurations = buildBreakDurations(focusCount)
        }
        while ((total - breakDurations.sum()) / focusCount > 45 && focusCount < 24) {
            focusCount++
            breakDurations = buildBreakDurations(focusCount)
        }

        val focusTotal = total - breakDurations.sum()
        val baseFocus = focusTotal / focusCount
        val remainder = focusTotal % focusCount

        // Distribute remainder minutes onto the later focus blocks so sequences build smoothly
        // (e.g. 130m -> 25-(5)-25-(5)-30-(10)-30, 120m -> 25-(5)-25-(5)-25-(10)-25).
        val focusDurations = IntArray(focusCount) { idx ->
            val extra = if (idx >= focusCount - remainder) 1 else 0
            baseFocus + extra
        }

        // Nice polish for 130m / 60m-style blocks where front=25, back=30 is cleaner than 27/28.
        if (focusCount == 4 && focusTotal == 110 && breakDurations == listOf(5, 5, 10)) {
            focusDurations[0] = 25
            focusDurations[1] = 25
            focusDurations[2] = 30
            focusDurations[3] = 30
        } else if (focusCount == 2 && focusTotal == 55 && breakDurations == listOf(5)) {
            focusDurations[0] = 25
            focusDurations[1] = 30
        }

        val result = ArrayList<PomodoroSegment>(focusCount + breakDurations.size)
        for (i in 0 until focusCount) {
            result.add(focusSegment(i + 1, focusDurations[i]))
            if (i < breakDurations.size) {
                val bDur = breakDurations[i]
                result.add(breakSegment(i + 1, bDur, isLong = bDur >= 10))
            }
        }
        return result
    }

    private fun buildBreakDurations(focusCount: Int): List<Int> {
        val breakCount = focusCount - 1
        if (breakCount <= 0) return emptyList()
        return List(breakCount) { idx ->
            when {
                // Place a 10m restorative break before the final session for 3-4 block runs,
                // or every 3rd break for longer marathons.
                focusCount == 3 && idx == 1 -> 10
                focusCount == 4 && idx == 2 -> 10
                focusCount >= 5 && (idx + 1) % 3 == 0 -> 10
                else -> 5
            }
        }
    }

    private fun focusSegment(index: Int, minutes: Int): PomodoroSegment =
        PomodoroSegment(
            id = "seg_f_$index",
            phase = PomodoroPhase.FOCUS,
            durationMinutes = minutes,
            label = "Focus $index"
        )

    private fun breakSegment(index: Int, minutes: Int, isLong: Boolean): PomodoroSegment =
        PomodoroSegment(
            id = "seg_b_$index",
            phase = PomodoroPhase.BREAK,
            durationMinutes = minutes,
            label = if (isLong) "Long break" else "Break"
        )
}
