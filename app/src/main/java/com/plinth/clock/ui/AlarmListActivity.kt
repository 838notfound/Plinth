package com.plinth.clock.ui

import android.app.Activity
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmRepository
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.databinding.ActivityAlarmListBinding
import com.plinth.clock.databinding.DialogAlarmEditBinding
import com.plinth.clock.databinding.DialogAlarmSkipBinding
import com.plinth.clock.prefs.AccentOption
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.server.AlarmWebServer
import com.plinth.clock.server.AlarmWebServerState
import com.plinth.clock.server.SettingsApiCodec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors

class AlarmListActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAlarmListBinding
    private lateinit var repository: AlarmRepository
    private lateinit var adapter: AlarmAdapter
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private var currentAccent: AccentOption = AccentOption.TEAL

    private var pendingRingtoneCallback: ((String?) -> Unit)? = null
    private var pendingBrowseCallback: ((String?) -> Unit)? = null

    private val alarmsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshList()
        }
    }

    private val settingsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (PlinthPrefs.getAccentOption(this@AlarmListActivity) != currentAccent) {
                recreate()
            } else {
                refreshList()
            }
        }
    }

    private val storagePermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val cb = pendingBrowseCallback
            pendingBrowseCallback = null
            if (cb != null && StorageAudioHelper.hasStoragePermission(this)) {
                openInternalAudioPicker(cb)
            }
        }

    private val importAudioLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val cb = pendingRingtoneCallback
            pendingRingtoneCallback = null
            if (uri == null || cb == null) return@registerForActivityResult
            ioExecutor.execute {
                val res = StorageAudioHelper.saveUploadedFromUri(this, uri)
                runOnUiThread {
                    res.onSuccess { saved ->
                        Toast.makeText(
                            this,
                            getString(R.string.alarm_sound_saved, saved.title),
                            Toast.LENGTH_SHORT
                        ).show()
                        cb(saved.uri)
                    }.onFailure { err ->
                        Toast.makeText(
                            this,
                            getString(R.string.alarm_sound_save_failed, err.message ?: "Error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

    private val ringtoneLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                val data = result.data
                val pickedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                }
                val defaultAlarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                val resolvedUri = when {
                    pickedUri == null -> "" // Explicit Silent
                    pickedUri == defaultAlarmUri -> null // Default system alarm
                    else -> pickedUri.toString()
                }
                pendingRingtoneCallback?.invoke(resolvedUri)
            }
            pendingRingtoneCallback = null
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        currentAccent = PlinthPrefs.getAccentOption(this)
        setTheme(currentAccent.appThemeRes)
        super.onCreate(savedInstanceState)

        binding = ActivityAlarmListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = AlarmRepository(this)

        binding.toolbar.setNavigationOnClickListener { finish() }

        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        binding.fabAddAlarm.backgroundTintList = ColorStateList.valueOf(accentColor)

        adapter = AlarmAdapter(
            context = this,
            onToggleEnabled = { alarm, enabled ->
                val updated = repository.setEnabled(alarm.id, enabled)
                if (updated != null) {
                    AlarmScheduler.scheduleAlarm(this, updated)
                }
                binding.recyclerAlarms.post { refreshList() }
            },
            onEditAlarm = { alarm ->
                showAlarmEditorDialog(alarm)
            },
            onSkipAlarm = { alarm ->
                showSkipDatesDialog(alarm, alarm.skippedDates) { updatedSkips ->
                    val saved = repository.setSkippedDates(alarm.id, updatedSkips)
                    if (saved != null) {
                        AlarmScheduler.scheduleAlarm(this, saved)
                    }
                    refreshList()
                }
            },
            onDeleteAlarm = { alarm ->
                confirmDeleteAlarm(alarm)
            }
        )

        binding.recyclerAlarms.layoutManager = LinearLayoutManager(this)
        binding.recyclerAlarms.adapter = adapter

        binding.fabAddAlarm.setOnClickListener {
            showNewAlarmFlow()
        }

        refreshList()
    }

    override fun onStart() {
        super.onStart()
        val alarmsFilter = IntentFilter(AlarmWebServer.ACTION_ALARMS_CHANGED)
        val settingsFilter = IntentFilter(SettingsApiCodec.ACTION_SETTINGS_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(alarmsChangedReceiver, alarmsFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(settingsChangedReceiver, settingsFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(alarmsChangedReceiver, alarmsFilter)
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(settingsChangedReceiver, settingsFilter)
        }
    }

    override fun onResume() {
        super.onResume()
        val url = AlarmWebServerState.getPrimaryUrl()
        binding.toolbar.subtitle = if (url != null) getString(R.string.alarms_web_subtitle, url) else null
        refreshList()
        val pending = pendingBrowseCallback
        if (pending != null && StorageAudioHelper.hasStoragePermission(this)) {
            pendingBrowseCallback = null
            openInternalAudioPicker(pending)
        }
    }

    override fun onStop() {
        super.onStop()
        try {
            unregisterReceiver(alarmsChangedReceiver)
        } catch (_: IllegalArgumentException) {
        }
        try {
            unregisterReceiver(settingsChangedReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun refreshList() {
        adapter.updateCornerRadius(CornerStyleHelper.radiusPx(this))
        val alarms = repository.getAll()
        adapter.submitList(alarms)
        binding.emptyAlarmsView.visibility = if (alarms.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerAlarms.visibility = if (alarms.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showNewAlarmFlow() {
        val use24h = PlinthPrefs.use24Hour(this)
        val defaultHour = 7
        val defaultMinute = 0
        TimePickerDialog(
            this,
            { _, hourOfDay, minute ->
                val draft = AlarmItem(
                    id = 0,
                    hour = hourOfDay,
                    minute = minute,
                    enabled = true,
                    daysMask = 0,
                    label = "",
                    ringtoneUri = null,
                    vibrate = true,
                    snoozeMinutes = PlinthPrefs.getDefaultSnoozeMinutes(this),
                    volumeRamp = PlinthPrefs.isDefaultVolumeRamp(this)
                )
                showAlarmEditorDialog(draft)
            },
            defaultHour,
            defaultMinute,
            use24h
        ).show()
    }

    private fun showAlarmEditorDialog(initialAlarm: AlarmItem) {
        val dialogBinding = DialogAlarmEditBinding.inflate(layoutInflater)
        val use24h = PlinthPrefs.use24Hour(this)
        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val darkInk = ContextCompat.getColor(this, R.color.plinth_fab_icon_tint)
        val secondaryText = ContextCompat.getColor(this, R.color.plinth_text_secondary)
        val windowBgColor = ContextCompat.getColor(this, R.color.plinth_surface_window)

        var editHour = initialAlarm.hour
        var editMinute = initialAlarm.minute
        var editDaysMask = initialAlarm.daysMask
        var editRingtoneUri = initialAlarm.ringtoneUri
        var editSnoozeMins = initialAlarm.snoozeMinutes
        var editSkippedDates = AlarmTimeCalculator.pruneExpiredSkippedDates(
            initialAlarm.skippedDates,
            System.currentTimeMillis()
        )

        fun updateTimeLabel() {
            dialogBinding.textEditTime.text = AlarmTimeCalculator.formatTime(editHour, editMinute, use24h)
        }

        fun updateRingtoneLabel() {
            dialogBinding.textEditRingtone.text = resolveRingtoneTitle(editRingtoneUri)
        }

        fun updateSnoozeLabel() {
            dialogBinding.textEditSnoozeValue.text = getString(R.string.alarm_snooze_minutes_fmt, editSnoozeMins)
        }

        fun updateSkipLabel() {
            val summary = AlarmTimeCalculator.formatSkippedDatesSummary(editSkippedDates)
            if (summary.isNotEmpty()) {
                dialogBinding.textEditSkipValue.text = summary
                dialogBinding.textEditSkipValue.setTextColor(accentColor)
            } else {
                dialogBinding.textEditSkipValue.setText(R.string.alarm_skip_none)
                dialogBinding.textEditSkipValue.setTextColor(secondaryText)
            }
        }

        val dayViews = listOf(
            dialogBinding.dayMon to AlarmItem.DAY_MON,
            dialogBinding.dayTue to AlarmItem.DAY_TUE,
            dialogBinding.dayWed to AlarmItem.DAY_WED,
            dialogBinding.dayThu to AlarmItem.DAY_THU,
            dialogBinding.dayFri to AlarmItem.DAY_FRI,
            dialogBinding.daySat to AlarmItem.DAY_SAT,
            dialogBinding.daySun to AlarmItem.DAY_SUN
        )

        fun updateDayToggleStyle(view: TextView, selected: Boolean) {
            val bg = view.background.mutate() as GradientDrawable
            if (selected) {
                bg.setColor(accentColor)
                view.setTextColor(darkInk)
            } else {
                bg.setColor(windowBgColor)
                view.setTextColor(secondaryText)
            }
        }

        val dayRadiusPx = CornerStyleHelper.radiusPx(this)
        for ((view, bit) in dayViews) {
            CornerStyleHelper.apply(view, dayRadiusPx)
            updateDayToggleStyle(view, (editDaysMask and bit) != 0)
            view.setOnClickListener {
                editDaysMask = editDaysMask xor bit
                updateDayToggleStyle(view, (editDaysMask and bit) != 0)
            }
        }

        dialogBinding.editAlarmLabel.setText(initialAlarm.label)
        dialogBinding.switchEditVibrate.isChecked = initialAlarm.vibrate
        dialogBinding.switchEditRamp.isChecked = initialAlarm.volumeRamp
        updateTimeLabel()
        updateRingtoneLabel()
        updateSnoozeLabel()
        updateSkipLabel()

        dialogBinding.rowEditTime.setOnClickListener {
            TimePickerDialog(
                this,
                { _, hourOfDay, minute ->
                    editHour = hourOfDay
                    editMinute = minute
                    updateTimeLabel()
                },
                editHour,
                editMinute,
                use24h
            ).show()
        }

        dialogBinding.rowEditRingtone.setOnClickListener {
            showAlarmSoundSourceChooser(editRingtoneUri) { newUri ->
                editRingtoneUri = newUri
                updateRingtoneLabel()
            }
        }

        dialogBinding.rowEditSnooze.setOnClickListener {
            val options = intArrayOf(5, 9, 10, 15, 20, 30)
            val labels = options.map { getString(R.string.alarm_snooze_minutes_fmt, it) }.toTypedArray()
            val checkedIdx = options.indexOf(editSnoozeMins).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle(R.string.alarm_field_snooze)
                .setSingleChoiceItems(labels, checkedIdx) { dlg, which ->
                    editSnoozeMins = options[which]
                    updateSnoozeLabel()
                    dlg.dismiss()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
        }

        dialogBinding.rowEditSkipDates.setOnClickListener {
            val draftPreview = initialAlarm.copy(
                hour = editHour,
                minute = editMinute,
                daysMask = editDaysMask,
                skippedDates = editSkippedDates
            )
            showSkipDatesDialog(draftPreview, editSkippedDates) { updatedSkips ->
                editSkippedDates = updatedSkips
                updateSkipLabel()
            }
        }

        val isNew = initialAlarm.id <= 0
        val titleRes = if (isNew) R.string.alarm_edit_title_new else R.string.alarm_edit_title_edit

        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val updated = initialAlarm.copy(
                    hour = editHour,
                    minute = editMinute,
                    enabled = true,
                    daysMask = editDaysMask,
                    label = dialogBinding.editAlarmLabel.text?.toString()?.trim().orEmpty(),
                    ringtoneUri = editRingtoneUri,
                    vibrate = dialogBinding.switchEditVibrate.isChecked,
                    snoozeMinutes = editSnoozeMins,
                    volumeRamp = dialogBinding.switchEditRamp.isChecked,
                    skippedDates = editSkippedDates
                )
                val saved = repository.save(updated)
                AlarmScheduler.scheduleAlarm(this, saved)
                refreshList()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showSkipDatesDialog(
        alarmPreview: AlarmItem,
        initialSkipped: Set<String>,
        onConfirmed: (Set<String>) -> Unit
    ) {
        val skipBinding = DialogAlarmSkipBinding.inflate(layoutInflater)
        val nowMs = System.currentTimeMillis()
        val todayKey = AlarmTimeCalculator.formatDateKey(nowMs)
        val selectedDates = AlarmTimeCalculator.pruneExpiredSkippedDates(initialSkipped, nowMs).toSortedSet()

        val accentColor = ContextCompat.getColor(this, currentAccent.colorRes)
        val darkInk = ContextCompat.getColor(this, R.color.plinth_fab_icon_tint)
        val primaryText = ContextCompat.getColor(this, R.color.plinth_text_primary)
        val secondaryText = ContextCompat.getColor(this, R.color.plinth_text_secondary)
        val disabledText = ContextCompat.getColor(this, R.color.plinth_text_disabled)
        val cornerRadiusPx = CornerStyleHelper.radiusPx(this)
        val strokePx = (1f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val cellHeightPx = (36f * resources.displayMetrics.density).toInt()
        val cellMarginPx = (2f * resources.displayMetrics.density).toInt()
        val dotSizePx = (4f * resources.displayMetrics.density).toInt().coerceAtLeast(3)

        val displayMonth = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val monthTitleFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        val effectiveMask = alarmPreview.daysMask and AlarmItem.ALL_DAYS
        val oneShotNextKey = if (effectiveMask == 0) {
            AlarmTimeCalculator.formatDateKey(
                AlarmTimeCalculator.nextTriggerTimeMillis(alarmPreview.copy(skippedDates = emptySet()), nowMs)
            )
        } else {
            null
        }

        fun updateSummary() {
            val summary = AlarmTimeCalculator.formatSkippedDatesSummary(selectedDates, nowMs)
            if (selectedDates.isEmpty() || summary.isEmpty()) {
                skipBinding.textSkipSummary.setText(R.string.alarm_skip_summary_empty)
                skipBinding.textSkipSummary.setTextColor(secondaryText)
            } else {
                skipBinding.textSkipSummary.text = getString(
                    R.string.alarm_skip_summary_count,
                    selectedDates.size,
                    summary
                )
                skipBinding.textSkipSummary.setTextColor(accentColor)
            }
        }

        fun renderMonth() {
            skipBinding.textSkipMonthTitle.text = monthTitleFmt.format(displayMonth.time).uppercase(Locale.getDefault())
            skipBinding.containerSkipCalendarGrid.removeAllViews()

            val firstDayOfWeek = displayMonth.get(Calendar.DAY_OF_WEEK)
            val leadingBlanks = (firstDayOfWeek - Calendar.MONDAY + 7) % 7
            val daysInMonth = displayMonth.getActualMaximum(Calendar.DAY_OF_MONTH)
            val totalSlots = leadingBlanks + daysInMonth
            val rows = ((totalSlots + 6) / 7).coerceAtLeast(5)

            for (r in 0 until rows) {
                val rowLayout = LinearLayout(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    orientation = LinearLayout.HORIZONTAL
                }

                for (c in 0 until 7) {
                    val slotIndex = r * 7 + c
                    val dayNum = slotIndex - leadingBlanks + 1
                    val cell = FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, cellHeightPx, 1f).apply {
                            setMargins(cellMarginPx, cellMarginPx, cellMarginPx, cellMarginPx)
                        }
                    }

                    if (dayNum in 1..daysInMonth) {
                        val dayCal = (displayMonth.clone() as Calendar).apply {
                            set(Calendar.DAY_OF_MONTH, dayNum)
                        }
                        val dateKey = AlarmTimeCalculator.formatDateKey(dayCal)
                        val isPast = dateKey < todayKey
                        val isToday = dateKey == todayKey
                        val isSkipped = dateKey in selectedDates
                        val dayBit = AlarmTimeCalculator.calendarDayToBit(dayCal.get(Calendar.DAY_OF_WEEK))
                        val isScheduledDay = !isPast && if (effectiveMask != 0) {
                            (effectiveMask and dayBit) != 0
                        } else {
                            dateKey == oneShotNextKey
                        }

                        val bg = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = cornerRadiusPx
                            when {
                                isSkipped -> setColor(accentColor)
                                isToday -> {
                                    setColor(android.graphics.Color.TRANSPARENT)
                                    setStroke(strokePx, accentColor)
                                }
                                else -> setColor(android.graphics.Color.TRANSPARENT)
                            }
                        }
                        cell.background = bg

                        val dayLabel = TextView(this).apply {
                            layoutParams = FrameLayout.LayoutParams(
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                FrameLayout.LayoutParams.WRAP_CONTENT,
                                Gravity.CENTER
                            )
                            text = dayNum.toString()
                            textSize = 13f
                            setTextColor(
                                when {
                                    isSkipped -> darkInk
                                    isPast -> disabledText
                                    isScheduledDay -> primaryText
                                    else -> secondaryText
                                }
                            )
                        }
                        cell.addView(dayLabel)

                        if (isScheduledDay) {
                            val dot = View(this).apply {
                                layoutParams = FrameLayout.LayoutParams(
                                    dotSizePx,
                                    dotSizePx,
                                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                                ).apply {
                                    bottomMargin = (4f * resources.displayMetrics.density).toInt()
                                }
                                background = GradientDrawable().apply {
                                    shape = GradientDrawable.OVAL
                                    setColor(if (isSkipped) darkInk else accentColor)
                                }
                            }
                            cell.addView(dot)
                        }

                        if (!isPast) {
                            cell.isClickable = true
                            cell.isFocusable = true
                            cell.setOnClickListener {
                                if (dateKey in selectedDates) {
                                    selectedDates.remove(dateKey)
                                } else if (selectedDates.size < AlarmItem.MAX_SKIPPED_DATES) {
                                    selectedDates.add(dateKey)
                                }
                                updateSummary()
                                renderMonth()
                            }
                        }
                    }

                    rowLayout.addView(cell)
                }
                skipBinding.containerSkipCalendarGrid.addView(rowLayout)
            }
        }

        fun applyPresetDates(keys: List<String>) {
            for (k in keys) {
                if (selectedDates.size >= AlarmItem.MAX_SKIPPED_DATES) break
                selectedDates.add(k)
            }
            keys.firstOrNull()?.let { firstKey ->
                AlarmTimeCalculator.parseDateKeyToCalendar(firstKey)?.let { target ->
                    displayMonth.set(Calendar.YEAR, target.get(Calendar.YEAR))
                    displayMonth.set(Calendar.MONTH, target.get(Calendar.MONTH))
                    displayMonth.set(Calendar.DAY_OF_MONTH, 1)
                }
            }
            updateSummary()
            renderMonth()
        }

        skipBinding.btnSkipNext1.setOnClickListener {
            applyPresetDates(AlarmTimeCalculator.nextOccurrenceDateKeys(alarmPreview, 1, System.currentTimeMillis()))
        }
        skipBinding.btnSkipNext2.setOnClickListener {
            applyPresetDates(AlarmTimeCalculator.nextOccurrenceDateKeys(alarmPreview, 2, System.currentTimeMillis()))
        }
        skipBinding.btnSkipNext3.setOnClickListener {
            applyPresetDates(AlarmTimeCalculator.nextOccurrenceDateKeys(alarmPreview, 3, System.currentTimeMillis()))
        }
        skipBinding.btnSkipNext7d.setOnClickListener {
            applyPresetDates(AlarmTimeCalculator.nextCalendarDateKeys(alarmPreview, 7, System.currentTimeMillis()))
        }
        skipBinding.btnSkipClear.setOnClickListener {
            selectedDates.clear()
            updateSummary()
            renderMonth()
        }

        skipBinding.btnSkipPrevMonth.setOnClickListener {
            displayMonth.add(Calendar.MONTH, -1)
            renderMonth()
        }
        skipBinding.btnSkipNextMonth.setOnClickListener {
            displayMonth.add(Calendar.MONTH, 1)
            renderMonth()
        }

        updateSummary()
        renderMonth()

        val timeText = AlarmTimeCalculator.formatTime(alarmPreview.hour, alarmPreview.minute, PlinthPrefs.use24Hour(this))
        val dlgTitle = if (alarmPreview.label.isNotBlank()) {
            "${getString(R.string.alarm_skip_dialog_title)} · $timeText (${alarmPreview.label})"
        } else {
            "${getString(R.string.alarm_skip_dialog_title)} · $timeText"
        }

        AlertDialog.Builder(this)
            .setTitle(dlgTitle)
            .setView(skipBinding.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                onConfirmed(selectedDates.toSortedSet())
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showAlarmSoundSourceChooser(
        currentUri: String?,
        onPicked: (String?) -> Unit
    ) {
        val options = arrayOf(
            getString(R.string.alarm_sound_default),
            getString(R.string.alarm_sound_silent),
            getString(R.string.alarm_sound_pick_system),
            getString(R.string.alarm_sound_pick_storage),
            getString(R.string.alarm_sound_upload_file)
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.alarm_sound_source_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> onPicked(null)
                    1 -> onPicked("")
                    2 -> launchSystemRingtonePicker(currentUri, onPicked)
                    3 -> {
                        if (!StorageAudioHelper.hasStoragePermission(this)) {
                            pendingBrowseCallback = onPicked
                            StoragePermissionPrompt.showDialog(
                                context = this,
                                onRequestLegacyRuntime = {
                                    storagePermLauncher.launch(StoragePermissionPrompt.LEGACY_PERMISSIONS)
                                },
                                onLater = {
                                    pendingBrowseCallback = null
                                    openInternalAudioPicker(onPicked)
                                }
                            )
                        } else {
                            openInternalAudioPicker(onPicked)
                        }
                    }
                    4 -> {
                        pendingRingtoneCallback = onPicked
                        importAudioLauncher.launch(arrayOf("audio/*", "*/*"))
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun launchSystemRingtonePicker(
        currentUri: String?,
        onPicked: (String?) -> Unit
    ) {
        pendingRingtoneCallback = onPicked
        val existingUri = when {
            currentUri == null -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            currentUri.isEmpty() -> null
            else -> Uri.parse(currentUri)
        }
        val pickerIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.alarm_field_sound))
            putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
        }
        ringtoneLauncher.launch(pickerIntent)
    }

    private fun openInternalAudioPicker(onPicked: (String?) -> Unit) {
        Toast.makeText(this, R.string.alarm_sound_scanning, Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val res = StorageAudioHelper.listAvailableSounds(this)
            val combined = res.uploadedFiles + res.storageFiles
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (combined.isEmpty()) {
                    Toast.makeText(
                        this,
                        getString(R.string.alarm_sound_storage_empty, res.soundsFolder),
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                val labels = combined.map { opt ->
                    if (opt.relativePath.isNotBlank()) opt.relativePath else opt.title
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle(R.string.alarm_sound_pick_storage)
                    .setItems(labels) { _, idx ->
                        onPicked(combined[idx].uri)
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            }
        }
    }

    private fun confirmDeleteAlarm(alarm: AlarmItem) {
        val timeText = AlarmTimeCalculator.formatTime(alarm.hour, alarm.minute, PlinthPrefs.use24Hour(this))
        AlertDialog.Builder(this)
            .setTitle(R.string.alarms_delete_title)
            .setMessage(getString(R.string.alarms_delete_message, timeText))
            .setPositiveButton(R.string.action_delete) { _, _ ->
                AlarmScheduler.cancelAlarm(this, alarm.id)
                repository.delete(alarm.id)
                refreshList()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun resolveRingtoneTitle(uriStr: String?): String =
        StorageAudioHelper.resolveSoundTitle(this, uriStr)
}
