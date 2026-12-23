package com.plinth.clock.timer

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmService
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONArray
import java.util.UUID

/**
 * Thread-safe countdown & Pomodoro runtime engine.
 * Driven by SystemClock.elapsedRealtime() so timers never drift across pauses or page changes.
 * Runs completely independently of AlarmManager / AlarmService so alarms always take priority.
 * Records every pause interval, pause duration, and skip timestamp into the unified JSON log.
 */
object TimerEngine {

    const val ACTION_TIMER_UPDATED = "com.plinth.clock.action.TIMER_UPDATED"
    const val ACTION_SWITCH_PAGE = "com.plinth.clock.action.SWITCH_PAGE"
    const val EXTRA_PAGE = "extra_page"
    const val EXTRA_WAKE = "extra_wake"
    const val AUTO_RETURN_AFTER_COMPLETE_MS = 5_000L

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

    // Pause history for the currently active timer/Pomodoro segment (guarded by lock).
    private val currentSegmentPauses = ArrayList<PauseInterval>()
    private var activePauseStartedWallMs: Long? = null
    private var activePauseStartedRealtimeMs: Long? = null

    private val completionRunnable = Runnable {
        val ctx = appContextRef ?: return@Runnable
        handleSegmentCompleted(ctx)
    }

    private val autoReturnToClockRunnable = Runnable {
        val ctx = appContextRef ?: return@Runnable
        handleAutoReturnAfterComplete(ctx)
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
        val previousToLog: TimerSessionRecord?
        val shouldSwitch: Boolean

        val snap = synchronized(lock) {
            previousToLog = buildSessionRecordLocked(nowRt, nowWall, "cancelled")
            clearPauseTrackingLocked()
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
                lastCompletedLabel = "",
                isRinging = false
            )
            state
        }

        previousToLog?.let { appendRecordAndRefreshCount(app, it) }
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
        TimerAudioPlayer.stop()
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
        val previousToLog: TimerSessionRecord?
        val shouldSwitch: Boolean

