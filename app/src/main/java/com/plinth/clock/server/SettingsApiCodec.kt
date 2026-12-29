package com.plinth.clock.server

import android.content.Context
import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.ambient.AmbientLightState
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.prefs.ClockFontOption
import com.plinth.clock.prefs.ClockVariableFontSpec
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class PlinthSettingsSnapshot(
    val use24Hour: Boolean,
    val showSeconds: Boolean,
    val accentColor: String,
    val clockFont: String,
    val applyFontToDate: Boolean,
    val burnInShift: Boolean,
    val deskBrightness: Int,
    val lookahead: String,
    val syncBirthdays: Boolean,
    val syncTasks: Boolean,
    val includeUndatedTasks: Boolean,
    val weekStartMonday: Boolean,
    val syncIntervalMinutes: Int,
    val hiddenCalendarIds: List<String>,
    val ambientEnabled: Boolean,
    val ambientStartMinutes: Int,
    val ambientEndMinutes: Int,
    val ambientDaysMask: Int,
    val ambientWakeSeconds: Int,
    val ambientWakeBrightness: Int,
    val nonRootBehavior: String,
    val lightBlackoutEnabled: Boolean,
    val lightOffLux: Int,
    val lightOnLux: Int,
    val lightDebounceSeconds: Int,
    val lightSensorAvailable: Boolean,
    val rootEnabled: Boolean,
    val rootSysfsPathOverride: String,
    val detectedSysfsPath: String?,
    val maxBrightness: Int,
    val defaultSnoozeMinutes: Int,
    val autoDismissMinutes: Int,
    val defaultVolumeRamp: Boolean,
    val webServerEnabled: Boolean,
    val preferredWebPort: Int,
    val activeWebPort: Int,
    val webPinSet: Boolean,
    val allFilesGranted: Boolean,
    val soundsFolder: String,
    val clockFontAxes: Map<String, Map<String, Float>> = emptyMap(),
    val autoBrightness: Boolean = false,
    val mediaPrioritizePage: Boolean = true,
    val roundedCorners: Boolean = true,
    val cornerRadiusDp: Int = PlinthPrefs.DEFAULT_CORNER_RADIUS_DP,
    val calendarIdleTimeoutEnabled: Boolean = true,
    val calendarIdleTimeoutSeconds: Int = PlinthPrefs.DEFAULT_CALENDAR_TIMEOUT_SECONDS
)

data class SettingsPatchResult(
    val updated: PlinthSettingsSnapshot,
    val newWebPin: String?, // non-null only when JSON explicitly provided "pin"
    val rootEnablingRequested: Boolean,
    val calendarConfigChanged: Boolean,
    val webServerConfigChanged: Boolean,
    val alarmScheduleConfigChanged: Boolean
)

object SettingsApiCodec {

    const val ACTION_SETTINGS_CHANGED = "com.plinth.clock.action.SETTINGS_CHANGED"

    private val VALID_ACCENTS = setOf("teal", "amber", "blue_grey", "red")
    private val VALID_CLOCK_FONTS = ClockFontOption.values().map { it.key }.toSet()
    private val VALID_LOOKAHEADS = setOf("7", "14", "30", "60", "month_end")
    private val VALID_SYNC_INTERVALS = setOf(0, 30, 60, 180)
    private val VALID_SNOOZE_MINUTES = setOf(5, 9, 10, 15, 20, 30)
    private val VALID_AUTO_DISMISS_MINUTES = setOf(0, 1, 2, 5, 10, 15, 30)
    private val VALID_NON_ROOT = setOf(
        PlinthPrefs.NON_ROOT_BLACK_SCREEN,
        PlinthPrefs.NON_ROOT_DISPLAY_SLEEP
    )

