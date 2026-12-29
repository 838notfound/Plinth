package com.plinth.clock.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.plinth.clock.R
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.databinding.DialogPomodoroNodeBinding
import com.plinth.clock.databinding.DialogTimerSettingsBinding
import com.plinth.clock.databinding.ItemPomodoroNodeBinding
import com.plinth.clock.databinding.PageTimerBinding
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.timer.PomodoroPhase
import com.plinth.clock.timer.PomodoroScheduleBuilder
import com.plinth.clock.timer.PomodoroSegment
import com.plinth.clock.timer.TimerAudioPlayer
import com.plinth.clock.timer.TimerEngine
import com.plinth.clock.timer.TimerMode
import com.plinth.clock.timer.TimerRuntimeSnapshot
import com.plinth.clock.timer.TimerSessionLogger
import com.plinth.clock.timer.TimerSettings
import com.plinth.clock.timer.TimerStatus
import com.plinth.clock.timer.TimerTimeFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class TimerPageController(
    private val context: Context,
    private val binding: PageTimerBinding
) {
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val inflater = LayoutInflater.from(context)

    private var accentColor: Int = ContextCompat.getColor(context, PlinthPrefs.getAccentOption(context).colorRes)
    private var selectedSetupMode: TimerMode = TimerMode.STANDARD
    private var stdHours: Int = 0
    private var stdMinutes: Int = 15
    private var stdSeconds: Int = 0
    private var pomoTotalMinutes: Int = 120
    private var currentSnapshot: TimerRuntimeSnapshot = TimerEngine.getSnapshot(context)

    init {
        pomoTotalMinutes = currentSnapshot.savedPomodoroTotalMinutes.coerceIn(
            PomodoroScheduleBuilder.MIN_TOTAL_MINUTES,
            PomodoroScheduleBuilder.MAX_TOTAL_MINUTES
        )
        setupListeners()
        applyAccent(accentColor)
        render(currentSnapshot, TimerEngine.currentRealtimeMs())
    }

    private fun setupListeners() {
        binding.tabTimerStandard.setOnClickListener {
            selectedSetupMode = TimerMode.STANDARD
            renderModeTabs()
            renderSetupPanels()
        }
        binding.tabTimerPomodoro.setOnClickListener {
            selectedSetupMode = TimerMode.POMODORO
            renderModeTabs()
            renderSetupPanels()
        }

        // Standard H:M:S steppers & direct tap input
        binding.btnStdHPlus.setOnClickListener { stdHours = (stdHours + 1).coerceIn(0, 99); renderStandardInputs() }
        binding.btnStdHMinus.setOnClickListener { stdHours = (stdHours - 1).coerceIn(0, 99); renderStandardInputs() }
        binding.btnStdMPlus.setOnClickListener {
            if (stdMinutes < 59) stdMinutes++ else { stdMinutes = 0; stdHours = (stdHours + 1).coerceAtMost(99) }
            renderStandardInputs()
        }
        binding.btnStdMMinus.setOnClickListener { stdMinutes = (stdMinutes - 1).coerceAtLeast(0); renderStandardInputs() }
        binding.btnStdSPlus.setOnClickListener {
            if (stdSeconds < 59) stdSeconds++ else { stdSeconds = 0; stdMinutes = (stdMinutes + 1).coerceAtMost(59) }
            renderStandardInputs()
        }
        binding.btnStdSMinus.setOnClickListener { stdSeconds = (stdSeconds - 1).coerceAtLeast(0); renderStandardInputs() }

        binding.textStdH.setOnClickListener { showNumberDialog(R.string.timer_unit_hours, stdHours, 0, 99) { stdHours = it; renderStandardInputs() } }
        binding.textStdM.setOnClickListener { showNumberDialog(R.string.timer_unit_minutes, stdMinutes, 0, 59) { stdMinutes = it; renderStandardInputs() } }
        binding.textStdS.setOnClickListener { showNumberDialog(R.string.timer_unit_seconds, stdSeconds, 0, 59) { stdSeconds = it; renderStandardInputs() } }

        binding.btnStdPreset5.setOnClickListener { setStandardPreset(0, 5, 0) }
        binding.btnStdPreset15.setOnClickListener { setStandardPreset(0, 15, 0) }
        binding.btnStdPreset30.setOnClickListener { setStandardPreset(0, 30, 0) }
        binding.btnStdPreset60.setOnClickListener { setStandardPreset(1, 0, 0) }

        binding.btnStdStart.setOnClickListener {
            val totalMs = (stdHours * 3600L + stdMinutes * 60L + stdSeconds) * 1000L
            if (totalMs <= 0L) {
                Toast.makeText(context, R.string.timer_duration_zero, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            TimerEngine.startStandardTimer(context, totalMs, label = "Timer", fromRemote = false)
        }

        // Pomodoro total time auto-divider
        binding.btnPomoTotalMinus.setOnClickListener { applyAutoDivideTotal(pomoTotalMinutes - 15) }
        binding.btnPomoTotalPlus.setOnClickListener { applyAutoDivideTotal(pomoTotalMinutes + 15) }
        binding.textPomoTotalValue.setOnClickListener {
            showNumberDialog(
                R.string.timer_pomo_total_dialog_title,
                pomoTotalMinutes,
                PomodoroScheduleBuilder.MIN_TOTAL_MINUTES,
                PomodoroScheduleBuilder.MAX_TOTAL_MINUTES
            ) { applyAutoDivideTotal(it) }
        }
        binding.btnPomoPreset30.setOnClickListener { applyAutoDivideTotal(30) }
        binding.btnPomoPreset60.setOnClickListener { applyAutoDivideTotal(60) }
        binding.btnPomoPreset90.setOnClickListener { applyAutoDivideTotal(90) }
        binding.btnPomoPreset120.setOnClickListener { applyAutoDivideTotal(120) }

        binding.btnTreeAddFocus.setOnClickListener { showNodeDialog(existing = null, index = -1, defaultPhase = PomodoroPhase.FOCUS) }
        binding.btnTreeAddBreak.setOnClickListener { showNodeDialog(existing = null, index = -1, defaultPhase = PomodoroPhase.BREAK) }

        binding.btnPomoStart.setOnClickListener {
            val tree = currentSnapshot.savedPomodoroTree.ifEmpty {
                PomodoroScheduleBuilder.buildFromTotalMinutes(pomoTotalMinutes)
            }
            TimerEngine.startPomodoro(context, segments = tree, totalMinutes = null, label = "", fromRemote = false)
        }

        // Active timer controls
        binding.btnTimerPlayPause.setOnClickListener {
            when (currentSnapshot.status) {
                TimerStatus.RUNNING -> TimerEngine.pause(context)
                TimerStatus.PAUSED -> TimerEngine.resume(context)
                TimerStatus.COMPLETED -> TimerEngine.reset(context)
                TimerStatus.IDLE -> Unit
            }
        }
        binding.btnTimerSkip.setOnClickListener {
            TimerEngine.skipCurrent(context)
        }
        binding.btnTimerReset.setOnClickListener {
            val isRunningOrPausedPomo = currentSnapshot.mode == TimerMode.POMODORO &&
                (currentSnapshot.status == TimerStatus.RUNNING || currentSnapshot.status == TimerStatus.PAUSED)
            if (isRunningOrPausedPomo) {
                AlertDialog.Builder(context)
                    .setTitle(R.string.timer_cancel_pomo_title)
                    .setMessage(R.string.timer_cancel_pomo_msg)
                    .setPositiveButton(R.string.timer_cancel_pomo_confirm) { _, _ ->
                        TimerEngine.reset(context)
                    }
                    .setNegativeButton(R.string.timer_cancel_pomo_keep, null)
                    .show()
            } else {
                TimerEngine.reset(context)
            }
        }

        binding.btnTimerDismiss.setOnClickListener {
            TimerEngine.reset(context)
        }

        // Header actions
        binding.btnTimerSettings.setOnClickListener { showTimerSettingsDialog() }
        binding.btnTimerExport.setOnClickListener { exportSessionsJson() }
    }

    fun applyAccent(color: Int) {
        accentColor = color
        (binding.btnStdStart.background.mutate() as? GradientDrawable)?.setColor(color)
        (binding.btnPomoStart.background.mutate() as? GradientDrawable)?.setColor(color)
        (binding.btnTimerDismiss.background.mutate() as? GradientDrawable)?.setColor(color)
        binding.textPomoFormulaPreview.setTextColor(color)
        binding.btnTreeAddFocus.setTextColor(color)
        binding.btnTimerPlayPause.imageTintList = ColorStateList.valueOf(color)
        val strokePx = (1 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        (binding.btnTimerPlayPause.background.mutate() as? GradientDrawable)?.setStroke(strokePx, color)
        (binding.textTimerCurrentClock.background.mutate() as? GradientDrawable)?.setStroke(strokePx, color)
        binding.progressTimerBar.progressTintList = ColorStateList.valueOf(color)
        binding.progressTimerBar.progressBackgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(context, R.color.plinth_divider_subtle))
        renderModeTabs()
        renderSetupTree(currentSnapshot.savedPomodoroTree)
        renderActiveTree(currentSnapshot)
    }

    fun applyCornerRadius(radiusPx: Float) {
        val views = arrayOf(
            binding.textTimerCurrentClock,
            binding.btnStdPreset5,
            binding.btnStdPreset15,
            binding.btnStdPreset30,
            binding.btnStdPreset60,
            binding.btnStdStart,
            binding.btnPomoTotalMinus,
            binding.btnPomoTotalPlus,
            binding.btnPomoPreset30,
            binding.btnPomoPreset60,
            binding.btnPomoPreset90,
            binding.btnPomoPreset120,
            binding.btnPomoStart,
            binding.btnTimerPlayPause,
            binding.btnTimerDismiss
        )
        for (v in views) {
            CornerStyleHelper.apply(v, radiusPx)
        }
    }

    fun render(snap: TimerRuntimeSnapshot, nowRealtimeMs: Long) {
        currentSnapshot = snap
        val isActive = snap.status != TimerStatus.IDLE
        if (isActive) {
            selectedSetupMode = snap.mode
        }
        binding.timerModeTabsContainer.visibility = if (isActive) View.GONE else View.VISIBLE
        renderModeTabs()
        renderStandardInputs()
        renderSetupPanels()
        renderSmallClock(isActive)

        if (!isActive) {
            pomoTotalMinutes = snap.savedPomodoroTotalMinutes.coerceIn(
                PomodoroScheduleBuilder.MIN_TOTAL_MINUTES,
                PomodoroScheduleBuilder.MAX_TOTAL_MINUTES
            )
            binding.textPomoTotalValue.text = TimerTimeFormatter.formatDurationMinutes(pomoTotalMinutes)
            binding.textPomoFormulaPreview.text = TimerTimeFormatter.formatPomodoroFormula(snap.savedPomodoroTree)
            renderSetupTree(snap.savedPomodoroTree)
            return
        }

        // Active / paused / completed display
        val isPomodoro = snap.mode == TimerMode.POMODORO && snap.activeTree.isNotEmpty()
        binding.panelActiveTree.visibility = if (isPomodoro) View.VISIBLE else View.GONE
        binding.dividerActiveTree.visibility = if (isPomodoro) View.VISIBLE else View.GONE
        val isRinging = snap.status == TimerStatus.COMPLETED && snap.isRinging
        binding.panelTimerControlsRow.visibility = if (isRinging) View.GONE else View.VISIBLE
        binding.btnTimerDismiss.visibility = if (isRinging) View.VISIBLE else View.GONE
        binding.btnTimerSkip.visibility = if (snap.status == TimerStatus.COMPLETED) View.INVISIBLE else View.VISIBLE

        val mutedColor = ContextCompat.getColor(context, R.color.plinth_text_muted)
        when {
            isRinging -> {
                binding.textTimerPhaseBadge.setText(R.string.timer_badge_ringing)
                binding.textTimerPhaseBadge.setTextColor(accentColor)
            }
            snap.status == TimerStatus.COMPLETED -> {
                binding.textTimerPhaseBadge.setText(R.string.timer_badge_complete)
                binding.textTimerPhaseBadge.setTextColor(accentColor)
                binding.btnTimerPlayPause.setImageResource(R.drawable.ic_stop)
                binding.btnTimerPlayPause.contentDescription = context.getString(R.string.timer_reset)
            }
            isPomodoro -> {
                val seg = snap.activeSegment()
                val phaseStr = context.getString(
                    if (seg?.phase == PomodoroPhase.BREAK) R.string.timer_phase_break else R.string.timer_phase_focus
                )
                binding.textTimerPhaseBadge.text = context.getString(
                    R.string.timer_badge_pomo_fmt,
                    phaseStr,
                    snap.activeSegmentIndex + 1,
                    snap.activeTree.size
                )
                binding.textTimerPhaseBadge.setTextColor(
                    if (seg?.phase == PomodoroPhase.BREAK) mutedColor else accentColor
                )
                syncPlayPauseIcon(snap.status)
            }
            else -> {
                binding.textTimerPhaseBadge.setText(R.string.timer_badge_standard)
                binding.textTimerPhaseBadge.setTextColor(accentColor)
                syncPlayPauseIcon(snap.status)
            }
        }

        binding.textTimerActiveLabel.text = snap.label.ifBlank {
            if (snap.status == TimerStatus.COMPLETED) snap.lastCompletedLabel else ""
        }
        binding.textActiveFormula.text = TimerTimeFormatter.formatPomodoroFormula(snap.activeTree)
        updateTickOnly(snap, nowRealtimeMs)
        renderActiveTree(snap)
    }

    fun updateTickOnly(snap: TimerRuntimeSnapshot, nowRealtimeMs: Long) {
        currentSnapshot = snap
        val isActive = snap.status != TimerStatus.IDLE
        renderSmallClock(isActive)
        if (!isActive) return
        val remaining = snap.computeRemainingMillis(nowRealtimeMs)
        binding.textTimerCountdown.text = TimerTimeFormatter.formatCountdownMillis(remaining)
        val prog = (snap.computeProgressFraction(nowRealtimeMs) * 1000f).toInt().coerceIn(0, 1000)
        binding.progressTimerBar.progress = if (snap.status == TimerStatus.COMPLETED) 1000 else prog
    }

    private fun syncPlayPauseIcon(status: TimerStatus) {
        if (status == TimerStatus.RUNNING) {
            binding.btnTimerPlayPause.setImageResource(R.drawable.ic_pause)
            binding.btnTimerPlayPause.contentDescription = context.getString(R.string.timer_pause)
        } else {
            binding.btnTimerPlayPause.setImageResource(R.drawable.ic_play_arrow)
            binding.btnTimerPlayPause.contentDescription = context.getString(R.string.timer_resume)
        }
    }

    fun updateCurrentClock() {
        renderSmallClock(currentSnapshot.status != TimerStatus.IDLE)
    }

    private fun renderSmallClock(show: Boolean) {
        if (!show) {
            binding.textTimerCurrentClock.visibility = View.GONE
            return
        }
        val use24h = PlinthPrefs.use24Hour(context)
        val pattern = if (use24h) "HH:mm" else "h:mm a"
        binding.textTimerCurrentClock.text = SimpleDateFormat(pattern, Locale.getDefault()).format(Date())
        binding.textTimerCurrentClock.visibility = View.VISIBLE
    }

    private fun renderModeTabs() {
        val isStd = selectedSetupMode == TimerMode.STANDARD
        val muted = ContextCompat.getColor(context, R.color.plinth_text_muted)
        binding.textTabStandard.setTextColor(if (isStd) accentColor else muted)
        binding.indicatorTabStandard.setBackgroundColor(if (isStd) accentColor else android.graphics.Color.TRANSPARENT)
        binding.textTabPomodoro.setTextColor(if (!isStd) accentColor else muted)
        binding.indicatorTabPomodoro.setBackgroundColor(if (!isStd) accentColor else android.graphics.Color.TRANSPARENT)
    }

    private fun renderSetupPanels() {
        val isActive = currentSnapshot.status != TimerStatus.IDLE
        binding.panelTimerActive.visibility = if (isActive) View.VISIBLE else View.GONE
        binding.panelSetupStandard.visibility = if (!isActive && selectedSetupMode == TimerMode.STANDARD) View.VISIBLE else View.GONE
        binding.panelSetupPomodoro.visibility = if (!isActive && selectedSetupMode == TimerMode.POMODORO) View.VISIBLE else View.GONE
    }

    private fun setStandardPreset(h: Int, m: Int, s: Int) {
        stdHours = h
        stdMinutes = m
        stdSeconds = s
        renderStandardInputs()
    }

    private fun renderStandardInputs() {
        binding.textStdH.text = String.format(Locale.US, "%02d", stdHours)
        binding.textStdM.text = String.format(Locale.US, "%02d", stdMinutes)
        binding.textStdS.text = String.format(Locale.US, "%02d", stdSeconds)
    }

    private fun applyAutoDivideTotal(rawMinutes: Int) {
        val clamped = rawMinutes.coerceIn(
            PomodoroScheduleBuilder.MIN_TOTAL_MINUTES,
            PomodoroScheduleBuilder.MAX_TOTAL_MINUTES
        )
        pomoTotalMinutes = clamped
        val generated = PomodoroScheduleBuilder.buildFromTotalMinutes(clamped)
        TimerEngine.savePomodoroTree(context, generated)
    }

    private fun renderSetupTree(tree: List<PomodoroSegment>) {
        val container = binding.listPomodoroTree
        container.removeAllViews()
        val mutedColor = ContextCompat.getColor(context, R.color.plinth_text_muted)
        tree.forEachIndexed { idx, seg ->
            val row = ItemPomodoroNodeBinding.inflate(inflater, container, false)
            row.viewNodeBar.setBackgroundColor(if (seg.phase == PomodoroPhase.FOCUS) accentColor else mutedColor)
            row.textNodeLabel.text = seg.label
            row.textNodeDuration.text = TimerTimeFormatter.formatDurationMinutes(seg.durationMinutes)
            row.btnNodeDelete.visibility = if (tree.size > 1) View.VISIBLE else View.INVISIBLE
            row.root.setOnClickListener {
                showNodeDialog(existing = seg, index = idx, defaultPhase = seg.phase)
            }
            row.btnNodeDelete.setOnClickListener {
                if (tree.size <= 1) return@setOnClickListener
                val updated = tree.toMutableList().apply { removeAt(idx) }
                TimerEngine.savePomodoroTree(context, updated)
            }
            container.addView(row.root)
        }
    }

    private fun renderActiveTree(snap: TimerRuntimeSnapshot) {
        val container = binding.listActiveTree
        container.removeAllViews()
        if (snap.mode != TimerMode.POMODORO || snap.activeTree.isEmpty()) return
        val mutedColor = ContextCompat.getColor(context, R.color.plinth_text_muted)
        val primaryColor = ContextCompat.getColor(context, R.color.plinth_text_primary)
        val disabledColor = ContextCompat.getColor(context, R.color.plinth_text_disabled)
        snap.activeTree.forEachIndexed { idx, seg ->
            val row = ItemPomodoroNodeBinding.inflate(inflater, container, false)
            row.btnNodeDelete.visibility = View.GONE
            val isCompleted = snap.status == TimerStatus.COMPLETED || idx < snap.activeSegmentIndex
            val isCurrent = snap.status != TimerStatus.COMPLETED && idx == snap.activeSegmentIndex
            row.textNodeLabel.text = seg.label
            row.textNodeDuration.text = TimerTimeFormatter.formatDurationMinutes(seg.durationMinutes)
            when {
                isCurrent -> {
                    row.viewNodeBar.setBackgroundColor(if (seg.phase == PomodoroPhase.FOCUS) accentColor else mutedColor)
                    row.textNodeLabel.setTextColor(primaryColor)
                    row.textNodeDuration.setTextColor(accentColor)
                    row.root.setBackgroundColor(ContextCompat.getColor(context, R.color.plinth_surface_toolbar))
                }
                isCompleted -> {
                    row.viewNodeBar.setBackgroundColor(disabledColor)
                    row.textNodeLabel.setTextColor(disabledColor)
                    row.textNodeDuration.setTextColor(disabledColor)
                    row.textNodeLabel.paintFlags = row.textNodeLabel.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                }
                else -> {
                    row.viewNodeBar.setBackgroundColor(if (seg.phase == PomodoroPhase.FOCUS) mutedColor else disabledColor)
                    row.textNodeLabel.setTextColor(mutedColor)
                    row.textNodeDuration.setTextColor(mutedColor)
                }
            }
            container.addView(row.root)
        }
    }

    private fun showNumberDialog(titleRes: Int, initial: Int, min: Int, max: Int, onPicked: (Int) -> Unit) {
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial.toString())
            setSelection(text.length)
        }
        val marginPx = (24 * context.resources.displayMetrics.density).toInt()
        val wrap = FrameLayout(context).apply {
            setPadding(marginPx, marginPx / 2, marginPx, 0)
            addView(input)
        }
        AlertDialog.Builder(context)
            .setTitle(titleRes)
            .setView(wrap)
            .setPositiveButton(R.string.action_ok) { _, _ ->
                val v = input.text?.toString()?.trim()?.toIntOrNull() ?: return@setPositiveButton
                onPicked(v.coerceIn(min, max))
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showNodeDialog(existing: PomodoroSegment?, index: Int, defaultPhase: PomodoroPhase) {
        val b = DialogPomodoroNodeBinding.inflate(inflater)
        val phase = existing?.phase ?: defaultPhase
        if (phase == PomodoroPhase.BREAK) b.radioPhaseBreak.isChecked = true else b.radioPhaseFocus.isChecked = true
        b.editNodeLabel.setText(existing?.label ?: if (phase == PomodoroPhase.BREAK) "Break" else "Focus")
        b.editNodeMinutes.setText((existing?.durationMinutes ?: if (phase == PomodoroPhase.BREAK) 5 else 25).toString())

        AlertDialog.Builder(context)
            .setTitle(if (existing != null) R.string.timer_node_edit_title else R.string.timer_node_add_title)
            .setView(b.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val pickedPhase = if (b.radioPhaseBreak.isChecked) PomodoroPhase.BREAK else PomodoroPhase.FOCUS
                val mins = (b.editNodeMinutes.text?.toString()?.trim()?.toIntOrNull() ?: 25).coerceIn(1, 240)
                val defaultLbl = if (pickedPhase == PomodoroPhase.BREAK) "Break" else "Focus"
                val lbl = b.editNodeLabel.text?.toString()?.trim()?.ifBlank { defaultLbl } ?: defaultLbl
                val node = PomodoroSegment(
                    id = existing?.id ?: "seg_${UUID.randomUUID().toString().take(8)}",
                    phase = pickedPhase,
                    durationMinutes = mins,
                    label = lbl
                )
                val updated = currentSnapshot.savedPomodoroTree.toMutableList()
                if (existing != null && index in updated.indices) {
                    updated[index] = node
                } else {
                    updated.add(node)
                }
                TimerEngine.savePomodoroTree(context, updated)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showTimerSettingsDialog() {
        val b = DialogTimerSettingsBinding.inflate(inflater)
        var settings = TimerEngine.getSnapshot(context).settings

        fun renderSoundLabels() {
            b.btnSetTimerSound.text = TimerAudioPlayer.resolveSoundTitle(context, settings.timerSoundUri)
            b.btnSetPomoTransitionSound.text = TimerAudioPlayer.resolveSoundTitle(context, settings.pomodoroTransitionSoundUri)
            b.btnSetPomoCompleteSound.text = TimerAudioPlayer.resolveSoundTitle(context, settings.pomodoroCompleteSoundUri)
            b.textSetTimerVolLabel.text = context.getString(R.string.timer_set_std_vol, settings.timerVolumePercent)
            b.textSetPomoVolLabel.text = context.getString(R.string.timer_set_pomo_vol, settings.pomodoroVolumePercent)
        }

        b.seekSetTimerVol.progress = (settings.timerVolumePercent - 5).coerceIn(0, 95)
        b.seekSetPomoVol.progress = (settings.pomodoroVolumePercent - 5).coerceIn(0, 95)
        b.switchPomoAutoBreaks.isChecked = settings.autoStartPomodoroBreaks
        b.switchTimerAutoSwitch.isChecked = settings.autoSwitchOnRemoteStart
        b.switchTimerPauseAlarm.isChecked = settings.pauseOnAlarm
        renderSoundLabels()

        b.seekSetTimerVol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                settings = settings.copy(timerVolumePercent = (progress + 5).coerceIn(5, 100))
                b.textSetTimerVolLabel.text = context.getString(R.string.timer_set_std_vol, settings.timerVolumePercent)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        b.seekSetPomoVol.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                settings = settings.copy(pomodoroVolumePercent = (progress + 5).coerceIn(5, 100))
                b.textSetPomoVolLabel.text = context.getString(R.string.timer_set_pomo_vol, settings.pomodoroVolumePercent)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        b.btnSetTimerSound.setOnClickListener {
            showSoundPicker(TimerSettings.BUILTIN_TIMER_CHIME, settings.timerVolumePercent) { picked ->
                settings = settings.copy(timerSoundUri = picked)
                renderSoundLabels()
            }
        }
        b.btnSetPomoTransitionSound.setOnClickListener {
            showSoundPicker(TimerSettings.BUILTIN_POMODORO_TRANSITION, settings.pomodoroVolumePercent) { picked ->
                settings = settings.copy(pomodoroTransitionSoundUri = picked)
                renderSoundLabels()
            }
        }
        b.btnSetPomoCompleteSound.setOnClickListener {
            showSoundPicker(TimerSettings.BUILTIN_POMODORO_COMPLETE, settings.pomodoroVolumePercent) { picked ->
                settings = settings.copy(pomodoroCompleteSoundUri = picked)
                renderSoundLabels()
            }
        }

        AlertDialog.Builder(context)
            .setTitle(R.string.timer_settings_title)
            .setView(b.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                settings = settings.copy(
                    autoStartPomodoroBreaks = b.switchPomoAutoBreaks.isChecked,
                    autoSwitchOnRemoteStart = b.switchTimerAutoSwitch.isChecked,
                    pauseOnAlarm = b.switchTimerPauseAlarm.isChecked
                )
                TimerEngine.updateSettings(context, settings)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showSoundPicker(defaultBuiltin: String, previewVolume: Int, onPicked: (String) -> Unit) {
        Toast.makeText(context, R.string.timer_sound_loading, Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val available = StorageAudioHelper.listAvailableSounds(context)
            val entries = ArrayList<Pair<String, String>>()
            entries.add(context.getString(R.string.timer_sound_builtin_pomo_transition) to TimerSettings.BUILTIN_POMODORO_TRANSITION)
            entries.add(context.getString(R.string.timer_sound_builtin_pomo_complete) to TimerSettings.BUILTIN_POMODORO_COMPLETE)
            entries.add(context.getString(R.string.timer_sound_builtin_timer) to TimerSettings.BUILTIN_TIMER_CHIME)
            entries.add(context.getString(R.string.alarm_sound_silent) to TimerSettings.SOUND_SILENT)
            available.uploadedFiles.forEach { opt -> opt.uri?.let { entries.add(opt.title to it) } }
            available.systemTones.take(25).forEach { opt -> opt.uri?.let { entries.add(opt.title to it) } }

            binding.root.post {
                val labels = entries.map { it.first }.toTypedArray()
                AlertDialog.Builder(context)
                    .setTitle(R.string.timer_sound_pick_title)
                    .setItems(labels) { _, which ->
                        val spec = entries[which].second
                        TimerAudioPlayer.playSound(context, spec, previewVolume)
                        onPicked(spec)
                    }
                    .setNeutralButton(R.string.timer_reset) { _, _ ->
                        onPicked(defaultBuiltin)
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        }
    }

    private fun exportSessionsJson() {
        ioExecutor.execute {
            val res = TimerSessionLogger.exportToDeviceFile(context)
            binding.root.post {
                res.onSuccess { file ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.timer_export_saved, file.absolutePath),
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure { err ->
                    Toast.makeText(
                        context,
                        context.getString(R.string.timer_export_failed, err.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