        val snap = synchronized(lock) {
            previousToLog = buildSessionRecordLocked(nowRt, nowWall, "cancelled")
            clearPauseTrackingLocked()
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
                lastCompletedLabel = "",
                isRinging = false
            )
            state
        }

        previousToLog?.let { appendRecordAndRefreshCount(app, it) }
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
        TimerAudioPlayer.stop()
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
        val nowWall = System.currentTimeMillis()
        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING) return state
            val remaining = state.computeRemainingMillis(nowRt)
            val elapsedThisRun = (nowRt - state.anchorRealtimeMs).coerceAtLeast(0L)
            activePauseStartedWallMs = nowWall
            activePauseStartedRealtimeMs = nowRt
            state = state.copy(
                status = TimerStatus.PAUSED,
                remainingAtAnchorMillis = remaining,
                anchorRealtimeMs = nowRt,
                activeSegmentElapsedPausedMs = state.activeSegmentElapsedPausedMs + elapsedThisRun,
                isRinging = false
            )
            state
        }
        mainHandler.removeCallbacks(completionRunnable)
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
        TimerAudioPlayer.stop()
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        return snap
    }

    fun resume(context: Context): TimerRuntimeSnapshot {
        ensureInitialized(context)
        val app = context.applicationContext
        val nowRt = SystemClock.elapsedRealtime()
        val nowWall = System.currentTimeMillis()
        val remaining: Long
        val snap = synchronized(lock) {
            if (state.status != TimerStatus.PAUSED) return state
            closeOpenPauseLocked(nowRt, nowWall, resumed = true)
            remaining = state.remainingAtAnchorMillis.coerceAtLeast(1_000L)
            state = state.copy(
                status = TimerStatus.RUNNING,
                anchorRealtimeMs = nowRt,
                isRinging = false
            )
            state
        }
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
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
        val recordToLog: TimerSessionRecord?
        var nextDurationMs: Long? = null
        var completedSequence = false

        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING && state.status != TimerStatus.PAUSED) {
                return state
            }
            recordToLog = buildSessionRecordLocked(nowRt, nowWall, "skipped")
            clearPauseTrackingLocked()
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
                    activeSegmentIndex = nextIndex,
                    isRinging = false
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
                    lastCompletedLabel = doneLabel,
                    isRinging = false
                )
            }
            state
        }

        mainHandler.removeCallbacks(completionRunnable)
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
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
        val recordToLog: TimerSessionRecord?
        val wasCompletedRinging: Boolean

        val snap = synchronized(lock) {
            wasCompletedRinging = state.status == TimerStatus.COMPLETED && state.isRinging
            recordToLog = buildSessionRecordLocked(nowRt, nowWall, "cancelled")
            clearPauseTrackingLocked()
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
                lastCompletedLabel = "",
                isRinging = false
            )
            state
        }

        mainHandler.removeCallbacks(completionRunnable)
        mainHandler.removeCallbacks(autoReturnToClockRunnable)
        TimerAudioPlayer.stop()
        recordToLog?.let { appendRecordAndRefreshCount(app, it) }
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        if (wasCompletedRinging && currentPageKey == "timer") {
            requestSwitchPage(app, "clock", wake = false)
        }
        return getSnapshot(app)
    }

    /**
     * Invoked by AlarmService when an alarm begins ringing.
     * Immediately silences any active timer chime or looping timer ring so it never clashes with the alarm,
     * dismisses a completed looping timer, and pauses a running countdown only if `pauseOnAlarm` is enabled.
     */
    fun onAlarmStarted(context: Context) {
        TimerAudioPlayer.stop()
        ensureInitialized(context)
        val action = synchronized(lock) {
            when {
                state.status == TimerStatus.COMPLETED && state.isRinging -> "dismiss_ringing"
                state.settings.pauseOnAlarm && state.status == TimerStatus.RUNNING -> "pause"
                else -> "none"
            }
        }
        when (action) {
            "dismiss_ringing" -> reset(context)
            "pause" -> pause(context)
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
        val completedRecord: TimerSessionRecord?
        val soundToPlay: String
        val volumePct: Int
        val fallbackRaw: Int
        var nextDurationMs: Long? = null

        val snap = synchronized(lock) {
            if (state.status != TimerStatus.RUNNING) return
            completedRecord = buildSessionRecordLocked(nowRt, nowWall, "completed")
            clearPauseTrackingLocked()

            if (state.mode == TimerMode.POMODORO && state.activeSegmentIndex + 1 < state.activeTree.size) {
                val nextIndex = state.activeSegmentIndex + 1
                val nextSeg = state.activeTree[nextIndex]
                val nextDurMs = nextSeg.durationMinutes * 60_000L
                soundToPlay = state.settings.pomodoroTransitionSoundUri
                volumePct = state.settings.pomodoroVolumePercent
                fallbackRaw = R.raw.pomodoro_transition
                val autoStart = state.settings.autoStartPomodoroBreaks || nextSeg.phase == PomodoroPhase.FOCUS
                state = state.copy(
                    status = if (autoStart) TimerStatus.RUNNING else TimerStatus.PAUSED,
                    label = nextSeg.label,
                    totalDurationMillis = nextDurMs,
                    remainingAtAnchorMillis = nextDurMs,
                    anchorRealtimeMs = nowRt,
                    segmentStartedWallMs = nowWall,
                    activeSegmentElapsedPausedMs = 0L,
                    activeSegmentIndex = nextIndex,
                    isRinging = false
                )
                if (autoStart) {
                    nextDurationMs = nextDurMs
                } else {
                    activePauseStartedWallMs = nowWall
                    activePauseStartedRealtimeMs = nowRt
                }
            } else {
                if (state.mode == TimerMode.POMODORO) {
                    soundToPlay = state.settings.pomodoroCompleteSoundUri
                    volumePct = state.settings.pomodoroVolumePercent
                    fallbackRaw = R.raw.pomodoro_complete
                } else {
                    soundToPlay = state.settings.timerSoundUri
                    volumePct = state.settings.timerVolumePercent
                    fallbackRaw = R.raw.timer_chime
                }
                val doneLabel = state.label
                state = state.copy(
                    status = TimerStatus.COMPLETED,
                    remainingAtAnchorMillis = 0L,
                    anchorRealtimeMs = nowRt,
                    lastCompletedLabel = doneLabel,
                    isRinging = false
                )
            }
            state
        }

        completedRecord?.let { appendRecordAndRefreshCount(app, it) }
        if (nextDurationMs != null) {
            mainHandler.removeCallbacks(autoReturnToClockRunnable)
            scheduleCompletion(nextDurationMs!!)
            TimerAudioPlayer.playSound(app, soundToPlay, volumePct, fallbackRaw, loop = false)
            TimerService.syncState(app, snap)
            notifyUpdated(app)
            return
        }

        if (snap.status == TimerStatus.COMPLETED) {
            val didPlay = TimerAudioPlayer.playSound(app, soundToPlay, volumePct, fallbackRaw, loop = true)
            mainHandler.removeCallbacks(autoReturnToClockRunnable)
            if (didPlay) {
                val ringingSnap = synchronized(lock) {
                    if (state.status != TimerStatus.COMPLETED) {
                        null
                    } else {
                        state = state.copy(isRinging = true)
                        state
                    }
                }
                if (ringingSnap == null) {
                    TimerAudioPlayer.stop()
                    return
                }
                val autoDismissMs = AlarmService.computeAutoDismissTimeoutMs(
                    PlinthPrefs.getAlarmAutoDismissMinutes(app)
                )
                if (autoDismissMs != null) {
                    mainHandler.postDelayed(autoReturnToClockRunnable, autoDismissMs)
                }
                TimerService.syncState(app, ringingSnap)
                notifyUpdated(app)
                requestSwitchPage(app, "timer", wake = true)
            } else {
                mainHandler.postDelayed(autoReturnToClockRunnable, AUTO_RETURN_AFTER_COMPLETE_MS)
                TimerService.syncState(app, snap)
                notifyUpdated(app)
            }
            return
        }

        TimerAudioPlayer.playSound(app, soundToPlay, volumePct, fallbackRaw, loop = false)
        TimerService.syncState(app, snap)
        notifyUpdated(app)
    }

    private fun handleAutoReturnAfterComplete(app: Context) {
        val snap = synchronized(lock) {
            if (state.status != TimerStatus.COMPLETED) return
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
                lastCompletedLabel = "",
                isRinging = false
            )
            state
        }
        TimerAudioPlayer.stop()
        TimerService.syncState(app, snap)
        notifyUpdated(app)
        if (currentPageKey == "timer") {
            requestSwitchPage(app, "clock", wake = false)
        }
    }

    private fun closeOpenPauseLocked(nowRt: Long, nowWall: Long, resumed: Boolean) {
        val pStartWall = activePauseStartedWallMs ?: return
        val pStartRt = activePauseStartedRealtimeMs
        val durMs = if (pStartRt != null) {
            (nowRt - pStartRt).coerceAtLeast(0L)
        } else {
            (nowWall - pStartWall).coerceAtLeast(0L)
        }
        val durSec = (durMs / 1000L).toInt().coerceAtLeast(0)
        currentSegmentPauses.add(
            PauseInterval(
                pausedAtMillis = pStartWall,
                resumedAtMillis = if (resumed) nowWall else null,
                durationSeconds = durSec
            )
        )
        activePauseStartedWallMs = null
        activePauseStartedRealtimeMs = null
    }

    private fun clearPauseTrackingLocked() {
        currentSegmentPauses.clear()
        activePauseStartedWallMs = null
        activePauseStartedRealtimeMs = null
    }

    private fun buildSessionRecordLocked(
        nowRt: Long,
        nowWall: Long,
        outcome: String
    ): TimerSessionRecord? {
        if (state.status != TimerStatus.RUNNING && state.status != TimerStatus.PAUSED) {
            return null
        }

        val plannedSeconds = (state.totalDurationMillis / 1000L).toInt().coerceAtLeast(1)
        val activeElapsedMs = when (outcome) {
            "completed" -> state.totalDurationMillis
            else -> if (state.status == TimerStatus.RUNNING) {
                state.activeSegmentElapsedPausedMs + (nowRt - state.anchorRealtimeMs).coerceAtLeast(0L)
            } else {
                state.activeSegmentElapsedPausedMs
            }
        }
        val actualSeconds = (activeElapsedMs / 1000L).toInt().coerceIn(0, plannedSeconds)

        if (outcome == "cancelled" && actualSeconds < 1 && currentSegmentPauses.isEmpty() && activePauseStartedWallMs == null) {
            return null
        }

        // Snapshot pause list without mutating open state if caller reads early.
        val finalizedPauses = ArrayList<PauseInterval>(currentSegmentPauses.size + 1)
        finalizedPauses.addAll(currentSegmentPauses)
        val openStartWall = activePauseStartedWallMs
        if (openStartWall != null) {
            val openStartRt = activePauseStartedRealtimeMs
            val openDurMs = if (openStartRt != null) {
                (nowRt - openStartRt).coerceAtLeast(0L)
            } else {
                (nowWall - openStartWall).coerceAtLeast(0L)
            }
            finalizedPauses.add(
                PauseInterval(
                    pausedAtMillis = openStartWall,
                    resumedAtMillis = null,
                    durationSeconds = (openDurMs / 1000L).toInt().coerceAtLeast(0)
                )
            )
        }

        val totalPausedSec = finalizedPauses.sumOf { it.durationSeconds }
        val elapsedWallSec = if (state.segmentStartedWallMs > 0L) {
            ((nowWall - state.segmentStartedWallMs) / 1000L).toInt().coerceAtLeast(actualSeconds + totalPausedSec)
        } else {
            actualSeconds + totalPausedSec
        }
        val skipped = outcome == "skipped"
        val remainingEnd = if (outcome == "completed") 0 else (plannedSeconds - actualSeconds).coerceAtLeast(0)
        val activeSeg = state.activeSegment()

        return TimerSessionRecord(
            id = UUID.randomUUID().toString(),
            kind = state.mode.key,
            phase = activeSeg?.phase?.key ?: "timer",
            label = state.label,
            plannedDurationSeconds = plannedSeconds,
            actualDurationSeconds = actualSeconds,
            elapsedWallSeconds = elapsedWallSec,
            startedAtMillis = state.segmentStartedWallMs,
            endedAtMillis = nowWall,
            outcome = outcome,
            skipped = skipped,
            skippedAtSeconds = if (skipped) actualSeconds else null,
            remainingSecondsAtEnd = remainingEnd,
            pauseCount = finalizedPauses.size,
            totalPausedSeconds = totalPausedSec,
            pauses = finalizedPauses,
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
