package com.plinth.clock.timer

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONArray
import java.util.UUID

/**
 * Thread-safe countdown & Pomodoro runtime engine.
 * Driven by SystemClock.elapsedRealtime() so timers never drift across pauses or page changes.
 * Runs completely independently of AlarmManager / AlarmService so alarms always take priority.
 */
object TimerEngine {

    const val ACTION_TIMER_UPDATED = "com.plinth.clock.action.TIMER_UPDATED"
    const val ACTION_SWITCH_PAGE = "com.plinth.clock.action.SWITCH_PAGE"
    const val EXTRA_PAGE = "extra_page"
    const val EXTRA_WAKE = "extra_wake"

    private val lock = Any()
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var currentPageKey: String = "clock"

    private var state: TimerRuntimeSnapshot = TimerRuntimeSnapshot(
        savedPomodoroTree = PomodoroScheduleBuilder.buildFromTotalMinutes(120),
        savedPomodoroTotalMinutes = 120
    )
    private var initializedFromPrefs = false

    private val completionRunnable = Runnable {
        val ctx = appContextRef ?: return@Runnable
        handleSegmentCompleted(ctx)
    }

    fun getCurrentPage(): String = currentPageKey

    fun setCurrentPage(pageKey: String) {
        currentPageKey = pageKey
    }

    fun ensureInitialized(context: Context) {
        val app = context.applicationContext
        appContextRef = app
        synchronized(lock) {
            if (initializedFromPrefs) return
            initializedFromPrefs = true
            val settings = PlinthPrefs.getTimerSettings(app)
            val savedTotal = PlinthPrefs.getSavedPomodoroTotalMinutes(app)
            val rawTree = PlinthPrefs.getSavedPomodoroTreeJson(app)
            val parsedTree = if (rawTree.isNotBlank()) {
                try {
                    TimerApiCodec.parseSegmentsArray(JSONArray(rawTree)).getOrNull()
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
            val tree = if (!parsedTree.isNullOrEmpty()) {
                parsedTree
            } else {
                PomodoroScheduleBuilder.buildFromTotalMinutes(savedTotal)
            }
            state = state.copy(
                savedPomodoroTree = tree,
                savedPomodoroTotalMinutes = tree.sumOf { it.durationMinutes },
                settings = settings,
                sessionCount = TimerSessionLogger.getRecordCount(app)
            )
        }
    }

    fun getSnapshot(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        return synchronized(lock) { state }
    }

    fun currentRealtimeMs(): Long = SystemClock.elapsedRealtime()

    fun savePomodoroTree(context: Context, segments: List<PomodoroSegment>): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val totalMins = segments.sumOf { it.durationMinutes }.coerceAtLeast(1)
        PlinthPrefs.setSavedPomodoroTreeJson(app, TimerApiCodec.segmentsToJsonArray(segments).toString())
        PlinthPrefs.setSavedPomodoroTotalMinutes(app, totalMins)
        val snap = synchronized(lock) {
            state = state.copy(
                savedPomodoroTree = segments.toList(),
                savedPomodoroTotalMinutes = totalMins
            )
            state
        }
        notifyUpdated(app)
        return snap
    }

    fun updateSettings(context: Context, newSettings: TimerSettings): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        PlinthPrefs.setTimerSettings(app, newSettings)
        val snap = synchronized(lock) {
            state = state.copy(settings = newSettings)
            state
        }
        notifyUpdated(app)
        return snap
    }

    fun startStandardTimer(
        context: Context,
        durationMillis: Long,
        label: String,
        fromRemote: Boolean = false,
        autoSwitchOverride: Boolean? = null
    ): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val safeDur = durationMillis.coerceAtLeast(1_000L)
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var previousToLog: TimerSessionRecord? = null
        val shouldSwitch: Boolean

        val snap = synchronized(lock) {
            previousToLog = buildInterruptedRecordLocked(nowRt, nowWall, "cancelled")
            shouldSwitch = resolveAutoSwitch(fromRemote, autoSwitchOverride, state.settings)
            val resolvedLabel = label.trim().ifBlank { "Timer" }
            state = state.copy(
                mode = TimerMode.STANDARD,
                status = TimerStatus.RUNNING,
                label = resolvedLabel,
                totalDurationMillis = safeDur,
                remainingAtAnchorMillis = safeDur,
                anchorRealtimeMs = nowRt,
                segmentStartedWallMs = nowWall,
                activeSegmentElapsedPausedMs = 0L,
                activeScheduleId = "",
                activeSegmentIndex = 0,
                activeTree = emptyList(),
                lastCompletedLabel = ""
            )
            state
        }

