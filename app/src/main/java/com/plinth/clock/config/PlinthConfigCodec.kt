package com.plinth.clock.config

import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.calendar.CalendarSourceInfo
import com.plinth.clock.server.AlarmApiCodec
import com.plinth.clock.server.PlinthSettingsSnapshot
import com.plinth.clock.server.SettingsApiCodec
import com.plinth.clock.server.SettingsPatchResult
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlinthCalendarSessionBackup(
    val oauthClientId: String = "",
    val oauthClientSecret: String = "",
    val refreshToken: String = "",
    val accessToken: String = "",
    val accessTokenExpiresAtMillis: Long = 0L,
    val accountEmail: String = "",
    val calendars: List<CalendarSourceInfo> = emptyList()
) {
    fun hasOAuthCredentials(): Boolean =
        oauthClientId.isNotBlank() && oauthClientSecret.isNotBlank()

    fun hasSessionToken(): Boolean = refreshToken.isNotBlank()

    fun hasAnyData(): Boolean =
        hasOAuthCredentials() || hasSessionToken() || accessToken.isNotBlank() ||
            accountEmail.isNotBlank() || calendars.isNotEmpty()
}

data class PlinthConfigExportData(
    val appVersion: String,
    val exportedAtMillis: Long,
    val settings: PlinthSettingsSnapshot?,
    val webPin: String?,
    val alarms: List<AlarmItem>?,
    val calendarSession: PlinthCalendarSessionBackup?
)

data class PlinthConfigParseResult(
    val formatVersion: Int,
    val appVersion: String,
    val exportedAtMillis: Long,
    val settingsPatch: SettingsPatchResult?,
    val alarms: List<AlarmItem>?,
    val calendarSession: PlinthCalendarSessionBackup?,
    val requestedImportMode: String?
)

object PlinthConfigCodec {

    const val FORMAT_ID = "plinth-config"
    const val FORMAT_VERSION = 1
    const val FILE_EXTENSION = ".plconf"
    const val IMPORT_MODE_REPLACE = "replace"
    const val IMPORT_MODE_MERGE = "merge"

