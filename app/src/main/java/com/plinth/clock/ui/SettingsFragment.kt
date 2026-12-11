package com.plinth.clock.ui

import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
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
import com.plinth.clock.calendar.CalendarRepository
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleAuthManager
import com.plinth.clock.calendar.GoogleOAuthConfig
import com.plinth.clock.calendar.GoogleOAuthParser
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.databinding.DialogOauthCredentialsBinding
import com.plinth.clock.databinding.DialogOauthSigninBinding
import com.plinth.clock.prefs.PlinthPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsFragment : PreferenceFragmentCompat() {

    private var startTimePref: Preference? = null
    private var endTimePref: Preference? = null
    private var daysPref: Preference? = null
    private var rootTogglePref: SwitchPreferenceCompat? = null
    private var sysfsPathPref: Preference? = null
    private var testBacklightPref: Preference? = null
    private var oauthCredsPref: Preference? = null
    private var googleAccountPref: Preference? = null
    private var syncNowPref: Preference? = null
    private var visibleCalendarsPref: Preference? = null

    private var lastDetectedPath: String? = null
    private var lastMaxBrightness: Int = 255
    private var pendingCredentialsDialogBinding: DialogOauthCredentialsBinding? = null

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

        findPreference<SwitchPreferenceCompat>(PlinthPrefs.KEY_USE_24H)?.setOnPreferenceChangeListener { _, newValue ->
            val use24 = newValue as? Boolean ?: false
            updateScheduleTimeSummaries(use24)
            true
        }

        findPreference<ListPreference>(PlinthPrefs.KEY_ACCENT_COLOR)?.setOnPreferenceChangeListener { _, _ ->
            activity?.recreate()
            true
        }

        setupCalendarPreferences()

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
        updateScheduleTimeSummaries(PlinthPrefs.use24Hour(ctx))
        daysPref?.summary = AlarmTimeCalculator.formatDaysSummary(PlinthPrefs.getAmbientDaysMask(ctx))
        updateSysfsSummary()
        refreshCalendarSummaries()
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
