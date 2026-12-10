package com.plinth.clock.ui

import android.app.TimePickerDialog
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.plinth.clock.R
import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmTimeCalculator
import com.plinth.clock.ambient.AmbientScheduleEvaluator
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.prefs.PlinthPrefs

class SettingsFragment : PreferenceFragmentCompat() {

    private var startTimePref: Preference? = null
    private var endTimePref: Preference? = null
    private var daysPref: Preference? = null
    private var rootTogglePref: SwitchPreferenceCompat? = null
    private var sysfsPathPref: Preference? = null
    private var testBacklightPref: Preference? = null
    private var lastDetectedPath: String? = null
    private var lastMaxBrightness: Int = 255

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.preferences, rootKey)

        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_USE_24H)?.setOnPreferenceChangeListener { _, newValue ->
            val use24 = newValue as? Boolean ?: false
            updateScheduleTimeSummaries(use24)
            true
        }

        findPreference<ListPreference>(PlinthPrefs.KEY_ACCENT_COLOR)?.setOnPreferenceChangeListener { _, _ ->
            activity?.recreate()
            true
        }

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

    override fun onResume() {
        super.onResume()
        testBacklightPref?.isEnabled = true
        testBacklightPref?.setSummary(R.string.pref_summary_root_test)
        refreshDynamicSummaries()
        if (PlinthPrefs.isRootBacklightEnabled(requireContext())) {
            probeSysfsDisplay()
        }
    }

    override fun onPause() {
        super.onPause()
        BacklightController.cancelPendingTestTimer()
        if (BacklightController.isBacklightCurrentlyZero()) {
            BacklightController.restoreOriginalBrightness(requireContext())
        }
    }

    private fun refreshDynamicSummaries() {
        val ctx = context ?: return
        updateScheduleTimeSummaries(PlinthPrefs.use24Hour(ctx))
        daysPref?.summary = AlarmTimeCalculator.formatDaysSummary(PlinthPrefs.getAmbientDaysMask(ctx))
        updateSysfsSummary()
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

    private fun showSysfsOverrideDialog() {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = getString(R.string.pref_sysfs_hint)
            setText(PlinthPrefs.getRootSysfsPath(ctx).ifBlank { lastDetectedPath.orEmpty() })
            setSelection(text.length)
        }
        val marginPx = (24 * resources.displayMetrics.density).toInt()
        val container = FrameLayout(ctx).apply {
            setPadding(marginPx, marginPx / 2, marginPx, 0)
            addView(input)
        }

        AlertDialog.Builder(ctx)
            .setTitle(R.string.pref_title_root_sysfs_path)
            .setView(container)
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
}