    fun snapshotToJson(s: PlinthSettingsSnapshot): JSONObject {
        return JSONObject().apply {
            put(
                "clock",
                JSONObject().apply {
                    put("use24Hour", s.use24Hour)
                    put("showSeconds", s.showSeconds)
                    put("accentColor", s.accentColor)
                    put("clockFont", s.clockFont)
                    put("applyFontToDate", s.applyFontToDate)
                    put("fontAxes", ClockVariableFontSpec.allAxesToJson(s.clockFontAxes))
                    put("supportedFontAxes", ClockVariableFontSpec.supportedAxesDescriptorToJson())
                    put("burnInShift", s.burnInShift)
                    put("autoBrightness", s.autoBrightness)
                    put("deskBrightness", s.deskBrightness)
                    put("mediaPrioritizePage", s.mediaPrioritizePage)
                    put("roundedCorners", s.roundedCorners)
                    put("cornerRadiusDp", s.cornerRadiusDp)
                }
            )
            put(
                "calendar",
                JSONObject().apply {
                    put("lookahead", s.lookahead)
                    put("syncBirthdays", s.syncBirthdays)
                    put("syncTasks", s.syncTasks)
                    put("includeUndatedTasks", s.includeUndatedTasks)
                    put("weekStartMonday", s.weekStartMonday)
                    put("syncIntervalMinutes", s.syncIntervalMinutes)
                    put("hiddenCalendarIds", JSONArray(s.hiddenCalendarIds))
                    put("idleTimeoutEnabled", s.calendarIdleTimeoutEnabled)
                    put("idleTimeoutSeconds", s.calendarIdleTimeoutSeconds)
                }
            )
            put(
                "ambient",
                JSONObject().apply {
                    put("enabled", s.ambientEnabled)
                    put("startMinutes", s.ambientStartMinutes)
                    put("endMinutes", s.ambientEndMinutes)
                    put("startTime", formatHhMm(s.ambientStartMinutes))
                    put("endTime", formatHhMm(s.ambientEndMinutes))
                    put("daysMask", s.ambientDaysMask)
                    put("days", AlarmApiCodec.daysMaskToArray(s.ambientDaysMask))
                    put("wakeSeconds", s.ambientWakeSeconds)
                    put("wakeBrightness", s.ambientWakeBrightness)
                    put("nonRootBehavior", s.nonRootBehavior)
                }
            )
            put(
                "lightBlackout",
                JSONObject().apply {
                    put("enabled", s.lightBlackoutEnabled)
                    put("turnOffLux", s.lightOffLux)
                    put("turnOnLux", s.lightOnLux)
                    put("debounceSeconds", s.lightDebounceSeconds)
                    put("sensorAvailable", s.lightSensorAvailable)
                }
            )
            put(
                "root",
                JSONObject().apply {
                    put("enabled", s.rootEnabled)
                    put("sysfsPathOverride", s.rootSysfsPathOverride)
                    put("detectedSysfsPath", s.detectedSysfsPath ?: JSONObject.NULL)
                    put("maxBrightness", s.maxBrightness)
                }
            )
            put(
                "alarms",
                JSONObject().apply {
                    put("defaultSnoozeMinutes", s.defaultSnoozeMinutes)
                    put("autoDismissMinutes", s.autoDismissMinutes)
                    put("defaultVolumeRamp", s.defaultVolumeRamp)
                }
            )
            put(
                "webServer",
                JSONObject().apply {
                    put("enabled", s.webServerEnabled)
                    put("preferredPort", s.preferredWebPort)
                    put("activePort", s.activeWebPort)
                    put("pinSet", s.webPinSet)
                }
            )
            put(
                "storage",
                JSONObject().apply {
                    put("allFilesGranted", s.allFilesGranted)
                    put("soundsFolder", s.soundsFolder)
                }
            )
        }
    }

    fun parseSettingsPatch(rawBody: String, current: PlinthSettingsSnapshot): Result<SettingsPatchResult> {
        val rootObj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }

