package com.plinth.clock.server

import com.plinth.clock.alarm.AlarmItem
import com.plinth.clock.alarm.AlarmTimeCalculator
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object AlarmApiCodec {

    private val DAY_NAMES = arrayOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
    private val DAY_BITS = intArrayOf(
        AlarmItem.DAY_MON,
        AlarmItem.DAY_TUE,
        AlarmItem.DAY_WED,
        AlarmItem.DAY_THU,
        AlarmItem.DAY_FRI,
        AlarmItem.DAY_SAT,
        AlarmItem.DAY_SUN
    )

    fun daysMaskToArray(daysMask: Int): JSONArray {
        val arr = JSONArray()
        for (i in DAY_BITS.indices) {
            if ((daysMask and DAY_BITS[i]) != 0) {
                arr.put(DAY_NAMES[i])
            }
        }
        return arr
    }

    fun skippedDatesToArray(skippedDates: Set<String>): JSONArray {
        val arr = JSONArray()
        for (dateKey in skippedDates.sorted()) {
            arr.put(dateKey)
        }
        return arr
    }

    fun parseSkippedDatesArray(arr: JSONArray): Result<Set<String>> {
        if (arr.length() > AlarmItem.MAX_SKIPPED_DATES) {
            return Result.failure(
                IllegalArgumentException("'skippedDates' cannot exceed ${AlarmItem.MAX_SKIPPED_DATES} entries")
            )
        }
        val parsed = sortedSetOf<String>()
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i, "")
            val normalized = AlarmTimeCalculator.normalizeDateKey(raw)
                ?: return Result.failure(IllegalArgumentException("Invalid date in 'skippedDates' (use YYYY-MM-DD): $raw"))
            parsed.add(normalized)
        }
        return Result.success(parsed)
    }

    fun parseDaysArray(arr: JSONArray): Result<Int> {
        var mask = 0
        for (i in 0 until arr.length()) {
            val token = arr.optString(i, "").trim().uppercase(Locale.US)
            val idx = DAY_NAMES.indexOf(token)
            if (idx < 0) {
                return Result.failure(IllegalArgumentException("Invalid day code: $token"))
            }
            mask = mask or DAY_BITS[idx]
        }
        return Result.success(mask)
    }

    fun alarmToJson(
        alarm: AlarmItem,
        nowMillis: Long = System.currentTimeMillis(),
        ringtoneTitle: String? = null
    ): JSONObject {
        val activeSkips = AlarmTimeCalculator.pruneExpiredSkippedDates(alarm.skippedDates, nowMillis)
        val effectiveAlarm = if (activeSkips != alarm.skippedDates) {
            alarm.copy(skippedDates = activeSkips)
        } else {
            alarm
        }
        val nextTrigger = if (effectiveAlarm.enabled) {
            AlarmTimeCalculator.nextTriggerTimeMillis(effectiveAlarm, nowMillis)
        } else {
            null
        }
        return JSONObject().apply {
            put("id", effectiveAlarm.id)
            put("hour", effectiveAlarm.hour)
            put("minute", effectiveAlarm.minute)
            put("enabled", effectiveAlarm.enabled)
            put("daysMask", effectiveAlarm.daysMask)
            put("days", daysMaskToArray(effectiveAlarm.daysMask))
            put("daysSummary", AlarmTimeCalculator.formatDaysSummary(effectiveAlarm.daysMask))
            put("label", effectiveAlarm.label)
            put("ringtoneUri", effectiveAlarm.ringtoneUri ?: JSONObject.NULL)
            if (ringtoneTitle != null) {
                put("ringtoneTitle", ringtoneTitle)
            }
            put("vibrate", effectiveAlarm.vibrate)
            put("snoozeMinutes", effectiveAlarm.snoozeMinutes)
            put("volumeRamp", effectiveAlarm.volumeRamp)
            put("skippedDates", skippedDatesToArray(activeSkips))
            put("skippedSummary", AlarmTimeCalculator.formatSkippedDatesSummary(activeSkips, nowMillis))
            put("nextTriggerMillis", nextTrigger ?: JSONObject.NULL)
        }
    }

    fun parseCreateAlarm(
        rawBody: String,
        defaultSnoozeMinutes: Int,
        defaultVolumeRamp: Boolean
    ): Result<AlarmItem> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }

        if (!obj.has("hour") || !obj.has("minute")) {
            return Result.failure(IllegalArgumentException("Fields 'hour' and 'minute' are required"))
        }

        val hour = obj.optInt("hour", -1)
        val minute = obj.optInt("minute", -1)
        if (hour !in 0..23) return Result.failure(IllegalArgumentException("'hour' must be 0..23"))
        if (minute !in 0..59) return Result.failure(IllegalArgumentException("'minute' must be 0..59"))

        val daysMask = extractDaysMask(obj, fallback = 0).getOrElse { return Result.failure(it) }
        val enabled = obj.optBoolean("enabled", true)
        val label = obj.optString("label", "").trim().take(80)
        val vibrate = obj.optBoolean("vibrate", true)
        val snooze = obj.optInt("snoozeMinutes", defaultSnoozeMinutes)
        if (snooze !in 1..60) return Result.failure(IllegalArgumentException("'snoozeMinutes' must be 1..60"))
        val volumeRamp = obj.optBoolean("volumeRamp", defaultVolumeRamp)
        val ringtoneUri = parseRingtoneUriField(obj, fallback = null).getOrElse { return Result.failure(it) }
        val skippedDates = extractSkippedDates(obj, fallback = emptySet()).getOrElse { return Result.failure(it) }

        return Result.success(
            AlarmItem(
                id = 0,
                hour = hour,
                minute = minute,
                enabled = enabled,
                daysMask = daysMask,
                label = label,
                ringtoneUri = ringtoneUri,
                vibrate = vibrate,
                snoozeMinutes = snooze,
                volumeRamp = volumeRamp,
                skippedDates = skippedDates
            )
        )
    }

    fun applyPatchAlarm(existing: AlarmItem, rawBody: String): Result<AlarmItem> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }

        val hour = if (obj.has("hour")) {
            val v = obj.optInt("hour", -1)
            if (v !in 0..23) return Result.failure(IllegalArgumentException("'hour' must be 0..23"))
            v
        } else {
            existing.hour
        }

        val minute = if (obj.has("minute")) {
            val v = obj.optInt("minute", -1)
            if (v !in 0..59) return Result.failure(IllegalArgumentException("'minute' must be 0..59"))
            v
        } else {
            existing.minute
        }

        val daysMask = extractDaysMask(obj, fallback = existing.daysMask)
            .getOrElse { return Result.failure(it) }
        val enabled = if (obj.has("enabled")) obj.optBoolean("enabled", existing.enabled) else existing.enabled
        val label = if (obj.has("label")) obj.optString("label", "").trim().take(80) else existing.label
        val ringtoneUri = parseRingtoneUriField(obj, fallback = existing.ringtoneUri)
            .getOrElse { return Result.failure(it) }
        val vibrate = if (obj.has("vibrate")) obj.optBoolean("vibrate", existing.vibrate) else existing.vibrate
        val snooze = if (obj.has("snoozeMinutes")) {
            val v = obj.optInt("snoozeMinutes", existing.snoozeMinutes)
            if (v !in 1..60) return Result.failure(IllegalArgumentException("'snoozeMinutes' must be 1..60"))
            v
        } else {
            existing.snoozeMinutes
        }
        val volumeRamp = if (obj.has("volumeRamp")) {
            obj.optBoolean("volumeRamp", existing.volumeRamp)
        } else {
            existing.volumeRamp
        }
        val skippedDates = extractSkippedDates(obj, fallback = existing.skippedDates)
            .getOrElse { return Result.failure(it) }

        return Result.success(
            existing.copy(
                hour = hour,
                minute = minute,
                enabled = enabled,
                daysMask = daysMask,
                label = label,
                ringtoneUri = ringtoneUri,
                vibrate = vibrate,
                snoozeMinutes = snooze,
                volumeRamp = volumeRamp,
                skippedDates = skippedDates
            )
        )
    }

    private fun parseRingtoneUriField(obj: JSONObject, fallback: String?): Result<String?> {
        if (!obj.has("ringtoneUri")) return Result.success(fallback)
        if (obj.isNull("ringtoneUri")) return Result.success(null)
        val raw = obj.optString("ringtoneUri", "").trim()
        if (raw.isEmpty()) return Result.success("")
        val allowed = raw.startsWith("content://") ||
            raw.startsWith("file://") ||
            raw.startsWith("/")
        if (!allowed) {
            return Result.failure(
                IllegalArgumentException("'ringtoneUri' must be null, empty (silent), content://, file://, or file path")
            )
        }
        return Result.success(raw.take(1024))
    }

    private fun extractDaysMask(obj: JSONObject, fallback: Int): Result<Int> {
        if (obj.has("days") && !obj.isNull("days")) {
            val arr = obj.optJSONArray("days")
                ?: return Result.failure(IllegalArgumentException("'days' must be a JSON array"))
            return parseDaysArray(arr)
        }
        if (obj.has("daysMask")) {
            val mask = obj.optInt("daysMask", -1)
            if (mask !in 0..AlarmItem.ALL_DAYS) {
                return Result.failure(IllegalArgumentException("'daysMask' must be 0..127"))
            }
            return Result.success(mask)
        }
        return Result.success(fallback)
    }

    private fun extractSkippedDates(obj: JSONObject, fallback: Set<String>): Result<Set<String>> {
        if (!obj.has("skippedDates")) return Result.success(fallback)
        if (obj.isNull("skippedDates")) return Result.success(emptySet())
        val arr = obj.optJSONArray("skippedDates")
            ?: return Result.failure(IllegalArgumentException("'skippedDates' must be a JSON array of YYYY-MM-DD strings"))
        return parseSkippedDatesArray(arr)
    }
}