    fun buildDefaultFilename(nowMillis: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(nowMillis))
        return "plinth-config-$stamp$FILE_EXTENSION"
    }

    fun exportToJson(data: PlinthConfigExportData): JSONObject {
        return JSONObject().apply {
            put("format", FORMAT_ID)
            put("formatVersion", FORMAT_VERSION)
            put("app", "Plinth")
            put("appVersion", data.appVersion)
            put("exportedAtMillis", data.exportedAtMillis)

            if (data.settings != null) {
                val settingsObj = SettingsApiCodec.snapshotToJson(data.settings)
                // Remove device/runtime-only readouts so the backup stays portable across devices.
                settingsObj.optJSONObject("clock")?.remove("supportedFontAxes")
                settingsObj.optJSONObject("lightBlackout")?.remove("sensorAvailable")
                settingsObj.optJSONObject("root")?.apply {
                    remove("detectedSysfsPath")
                    remove("maxBrightness")
                }
                settingsObj.optJSONObject("webServer")?.apply {
                    remove("activePort")
                    remove("pinSet")
                    put("pin", data.webPin.orEmpty())
                }
                settingsObj.remove("storage")
                put("settings", settingsObj)
            }

            if (data.alarms != null) {
                val alarmsArr = JSONArray()
                for (alarm in data.alarms) {
                    alarmsArr.put(
                        JSONObject().apply {
                            put("id", alarm.id)
                            put("hour", alarm.hour)
                            put("minute", alarm.minute)
                            put("enabled", alarm.enabled)
                            put("daysMask", alarm.daysMask)
                            put("days", AlarmApiCodec.daysMaskToArray(alarm.daysMask))
                            put("label", alarm.label)
                            put("ringtoneUri", alarm.ringtoneUri ?: JSONObject.NULL)
                            put("vibrate", alarm.vibrate)
                            put("snoozeMinutes", alarm.snoozeMinutes)
                            put("volumeRamp", alarm.volumeRamp)
                            put("skippedDates", AlarmApiCodec.skippedDatesToArray(alarm.skippedDates))
                        }
                    )
                }
                put("alarms", alarmsArr)
            }

            val cal = data.calendarSession
            if (cal != null && cal.hasAnyData()) {
                val calObj = JSONObject().apply {
                    put("oauthClientId", cal.oauthClientId)
                    put("oauthClientSecret", cal.oauthClientSecret)
                    put("refreshToken", cal.refreshToken)
                    put("accessToken", cal.accessToken)
                    put("accessTokenExpiresAtMillis", cal.accessTokenExpiresAtMillis)
                    put("accountEmail", cal.accountEmail)
                    val calsArr = JSONArray()
                    for (source in cal.calendars) {
                        calsArr.put(
                            JSONObject().apply {
                                put("id", source.id)
                                put("summary", source.summary)
                                put("colorHex", source.colorHex)
                                put("isPrimary", source.isPrimary)
                            }
                        )
                    }
                    put("calendars", calsArr)
                }
                put("calendarSession", calObj)
            }
        }
    }

    fun parseConfig(
        rawJson: String,
        currentSettings: PlinthSettingsSnapshot
    ): Result<PlinthConfigParseResult> {
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON in .plconf file"))
        }

        if (root.has("format") && !root.isNull("format")) {
            val fmt = root.optString("format", "").trim()
            if (fmt != FORMAT_ID) {
                return Result.failure(IllegalArgumentException("Unsupported config format: '$fmt'"))
            }
        }

        val formatVersion = if (root.has("formatVersion") && !root.isNull("formatVersion")) {
            val v = root.optInt("formatVersion", -1)
            if (v <= 0 || v > FORMAT_VERSION) {
                return Result.failure(IllegalArgumentException("Unsupported config version: $v"))
            }
            v
        } else {
            FORMAT_VERSION
        }

        val appVersion = root.optString("appVersion", "")
        val exportedAtMillis = root.optLong("exportedAtMillis", 0L)

        val settingsPatch = if (root.has("settings") && !root.isNull("settings")) {
            val settingsObj = root.optJSONObject("settings")
                ?: return Result.failure(IllegalArgumentException("'settings' must be a JSON object"))
            SettingsApiCodec.parseSettingsPatch(settingsObj.toString(), currentSettings)
                .getOrElse { return Result.failure(it) }
        } else {
            null
        }

        val alarms = if (root.has("alarms") && !root.isNull("alarms")) {
            val arr = root.optJSONArray("alarms")
                ?: return Result.failure(IllegalArgumentException("'alarms' must be a JSON array"))
            parseAlarmsArray(
                arr = arr,
                defaultSnooze = settingsPatch?.updated?.defaultSnoozeMinutes ?: currentSettings.defaultSnoozeMinutes,
                defaultRamp = settingsPatch?.updated?.defaultVolumeRamp ?: currentSettings.defaultVolumeRamp
            ).getOrElse { return Result.failure(it) }
        } else {
            null
        }

        val calendarSession = if (root.has("calendarSession") && !root.isNull("calendarSession")) {
            val calObj = root.optJSONObject("calendarSession")
                ?: return Result.failure(IllegalArgumentException("'calendarSession' must be a JSON object"))
            parseCalendarSession(calObj).getOrElse { return Result.failure(it) }
        } else {
            null
        }

        if (settingsPatch == null && alarms == null && calendarSession == null) {
            return Result.failure(
                IllegalArgumentException("Config file contains no 'settings', 'alarms', or 'calendarSession' sections")
            )
        }

        val rawMode = if (root.has("importMode") && !root.isNull("importMode")) {
            val m = root.optString("importMode", "").trim().lowercase(Locale.US)
            if (m != IMPORT_MODE_REPLACE && m != IMPORT_MODE_MERGE) {
                return Result.failure(IllegalArgumentException("'importMode' must be 'replace' or 'merge'"))
            }
            m
        } else {
            null
        }

        return Result.success(
            PlinthConfigParseResult(
                formatVersion = formatVersion,
                appVersion = appVersion,
                exportedAtMillis = exportedAtMillis,
                settingsPatch = settingsPatch,
                alarms = alarms,
                calendarSession = calendarSession,
                requestedImportMode = rawMode
            )
        )
    }

    private fun parseAlarmsArray(
        arr: JSONArray,
        defaultSnooze: Int,
        defaultRamp: Boolean
    ): Result<List<AlarmItem>> {
        val list = ArrayList<AlarmItem>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
                ?: return Result.failure(IllegalArgumentException("'alarms[$i]' must be a JSON object"))
            if (!obj.has("hour") || !obj.has("minute")) {
                return Result.failure(IllegalArgumentException("'alarms[$i]' requires 'hour' and 'minute'"))
            }
            val hour = obj.optInt("hour", -1)
            val minute = obj.optInt("minute", -1)
            if (hour !in 0..23) {
                return Result.failure(IllegalArgumentException("'alarms[$i].hour' must be 0..23"))
            }
            if (minute !in 0..59) {
                return Result.failure(IllegalArgumentException("'alarms[$i].minute' must be 0..59"))
            }

            val daysMask = if (obj.has("days") && !obj.isNull("days")) {
                val daysArr = obj.optJSONArray("days")
                    ?: return Result.failure(IllegalArgumentException("'alarms[$i].days' must be a JSON array"))
                AlarmApiCodec.parseDaysArray(daysArr).getOrElse { return Result.failure(it) }
            } else if (obj.has("daysMask")) {
                val mask = obj.optInt("daysMask", -1)
                if (mask !in 0..AlarmItem.ALL_DAYS) {
                    return Result.failure(IllegalArgumentException("'alarms[$i].daysMask' must be 0..127"))
                }
                mask
            } else {
                0
            }

            val ringtoneUri = if (!obj.has("ringtoneUri") || obj.isNull("ringtoneUri")) {
                null
            } else {
                val raw = obj.optString("ringtoneUri", "").trim()
                if (raw.isEmpty()) {
                    ""
                } else {
                    val allowed = raw.startsWith("content://") ||
                        raw.startsWith("file://") ||
                        raw.startsWith("/")
                    if (!allowed) {
                        return Result.failure(
                            IllegalArgumentException("'alarms[$i].ringtoneUri' must be null, empty, content://, file://, or path")
                        )
                    }
                    raw.take(1024)
                }
            }

            val snooze = obj.optInt("snoozeMinutes", defaultSnooze)
            if (snooze !in 1..60) {
                return Result.failure(IllegalArgumentException("'alarms[$i].snoozeMinutes' must be 1..60"))
            }

            val skippedDates = if (!obj.has("skippedDates") || obj.isNull("skippedDates")) {
                emptySet()
            } else {
                val skipArr = obj.optJSONArray("skippedDates")
                    ?: return Result.failure(IllegalArgumentException("'alarms[$i].skippedDates' must be a JSON array"))
                AlarmApiCodec.parseSkippedDatesArray(skipArr).getOrElse { return Result.failure(it) }
            }

            val id = obj.optInt("id", 0).coerceAtLeast(0)
            list.add(
                AlarmItem(
                    id = id,
                    hour = hour,
                    minute = minute,
                    enabled = obj.optBoolean("enabled", true),
                    daysMask = daysMask,
                    label = obj.optString("label", "").trim().take(80),
                    ringtoneUri = ringtoneUri,
                    vibrate = obj.optBoolean("vibrate", true),
                    snoozeMinutes = snooze,
                    volumeRamp = obj.optBoolean("volumeRamp", defaultRamp),
                    skippedDates = skippedDates
                )
            )
        }
        return Result.success(list)
    }

    private fun parseCalendarSession(obj: JSONObject): Result<PlinthCalendarSessionBackup> {
        val cals = ArrayList<CalendarSourceInfo>()
        if (obj.has("calendars") && !obj.isNull("calendars")) {
            val arr = obj.optJSONArray("calendars")
                ?: return Result.failure(IllegalArgumentException("'calendarSession.calendars' must be a JSON array"))
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val id = c.optString("id", "").trim()
                if (id.isEmpty()) continue
                cals.add(
                    CalendarSourceInfo(
                        id = id,
                        summary = c.optString("summary", ""),
                        colorHex = c.optString("colorHex", "#80CBC4").ifBlank { "#80CBC4" },
                        isPrimary = c.optBoolean("isPrimary", false)
                    )
                )
            }
        }

        val backup = PlinthCalendarSessionBackup(
            oauthClientId = obj.optString("oauthClientId", "").trim(),
            oauthClientSecret = obj.optString("oauthClientSecret", "").trim(),
            refreshToken = obj.optString("refreshToken", "").trim(),
            accessToken = obj.optString("accessToken", "").trim(),
            accessTokenExpiresAtMillis = obj.optLong("accessTokenExpiresAtMillis", 0L).coerceAtLeast(0L),
            accountEmail = obj.optString("accountEmail", "").trim(),
            calendars = cals
        )
        return Result.success(backup)
    }
}