        val clockObj = rootObj.optJSONObject("clock")
        val calObj = rootObj.optJSONObject("calendar")
        val ambientObj = rootObj.optJSONObject("ambient")
        val lightObj = rootObj.optJSONObject("lightBlackout")
        val rootHwObj = rootObj.optJSONObject("root")
        val alarmsObj = rootObj.optJSONObject("alarms")
        val webObj = rootObj.optJSONObject("webServer")

        // Clock settings
        val use24Hour = clockObj?.optBooleanOrNull("use24Hour") ?: current.use24Hour
        val showSeconds = clockObj?.optBooleanOrNull("showSeconds") ?: current.showSeconds
        val accentColor = if (clockObj != null && clockObj.has("accentColor")) {
            val raw = clockObj.optString("accentColor", "").trim().lowercase(Locale.US)
            if (raw !in VALID_ACCENTS) {
                return Result.failure(IllegalArgumentException("'clock.accentColor' must be teal, amber, blue_grey, or red"))
            }
            raw
        } else {
            current.accentColor
        }
        val clockFont = if (clockObj != null && clockObj.has("clockFont")) {
            val raw = clockObj.optString("clockFont", "").trim().lowercase(Locale.US)
            if (raw !in VALID_CLOCK_FONTS) {
                return Result.failure(
                    IllegalArgumentException(
                        "'clock.clockFont' must be default, google_sans_flex, montserrat, barlow_condensed, roboto_mono, rubik, roboto_slab, space_grotesk, or inter"
                    )
                )
            }
            raw
        } else {
            current.clockFont
        }
        val clockFontAxes = if (clockObj != null && clockObj.has("fontAxes") && !clockObj.isNull("fontAxes")) {
            val axesObj = clockObj.optJSONObject("fontAxes")
                ?: return Result.failure(IllegalArgumentException("'clock.fontAxes' must be a JSON object"))
            ClockVariableFontSpec.parseAxesPatchObject(axesObj, current.clockFontAxes)
                .getOrElse { return Result.failure(it) }
        } else {
            current.clockFontAxes
        }
        val applyFontToDate = clockObj?.optBooleanOrNull("applyFontToDate") ?: current.applyFontToDate
        val burnInShift = clockObj?.optBooleanOrNull("burnInShift") ?: current.burnInShift
        val autoBrightness = clockObj?.optBooleanOrNull("autoBrightness") ?: current.autoBrightness
        val deskBrightness = if (clockObj != null && clockObj.has("deskBrightness")) {
            val v = clockObj.optInt("deskBrightness", -1)
            if (v !in 1..100) return Result.failure(IllegalArgumentException("'clock.deskBrightness' must be 1..100"))
            v
        } else {
            current.deskBrightness
        }
        val mediaPrioritizePage = clockObj?.optBooleanOrNull("mediaPrioritizePage") ?: current.mediaPrioritizePage
        val roundedCorners = clockObj?.optBooleanOrNull("roundedCorners") ?: current.roundedCorners
        val cornerRadiusDp = if (clockObj != null && clockObj.has("cornerRadiusDp")) {
            val v = clockObj.optInt("cornerRadiusDp", -1)
            if (v !in 2..12) return Result.failure(IllegalArgumentException("'clock.cornerRadiusDp' must be 2..12"))
            v
        } else {
            current.cornerRadiusDp
        }

