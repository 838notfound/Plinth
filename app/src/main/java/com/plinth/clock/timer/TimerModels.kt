package com.plinth.clock.timer

import java.util.Locale

enum class TimerMode(val key: String) {
    STANDARD("standard"),
    POMODORO("pomodoro");

    companion object {
        fun fromKey(key: String?): TimerMode =
            values().firstOrNull { it.key == key } ?: STANDARD
    }
}

enum class TimerStatus(val key: String) {
    IDLE("idle"),
    RUNNING("running"),
    PAUSED("paused"),
    COMPLETED("completed");

    companion object {
        fun fromKey(key: String?): TimerStatus =
            values().firstOrNull { it.key == key } ?: IDLE
    }
}

enum class PomodoroPhase(val key: String) {
    FOCUS("focus"),
    BREAK("break");

    companion object {
        fun fromKey(key: String?): PomodoroPhase =
            values().firstOrNull { it.key == key } ?: FOCUS
    }
}

data class PomodoroSegment(
    val id: String,
    val phase: PomodoroPhase,
    val durationMinutes: Int,
    val label: String
)

data class PauseInterval(
    val pausedAtMillis: Long,
    val resumedAtMillis: Long?,
    val durationSeconds: Int
)

data class TimerSessionRecord(
    val id: String,
    val kind: String,
    val phase: String,
    val label: String,
    val plannedDurationSeconds: Int,
    val actualDurationSeconds: Int,
    val elapsedWallSeconds: Int = actualDurationSeconds,
    val startedAtMillis: Long,
    val endedAtMillis: Long,
    val outcome: String,
    val skipped: Boolean = outcome == "skipped",
    val skippedAtSeconds: Int? = if (outcome == "skipped") actualDurationSeconds else null,
    val remainingSecondsAtEnd: Int = if (outcome == "completed") 0 else (plannedDurationSeconds - actualDurationSeconds).coerceAtLeast(0),
    val pauseCount: Int = 0,
    val totalPausedSeconds: Int = 0,
    val pauses: List<PauseInterval> = emptyList(),
    val scheduleId: String = "",
    val segmentIndex: Int = 0,
    val totalSegments: Int = 1
)

data class TimerSettings(
    val timerSoundUri: String = BUILTIN_TIMER_CHIME,
    val pomodoroTransitionSoundUri: String = BUILTIN_POMODORO_TRANSITION,
    val pomodoroCompleteSoundUri: String = BUILTIN_POMODORO_COMPLETE,
    val timerVolumePercent: Int = 75,
    val pomodoroVolumePercent: Int = 35,
    val autoSwitchOnRemoteStart: Boolean = true,
    val pauseOnAlarm: Boolean = false,
    val autoStartPomodoroBreaks: Boolean = true
) {
    companion object {
        const val BUILTIN_TIMER_CHIME = "builtin:timer_chime"
        const val BUILTIN_POMODORO_TRANSITION = "builtin:pomodoro_transition"
        const val BUILTIN_POMODORO_COMPLETE = "builtin:pomodoro_complete"
        const val SOUND_SILENT = ""
    }
}

data class TimerRuntimeSnapshot(
    val mode: TimerMode = TimerMode.STANDARD,
    val status: TimerStatus = TimerStatus.IDLE,
    val label: String = "",
    val totalDurationMillis: Long = 0L,
    val remainingAtAnchorMillis: Long = 0L,
    val anchorRealtimeMs: Long = 0L,
    val segmentStartedWallMs: Long = 0L,
    val activeSegmentElapsedPausedMs: Long = 0L,
    val activeScheduleId: String = "",
    val activeSegmentIndex: Int = 0,
    val activeTree: List<PomodoroSegment> = emptyList(),
    val savedPomodoroTree: List<PomodoroSegment> = emptyList(),
    val savedPomodoroTotalMinutes: Int = 120,
    val settings: TimerSettings = TimerSettings(),
    val lastCompletedLabel: String = "",
    val sessionCount: Int = 0,
    val isRinging: Boolean = false
) {
    fun computeRemainingMillis(nowRealtimeMs: Long): Long {
        return when (status) {
            TimerStatus.RUNNING -> (remainingAtAnchorMillis - (nowRealtimeMs - anchorRealtimeMs)).coerceAtLeast(0L)
            TimerStatus.PAUSED -> remainingAtAnchorMillis.coerceAtLeast(0L)
            TimerStatus.COMPLETED -> 0L
            TimerStatus.IDLE -> totalDurationMillis.coerceAtLeast(0L)
        }
    }

    fun activeSegment(): PomodoroSegment? {
        if (mode != TimerMode.POMODORO) return null
        return activeTree.getOrNull(activeSegmentIndex)
    }

    fun computeProgressFraction(nowRealtimeMs: Long): Float {
        if (totalDurationMillis <= 0L) return 0f
        val remaining = computeRemainingMillis(nowRealtimeMs)
        return (1f - (remaining.toFloat() / totalDurationMillis.toFloat())).coerceIn(0f, 1f)
    }
}

object TimerTimeFormatter {

    fun formatCountdownMillis(millis: Long): String {
        val safeMs = millis.coerceAtLeast(0L)
        val totalSeconds = ((safeMs + 999L) / 1000L).coerceAtLeast(0L)
        return formatSeconds(totalSeconds)
    }

    fun formatSeconds(totalSeconds: Long): String {
        val safe = totalSeconds.coerceAtLeast(0L)
        val hours = safe / 3600L
        val minutes = (safe % 3600L) / 60L
        val seconds = safe % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun formatDurationMinutes(minutes: Int): String {
        val safe = minutes.coerceAtLeast(0)
        val h = safe / 60
        val m = safe % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    fun formatPomodoroFormula(segments: List<PomodoroSegment>): String {
        if (segments.isEmpty()) return ""
        return segments.joinToString("-") { seg ->
            if (seg.phase == PomodoroPhase.BREAK) "(${seg.durationMinutes})" else "${seg.durationMinutes}"
        }
    }
}
