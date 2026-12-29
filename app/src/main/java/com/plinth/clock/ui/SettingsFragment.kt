package com.plinth.clock.ui

import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeekBarPreference
import androidx.preference.SwitchPreferenceCompat
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.ambient.AmbientLightScale
import com.plinth.clock.ambient.AmbientLightState
import com.plinth.clock.ambient.AmbientScheduleEvaluator
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.calendar.CalendarRepository
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleAuthManager
import com.plinth.clock.calendar.GoogleOAuthConfig
import com.plinth.clock.calendar.GoogleOAuthParser
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.config.PlinthConfigCodec
import com.plinth.clock.config.PlinthConfigManager
import com.plinth.clock.config.PlinthConfigParseResult
import com.plinth.clock.databinding.DialogAmbientLightBinding
import com.plinth.clock.databinding.DialogFontAxesBinding
import com.plinth.clock.databinding.DialogOauthCredentialsBinding
import com.plinth.clock.databinding.DialogOauthSigninBinding
import com.plinth.clock.prefs.ClockFontLoader
import com.plinth.clock.prefs.ClockFontOption
import com.plinth.clock.prefs.ClockVariableFontSpec
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.server.AlarmWebServerService
import com.plinth.clock.server.AlarmWebServerState
import com.plinth.clock.server.SettingsApiCodec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class SettingsFragment : PreferenceFragmentCompat() {

    private var fontAxesPref: Preference? = null
    private var startTimePref: Preference? = null
    private var endTimePref: Preference? = null
    private var daysPref: Preference? = null
    private var lightTogglePref: SwitchPreferenceCompat? = null
    private var lightThresholdsPref: Preference? = null
    private var lightCheckNowPref: Preference? = null
    private var rootTogglePref: SwitchPreferenceCompat? = null
    private var sysfsPathPref: Preference? = null
    private var testBacklightPref: Preference? = null
    private var oauthCredsPref: Preference? = null
    private var googleAccountPref: Preference? = null
    private var syncNowPref: Preference? = null
    private var visibleCalendarsPref: Preference? = null
    private var webEnabledPref: SwitchPreferenceCompat? = null
    private var webUrlPref: Preference? = null
    private var webPortPref: Preference? = null
    private var webPinPref: Preference? = null
    private var storagePref: Preference? = null
    private var lastLoadedAccentKey: String? = null

    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var latestLiveLux: Float? = null
    private var isLightListenerActive = false
    private var activeLightDialogCallback: ((Float) -> Unit)? = null

    private val settingsLightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            val ev = event ?: return
            if (ev.sensor.type != Sensor.TYPE_LIGHT || ev.values.isEmpty()) return
            val lux = ev.values[0].coerceAtLeast(0f)
            latestLiveLux = lux
            AmbientLightState.recordReading(lux)
            refreshLightSummaries()
            activeLightDialogCallback?.invoke(lux)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            // Not needed for room lux display.
        }
    }

    private val storagePermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshStorageSummary()
        }

    private val remoteSettingsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = getContext() ?: return
            if (PlinthPrefs.getAccentOption(ctx).key != lastLoadedAccentKey) {
                activity?.recreate()
                return
            }
            syncWidgetsFromPrefs()
            refreshDynamicSummaries()
        }
    }

    private var lastDetectedPath: String? = null
    private var lastMaxBrightness: Int = 255
    private var pendingCredentialsDialogBinding: DialogOauthCredentialsBinding? = null
    private var pendingExportIncludeAlarms: Boolean = true
    private var pendingExportIncludeCalendar: Boolean = true
    private val configIoExecutor = Executors.newSingleThreadExecutor()

    private val exportConfigLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val ctx = context?.applicationContext ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            val includeAlarms = pendingExportIncludeAlarms
            val includeCalendar = pendingExportIncludeCalendar
            configIoExecutor.execute {
                val res = try {
                    val json = PlinthConfigManager.exportConfigJson(
                        context = ctx,
                        includeSettings = true,
                        includeAlarms = includeAlarms,
                        includeCalendarSession = includeCalendar
                    )
                    ctx.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toString(2).toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("Could not open destination file")
                    Result.success(uri.lastPathSegment ?: PlinthConfigCodec.buildDefaultFilename())
                } catch (e: Exception) {
                    Result.failure(e)
                }
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    val uiCtx = context ?: return@runOnUiThread
                    res.onSuccess { name ->
                        Toast.makeText(
                            uiCtx,
                            getString(R.string.config_export_success, name),
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            uiCtx,
                            getString(R.string.config_export_failed, err.message ?: "Unknown error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

    private val importConfigLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val ctx = context?.applicationContext ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            configIoExecutor.execute {
                val rawResult = try {
                    val raw = ctx.contentResolver.openInputStream(uri)
                        ?.bufferedReader(Charsets.UTF_8)
                        ?.use { it.readText() }
                        ?: throw IllegalStateException("Could not read selected file")
                    val parsed = PlinthConfigManager.inspectConfig(ctx, raw)
                    parsed.map { raw to it }
                } catch (e: Exception) {
                    Result.failure(e)
                }
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    rawResult.onSuccess { (rawJson, parsed) ->
                        showImportConfigConfirmDialog(rawJson, parsed)
                    }.onFailure { err ->
                        val uiCtx = context ?: return@onFailure
                        Toast.makeText(
                            uiCtx,
                            getString(R.string.config_import_failed, err.message ?: "Unknown error"),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

    private val importJsonLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val ctx = context ?: return@registerForActivityResult
            if (uri == null) return@registerForActivityResult
            val raw = try {
                ctx.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            } catch (_: Exception) {
                ""
            }
            val parsed = GoogleOAuthParser.parseClientCredentialsJson(raw)
            if (parsed == null) {
                Toast.makeText(ctx, R.string.pref_oauth_import_failed, Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            val dialogBinding = pendingCredentialsDialogBinding
            if (dialogBinding != null) {
                dialogBinding.editOauthClientId.setText(parsed.clientId)
                dialogBinding.editOauthClientSecret.setText(parsed.clientSecret)
            } else {
                GoogleAuthManager(ctx).saveOAuthConfig(parsed)
                refreshCalendarSummaries()
            }
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)
        lastLoadedAccentKey = PlinthPrefs.getAccentOption(requireContext()).key

        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_USE_24H)?.setOnPreferenceChangeListener { _, newValue ->
            val use24 = newValue as? Boolean ?: false
            updateScheduleTimeSummaries(use24)
            true
        }

        findPreference<ListPreference>(PlinthPrefs.KEY_ACCENT_COLOR)?.setOnPreferenceChangeListener { _, _ ->
            activity?.recreate()
            true
        }

        fontAxesPref = findPreference(PlinthPrefs.KEY_CLOCK_FONT_AXES)
        findPreference<ListPreference>(PlinthPrefs.KEY_CLOCK_FONT)?.setOnPreferenceChangeListener { _, newValue ->
            val key = (newValue as? String) ?: ClockFontOption.DEFAULT.key
            refreshFontAxesSummary(key)
            true
        }
        fontAxesPref?.setOnPreferenceClickListener {
            showClockFontAxesDialog()
            true
        }

        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_AUTO_BRIGHTNESS_ENABLED)
            ?.setOnPreferenceChangeListener { _, newValue ->
                val autoOn = newValue as? Boolean ?: false
                findPreference<SeekBarPreference>(PlinthPrefs.KEY_DESK_BRIGHTNESS)?.isEnabled = !autoOn
                true
            }

        setupCalendarPreferences()
        setupWebServerPreferences()
        setupStoragePreference()
        setupBackupPreferences()

        startTimePref = findPreference("pref_ambient_start_picker")
        endTimePref = findPreference("pref_ambient_end_picker")
        daysPref = findPreference("pref_ambient_days_picker")

        startTimePref?.setOnPreferenceClickListener {
            showAmbientTimePicker(isStart = true)
            true
        }
        endTimePref?.setOnPreferenceClickListener {
            showAmbientTimePicker(isStart = false)
            true
        }
        daysPref?.setOnPreferenceClickListener {
            showAmbientDaysDialog()
            true
        }

        setupAmbientLightPreferences()

        rootTogglePref = findPreference(PlinthPrefs.KEY_ROOT_BACKLIGHT_ENABLED)
        sysfsPathPref = findPreference("pref_root_sysfs_override")
        testBacklightPref = findPreference(PlinthPrefs.KEY_ROOT_TEST_BACKLIGHT)

        rootTogglePref?.setOnPreferenceChangeListener { _, newValue ->
            val enabling = newValue as? Boolean ?: false
            if (enabling) {
                verifyRootOnEnable()
            } else {
                BacklightController.closePersistentShellAsync()
            }
            true
        }

        sysfsPathPref?.setOnPreferenceClickListener {
            showSysfsOverrideDialog()
            true
        }

        testBacklightPref?.setOnPreferenceClickListener {
            runThreeSecondBacklightTest()
            true
        }

        refreshDynamicSummaries()
    }

    override fun onStart() {
        super.onStart()
        val ctx = context ?: return
        val filter = IntentFilter().apply {
            addAction(SettingsApiCodec.ACTION_SETTINGS_CHANGED)
            addAction(GoogleSyncClient.ACTION_CALENDAR_UPDATED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(remoteSettingsReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(remoteSettingsReceiver, filter)
        }
    }

    override fun onResume() {
        super.onResume()
        testBacklightPref?.isEnabled = true
        testBacklightPref?.setSummary(R.string.pref_summary_root_test)
        syncWidgetsFromPrefs()
        refreshDynamicSummaries()
        startLightSensorUpdates()
        if (PlinthPrefs.isRootBacklightEnabled(requireContext())) {
            probeSysfsDisplay()
        }
    }

    override fun onPause() {
        super.onPause()
        stopLightSensorUpdates()
        BacklightController.cancelPendingTestTimer()
        if (BacklightController.isBacklightCurrentlyZero()) {
            BacklightController.restoreOriginalBrightness(requireContext())
        }
    }

    override fun onStop() {
        super.onStop()
        val ctx = context ?: return
        try {
            ctx.unregisterReceiver(remoteSettingsReceiver)
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun setupStoragePreference() {
        storagePref = findPreference("pref_storage_all_files")
        storagePref?.setOnPreferenceClickListener {
            val ctx = requireContext()
            StoragePermissionPrompt.launchGrantFlow(ctx) {
                storagePermLauncher.launch(StoragePermissionPrompt.LEGACY_PERMISSIONS)
            }
            true
        }
    }

    private fun refreshStorageSummary() {
        val ctx = context ?: return
        val granted = StorageAudioHelper.hasStoragePermission(ctx)
        val folder = StorageAudioHelper.getAlarmSoundsDirectory(ctx).absolutePath
        storagePref?.summary = if (granted) {
            getString(R.string.pref_summary_storage_granted, folder)
        } else {
            getString(R.string.pref_summary_storage_missing, folder)
        }
    }

    private fun syncWidgetsFromPrefs() {
        val ctx = context ?: return
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_USE_24H)?.isChecked = PlinthPrefs.use24Hour(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_SHOW_SECONDS)?.isChecked = PlinthPrefs.showSeconds(ctx)
        findPreference<ListPreference>(PlinthPrefs.KEY_ACCENT_COLOR)?.value = PlinthPrefs.getAccentOption(ctx).key
        findPreference<ListPreference>(PlinthPrefs.KEY_CLOCK_FONT)?.value = PlinthPrefs.getClockFontOption(ctx).key
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CLOCK_FONT_APPLY_DATE)?.isChecked = PlinthPrefs.applyClockFontToDate(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_BURN_IN_SHIFT)?.isChecked = PlinthPrefs.isBurnInShiftEnabled(ctx)
        val autoBrightness = PlinthPrefs.isAutoBrightnessEnabled(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_AUTO_BRIGHTNESS_ENABLED)?.isChecked = autoBrightness
        findPreference<SeekBarPreference>(PlinthPrefs.KEY_DESK_BRIGHTNESS)?.apply {
            value = PlinthPrefs.getDeskBrightness(ctx)
            isEnabled = !autoBrightness
        }
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_MEDIA_PRIORITIZE_PAGE)?.isChecked =
            PlinthPrefs.isMediaPrioritizePageEnabled(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_ROUNDED_CORNERS_ENABLED)?.isChecked =
            PlinthPrefs.isRoundedCornersEnabled(ctx)
        findPreference<SeekBarPreference>(PlinthPrefs.KEY_CORNER_RADIUS_DP)?.value =
            PlinthPrefs.getCornerRadiusDp(ctx)

        findPreference<ListPreference>(PlinthPrefs.KEY_CALENDAR_LOOKAHEAD)?.value = PlinthPrefs.getCalendarLookaheadOption(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CALENDAR_SYNC_BIRTHDAYS)?.isChecked = PlinthPrefs.isSyncBirthdaysEnabled(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CALENDAR_SYNC_TASKS)?.isChecked = PlinthPrefs.isSyncTasksEnabled(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CALENDAR_INCLUDE_UNDATED_TASKS)?.isChecked = PlinthPrefs.includeUndatedTasks(ctx)
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CALENDAR_WEEK_START_MON)?.isChecked = PlinthPrefs.isCalendarWeekStartMonday(ctx)
        findPreference<ListPreference>(PlinthPrefs.KEY_CALENDAR_SYNC_INTERVAL_MIN)?.value =
            PlinthPrefs.getCalendarSyncIntervalMinutes(ctx).toString()
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_CALENDAR_TIMEOUT_ENABLED)?.isChecked =
            PlinthPrefs.isCalendarTimeoutEnabled(ctx)
        findPreference<SeekBarPreference>(PlinthPrefs.KEY_CALENDAR_TIMEOUT_SECONDS)?.value =
            PlinthPrefs.getCalendarTimeoutSeconds(ctx)

        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_AMBIENT_ENABLED)?.isChecked = PlinthPrefs.isAmbientEnabled(ctx)
        findPreference<SeekBarPreference>(PlinthPrefs.KEY_AMBIENT_WAKE_SECONDS)?.value = PlinthPrefs.getAmbientWakeSeconds(ctx)
        findPreference<SeekBarPreference>(PlinthPrefs.KEY_AMBIENT_WAKE_BRIGHTNESS)?.value = PlinthPrefs.getAmbientWakeBrightness(ctx)
        findPreference<ListPreference>(PlinthPrefs.KEY_NON_ROOT_BEHAVIOR)?.value = PlinthPrefs.getNonRootBehavior(ctx)
        lightTogglePref?.isChecked = PlinthPrefs.isLightBlackoutEnabled(ctx)

        rootTogglePref?.isChecked = PlinthPrefs.isRootBacklightEnabled(ctx)
        findPreference<ListPreference>(PlinthPrefs.KEY_DEFAULT_SNOOZE_MINUTES)?.value =
            PlinthPrefs.getDefaultSnoozeMinutes(ctx).toString()
        findPreference<ListPreference>(PlinthPrefs.KEY_ALARM_AUTO_DISMISS_MINUTES)?.value =
            PlinthPrefs.getAlarmAutoDismissMinutes(ctx).toString()
        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_DEFAULT_VOLUME_RAMP)?.isChecked = PlinthPrefs.isDefaultVolumeRamp(ctx)
        webEnabledPref?.isChecked = PlinthPrefs.isWebServerEnabled(ctx)
    }

    private fun setupCalendarPreferences() {
        oauthCredsPref = findPreference("pref_google_oauth_credentials")
        googleAccountPref = findPreference("pref_google_account_action")
        syncNowPref = findPreference("pref_calendar_sync_now")
        visibleCalendarsPref = findPreference("pref_calendar_visible_cals")

        oauthCredsPref?.setOnPreferenceClickListener {
            showOAuthCredentialsDialog()
            true
        }
        googleAccountPref?.setOnPreferenceClickListener {
            handleGoogleAccountClick()
            true
        }
        syncNowPref?.setOnPreferenceClickListener {
            triggerManualSyncFromSettings()
            true
        }
        visibleCalendarsPref?.setOnPreferenceClickListener {
            showVisibleCalendarsDialog()
            true
        }

        findPreference<ListPreference>(PlinthPrefs.KEY_CALENDAR_SYNC_INTERVAL_MIN)
            ?.setOnPreferenceChangeListener { _, newValue ->
                val ctx = context ?: return@setOnPreferenceChangeListener true
                val minutes = (newValue as? String)?.toIntOrNull() ?: 60
                // Persist before scheduling so CalendarSyncScheduler reads the updated value.
                androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
                    .edit()
                    .putString(PlinthPrefs.KEY_CALENDAR_SYNC_INTERVAL_MIN, minutes.toString())
                    .apply()
                CalendarSyncScheduler.scheduleOrCancel(ctx)
                true
            }
    }

    private fun refreshDynamicSummaries() {
        val ctx = context ?: return
        refreshFontAxesSummary(PlinthPrefs.getClockFontOption(ctx).key)
        updateScheduleTimeSummaries(PlinthPrefs.use24Hour(ctx))
        daysPref?.summary = AlarmTimeCalculator.formatDaysSummary(PlinthPrefs.getAmbientDaysMask(ctx))
        refreshLightSummaries()
        updateSysfsSummary()
        refreshCalendarSummaries()
        refreshWebServerSummaries()
        refreshStorageSummary()
    }

    private fun refreshFontAxesSummary(fontKey: String) {
        val ctx = context ?: return
        val opt = ClockFontOption.fromKey(fontKey)
        val axes = ClockVariableFontSpec.axesFor(opt.key)
        if (axes.isEmpty()) {
            fontAxesPref?.isEnabled = false
            fontAxesPref?.setSummary(R.string.pref_summary_clock_font_axes_static)
            return
        }
        fontAxesPref?.isEnabled = true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            fontAxesPref?.setSummary(R.string.pref_summary_clock_font_axes_api24)
            return
        }
        val saved = PlinthPrefs.getClockFontAxesFor(ctx, opt.key)
        fontAxesPref?.summary = ClockVariableFontSpec.formatSummary(opt.key, saved)
    }

    private fun showClockFontAxesDialog() {
        val ctx = requireContext()
        val fontOption = PlinthPrefs.getClockFontOption(ctx)
        val axes = ClockVariableFontSpec.axesFor(fontOption.key)
        if (axes.isEmpty()) return

        val b = DialogFontAxesBinding.inflate(layoutInflater)
        val working = ClockVariableFontSpec.resolvedValuesFor(
            fontOption.key,
            PlinthPrefs.getClockFontAxesFor(ctx, fontOption.key)
        ).toMutableMap()

        val primaryText = ContextCompat.getColor(ctx, R.color.plinth_text_primary)
        val secondaryText = ContextCompat.getColor(ctx, R.color.plinth_text_secondary)
        val isApi26Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
        b.textFontAxesApiNote.visibility = if (isApi26Plus) View.GONE else View.VISIBLE

        val fontEntries = resources.getStringArray(R.array.clock_font_entries)
        val fontValues = resources.getStringArray(R.array.clock_font_values)
        val fontDisplayName = fontValues.indexOf(fontOption.key)
            .takeIf { it in fontEntries.indices }
            ?.let { fontEntries[it] }
            ?: fontOption.key

        fun updatePreview() {
            val tf = ClockFontLoader.loadSingleTypeface(
                context = ctx,
                fontOption = fontOption,
                axisOverrides = working,
                weightOffset = 0f,
                forceVariable = true
            )
            if (tf != null) {
                b.textFontAxesPreview.typeface = tf
            }
            b.textFontAxesPreview.fontFeatureSettings = "tnum"
        }

        val syncCallbacks = ArrayList<() -> Unit>(axes.size)
        val padTopPx = (8 * resources.displayMetrics.density).toInt()
        val padBottomPx = (4 * resources.displayMetrics.density).toInt()

        for (axis in axes) {
            if (axis.isToggle) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(0, padTopPx, 0, padBottomPx)
                }
                val lbl = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = "${axis.label} (${axis.tag})"
                    textSize = 14f
                    setTextColor(primaryText)
                }
                val sw = SwitchCompat(ctx).apply {
                    isChecked = (working[axis.tag] ?: axis.defaultValue) >= 0.5f
                    setOnCheckedChangeListener { _, checked ->
                        working[axis.tag] = if (checked) 1f else 0f
                        updatePreview()
                    }
                }
                row.addView(lbl)
                row.addView(sw)
                b.containerFontAxesControls.addView(row)
                syncCallbacks.add {
                    sw.isChecked = (working[axis.tag] ?: axis.defaultValue) >= 0.5f
                }
            } else {
                val header = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, padTopPx, 0, 0)
                }
                val lbl = TextView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    text = "${axis.label} (${axis.tag})"
                    textSize = 13f
                    setTextColor(primaryText)
                }
                val valText = TextView(ctx).apply {
                    textSize = 13f
                    fontFeatureSettings = "tnum"
                    setTextColor(secondaryText)
                    text = axis.formatValue(working[axis.tag] ?: axis.defaultValue)
                }
                header.addView(lbl)
                header.addView(valText)

                val steps = ((axis.max - axis.min) / axis.step).toInt().coerceAtLeast(1)
                val seek = SeekBar(ctx).apply {
                    max = steps
                    progress = (((working[axis.tag] ?: axis.defaultValue) - axis.min) / axis.step)
                        .toInt()
                        .coerceIn(0, steps)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                            if (!fromUser) return
                            val nextVal = axis.clamp(axis.min + progress * axis.step)
                            working[axis.tag] = nextVal
                            valText.text = axis.formatValue(nextVal)
                            updatePreview()
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    })
                }
                b.containerFontAxesControls.addView(header)
                b.containerFontAxesControls.addView(seek)
                syncCallbacks.add {
                    val v = axis.clamp(working[axis.tag] ?: axis.defaultValue)
                    seek.progress = ((v - axis.min) / axis.step).toInt().coerceIn(0, steps)
                    valText.text = axis.formatValue(v)
                }
            }
        }

        updatePreview()

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.font_axes_dialog_title, fontDisplayName))
            .setView(b.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                PlinthPrefs.setClockFontAxesFor(ctx, fontOption.key, working)
                refreshFontAxesSummary(fontOption.key)
            }
            .setNeutralButton(R.string.font_axes_reset, null)
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                working.clear()
                working.putAll(ClockVariableFontSpec.defaultValuesFor(fontOption.key))
                syncCallbacks.forEach { it() }
                updatePreview()
            }
        }
        dialog.show()
    }

    private fun refreshCalendarSummaries() {
        val ctx = context ?: return
        val auth = GoogleAuthManager(ctx)
        val oauthConfig = auth.getOAuthConfig()

        oauthCredsPref?.summary = if (oauthConfig == null) {
            getString(R.string.pref_summary_oauth_unset)
        } else {
            val preview = if (oauthConfig.clientId.length > 26) {
                oauthConfig.clientId.take(24) + "…"
            } else {
                oauthConfig.clientId
            }
            getString(R.string.pref_summary_oauth_set, preview)
        }

        if (auth.isSignedIn()) {
            val email = auth.getConnectedEmail().ifBlank { "Google Account" }
            googleAccountPref?.setTitle(R.string.pref_title_google_connected)
            googleAccountPref?.summary = getString(R.string.pref_summary_google_connected, email)
        } else {
            googleAccountPref?.setTitle(R.string.pref_title_google_connect)
            googleAccountPref?.setSummary(R.string.pref_summary_google_connect)
        }

        val snapshot = CalendarRepository(ctx).loadSnapshot()
        syncNowPref?.summary = if (snapshot.lastSyncMillis > 0L) {
            val pat = if (PlinthPrefs.use24Hour(ctx)) "MMM d, HH:mm" else "MMM d, h:mm a"
            val timeStr = SimpleDateFormat(pat, Locale.getDefault()).format(Date(snapshot.lastSyncMillis))
            "${getString(R.string.calendar_status_synced_at, timeStr)} (${snapshot.items.size} items)"
        } else {
            getString(R.string.calendar_status_never_synced)
        }

        val cals = snapshot.calendars
        val hidden = PlinthPrefs.getHiddenCalendarIds(ctx)
        visibleCalendarsPref?.summary = if (cals.isEmpty()) {
            getString(R.string.pref_summary_cal_visible_empty)
        } else {
            val selectedCount = cals.count { !hidden.contains(it.id) }
            getString(R.string.pref_summary_cal_visible_count, selectedCount, cals.size)
        }
    }

    private fun showOAuthCredentialsDialog() {
        val ctx = requireContext()
        val auth = GoogleAuthManager(ctx)
        val existing = auth.getOAuthConfig()
        val dialogBinding = DialogOauthCredentialsBinding.inflate(layoutInflater)
        pendingCredentialsDialogBinding = dialogBinding

        if (existing != null) {
            dialogBinding.editOauthClientId.setText(existing.clientId)
            dialogBinding.editOauthClientSecret.setText(existing.clientSecret)
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_oauth_creds)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                val cid = dialogBinding.editOauthClientId.text?.toString()?.trim().orEmpty()
                val secret = dialogBinding.editOauthClientSecret.text?.toString()?.trim().orEmpty()
                if (cid.isNotEmpty() && secret.isNotEmpty()) {
                    auth.saveOAuthConfig(GoogleOAuthConfig(cid, secret))
                    refreshCalendarSummaries()
                }
            }
            .setNeutralButton(R.string.pref_oauth_import_json, null)
            .setNegativeButton(R.string.action_cancel, null)
            .setOnDismissListener {
                pendingCredentialsDialogBinding = null
            }
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                importJsonLauncher.launch(arrayOf("application/json", "*/*"))
            }
        }
        dialog.show()
    }

    private fun handleGoogleAccountClick() {
        val ctx = requireContext()
        val auth = GoogleAuthManager(ctx)
        if (auth.isSignedIn()) {
            val email = auth.getConnectedEmail().ifBlank { "Google Account" }
            AlertDialog.Builder(ctx)
                .setTitle(R.string.pref_google_disconnect_title)
                .setMessage(getString(R.string.pref_google_disconnect_msg, email))
                .setPositiveButton(R.string.pref_google_disconnect_action) { _, _ ->
                    auth.signOut()
                    CalendarRepository(ctx).clearCache()
                    CalendarSyncScheduler.scheduleOrCancel(ctx)
                    refreshCalendarSummaries()
                }
                .setNegativeButton(R.string.action_cancel, null)
                .show()
            return
        }

        val config = auth.getOAuthConfig()
        if (config == null) {
            showOAuthCredentialsDialog()
            return
        }

        val signinBinding = DialogOauthSigninBinding.inflate(layoutInflater)
        val manualSession = auth.buildManualAuthSession(config)
        var completed = false

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_google_signin_title)
            .setView(signinBinding.root)
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                auth.cancelLoopbackServer()
            }
            .setOnCancelListener {
                auth.cancelLoopbackServer()
            }
            .create()

        signinBinding.btnCopyAuthUrl.setOnClickListener {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Plinth Google Auth URL", manualSession.authUrl))
            Toast.makeText(ctx, R.string.pref_google_url_copied, Toast.LENGTH_SHORT).show()
        }

        signinBinding.btnSubmitPastedRedirect.setOnClickListener {
            val pasted = signinBinding.editPastedRedirect.text?.toString().orEmpty()
            signinBinding.btnSubmitPastedRedirect.isEnabled = false
            auth.completeManualAuthFlow(manualSession, pasted) { res ->
                if (!isAdded) return@completeManualAuthFlow
                signinBinding.btnSubmitPastedRedirect.isEnabled = true
                res.onSuccess { email ->
                    if (!completed) {
                        completed = true
                        auth.cancelLoopbackServer()
                        dialog.dismiss()
                        onGoogleConnected(email)
                    }
                }.onFailure { err ->
                    Toast.makeText(
                        requireContext(),
                        getString(R.string.pref_google_auth_failed, err.message ?: "Error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        dialog.show()

        auth.startLoopbackAuthFlow(
            onAuthUrlReady = { session ->
                if (!isAdded || completed) return@startLoopbackAuthFlow
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(session.authUrl)))
                } catch (_: ActivityNotFoundException) {
                    signinBinding.textSigninStatus.setText(R.string.pref_google_signin_no_browser)
                }
            },
            onComplete = { res ->
                if (!isAdded || completed) return@startLoopbackAuthFlow
                res.onSuccess { email ->
                    completed = true
                    dialog.dismiss()
                    onGoogleConnected(email)
                }.onFailure { err ->
                    signinBinding.textSigninStatus.text =
                        getString(R.string.pref_google_auth_failed, err.message ?: "Error")
                }
            }
        )
    }

    private fun onGoogleConnected(email: String) {
        val ctx = requireContext()
        Toast.makeText(ctx, getString(R.string.pref_google_connected_toast, email), Toast.LENGTH_SHORT).show()
        CalendarSyncScheduler.scheduleOrCancel(ctx)
        refreshCalendarSummaries()
        triggerManualSyncFromSettings()
    }

    private fun triggerManualSyncFromSettings() {
        val ctx = requireContext()
        if (!GoogleAuthManager(ctx).isSignedIn()) {
            Toast.makeText(ctx, R.string.calendar_not_connected_toast, Toast.LENGTH_SHORT).show()
            return
        }
        syncNowPref?.isEnabled = false
        syncNowPref?.setSummary(R.string.calendar_syncing)
        GoogleSyncClient(ctx).syncNowAsync { result ->
            if (!isAdded) return@syncNowAsync
            syncNowPref?.isEnabled = true
            refreshCalendarSummaries()
            val msg = if (result.success) {
                result.warningMessage?.let {
                    getString(R.string.calendar_sync_partial, result.itemCount, it)
                } ?: getString(R.string.calendar_sync_done, result.itemCount)
            } else {
                getString(R.string.calendar_sync_failed, result.errorMessage ?: "Error")
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun showVisibleCalendarsDialog() {
        val ctx = requireContext()
        val cals = CalendarRepository(ctx).loadSnapshot().calendars
        if (cals.isEmpty()) {
            Toast.makeText(ctx, R.string.pref_summary_cal_visible_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val hidden = PlinthPrefs.getHiddenCalendarIds(ctx).toMutableSet()
        val labels = cals.map { it.summary }.toTypedArray()
        val checked = BooleanArray(cals.size) { idx -> !hidden.contains(cals[idx].id) }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_cal_visible)
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (isChecked) {
                    hidden.remove(cals[which].id)
                } else {
                    hidden.add(cals[which].id)
                }
            }
            .setPositiveButton(R.string.action_save) { _, _ ->
                PlinthPrefs.setHiddenCalendarIds(ctx, hidden)
                refreshCalendarSummaries()
                triggerManualSyncFromSettings()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun updateScheduleTimeSummaries(use24Hour: Boolean) {
        val ctx = context ?: return
        val startMins = PlinthPrefs.getAmbientStartMinutes(ctx)
        val endMins = PlinthPrefs.getAmbientEndMinutes(ctx)
        startTimePref?.summary = AmbientScheduleEvaluator.formatMinuteOfDay(startMins, use24Hour)
        endTimePref?.summary = AmbientScheduleEvaluator.formatMinuteOfDay(endMins, use24Hour)
    }

    private fun showAmbientTimePicker(isStart: Boolean) {
        val ctx = requireContext()
        val currentMins = if (isStart) {
            PlinthPrefs.getAmbientStartMinutes(ctx)
        } else {
            PlinthPrefs.getAmbientEndMinutes(ctx)
        }
        val use24 = PlinthPrefs.use24Hour(ctx)
        TimePickerDialog(
            ctx,
            { _, hourOfDay, minute ->
                val total = hourOfDay * 60 + minute
                if (isStart) {
                    PlinthPrefs.setAmbientStartMinutes(ctx, total)
                } else {
                    PlinthPrefs.setAmbientEndMinutes(ctx, total)
                }
                updateScheduleTimeSummaries(use24)
            },
            currentMins / 60,
            currentMins % 60,
            use24
        ).show()
    }

    private fun showAmbientDaysDialog() {
        val ctx = requireContext()
        val dayBits = intArrayOf(
            AlarmItem.DAY_MON,
            AlarmItem.DAY_TUE,
            AlarmItem.DAY_WED,
            AlarmItem.DAY_THU,
            AlarmItem.DAY_FRI,
            AlarmItem.DAY_SAT,
            AlarmItem.DAY_SUN
        )
        val dayNames = resources.getStringArray(R.array.weekday_names)
        val currentMask = PlinthPrefs.getAmbientDaysMask(ctx)
        val checked = BooleanArray(dayBits.size) { idx -> (currentMask and dayBits[idx]) != 0 }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_ambient_days)
            .setMultiChoiceItems(dayNames, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.action_save) { _, _ ->
                var newMask = 0
                for (i in dayBits.indices) {
                    if (checked[i]) newMask = newMask or dayBits[i]
                }
                PlinthPrefs.setAmbientDaysMask(ctx, newMask)
                daysPref?.summary = AlarmTimeCalculator.formatDaysSummary(newMask)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun setupAmbientLightPreferences() {
        val ctx = context ?: return
        sensorManager = ctx.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)

        lightTogglePref = findPreference(PlinthPrefs.KEY_LIGHT_BLACKOUT_ENABLED)
        lightThresholdsPref = findPreference("pref_light_threshold_config")
        lightCheckNowPref = findPreference("pref_light_check_now")

        val hasSensor = lightSensor != null
        lightTogglePref?.isEnabled = hasSensor
        if (!hasSensor) {
            lightTogglePref?.summary = getString(R.string.pref_summary_light_unavailable)
        }

        lightTogglePref?.setOnPreferenceChangeListener { _, newValue ->
            val enabling = newValue as? Boolean ?: false
            if (enabling && lightSensor == null) {
                Toast.makeText(requireContext(), R.string.clock_auto_light_unavailable, Toast.LENGTH_SHORT).show()
                false
            } else {
                true
            }
        }

        lightThresholdsPref?.setOnPreferenceClickListener {
            showAmbientLightDialog()
            true
        }
        lightCheckNowPref?.setOnPreferenceClickListener {
            showAmbientLightDialog()
            true
        }
    }

    private fun startLightSensorUpdates() {
        val sm = sensorManager ?: return
        val sensor = lightSensor ?: return
        if (isLightListenerActive) return
        val cached = AmbientLightState.getCachedReading(requireContext())
        if (latestLiveLux == null && cached.lux != null) {
            latestLiveLux = cached.lux
        }
        isLightListenerActive = sm.registerListener(settingsLightListener, sensor, SensorManager.SENSOR_DELAY_UI)
        refreshLightSummaries()
    }

    private fun stopLightSensorUpdates() {
        activeLightDialogCallback = null
        if (!isLightListenerActive) return
        sensorManager?.unregisterListener(settingsLightListener)
        isLightListenerActive = false
    }

    private fun refreshLightSummaries() {
        val ctx = context ?: return
        val offLux = PlinthPrefs.getLightOffLux(ctx)
        val onLux = PlinthPrefs.getLightOnLux(ctx)
        val delaySec = PlinthPrefs.getLightDebounceSeconds(ctx)
        lightThresholdsPref?.summary =
            getString(R.string.pref_summary_light_thresholds, offLux, onLux, delaySec)

        if (lightSensor == null) {
            lightCheckNowPref?.summary = getString(R.string.pref_summary_light_unavailable)
            return
        }
        val lux = latestLiveLux
        lightCheckNowPref?.summary = if (lux != null) {
            getString(
                R.string.pref_summary_light_live,
                AmbientLightScale.formatLux(lux),
                AmbientLightScale.describeLux(lux)
            )
        } else {
            getString(R.string.pref_summary_light_waiting)
        }
    }

    private fun showAmbientLightDialog() {
        val ctx = requireContext()
        if (lightSensor == null) {
            Toast.makeText(ctx, R.string.clock_auto_light_unavailable, Toast.LENGTH_SHORT).show()
            return
        }

        val dialogBinding = DialogAmbientLightBinding.inflate(layoutInflater)
        val accentColor = ContextCompat.getColor(ctx, PlinthPrefs.getAccentOption(ctx).colorRes)
        dialogBinding.lightMeterFill.setBackgroundColor(accentColor)
        dialogBinding.btnUseCurrentOff.setTextColor(accentColor)
        dialogBinding.btnUseCurrentOn.setTextColor(accentColor)

        val maxRange = lightSensor?.maximumRange?.toInt() ?: 0
        dialogBinding.textLightSensorNote.text = getString(R.string.light_sensor_range, maxRange)

        var selectedOffLux = PlinthPrefs.getLightOffLux(ctx)
        var selectedOnLux = PlinthPrefs.getLightOnLux(ctx).coerceAtLeast(selectedOffLux)
        var selectedDebounce = PlinthPrefs.getLightDebounceSeconds(ctx)

        dialogBinding.seekOffLux.max = AmbientLightScale.MAX_SLIDER_INDEX
        dialogBinding.seekOnLux.max = AmbientLightScale.MAX_SLIDER_INDEX
        dialogBinding.seekOffLux.progress = AmbientLightScale.luxToSliderIndex(selectedOffLux.toFloat())
        dialogBinding.seekOnLux.progress = AmbientLightScale.luxToSliderIndex(selectedOnLux.toFloat())
        dialogBinding.seekLightDebounce.progress = (selectedDebounce - 1).coerceIn(0, 29)

        fun updateMeterPositions(liveLux: Float?) {
            val trackW = dialogBinding.lightMeterTrack.width
            if (trackW <= 0) return

            val fillFrac = if (liveLux != null) AmbientLightScale.luxToFraction(liveLux) else 0f
            dialogBinding.lightMeterFill.layoutParams = dialogBinding.lightMeterFill.layoutParams.apply {
                width = (trackW * fillFrac).toInt().coerceIn(0, trackW)
            }
            val offFrac = AmbientLightScale.luxToFraction(selectedOffLux.toFloat())
            val onFrac = AmbientLightScale.luxToFraction(selectedOnLux.toFloat())
            val markerW = dialogBinding.lightMeterMarkerOff.width.coerceAtLeast(2)
            dialogBinding.lightMeterMarkerOff.translationX =
                ((trackW - markerW) * offFrac).coerceIn(0f, (trackW - markerW).toFloat())
            dialogBinding.lightMeterMarkerOn.translationX =
                ((trackW - markerW) * onFrac).coerceIn(0f, (trackW - markerW).toFloat())
        }

        fun renderLiveReadout(liveLux: Float?) {
            if (liveLux != null) {
                dialogBinding.textLiveLuxValue.text = AmbientLightScale.formatLux(liveLux)
                dialogBinding.textLiveLuxDesc.text = AmbientLightScale.describeLux(liveLux)
            } else {
                dialogBinding.textLiveLuxValue.setText(R.string.light_reading_waiting)
                dialogBinding.textLiveLuxDesc.text = ""
            }
            updateMeterPositions(liveLux)
        }

        fun renderLabels() {
            dialogBinding.textOffLuxLabel.text = getString(R.string.light_off_label, selectedOffLux)
            dialogBinding.textOnLuxLabel.text = getString(R.string.light_on_label, selectedOnLux)
            dialogBinding.textDebounceLabel.text = getString(R.string.light_debounce_label, selectedDebounce)
            updateMeterPositions(latestLiveLux)
        }

        dialogBinding.seekOffLux.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                selectedOffLux = AmbientLightScale.sliderIndexToLux(progress)
                if (selectedOnLux < selectedOffLux) {
                    selectedOnLux = selectedOffLux
                    dialogBinding.seekOnLux.progress = AmbientLightScale.luxToSliderIndex(selectedOnLux.toFloat())
                }
                renderLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        dialogBinding.seekOnLux.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                selectedOnLux = AmbientLightScale.sliderIndexToLux(progress)
                if (selectedOnLux < selectedOffLux) {
                    selectedOffLux = selectedOnLux
                    dialogBinding.seekOffLux.progress = AmbientLightScale.luxToSliderIndex(selectedOffLux.toFloat())
                }
                renderLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        dialogBinding.seekLightDebounce.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                selectedDebounce = (progress + 1).coerceIn(1, 30)
                renderLabels()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        dialogBinding.btnUseCurrentOff.setOnClickListener {
            val lux = latestLiveLux ?: return@setOnClickListener
            val idx = AmbientLightScale.luxToSliderIndex(lux)
            selectedOffLux = AmbientLightScale.sliderIndexToLux(idx)
            dialogBinding.seekOffLux.progress = idx
            if (selectedOnLux < selectedOffLux) {
                selectedOnLux = selectedOffLux
                dialogBinding.seekOnLux.progress = idx
            }
            renderLabels()
        }

        dialogBinding.btnUseCurrentOn.setOnClickListener {
            val lux = latestLiveLux ?: return@setOnClickListener
            val idx = AmbientLightScale.luxToSliderIndex(lux)
            selectedOnLux = AmbientLightScale.sliderIndexToLux(idx)
            dialogBinding.seekOnLux.progress = idx
            if (selectedOffLux > selectedOnLux) {
                selectedOffLux = selectedOnLux
                dialogBinding.seekOffLux.progress = idx
            }
            renderLabels()
        }

        renderLabels()
        renderLiveReadout(latestLiveLux)
        dialogBinding.lightMeterTrack.post { updateMeterPositions(latestLiveLux) }

        activeLightDialogCallback = { liveLux ->
            if (isAdded) {
                renderLiveReadout(liveLux)
            }
        }

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.light_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.action_save) { _, _ ->
                PlinthPrefs.setLightOffLux(ctx, selectedOffLux)
                PlinthPrefs.setLightOnLux(ctx, selectedOnLux.coerceAtLeast(selectedOffLux))
                PlinthPrefs.setLightDebounceSeconds(ctx, selectedDebounce)
                refreshLightSummaries()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .create()

        dialog.setOnDismissListener {
            activeLightDialogCallback = null
        }
        dialog.show()
    }

    private fun verifyRootOnEnable() {
        val ctx = context ?: return
        sysfsPathPref?.summary = getString(R.string.pref_root_checking)
        BacklightController.probeBacklightAsync(ctx, forceRetry = true) { result ->
            if (!isAdded) return@probeBacklightAsync
            if (!result.rootAvailable) {
                rootTogglePref?.isChecked = false
                PlinthPrefs.setRootBacklightEnabled(requireContext(), false)
                updateSysfsSummary()
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.pref_root_unavailable_title)
                    .setMessage(R.string.pref_root_unavailable_msg)
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
            } else {
                lastDetectedPath = result.detectedPath
                lastMaxBrightness = result.maxBrightness
                updateSysfsSummary()
            }
        }
    }

    private fun probeSysfsDisplay(forceRetry: Boolean = false) {
        val ctx = context ?: return
        sysfsPathPref?.summary = getString(R.string.pref_root_checking)
        BacklightController.probeBacklightAsync(ctx, forceRetry = forceRetry) { result ->
            if (!isAdded) return@probeBacklightAsync
            lastDetectedPath = if (result.rootAvailable) result.detectedPath else null
            lastMaxBrightness = result.maxBrightness
            updateSysfsSummary()
        }
    }

    private fun updateSysfsSummary() {
        val ctx = context ?: return
        val custom = PlinthPrefs.getRootSysfsPath(ctx)
        sysfsPathPref?.summary = when {
            custom.isNotBlank() -> getString(R.string.pref_sysfs_custom_prefix, custom, lastMaxBrightness)
            !lastDetectedPath.isNullOrBlank() ->
                getString(R.string.pref_sysfs_auto_prefix, lastDetectedPath, lastMaxBrightness)
            PlinthPrefs.isRootBacklightEnabled(ctx) -> getString(R.string.pref_sysfs_not_found)
            else -> getString(R.string.pref_sysfs_not_probed)
        }
    }

    private fun wrapDialogInput(ctx: Context, input: EditText): FrameLayout {
        val marginPx = (24 * resources.displayMetrics.density).toInt()
        return FrameLayout(ctx).apply {
            setPadding(marginPx, marginPx / 2, marginPx, 0)
            addView(input)
        }
    }

    private fun showSysfsOverrideDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.pref_sysfs_hint)
            setText(PlinthPrefs.getRootSysfsPath(ctx).ifBlank { lastDetectedPath.orEmpty() })
            setSelection(text.length)
        }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_root_sysfs_path)
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton(R.string.action_save) { _, _ ->
                PlinthPrefs.setRootSysfsPath(ctx, input.text?.toString().orEmpty())
                probeSysfsDisplay(forceRetry = true)
            }
            .setNeutralButton(R.string.action_auto_detect) { _, _ ->
                PlinthPrefs.setRootSysfsPath(ctx, "")
                probeSysfsDisplay(forceRetry = true)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun setupWebServerPreferences() {
        webEnabledPref = findPreference(PlinthPrefs.KEY_WEB_SERVER_ENABLED)
        webUrlPref = findPreference("pref_web_server_url")
        webPortPref = findPreference("pref_web_server_port_picker")
        webPinPref = findPreference("pref_web_server_pin_picker")

        webEnabledPref?.setOnPreferenceChangeListener { _, newValue ->
            val ctx = context ?: return@setOnPreferenceChangeListener true
            val enabled = newValue as? Boolean ?: true
            // Persist before syncing the service so AlarmWebServerService sees the new value.
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx)
                .edit()
                .putBoolean(PlinthPrefs.KEY_WEB_SERVER_ENABLED, enabled)
                .apply()
            AlarmWebServerService.syncServiceState(ctx)
            view?.postDelayed({ if (isAdded) refreshWebServerSummaries() }, 200L)
            true
        }

        webUrlPref?.setOnPreferenceClickListener {
            val ctx = context ?: return@setOnPreferenceClickListener true
            val url = AlarmWebServerState.getPrimaryUrl()
            if (url != null) {
                val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("Plinth Web UI", url))
                Toast.makeText(ctx, getString(R.string.pref_web_url_copied, url), Toast.LENGTH_SHORT).show()
            } else {
                AlarmWebServerService.syncServiceState(ctx)
                view?.postDelayed({ if (isAdded) refreshWebServerSummaries() }, 200L)
            }
            true
        }

        webPortPref?.setOnPreferenceClickListener {
            showWebPortDialog()
            true
        }

        webPinPref?.setOnPreferenceClickListener {
            showWebPinDialog()
            true
        }
    }

    private fun refreshWebServerSummaries() {
        val ctx = context ?: return
        val urls = AlarmWebServerState.getAllUrls()
        webUrlPref?.summary = if (urls.isNotEmpty()) {
            getString(R.string.pref_web_url_summary, urls.joinToString("\n"))
        } else {
            getString(R.string.pref_web_url_stopped)
        }

        val preferredPort = PlinthPrefs.getPreferredWebServerPort(ctx)
        webPortPref?.summary = if (preferredPort == 0) {
            getString(R.string.pref_web_port_auto)
        } else {
            getString(R.string.pref_web_port_value, preferredPort)
        }

        val pin = PlinthPrefs.getWebServerPin(ctx)
        webPinPref?.summary = if (pin.isEmpty()) {
            getString(R.string.pref_web_pin_unset)
        } else {
            getString(R.string.pref_web_pin_set)
        }
    }

    private fun showWebPortDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.pref_web_port_hint)
            setText(PlinthPrefs.getPreferredWebServerPort(ctx).toString())
            setSelection(text.length)
        }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_web_port)
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton(R.string.action_save) { _, _ ->
                val port = input.text?.toString()?.trim()?.toIntOrNull()
                if (port == null || (port != 0 && port !in 1024..65535)) {
                    Toast.makeText(ctx, R.string.pref_web_port_invalid, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                PlinthPrefs.setPreferredWebServerPort(ctx, port)
                AlarmWebServerService.restartIfEnabled(ctx)
                refreshWebServerSummaries()
                view?.postDelayed({ if (isAdded) refreshWebServerSummaries() }, 200L)
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showWebPinDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.pref_web_pin_hint)
            setText(PlinthPrefs.getWebServerPin(ctx))
            setSelection(text.length)
        }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_web_pin)
            .setView(wrapDialogInput(ctx, input))
            .setPositiveButton(R.string.action_save) { _, _ ->
                PlinthPrefs.setWebServerPin(ctx, input.text?.toString().orEmpty())
                refreshWebServerSummaries()
            }
            .setNeutralButton(R.string.action_clear) { _, _ ->
                PlinthPrefs.setWebServerPin(ctx, "")
                refreshWebServerSummaries()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun runThreeSecondBacklightTest() {
        val ctx = requireContext()
        testBacklightPref?.isEnabled = false
        testBacklightPref?.summary = getString(R.string.pref_root_test_running)
        BacklightController.runThreeSecondTest(ctx) { success, detail ->
            if (!isAdded) return@runThreeSecondTest
            testBacklightPref?.isEnabled = true
            testBacklightPref?.setSummary(R.string.pref_summary_root_test)
            val msg = if (success) {
                getString(R.string.pref_root_test_ok, detail.orEmpty())
            } else {
                getString(R.string.pref_root_test_fail, detail ?: "Unknown error")
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_LONG).show()
            probeSysfsDisplay()
        }
    }

    private fun setupBackupPreferences() {
        findPreference<Preference>("pref_config_export")?.setOnPreferenceClickListener {
            showExportConfigDialog()
            true
        }
        findPreference<Preference>("pref_config_import")?.setOnPreferenceClickListener {
            try {
                importConfigLauncher.launch(arrayOf("*/*"))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(requireContext(), "No file picker found on this device", Toast.LENGTH_LONG).show()
            }
            true
        }
    }

    private fun showExportConfigDialog() {
        val ctx = requireContext()
        val options = arrayOf(
            getString(R.string.config_export_opt_alarms),
            getString(R.string.config_export_opt_calendar)
        )
        val checked = booleanArrayOf(true, true)

        AlertDialog.Builder(ctx)
            .setTitle(R.string.config_export_dialog_title)
            .setMultiChoiceItems(options, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton(R.string.config_export_action) { _, _ ->
                pendingExportIncludeAlarms = checked[0]
                pendingExportIncludeCalendar = checked[1]
                try {
                    exportConfigLauncher.launch(PlinthConfigCodec.buildDefaultFilename())
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(ctx, "No file saver found on this device", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showImportConfigConfirmDialog(rawJson: String, parsed: PlinthConfigParseResult) {
        val ctx = context ?: return
        val lines = ArrayList<String>()
        if (parsed.appVersion.isNotBlank()) {
            lines.add("From Plinth v${parsed.appVersion}")
        }
        if (parsed.settingsPatch != null) {
            lines.add("• All device settings")
        }
        val alarmCount = parsed.alarms?.size
        if (alarmCount != null) {
            lines.add("• $alarmCount alarm${if (alarmCount == 1) "" else "s"}")
        }
        val cal = parsed.calendarSession
        if (cal != null && cal.hasAnyData()) {
            val parts = ArrayList<String>()
            if (cal.hasOAuthCredentials()) parts.add("OAuth credentials")
            if (cal.hasSessionToken()) {
                parts.add(if (cal.accountEmail.isNotBlank()) "session (${cal.accountEmail})" else "Google session")
            }
            if (cal.calendars.isNotEmpty()) {
                parts.add("${cal.calendars.size} calendar${if (cal.calendars.size == 1) "" else "s"}")
            }
            if (parts.isNotEmpty()) {
                lines.add("• Google Calendar: ${parts.joinToString(", ")}")
            }
        }

        val builder = AlertDialog.Builder(ctx)
            .setTitle(R.string.config_import_dialog_title)
            .setMessage(lines.joinToString("\n"))
            .setNegativeButton(R.string.action_cancel, null)

        if (alarmCount != null) {
            builder.setPositiveButton(R.string.config_import_replace_btn) { _, _ ->
                executeImportConfig(rawJson, PlinthConfigCodec.IMPORT_MODE_REPLACE, hasAlarms = true)
            }
            builder.setNeutralButton(R.string.config_import_merge_btn) { _, _ ->
                executeImportConfig(rawJson, PlinthConfigCodec.IMPORT_MODE_MERGE, hasAlarms = true)
            }
        } else {
            builder.setPositiveButton(R.string.action_ok) { _, _ ->
                executeImportConfig(rawJson, PlinthConfigCodec.IMPORT_MODE_REPLACE, hasAlarms = false)
            }
        }
        builder.show()
    }

    private fun executeImportConfig(rawJson: String, mode: String, hasAlarms: Boolean) {
        val ctx = context?.applicationContext ?: return
        configIoExecutor.execute {
            val res = PlinthConfigManager.importConfigBlocking(
                context = ctx,
                rawJson = rawJson,
                modeOverride = mode,
                triggerCalendarSync = true
            )
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                val uiCtx = context ?: return@runOnUiThread
                res.onSuccess { summary ->
                    val parts = ArrayList<String>()
                    if (summary.settingsRestored) parts.add("settings")
                    if (hasAlarms) {
                        parts.add("${summary.alarmsImported} alarm${if (summary.alarmsImported == 1) "" else "s"}")
                    }
                    if (summary.calendarSessionRestored) {
                        parts.add("Google session")
                    } else if (summary.calendarOAuthRestored) {
                        parts.add("OAuth client")
                    }
                    val warnText = if (summary.warnings.isNotEmpty()) {
                        getString(R.string.config_import_warning_suffix, summary.warnings.joinToString("; "))
                    } else {
                        ""
                    }
                    Toast.makeText(
                        uiCtx,
                        getString(R.string.config_import_success, parts.joinToString(", ")) + warnText,
                        Toast.LENGTH_LONG
                    ).show()
                    if (summary.accentChanged) {
                        activity?.recreate()
                    } else {
                        syncWidgetsFromPrefs()
                        refreshDynamicSummaries()
                    }
                }.onFailure { err ->
                    Toast.makeText(
                        uiCtx,
                        getString(R.string.config_import_failed, err.message ?: "Unknown error"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}