        // Calendar settings
        val lookahead = if (calObj != null && calObj.has("lookahead")) {
            val v = calObj.optString("lookahead", "").trim()
            if (v !in VALID_LOOKAHEADS) {
                return Result.failure(IllegalArgumentException("'calendar.lookahead' must be 7, 14, 30, 60, or month_end"))
            }
            v
        } else {
            current.lookahead
        }
        val syncBirthdays = calObj?.optBooleanOrNull("syncBirthdays") ?: current.syncBirthdays
        val syncTasks = calObj?.optBooleanOrNull("syncTasks") ?: current.syncTasks
        val includeUndatedTasks = calObj?.optBooleanOrNull("includeUndatedTasks") ?: current.includeUndatedTasks
        val weekStartMonday = calObj?.optBooleanOrNull("weekStartMonday") ?: current.weekStartMonday
        val syncIntervalMinutes = if (calObj != null && calObj.has("syncIntervalMinutes")) {
            val v = calObj.optInt("syncIntervalMinutes", -1)
            if (v !in VALID_SYNC_INTERVALS) {
                return Result.failure(IllegalArgumentException("'calendar.syncIntervalMinutes' must be 0, 30, 60, or 180"))
            }
            v
        } else {
            current.syncIntervalMinutes
        }
        val hiddenCalendarIds = if (calObj != null && calObj.has("hiddenCalendarIds")) {
            val arr = calObj.optJSONArray("hiddenCalendarIds")
                ?: return Result.failure(IllegalArgumentException("'calendar.hiddenCalendarIds' must be an array"))
            val ids = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "").trim()
                if (id.isNotEmpty()) ids.add(id)
            }
            ids.distinct()
        } else {
            current.hiddenCalendarIds
        }
        val calendarIdleTimeoutEnabled = calObj?.optBooleanOrNull("idleTimeoutEnabled") ?: current.calendarIdleTimeoutEnabled
        val calendarIdleTimeoutSeconds = if (calObj != null && calObj.has("idleTimeoutSeconds")) {
            val v = calObj.optInt("idleTimeoutSeconds", -1)
            if (v !in 5..120) {
                return Result.failure(IllegalArgumentException("'calendar.idleTimeoutSeconds' must be 5..120"))
            }
            v
        } else {
            current.calendarIdleTimeoutSeconds
        }

        // Ambient & proximity wake
        val ambientEnabled = ambientObj?.optBooleanOrNull("enabled") ?: current.ambientEnabled
        val ambientStartMinutes = parseMinuteField(ambientObj, "startMinutes", "startTime", current.ambientStartMinutes)
            .getOrElse { return Result.failure(it) }
        val ambientEndMinutes = parseMinuteField(ambientObj, "endMinutes", "endTime", current.ambientEndMinutes)
            .getOrElse { return Result.failure(it) }
        val ambientDaysMask = if (ambientObj != null && ambientObj.has("days") && !ambientObj.isNull("days")) {
            val arr = ambientObj.optJSONArray("days")
                ?: return Result.failure(IllegalArgumentException("'ambient.days' must be a JSON array"))
            AlarmApiCodec.parseDaysArray(arr).getOrElse { return Result.failure(it) }
        } else if (ambientObj != null && ambientObj.has("daysMask")) {
            val m = ambientObj.optInt("daysMask", -1)
            if (m !in 0..AlarmItem.ALL_DAYS) {
                return Result.failure(IllegalArgumentException("'ambient.daysMask' must be 0..127"))
            }
            m
        } else {
            current.ambientDaysMask
        }
        val ambientWakeSeconds = if (ambientObj != null && ambientObj.has("wakeSeconds")) {
            val v = ambientObj.optInt("wakeSeconds", -1)
            if (v !in 3..30) return Result.failure(IllegalArgumentException("'ambient.wakeSeconds' must be 3..30"))
            v
        } else {
            current.ambientWakeSeconds
        }
        val ambientWakeBrightness = if (ambientObj != null && ambientObj.has("wakeBrightness")) {
            val v = ambientObj.optInt("wakeBrightness", -1)
            if (v !in 1..50) return Result.failure(IllegalArgumentException("'ambient.wakeBrightness' must be 1..50"))
            v
        } else {
            current.ambientWakeBrightness
        }
        val nonRootBehavior = if (ambientObj != null && ambientObj.has("nonRootBehavior")) {
            val v = ambientObj.optString("nonRootBehavior", "").trim()
            if (v !in VALID_NON_ROOT) {
                return Result.failure(IllegalArgumentException("'ambient.nonRootBehavior' must be black_screen or display_sleep"))
            }
            v
        } else {
            current.nonRootBehavior
        }

        // Auto ambient light blackout
        val lightBlackoutEnabled = lightObj?.optBooleanOrNull("enabled") ?: current.lightBlackoutEnabled
        val lightOffLux = if (lightObj != null && lightObj.has("turnOffLux")) {
            val v = lightObj.optInt("turnOffLux", -1)
            if (v !in 0..2000) {
                return Result.failure(IllegalArgumentException("'lightBlackout.turnOffLux' must be 0..2000"))
            }
            v
        } else {
            current.lightOffLux
        }
        val lightOnLux = if (lightObj != null && lightObj.has("turnOnLux")) {
            val v = lightObj.optInt("turnOnLux", -1)
            if (v !in 0..5000) {
                return Result.failure(IllegalArgumentException("'lightBlackout.turnOnLux' must be 0..5000"))
            }
            v
        } else {
            current.lightOnLux
        }
        if (lightOnLux < lightOffLux) {
            return Result.failure(IllegalArgumentException("'lightBlackout.turnOnLux' must be >= 'turnOffLux'"))
        }
        val lightDebounceSeconds = if (lightObj != null && lightObj.has("debounceSeconds")) {
            val v = lightObj.optInt("debounceSeconds", -1)
            if (v !in 1..30) {
                return Result.failure(IllegalArgumentException("'lightBlackout.debounceSeconds' must be 1..30"))
            }
            v
        } else {
            current.lightDebounceSeconds
        }

        // Root hardware control
        val rootEnabled = rootHwObj?.optBooleanOrNull("enabled") ?: current.rootEnabled
        val rootSysfsPathOverride = if (rootHwObj != null && rootHwObj.has("sysfsPathOverride")) {
            rootHwObj.optString("sysfsPathOverride", "").trim().take(256)
        } else {
            current.rootSysfsPathOverride
        }

        // Alarms defaults
        val defaultSnoozeMinutes = if (alarmsObj != null && alarmsObj.has("defaultSnoozeMinutes")) {
            val v = alarmsObj.optInt("defaultSnoozeMinutes", -1)
            if (v !in VALID_SNOOZE_MINUTES) {
                return Result.failure(IllegalArgumentException("'alarms.defaultSnoozeMinutes' must be 5, 9, 10, 15, 20, or 30"))
            }
            v
        } else {
            current.defaultSnoozeMinutes
        }
        val autoDismissMinutes = if (alarmsObj != null && alarmsObj.has("autoDismissMinutes")) {
            val v = alarmsObj.optInt("autoDismissMinutes", -1)
            if (v !in VALID_AUTO_DISMISS_MINUTES) {
                return Result.failure(IllegalArgumentException("'alarms.autoDismissMinutes' must be 0, 1, 2, 5, 10, 15, or 30"))
            }
            v
        } else {
            current.autoDismissMinutes
        }
        val defaultVolumeRamp = alarmsObj?.optBooleanOrNull("defaultVolumeRamp") ?: current.defaultVolumeRamp

        // Web server config
        val webServerEnabled = webObj?.optBooleanOrNull("enabled") ?: current.webServerEnabled
        val preferredWebPort = if (webObj != null && webObj.has("preferredPort")) {
            val p = webObj.optInt("preferredPort", -1)
            if (p != 0 && p !in 1024..65535) {
                return Result.failure(IllegalArgumentException("'webServer.preferredPort' must be 0 or 1024..65535"))
            }
            p
        } else {
            current.preferredWebPort
        }
        val newWebPin: String? = if (webObj != null && webObj.has("pin")) {
            if (webObj.isNull("pin")) "" else webObj.optString("pin", "").trim().take(32)
        } else {
            null
        }

        val updated = current.copy(
            use24Hour = use24Hour,
            showSeconds = showSeconds,
            accentColor = accentColor,
            clockFont = clockFont,
            applyFontToDate = applyFontToDate,
            clockFontAxes = clockFontAxes,
            burnInShift = burnInShift,
            autoBrightness = autoBrightness,
            deskBrightness = deskBrightness,
            mediaPrioritizePage = mediaPrioritizePage,
            roundedCorners = roundedCorners,
            cornerRadiusDp = cornerRadiusDp,
            lookahead = lookahead,
            syncBirthdays = syncBirthdays,
            syncTasks = syncTasks,
            includeUndatedTasks = includeUndatedTasks,
            weekStartMonday = weekStartMonday,
            syncIntervalMinutes = syncIntervalMinutes,
            hiddenCalendarIds = hiddenCalendarIds,
            calendarIdleTimeoutEnabled = calendarIdleTimeoutEnabled,
            calendarIdleTimeoutSeconds = calendarIdleTimeoutSeconds,
            ambientEnabled = ambientEnabled,
            ambientStartMinutes = ambientStartMinutes,
            ambientEndMinutes = ambientEndMinutes,
            ambientDaysMask = ambientDaysMask,
            ambientWakeSeconds = ambientWakeSeconds,
            ambientWakeBrightness = ambientWakeBrightness,
            nonRootBehavior = nonRootBehavior,
            lightBlackoutEnabled = lightBlackoutEnabled,
            lightOffLux = lightOffLux,
            lightOnLux = lightOnLux,
            lightDebounceSeconds = lightDebounceSeconds,
            rootEnabled = rootEnabled,
            rootSysfsPathOverride = rootSysfsPathOverride,
            defaultSnoozeMinutes = defaultSnoozeMinutes,
            autoDismissMinutes = autoDismissMinutes,
            defaultVolumeRamp = defaultVolumeRamp,
            webServerEnabled = webServerEnabled,
            preferredWebPort = preferredWebPort,
            webPinSet = newWebPin?.isNotEmpty() ?: current.webPinSet
        )

        val calChanged = syncIntervalMinutes != current.syncIntervalMinutes ||
            hiddenCalendarIds != current.hiddenCalendarIds
        val webChanged = webServerEnabled != current.webServerEnabled ||
            preferredWebPort != current.preferredWebPort
        val alarmChanged = use24Hour != current.use24Hour

        return Result.success(
            SettingsPatchResult(
                updated = updated,
                newWebPin = newWebPin,
                rootEnablingRequested = !current.rootEnabled && rootEnabled,
                calendarConfigChanged = calChanged,
                webServerConfigChanged = webChanged,
                alarmScheduleConfigChanged = alarmChanged
            )
        )
    }

    fun readSnapshotFromDevice(
        context: Context,
        detectedSysfsPath: String? = null,
        maxBrightness: Int = 255
    ): PlinthSettingsSnapshot {
        val soundsDir = StorageAudioHelper.getAlarmSoundsDirectory(context).absolutePath
        return PlinthSettingsSnapshot(
            use24Hour = PlinthPrefs.use24Hour(context),
            showSeconds = PlinthPrefs.showSeconds(context),
            accentColor = PlinthPrefs.getAccentOption(context).key,
            clockFont = PlinthPrefs.getClockFontOption(context).key,
            applyFontToDate = PlinthPrefs.applyClockFontToDate(context),
            clockFontAxes = PlinthPrefs.getAllClockFontAxes(context),
            burnInShift = PlinthPrefs.isBurnInShiftEnabled(context),
            autoBrightness = PlinthPrefs.isAutoBrightnessEnabled(context),
            deskBrightness = PlinthPrefs.getDeskBrightness(context),
            mediaPrioritizePage = PlinthPrefs.isMediaPrioritizePageEnabled(context),
            roundedCorners = PlinthPrefs.isRoundedCornersEnabled(context),
            cornerRadiusDp = PlinthPrefs.getCornerRadiusDp(context),
            lookahead = PlinthPrefs.getCalendarLookaheadOption(context),
            syncBirthdays = PlinthPrefs.isSyncBirthdaysEnabled(context),
            syncTasks = PlinthPrefs.isSyncTasksEnabled(context),
            includeUndatedTasks = PlinthPrefs.includeUndatedTasks(context),
            weekStartMonday = PlinthPrefs.isCalendarWeekStartMonday(context),
            syncIntervalMinutes = PlinthPrefs.getCalendarSyncIntervalMinutes(context),
            hiddenCalendarIds = PlinthPrefs.getHiddenCalendarIds(context).sorted(),
            calendarIdleTimeoutEnabled = PlinthPrefs.isCalendarTimeoutEnabled(context),
            calendarIdleTimeoutSeconds = PlinthPrefs.getCalendarTimeoutSeconds(context),
            ambientEnabled = PlinthPrefs.isAmbientEnabled(context),
            ambientStartMinutes = PlinthPrefs.getAmbientStartMinutes(context),
            ambientEndMinutes = PlinthPrefs.getAmbientEndMinutes(context),
            ambientDaysMask = PlinthPrefs.getAmbientDaysMask(context),
            ambientWakeSeconds = PlinthPrefs.getAmbientWakeSeconds(context),
            ambientWakeBrightness = PlinthPrefs.getAmbientWakeBrightness(context),
            nonRootBehavior = PlinthPrefs.getNonRootBehavior(context),
            lightBlackoutEnabled = PlinthPrefs.isLightBlackoutEnabled(context),
            lightOffLux = PlinthPrefs.getLightOffLux(context),
            lightOnLux = PlinthPrefs.getLightOnLux(context),
            lightDebounceSeconds = PlinthPrefs.getLightDebounceSeconds(context),
            lightSensorAvailable = AmbientLightState.isSensorAvailable(context),
            rootEnabled = PlinthPrefs.isRootBacklightEnabled(context),
            rootSysfsPathOverride = PlinthPrefs.getRootSysfsPath(context),
            detectedSysfsPath = detectedSysfsPath,
            maxBrightness = maxBrightness,
            defaultSnoozeMinutes = PlinthPrefs.getDefaultSnoozeMinutes(context),
            autoDismissMinutes = PlinthPrefs.getAlarmAutoDismissMinutes(context),
            defaultVolumeRamp = PlinthPrefs.isDefaultVolumeRamp(context),
            webServerEnabled = PlinthPrefs.isWebServerEnabled(context),
            preferredWebPort = PlinthPrefs.getPreferredWebServerPort(context),
            activeWebPort = AlarmWebServerState.activePort,
            webPinSet = PlinthPrefs.getWebServerPin(context).isNotEmpty(),
            allFilesGranted = StorageAudioHelper.hasStoragePermission(context),
            soundsFolder = soundsDir
        )
    }

    fun writeSnapshotToDevice(context: Context, s: PlinthSettingsSnapshot, newWebPin: String?) {
        PlinthPrefs.setUse24Hour(context, s.use24Hour)
        PlinthPrefs.setShowSeconds(context, s.showSeconds)
        PlinthPrefs.setAccentOption(context, s.accentColor)
        PlinthPrefs.setClockFontOption(context, s.clockFont)
        PlinthPrefs.setApplyClockFontToDate(context, s.applyFontToDate)
        PlinthPrefs.setAllClockFontAxes(context, s.clockFontAxes)
        PlinthPrefs.setBurnInShiftEnabled(context, s.burnInShift)
        PlinthPrefs.setAutoBrightnessEnabled(context, s.autoBrightness)
        PlinthPrefs.setDeskBrightness(context, s.deskBrightness)
        PlinthPrefs.setMediaPrioritizePageEnabled(context, s.mediaPrioritizePage)
        PlinthPrefs.setRoundedCornersEnabled(context, s.roundedCorners)
        PlinthPrefs.setCornerRadiusDp(context, s.cornerRadiusDp)

        PlinthPrefs.setCalendarLookaheadOption(context, s.lookahead)
        PlinthPrefs.setSyncBirthdaysEnabled(context, s.syncBirthdays)
        PlinthPrefs.setSyncTasksEnabled(context, s.syncTasks)
        PlinthPrefs.setIncludeUndatedTasks(context, s.includeUndatedTasks)
        PlinthPrefs.setCalendarWeekStartMonday(context, s.weekStartMonday)
        PlinthPrefs.setCalendarSyncIntervalMinutes(context, s.syncIntervalMinutes)
        PlinthPrefs.setHiddenCalendarIds(context, s.hiddenCalendarIds.toSet())
        PlinthPrefs.setCalendarTimeoutEnabled(context, s.calendarIdleTimeoutEnabled)
        PlinthPrefs.setCalendarTimeoutSeconds(context, s.calendarIdleTimeoutSeconds)

        PlinthPrefs.setAmbientEnabled(context, s.ambientEnabled)
        PlinthPrefs.setAmbientStartMinutes(context, s.ambientStartMinutes)
        PlinthPrefs.setAmbientEndMinutes(context, s.ambientEndMinutes)
        PlinthPrefs.setAmbientDaysMask(context, s.ambientDaysMask)
        PlinthPrefs.setAmbientWakeSeconds(context, s.ambientWakeSeconds)
        PlinthPrefs.setAmbientWakeBrightness(context, s.ambientWakeBrightness)
        PlinthPrefs.setNonRootBehavior(context, s.nonRootBehavior)

        PlinthPrefs.setLightBlackoutEnabled(context, s.lightBlackoutEnabled)
        PlinthPrefs.setLightOffLux(context, s.lightOffLux)
        PlinthPrefs.setLightOnLux(context, s.lightOnLux.coerceAtLeast(s.lightOffLux))
        PlinthPrefs.setLightDebounceSeconds(context, s.lightDebounceSeconds)

        PlinthPrefs.setRootBacklightEnabled(context, s.rootEnabled)
        PlinthPrefs.setRootSysfsPath(context, s.rootSysfsPathOverride)
        if (!s.rootEnabled) {
            BacklightController.closePersistentShellAsync()
        }

        PlinthPrefs.setDefaultSnoozeMinutes(context, s.defaultSnoozeMinutes)
        PlinthPrefs.setAlarmAutoDismissMinutes(context, s.autoDismissMinutes)
        PlinthPrefs.setDefaultVolumeRamp(context, s.defaultVolumeRamp)

        PlinthPrefs.setWebServerEnabled(context, s.webServerEnabled)
        PlinthPrefs.setPreferredWebServerPort(context, s.preferredWebPort)
        if (newWebPin != null) {
            PlinthPrefs.setWebServerPin(context, newWebPin)
        }
    }

    private fun parseMinuteField(
        obj: JSONObject?,
        intKey: String,
        timeKey: String,
        fallback: Int
    ): Result<Int> {
        if (obj == null) return Result.success(fallback)
        if (obj.has(intKey) && !obj.isNull(intKey)) {
            val mins = obj.optInt(intKey, -1)
            if (mins !in 0..1439) {
                return Result.failure(IllegalArgumentException("'ambient.$intKey' must be 0..1439"))
            }
            return Result.success(mins)
        }
        if (obj.has(timeKey) && !obj.isNull(timeKey)) {
            val raw = obj.optString(timeKey, "").trim()
            val parts = raw.split(':')
            if (parts.size != 2) {
                return Result.failure(IllegalArgumentException("'ambient.$timeKey' must be HH:MM"))
            }
            val h = parts[0].toIntOrNull()
            val m = parts[1].toIntOrNull()
            if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                return Result.failure(IllegalArgumentException("'ambient.$timeKey' must be valid 24h HH:MM"))
            }
            return Result.success(h * 60 + m)
        }
        return Result.success(fallback)
    }

    private fun JSONObject.optBooleanOrNull(key: String): Boolean? =
        if (has(key) && !isNull(key)) optBoolean(key) else null

    private fun formatHhMm(minutes: Int): String {
        val m = minutes.coerceIn(0, 1439)
        return String.format(Locale.US, "%02d:%02d", m / 60, m % 60)
    }
}
