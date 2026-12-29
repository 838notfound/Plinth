package com.plinth.clock.prefs

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.ColorRes
import androidx.annotation.FontRes
import androidx.annotation.StyleRes
import androidx.preference.PreferenceManager
import com.plinth.clock.R
import com.plinth.clock.timer.TimerSettings

enum class AccentOption(
    val key: String,
    @ColorRes val colorRes: Int,
    @StyleRes val appThemeRes: Int,
    @StyleRes val clockThemeRes: Int
) {
    TEAL("teal", R.color.plinth_accent_teal, R.style.Theme_Plinth_Teal, R.style.Theme_Plinth_Clock_Teal),
    AMBER("amber", R.color.plinth_accent_amber, R.style.Theme_Plinth_Amber, R.style.Theme_Plinth_Clock_Amber),
    BLUE_GREY("blue_grey", R.color.plinth_accent_blue_grey, R.style.Theme_Plinth_BlueGrey, R.style.Theme_Plinth_Clock_BlueGrey),
    RED("red", R.color.plinth_accent_red, R.style.Theme_Plinth_Red, R.style.Theme_Plinth_Clock_Red);

    companion object {
        fun fromKey(key: String?): AccentOption =
            values().firstOrNull { it.key == key } ?: TEAL
    }
}

enum class ClockFontOption(
    val key: String,
    @FontRes val displayFontRes: Int?,
    @FontRes val labelFontRes: Int?,
    val variableFontAsset: String? = null,
    val italicVariableFontAsset: String? = null
) {
    DEFAULT(
        key = "default",
        displayFontRes = null,
        labelFontRes = null,
        variableFontAsset = "fonts/roboto_vf.ttf",
        italicVariableFontAsset = "fonts/roboto_italic_vf.ttf"
    ),
    GOOGLE_SANS_FLEX(
        key = "google_sans_flex",
        displayFontRes = null,
        labelFontRes = null,
        variableFontAsset = "fonts/google_sans_flex_vf.ttf",
        italicVariableFontAsset = null
    ),
    MONTSERRAT(
        key = "montserrat",
        displayFontRes = null,
        labelFontRes = null,
        variableFontAsset = "fonts/montserrat_vf.ttf",
        italicVariableFontAsset = "fonts/montserrat_italic_vf.ttf"
    ),
    BARLOW_CONDENSED("barlow_condensed", R.font.barlow_condensed_light, R.font.barlow_condensed_medium),
    ROBOTO_MONO("roboto_mono", R.font.roboto_mono_light, R.font.roboto_mono_medium),
    RUBIK("rubik", R.font.rubik_light, R.font.rubik_medium),
    ROBOTO_SLAB("roboto_slab", R.font.roboto_slab_light, R.font.roboto_slab_medium),
    SPACE_GROTESK("space_grotesk", R.font.space_grotesk_light, R.font.space_grotesk_medium),
    INTER(
        key = "inter",
        displayFontRes = R.font.inter_light,
        labelFontRes = R.font.inter_medium,
        variableFontAsset = "fonts/inter_vf.ttf",
        italicVariableFontAsset = "fonts/inter_italic_vf.ttf"
    );

    val supportsVariableAxes: Boolean
        get() = ClockVariableFontSpec.axesFor(key).isNotEmpty()

    companion object {
        fun fromKey(key: String?): ClockFontOption =
            values().firstOrNull { it.key == key } ?: DEFAULT
    }
}

object PlinthPrefs {
    const val KEY_USE_24H = "pref_use_24h"
    const val KEY_SHOW_SECONDS = "pref_show_seconds"
    const val KEY_ACCENT_COLOR = "pref_accent_color"
    const val KEY_CLOCK_FONT = "pref_clock_font"
    const val KEY_CLOCK_FONT_AXES = "pref_clock_font_axes"
    const val KEY_CLOCK_FONT_AXES_JSON = "pref_clock_font_axes_json"
    const val KEY_CLOCK_FONT_APPLY_DATE = "pref_clock_font_apply_date"
    const val KEY_BURN_IN_SHIFT = "pref_burn_in_shift"
    const val KEY_AUTO_BRIGHTNESS_ENABLED = "pref_auto_brightness_enabled"
    const val KEY_DESK_BRIGHTNESS = "pref_desk_brightness"
    const val KEY_MEDIA_PRIORITIZE_PAGE = "pref_media_prioritize_page"
    const val KEY_ROUNDED_CORNERS_ENABLED = "pref_rounded_corners_enabled"
    const val KEY_CORNER_RADIUS_DP = "pref_corner_radius_dp"