        previousToLog?.let { appendRecordAndRefreshCount(app, it) }
        scheduleCompletion(safeDur)
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        if (shouldSwitch) {
            requestSwitchPage(app, "timer", wake = true)
        }
        return getSnapshot(app)
    }

    fun startPomodoro(
        context: Context,
        segments: List<PomodoroSegment>? = null,
        totalMinutes: Int? = null,
        label: String = "",
        fromRemote: Boolean = false,
        autoSwitchOverride: Boolean? = null
    ): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val resolvedTree = when {
            !segments.isNullOrEmpty() -> segments
            totalMinutes != null -> PomodoroScheduleBuilder.buildFromTotalMinutes(totalMinutes)
            else -> getSnapshot(app).savedPomodoroTree.ifEmpty {
                PomodoroScheduleBuilder.buildFromTotalMinutes(120)
            }
        }
        savePomodoroTree(app, resolvedTree)

        val first = resolvedTree.first()
        val firstDurMs = first.durationMinutes * 60_000L
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var previousToLog: TimerSessionRecord? = null
        val shouldSwitch: Boolean

        val snap = synchronized(lock) {
            previousToLog = buildInterruptedRecordLocked(nowRt, nowWall, "cancelled")
            shouldSwitch = resolveAutoSwitch(fromRemote, autoSwitchOverride, state.settings)
            val resolvedLabel = label.trim().ifBlank { first.label }
            state = state.copy(
                mode = TimerMode.POMODORO,
                status = TimerStatus.RUNNING,
                label = resolvedLabel,
                totalDurationMillis = firstDurMs,
                remainingAtAnchorMillis = firstDurMs,
                anchorRealtimeMs = nowRt,
                segmentStartedWallMs = nowWall,
                activeSegmentElapsedPausedMs = 0L,
                activeScheduleId = UUID.randomUUID().toString(),
                activeSegmentIndex = 0,
                activeTree = resolvedTree.toList(),
                lastCompletedLabel = ""
            )
            state
        }

        previousToLog?.let { appendRecordAndRefreshCount(app, it) }
        scheduleCompletion(firstDurMs)
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        if (shouldSwitch) {
            requestSwitchPage(app, "timer", wake = true)
        }
        return getSnapshot(app)
    }

    fun pause(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val nowRt = SystemClock.elapsedRealtime()
        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING) return state
            val remaining = state.computeRemainingMillis(nowRt)
            val elapsedThisRun = (nowRt - state.anchorRealtimeMs).coerceAtLeast(0L)
            state = state.copy(
                status = TimerStatus.PAUSED,
                remainingAtAnchorMillis = remaining,
                anchorRealtimeMs = nowRt,
                activeSegmentElapsedPausedMs = state.activeSegmentElapsedPausedMs + elapsedThisRun
            )
            state
        }
        mainHandler.removeCallbacks(completionRunnable)
        TimerAudioPlayer.stop()
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        return snap
    }

    fun resume(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val nowRt = SystemClock.elapsedRealtime()
        val remaining: Long
        val snap = synchronized(lock) {
            if (state.status != TimerStatus.PAUSED) return state
            remaining = state.remainingAtAnchorMillis.coerceAtLeast(1_000L)
            state = state.copy(
                status = TimerStatus.RUNNING,
                anchorRealtimeMs = nowRt
            )
            state
        }
        scheduleCompletion(remaining)
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        return snap
    }

    fun skipCurrent(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var recordToLog: TimerSessionRecord? = null
        var nextDurationMs: Long? = null
        var completedSequence = false

        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING && state.status != TimerStatus.PAUSED) {
                return state
            }
            recordToLog = buildInterruptedRecordLocked(nowRt, nowWall, "skipped")
            if (state.mode == TimerMode.POMODORO && state.activeSegmentIndex + 1 < state.activeTree.size) {
                val nextIndex = state.activeSegmentIndex + 1
                val nextSeg = state.activeTree[nextIndex]
                val durMs = nextSeg.durationMinutes * 60_000L
                nextDurationMs = durMs
                state = state.copy(
                    status = TimerStatus.RUNNING,
                    label = nextSeg.label,
                    totalDurationMillis = durMs,
                    remainingAtAnchorMillis = durMs,
                    anchorRealtimeMs = nowRt,
                    segmentStartedWallMs = nowWall,
                    activeSegmentElapsedPausedMs = 0L,
                    activeSegmentIndex = nextIndex
                )
            } else {
                completedSequence = true
                val doneLabel = state.label
                state = state.copy(
                    status = TimerStatus.IDLE,
                    totalDurationMillis = 0L,
                    remainingAtAnchorMillis = 0L,
                    anchorRealtimeMs = 0L,
                    segmentStartedWallMs = 0L,
                    activeSegmentElapsedPausedMs = 0L,
                    activeScheduleId = "",
                    activeSegmentIndex = 0,
                    activeTree = emptyList(),
                    lastCompletedLabel = doneLabel
                )
            }
            state
        }

        mainHandler.removeCallbacks(completionRunnable)
        TimerAudioPlayer.stop()
        recordToLog?.let { appendRecordAndRefreshCount(app, it) }
        if (nextDurationMs != null && !completedSequence) {
            scheduleCompletion(nextDurationMs!!)
        }
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        return getSnapshot(app)
    }

    fun reset(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var recordToLog: TimerSessionRecord? = null

        val snap = synchronized(lock) {
            recordToLog = buildInterruptedRecordLocked(nowRt, nowWall, "cancelled")
            state = state.copy(
                status = TimerStatus.IDLE,
                label = "",
                totalDurationMillis = 0L,
                remainingAtAnchorMillis = 0L,
                anchorRealtimeMs = 0L,
                segmentStartedWallMs = 0L,
                activeSegmentElapsedPausedMs = 0L,
                activeScheduleId = "",
                activeSegmentIndex = 0,
                activeTree = emptyList(),
                lastCompletedLabel = ""
            )
            state
        }

        mainHandler.removeCallbacks(completionRunnable)
        TimerAudioPlayer.stop()
        recordToLog?.let { appendRecordAndRefreshCount(app, it) }
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        return getSnapshot(app)
    }

    /**
     * Invoked by AlarmService when an alarm begins ringing.
     * Immediately silences any active timer chime so it never clashes with the alarm,
     * and pauses the countdown only if the user explicitly enabled `pauseOnAlarm`.
     */
    fun onAlarmStarted(context: Context) {
        TimerAudioPlayer.stop()
        ensureInitialized(context)
        val shouldPause = synchronized(lock) {
            state.settings.pauseOnAlarm && state.status == TimerStatus.RUNNING
        }
        if (shouldPause) {
            pause(context)
        }
    }

    fun requestSwitchPage(context: Context, pageKey: String, wake: Boolean = true) {
        val app = context.applicationContext
        currentPageKey = pageKey
        app.sendBroadcast(
            Intent(ACTION_SWITCH_PAGE)
                .setPackage(app.packageName)
                .putExtra(EXTRA_PAGE, pageKey)
                .putExtra(EXTRA_WAKE, wake)
        )
    }

    fun notifySessionCountChanged(context: Context) {
        val app = context.applicationContext
        val count = TimerSessionLogger.getRecordCount(app)
        synchronized(lock) {
            state = state.copy(sessionCount = count)
        }
        notifyUpdated(app)
    }

    private fun handleSegmentCompleted(app: Context) {
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        var completedRecord: TimerSessionRecord? = null
        var soundToPlay = ""
        var volumePct = 35
        var fallbackRaw = com.plinth.clock.R.raw.pomodoro_transition
        var nextDurationMs: Long? = null

        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING) return
            val activeSeg = state.activeSegment()
            val plannedSecs = (state.totalDurationMillis / 1000L).toInt().coerceAtLeast(1)
            completedRecord = TimerSessionRecord(
                id = UUID.randomUUID().toString(),
                kind = state.mode.key,
                phase = activeSeg?.phase?.key ?: "timer",
                label = state.label,
                plannedDurationSeconds = plannedSecs,
                actualDurationSeconds = plannedSecs,
                startedAtMillis = state.segmentStartedWallMs,
                endedAtMillis = nowWall,
                outcome = "completed",
                scheduleId = state.activeScheduleId,
                segmentIndex = state.activeSegmentIndex,
                totalSegments = if (state.mode == TimerMode.POMODORO) state.activeTree.size else 1
            )

            if (state.mode == TimerMode.POMODORO && state.activeSegmentIndex + 1 < state.activeTree.size) {
                // Seamless transition to next Pomodoro focus session or break with one peaceful chime.
                val nextIndex = state.activeSegmentIndex + 1
                val nextSeg = state.activeTree[nextIndex]
                val nextDurMs = nextSeg.durationMinutes * 60_000L
                soundToPlay = state.settings.pomodoroTransitionSoundUri
                volumePct = state.settings.pomodoroVolumePercent
                fallbackRaw = com.plinth.clock.R.raw.pomodoro_transition
                val autoStart = state.settings.autoStartPomodoroBreaks || nextSeg.phase == PomodoroPhase.FOCUS
                state = state.copy(
                    status = if (autoStart) TimerStatus.RUNNING else TimerStatus.PAUSED,
                    label = nextSeg.label,
                    totalDurationMillis = nextDurMs,
                    remainingAtAnchorMillis = nextDurMs,
                    anchorRealtimeMs = nowRt,
                    segmentStartedWallMs = nowWall,
                    activeSegmentElapsedPausedMs = 0L,
                    activeSegmentIndex = nextIndex
                )
                if (autoStart) {
                    nextDurationMs = nextDurMs
                }
            } else {
                if (state.mode == TimerMode.POMODORO) {
                    soundToPlay = state.settings.pomodoroCompleteSoundUri
                    volumePct = state.settings.pomodoroVolumePercent
                    fallbackRaw = com.plinth.clock.R.raw.pomodoro_complete
                } else {
                    soundToPlay = state.settings.timerSoundUri
                    volumePct = state.settings.timerVolumePercent
                    fallbackRaw = com.plinth.clock.R.raw.timer_chime
                }
                val doneLabel = state.label
                state = state.copy(
                    status = TimerStatus.COMPLETED,
                    remainingAtAnchorMillis = 0L,
                    anchorRealtimeMs = nowRt,
                    lastCompletedLabel = doneLabel
                )
            }
            state
        }

        completedRecord?.let { appendRecordAndRefreshCount(app, it) }
        if (nextDurationMs != null) {
            scheduleCompletion(nextDurationMs!!)
        }
        TimerAudioPlayer.playSound(app, soundToPlay, volumePct, fallbackRaw)
        TimerService.syncState(app, snap)
        notifyUpdated(app)
    }

    private fun buildInterruptedRecordLocked(
        nowRt: Long,
        nowWall: Long,
        outcome: String
    ): TimerSessionRecord? {
        if (state.status != TimerStatus.RUNNING && state.status != TimerStatus.PAUSED) {
            return null
        }
        val elapsedMs = if (state.status == TimerStatus.RUNNING) {
            state.activeSegmentElapsedPausedMs + (nowRt - state.anchorRealtimeMs).coerceAtLeast(0L)
        } else {
            state.activeSegmentElapsedPausedMs
        }
        val actualSeconds = (elapsedMs / 1000L).toInt().coerceAtLeast(0)
        if (outcome == "cancelled" && actualSeconds < 1) {
            return null
        }
        val plannedSeconds = (state.totalDurationMillis / 1000L).toInt().coerceAtLeast(1)
        val activeSeg = state.activeSegment()
        return TimerSessionRecord(
            id = UUID.randomUUID().toString(),
            kind = state.mode.key,
            phase = activeSeg?.phase?.key ?: "timer",
            label = state.label,
            plannedDurationSeconds = plannedSeconds,
            actualDurationSeconds = actualSeconds.coerceAtMost(plannedSeconds),
            startedAtMillis = state.segmentStartedWallMs,
            endedAtMillis = nowWall,
            outcome = outcome,
            scheduleId = state.activeScheduleId,
            segmentIndex = state.activeSegmentIndex,
            totalSegments = if (state.mode == TimerMode.POMODORO) state.activeTree.size else 1
        )
    }

    private fun appendRecordAndRefreshCount(app: Context, record: TimerSessionRecord) {
        TimerSessionLogger.appendRecord(app, record)
        val count = TimerSessionLogger.getRecordCount(app)
        synchronized(lock) {
            state = state.copy(sessionCount = count)
        }
    }

    private fun scheduleCompletion(delayMs: Long) {
        mainHandler.removeCallbacks(completionRunnable)
        mainHandler.postDelayed(completionRunnable, delayMs.coerceAtLeast(250L))
    }

    private fun resolveAutoSwitch(
        fromRemote: Boolean,
        autoSwitchOverride: Boolean?,
        settings: TimerSettings
    ): Boolean = when {
        autoSwitchOverride != null -> autoSwitchOverride
        fromRemote -> settings.autoSwitchOnRemoteStart
        else -> false
    }

    private fun notifyUpdated(app: Context) {
        app.sendBroadcast(Intent(ACTION_TIMER_UPDATED).setPackage(app.packageName))
    }
}