    const val DEFAULT_CORNER_RADIUS_DP = 6

    const val KEY_AMBIENT_ENABLED = "pref_ambient_enabled"
    const val KEY_AMBIENT_START_MINUTES = "pref_ambient_start_minutes"
    const val KEY_AMBIENT_END_MINUTES = "pref_ambient_end_minutes"
    const val KEY_AMBIENT_DAYS_MASK = "pref_ambient_days_mask"
    const val KEY_AMBIENT_WAKE_SECONDS = "pref_ambient_wake_seconds"
    const val KEY_AMBIENT_WAKE_BRIGHTNESS = "pref_ambient_wake_brightness"
    const val KEY_NON_ROOT_BEHAVIOR = "pref_non_root_behavior"

    const val KEY_LIGHT_BLACKOUT_ENABLED = "pref_light_blackout_enabled"
    const val KEY_LIGHT_OFF_LUX = "pref_light_off_lux"
    const val KEY_LIGHT_ON_LUX = "pref_light_on_lux"
    const val KEY_LIGHT_DEBOUNCE_SECONDS = "pref_light_debounce_seconds"

    const val DEFAULT_LIGHT_OFF_LUX = 5
    const val DEFAULT_LIGHT_ON_LUX = 15
    const val DEFAULT_LIGHT_DEBOUNCE_SECONDS = 3

    const val KEY_ROOT_BACKLIGHT_ENABLED = "pref_root_backlight_enabled"
    const val KEY_ROOT_SYSFS_PATH = "pref_root_sysfs_path"
    const val KEY_ROOT_TEST_BACKLIGHT = "pref_root_test_backlight"
    const val KEY_BACKLIGHT_FORCED_ZERO = "pref_backlight_forced_zero"
    const val KEY_BACKLIGHT_LAST_BRIGHTNESS = "pref_backlight_last_brightness"

    const val KEY_DEFAULT_SNOOZE_MINUTES = "pref_default_snooze_minutes"
    const val KEY_ALARM_AUTO_DISMISS_MINUTES = "pref_alarm_auto_dismiss_minutes"
    const val KEY_DEFAULT_VOLUME_RAMP = "pref_default_volume_ramp"

    const val DEFAULT_ALARM_AUTO_DISMISS_MINUTES = 10

    const val KEY_CALENDAR_LOOKAHEAD = "pref_calendar_lookahead"
    const val KEY_CALENDAR_SYNC_BIRTHDAYS = "pref_calendar_sync_birthdays"
    const val KEY_CALENDAR_SYNC_TASKS = "pref_calendar_sync_tasks"
    const val KEY_CALENDAR_INCLUDE_UNDATED_TASKS = "pref_calendar_include_undated_tasks"
    const val KEY_CALENDAR_WEEK_START_MON = "pref_calendar_week_start_mon"
    const val KEY_CALENDAR_SYNC_INTERVAL_MIN = "pref_calendar_sync_interval_min"
    const val KEY_CALENDAR_HIDDEN_IDS = "pref_calendar_hidden_ids"
    const val KEY_CALENDAR_TIMEOUT_ENABLED = "pref_calendar_timeout_enabled"
    const val KEY_CALENDAR_TIMEOUT_SECONDS = "pref_calendar_timeout_seconds"

    const val DEFAULT_CALENDAR_TIMEOUT_SECONDS = 15

    const val KEY_WEB_SERVER_ENABLED = "pref_web_server_enabled"
    const val KEY_WEB_SERVER_PORT = "pref_web_server_port"
    const val KEY_WEB_SERVER_PIN = "pref_web_server_pin"

    const val DEFAULT_WEB_SERVER_PORT = 8420

    const val NON_ROOT_BLACK_SCREEN = "black_screen"
    const val NON_ROOT_DISPLAY_SLEEP = "display_sleep"

    const val LOOKAHEAD_7_DAYS = "7"
    const val LOOKAHEAD_14_DAYS = "14"
    const val LOOKAHEAD_30_DAYS = "30"
    const val LOOKAHEAD_60_DAYS = "60"
    const val LOOKAHEAD_MONTH_END = "month_end"

    const val DEFAULT_AMBIENT_START_MINUTES = 23 * 60 // 23:00
    const val DEFAULT_AMBIENT_END_MINUTES = 6 * 60 + 30 // 06:30

    private fun prefs(context: Context): SharedPreferences =
        PreferenceManager.getDefaultSharedPreferences(context)

    fun use24Hour(context: Context): Boolean =
        prefs(context).getBoolean(KEY_USE_24H, false)

    fun showSeconds(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_SECONDS, false)

    fun getAccentOption(context: Context): AccentOption =
        AccentOption.fromKey(prefs(context).getString(KEY_ACCENT_COLOR, AccentOption.TEAL.key))

    fun isBurnInShiftEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BURN_IN_SHIFT, true)

    fun isAutoBrightnessEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_BRIGHTNESS_ENABLED, false)

    fun setAutoBrightnessEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_BRIGHTNESS_ENABLED, enabled).apply()
    }

    fun getDeskBrightness(context: Context): Int =
        prefs(context).getInt(KEY_DESK_BRIGHTNESS, 50).coerceIn(1, 100)

    fun setDeskBrightness(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_DESK_BRIGHTNESS, percent.coerceIn(1, 100)).apply()
    }

    fun isMediaPrioritizePageEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MEDIA_PRIORITIZE_PAGE, true)

    fun setMediaPrioritizePageEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MEDIA_PRIORITIZE_PAGE, enabled).apply()
    }

    fun isRoundedCornersEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ROUNDED_CORNERS_ENABLED, true)

    fun setRoundedCornersEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ROUNDED_CORNERS_ENABLED, enabled).apply()
    }

    fun getCornerRadiusDp(context: Context): Int =
        prefs(context).getInt(KEY_CORNER_RADIUS_DP, DEFAULT_CORNER_RADIUS_DP).coerceIn(2, 12)

    fun setCornerRadiusDp(context: Context, dp: Int) {
        prefs(context).edit().putInt(KEY_CORNER_RADIUS_DP, dp.coerceIn(2, 12)).apply()
    }

    fun isAmbientEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AMBIENT_ENABLED, false)

    fun getAmbientStartMinutes(context: Context): Int =
        prefs(context).getInt(KEY_AMBIENT_START_MINUTES, DEFAULT_AMBIENT_START_MINUTES).coerceIn(0, 1439)

    fun getAmbientEndMinutes(context: Context): Int =
        prefs(context).getInt(KEY_AMBIENT_END_MINUTES, DEFAULT_AMBIENT_END_MINUTES).coerceIn(0, 1439)

    fun setAmbientStartMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_AMBIENT_START_MINUTES, minutes.coerceIn(0, 1439)).apply()
    }

    fun setAmbientEndMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_AMBIENT_END_MINUTES, minutes.coerceIn(0, 1439)).apply()
    }

    fun getAmbientDaysMask(context: Context): Int =
        prefs(context).getInt(KEY_AMBIENT_DAYS_MASK, 0b1111111)

    fun setAmbientDaysMask(context: Context, mask: Int) {
        prefs(context).edit().putInt(KEY_AMBIENT_DAYS_MASK, mask and 0b1111111).apply()
    }

    fun getAmbientWakeSeconds(context: Context): Int =
        prefs(context).getInt(KEY_AMBIENT_WAKE_SECONDS, 7).coerceIn(3, 30)

    fun getAmbientWakeBrightness(context: Context): Int =
        prefs(context).getInt(KEY_AMBIENT_WAKE_BRIGHTNESS, 15).coerceIn(1, 50)

    fun useNonRootDisplaySleep(context: Context): Boolean =
        prefs(context).getString(KEY_NON_ROOT_BEHAVIOR, NON_ROOT_BLACK_SCREEN) == NON_ROOT_DISPLAY_SLEEP

    fun isRootBacklightEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ROOT_BACKLIGHT_ENABLED, false)

    fun setRootBacklightEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ROOT_BACKLIGHT_ENABLED, enabled).apply()
    }

    fun getRootSysfsPath(context: Context): String =
        prefs(context).getString(KEY_ROOT_SYSFS_PATH, "")?.trim().orEmpty()

    fun setRootSysfsPath(context: Context, path: String) {
        prefs(context).edit().putString(KEY_ROOT_SYSFS_PATH, path.trim()).apply()
    }

    fun setBacklightForcedZero(context: Context, forcedZero: Boolean, lastBrightness: Int? = null) {
        val editor = prefs(context).edit().putBoolean(KEY_BACKLIGHT_FORCED_ZERO, forcedZero)
        if (lastBrightness != null) {
            editor.putInt(KEY_BACKLIGHT_LAST_BRIGHTNESS, lastBrightness)
        }
        editor.apply()
    }

    fun isBacklightForcedZero(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BACKLIGHT_FORCED_ZERO, false)

    fun getLastCachedBrightness(context: Context): Int =
        prefs(context).getInt(KEY_BACKLIGHT_LAST_BRIGHTNESS, -1)

    fun getDefaultSnoozeMinutes(context: Context): Int {
        val raw = prefs(context).all[KEY_DEFAULT_SNOOZE_MINUTES]
        val parsed = when (raw) {
            is Int -> raw
            is String -> raw.toIntOrNull()
            else -> null
        } ?: 9
        return parsed.coerceIn(1, 60)
    }

    fun getAlarmAutoDismissMinutes(context: Context): Int {
        val raw = prefs(context).all[KEY_ALARM_AUTO_DISMISS_MINUTES]
        val parsed = when (raw) {
            is Int -> raw
            is String -> raw.toIntOrNull()
            else -> null
        } ?: DEFAULT_ALARM_AUTO_DISMISS_MINUTES
        return parsed.coerceIn(0, 60)
    }

    fun isDefaultVolumeRamp(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEFAULT_VOLUME_RAMP, true)

    fun getCalendarLookaheadOption(context: Context): String =
        prefs(context).getString(KEY_CALENDAR_LOOKAHEAD, LOOKAHEAD_14_DAYS) ?: LOOKAHEAD_14_DAYS

    fun isSyncBirthdaysEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALENDAR_SYNC_BIRTHDAYS, true)

    fun isSyncTasksEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALENDAR_SYNC_TASKS, true)

    fun includeUndatedTasks(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALENDAR_INCLUDE_UNDATED_TASKS, true)

    fun isCalendarWeekStartMonday(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALENDAR_WEEK_START_MON, true)

    fun getCalendarSyncIntervalMinutes(context: Context): Int {
        val raw = prefs(context).all[KEY_CALENDAR_SYNC_INTERVAL_MIN]
        val parsed = when (raw) {
            is Int -> raw
            is String -> raw.toIntOrNull()
            else -> null
        } ?: 60
        return parsed.coerceAtLeast(0)
    }

    fun getHiddenCalendarIds(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_CALENDAR_HIDDEN_IDS, emptySet())?.toSet() ?: emptySet()

    fun setHiddenCalendarIds(context: Context, hiddenIds: Set<String>) {
        prefs(context).edit().putStringSet(KEY_CALENDAR_HIDDEN_IDS, hiddenIds.toSet()).apply()
    }

    fun isCalendarTimeoutEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CALENDAR_TIMEOUT_ENABLED, true)

    fun setCalendarTimeoutEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALENDAR_TIMEOUT_ENABLED, enabled).apply()
    }

    fun getCalendarTimeoutSeconds(context: Context): Int =
        prefs(context).getInt(KEY_CALENDAR_TIMEOUT_SECONDS, DEFAULT_CALENDAR_TIMEOUT_SECONDS).coerceIn(5, 120)

    fun setCalendarTimeoutSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_CALENDAR_TIMEOUT_SECONDS, seconds.coerceIn(5, 120)).apply()
    }

    fun isWebServerEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_WEB_SERVER_ENABLED, true)

    fun setWebServerEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_WEB_SERVER_ENABLED, enabled).apply()
    }

    fun getPreferredWebServerPort(context: Context): Int {
        val raw = prefs(context).all[KEY_WEB_SERVER_PORT]
        val parsed = when (raw) {
            is Int -> raw
            is String -> raw.toIntOrNull()
            else -> null
        } ?: DEFAULT_WEB_SERVER_PORT
        return if (parsed == 0 || parsed in 1024..65535) parsed else DEFAULT_WEB_SERVER_PORT
    }

    fun setPreferredWebServerPort(context: Context, port: Int) {
        val safe = if (port == 0 || port in 1024..65535) port else DEFAULT_WEB_SERVER_PORT
        prefs(context).edit().putInt(KEY_WEB_SERVER_PORT, safe).apply()
    }

    fun getWebServerPin(context: Context): String =
        prefs(context).getString(KEY_WEB_SERVER_PIN, "")?.trim().orEmpty()

    fun setWebServerPin(context: Context, pin: String) {
        prefs(context).edit().putString(KEY_WEB_SERVER_PIN, pin.trim()).apply()
    }

    fun setUse24Hour(context: Context, use24h: Boolean) {
        prefs(context).edit().putBoolean(KEY_USE_24H, use24h).apply()
    }

    fun setShowSeconds(context: Context, showSeconds: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_SECONDS, showSeconds).apply()
    }

    fun setAccentOption(context: Context, key: String) {
        prefs(context).edit().putString(KEY_ACCENT_COLOR, AccentOption.fromKey(key).key).apply()
    }

    fun getClockFontOption(context: Context): ClockFontOption =
        ClockFontOption.fromKey(prefs(context).getString(KEY_CLOCK_FONT, ClockFontOption.DEFAULT.key))

    fun setClockFontOption(context: Context, key: String) {
        prefs(context).edit().putString(KEY_CLOCK_FONT, ClockFontOption.fromKey(key).key).apply()
    }

    fun getAllClockFontAxes(context: Context): Map<String, Map<String, Float>> {
        val raw = prefs(context).getString(KEY_CLOCK_FONT_AXES_JSON, "").orEmpty()
        return ClockVariableFontSpec.parseAllAxesJson(raw)
    }

    fun getClockFontAxesFor(context: Context, fontKey: String): Map<String, Float> =
        getAllClockFontAxes(context)[fontKey].orEmpty()

    fun setClockFontAxesFor(context: Context, fontKey: String, axes: Map<String, Float>) {
        val all = getAllClockFontAxes(context).toMutableMap()
        if (axes.isEmpty()) {
            all.remove(fontKey)
        } else {
            all[fontKey] = axes.toMap()
        }
        setAllClockFontAxes(context, all)
    }

    fun setAllClockFontAxes(context: Context, allAxes: Map<String, Map<String, Float>>) {
        prefs(context).edit()
            .putString(KEY_CLOCK_FONT_AXES_JSON, ClockVariableFontSpec.serializeAllAxes(allAxes))
            .apply()
    }

    fun applyClockFontToDate(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLOCK_FONT_APPLY_DATE, false)

    fun setApplyClockFontToDate(context: Context, apply: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLOCK_FONT_APPLY_DATE, apply).apply()
    }

    fun setBurnInShiftEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BURN_IN_SHIFT, enabled).apply()
    }

    fun setAmbientEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AMBIENT_ENABLED, enabled).apply()
    }

    fun setAmbientWakeSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_AMBIENT_WAKE_SECONDS, seconds.coerceIn(3, 30)).apply()
    }

    fun setAmbientWakeBrightness(context: Context, percent: Int) {
        prefs(context).edit().putInt(KEY_AMBIENT_WAKE_BRIGHTNESS, percent.coerceIn(1, 50)).apply()
    }

    fun getNonRootBehavior(context: Context): String =
        prefs(context).getString(KEY_NON_ROOT_BEHAVIOR, NON_ROOT_BLACK_SCREEN) ?: NON_ROOT_BLACK_SCREEN

    fun setNonRootBehavior(context: Context, behavior: String) {
        val safe = if (behavior == NON_ROOT_DISPLAY_SLEEP) NON_ROOT_DISPLAY_SLEEP else NON_ROOT_BLACK_SCREEN
        prefs(context).edit().putString(KEY_NON_ROOT_BEHAVIOR, safe).apply()
    }

    fun isLightBlackoutEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LIGHT_BLACKOUT_ENABLED, false)

    fun setLightBlackoutEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_LIGHT_BLACKOUT_ENABLED, enabled).apply()
    }

    fun getLightOffLux(context: Context): Int =
        prefs(context).getInt(KEY_LIGHT_OFF_LUX, DEFAULT_LIGHT_OFF_LUX).coerceIn(0, 2000)

    fun setLightOffLux(context: Context, lux: Int) {
        prefs(context).edit().putInt(KEY_LIGHT_OFF_LUX, lux.coerceIn(0, 2000)).apply()
    }

    fun getLightOnLux(context: Context): Int {
        val off = getLightOffLux(context)
        return prefs(context).getInt(KEY_LIGHT_ON_LUX, DEFAULT_LIGHT_ON_LUX).coerceIn(off, 5000)
    }

    fun setLightOnLux(context: Context, lux: Int) {
        val off = getLightOffLux(context)
        prefs(context).edit().putInt(KEY_LIGHT_ON_LUX, lux.coerceIn(off, 5000)).apply()
    }

    fun getLightDebounceSeconds(context: Context): Int =
        prefs(context).getInt(KEY_LIGHT_DEBOUNCE_SECONDS, DEFAULT_LIGHT_DEBOUNCE_SECONDS).coerceIn(1, 30)

    fun setLightDebounceSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_LIGHT_DEBOUNCE_SECONDS, seconds.coerceIn(1, 30)).apply()
    }

    fun setDefaultSnoozeMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putString(KEY_DEFAULT_SNOOZE_MINUTES, minutes.coerceIn(1, 60).toString()).apply()
    }

    fun setAlarmAutoDismissMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putString(KEY_ALARM_AUTO_DISMISS_MINUTES, minutes.coerceIn(0, 60).toString()).apply()
    }

    fun setDefaultVolumeRamp(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEFAULT_VOLUME_RAMP, enabled).apply()
    }

    fun setCalendarLookaheadOption(context: Context, option: String) {
        prefs(context).edit().putString(KEY_CALENDAR_LOOKAHEAD, option).apply()
    }

    fun setSyncBirthdaysEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALENDAR_SYNC_BIRTHDAYS, enabled).apply()
    }

    fun setSyncTasksEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALENDAR_SYNC_TASKS, enabled).apply()
    }

    fun setIncludeUndatedTasks(context: Context, include: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALENDAR_INCLUDE_UNDATED_TASKS, include).apply()
    }

    fun setCalendarWeekStartMonday(context: Context, startMon: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALENDAR_WEEK_START_MON, startMon).apply()
    }

    fun setCalendarSyncIntervalMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putString(KEY_CALENDAR_SYNC_INTERVAL_MIN, minutes.coerceAtLeast(0).toString()).apply()
    }

    fun wasStoragePromptShown(context: Context): Boolean =
        prefs(context).getBoolean("pref_storage_prompt_shown", false)

    fun setStoragePromptShown(context: Context, shown: Boolean) {
        prefs(context).edit().putBoolean("pref_storage_prompt_shown", shown).apply()
    }

    fun getTimerSettings(context: Context): TimerSettings {
        val p = prefs(context)
        return TimerSettings(
            timerSoundUri = p.getString("pref_timer_sound_uri", TimerSettings.BUILTIN_TIMER_CHIME)
                ?: TimerSettings.BUILTIN_TIMER_CHIME,
            pomodoroTransitionSoundUri = p.getString(
                "pref_pomo_transition_sound_uri",
                TimerSettings.BUILTIN_POMODORO_TRANSITION
            ) ?: TimerSettings.BUILTIN_POMODORO_TRANSITION,
            pomodoroCompleteSoundUri = p.getString(
                "pref_pomo_complete_sound_uri",
                TimerSettings.BUILTIN_POMODORO_COMPLETE
            ) ?: TimerSettings.BUILTIN_POMODORO_COMPLETE,
            timerVolumePercent = p.getInt("pref_timer_volume_pct", 75).coerceIn(5, 100),
            pomodoroVolumePercent = p.getInt("pref_pomo_volume_pct", 35).coerceIn(5, 100),
            autoSwitchOnRemoteStart = p.getBoolean("pref_timer_auto_switch_remote", true),
            pauseOnAlarm = p.getBoolean("pref_timer_pause_on_alarm", false),
            autoStartPomodoroBreaks = p.getBoolean("pref_pomo_auto_start_breaks", true)
        )
    }

    fun setTimerSettings(context: Context, s: TimerSettings) {
        prefs(context).edit()
            .putString("pref_timer_sound_uri", s.timerSoundUri)
            .putString("pref_pomo_transition_sound_uri", s.pomodoroTransitionSoundUri)
            .putString("pref_pomo_complete_sound_uri", s.pomodoroCompleteSoundUri)
            .putInt("pref_timer_volume_pct", s.timerVolumePercent.coerceIn(5, 100))
            .putInt("pref_pomo_volume_pct", s.pomodoroVolumePercent.coerceIn(5, 100))
            .putBoolean("pref_timer_auto_switch_remote", s.autoSwitchOnRemoteStart)
            .putBoolean("pref_timer_pause_on_alarm", s.pauseOnAlarm)
            .putBoolean("pref_pomo_auto_start_breaks", s.autoStartPomodoroBreaks)
            .apply()
    }

    fun getSavedPomodoroTreeJson(context: Context): String =
        prefs(context).getString("pref_pomodoro_saved_tree_json", "").orEmpty()

    fun setSavedPomodoroTreeJson(context: Context, json: String) {
        prefs(context).edit().putString("pref_pomodoro_saved_tree_json", json).apply()
    }

    fun getSavedPomodoroTotalMinutes(context: Context): Int =
        prefs(context).getInt("pref_pomodoro_saved_total_min", 120).coerceIn(1, 720)

    fun setSavedPomodoroTotalMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt("pref_pomodoro_saved_total_min", minutes.coerceIn(1, 720)).apply()
    }
}
