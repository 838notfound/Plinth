package com.plinth.clock.timer

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class StandardStartRequest(
    val durationMillis: Long,
    val label: String,
    val autoSwitchPage: Boolean?
)

data class PomodoroStartRequest(
    val segments: List<PomodoroSegment>?,
    val totalMinutes: Int?,
    val label: String,
    val autoSwitchPage: Boolean?
)

object TimerApiCodec {

    private val VALID_PAGES = setOf("timer", "clock", "calendar", "media")

    fun snapshotToJson(
        snap: TimerRuntimeSnapshot,
        nowRealtimeMs: Long,
        currentPage: String
    ): JSONObject {
        val remaining = snap.computeRemainingMillis(nowRealtimeMs)
        val activeSeg = snap.activeSegment()
        return JSONObject().apply {
            put("mode", snap.mode.key)
            put("status", snap.status.key)
            put("label", snap.label)
            put("totalDurationMillis", snap.totalDurationMillis)
            put("remainingMillis", remaining)
            put("remainingFormatted", TimerTimeFormatter.formatCountdownMillis(remaining))
            put("progress", snap.computeProgressFraction(nowRealtimeMs).toDouble())
            put("activeScheduleId", snap.activeScheduleId)
            put("activeSegmentIndex", snap.activeSegmentIndex)
            put("activeSegment", activeSeg?.let { segmentToJson(it) } ?: JSONObject.NULL)
            put("activeTree", segmentsToJsonArray(snap.activeTree))
            put("activeFormula", TimerTimeFormatter.formatPomodoroFormula(snap.activeTree))
            put("savedPomodoroTree", segmentsToJsonArray(snap.savedPomodoroTree))
            put("savedPomodoroTotalMinutes", snap.savedPomodoroTotalMinutes)
            put("savedFormula", TimerTimeFormatter.formatPomodoroFormula(snap.savedPomodoroTree))
            put("settings", settingsToJson(snap.settings))
            put("lastCompletedLabel", snap.lastCompletedLabel)
            put("sessionCount", snap.sessionCount)
            put("isRinging", snap.isRinging)
            put("currentPage", currentPage)
        }
    }

    fun segmentToJson(seg: PomodoroSegment): JSONObject = JSONObject().apply {
        put("id", seg.id)
        put("phase", seg.phase.key)
        put("durationMinutes", seg.durationMinutes)
        put("label", seg.label)
    }

    fun segmentsToJsonArray(segments: List<PomodoroSegment>): JSONArray {
        val arr = JSONArray()
        for (seg in segments) {
            arr.put(segmentToJson(seg))
        }
        return arr
    }

    fun parseSegmentsArray(arr: JSONArray): Result<List<PomodoroSegment>> {
        if (arr.length() == 0) {
            return Result.failure(IllegalArgumentException("'segments' must contain at least 1 entry"))
        }
        if (arr.length() > 48) {
            return Result.failure(IllegalArgumentException("'segments' cannot exceed 48 entries"))
        }
        val list = ArrayList<PomodoroSegment>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i)
                ?: return Result.failure(IllegalArgumentException("Each segment must be a JSON object"))
            val phaseRaw = obj.optString("phase", "focus").trim().lowercase(Locale.US)
            if (phaseRaw != "focus" && phaseRaw != "break") {
                return Result.failure(IllegalArgumentException("Segment phase must be 'focus' or 'break'"))
            }
            val duration = obj.optInt("durationMinutes", -1)
            if (duration !in 1..240) {
                return Result.failure(IllegalArgumentException("Segment 'durationMinutes' must be 1..240"))
            }
            val id = obj.optString("id", "").trim().ifBlank { "seg_${i + 1}" }.take(40)
            val defaultLabel = if (phaseRaw == "break") "Break" else "Focus"
            val label = obj.optString("label", defaultLabel).trim().ifBlank { defaultLabel }.take(60)
            list.add(PomodoroSegment(id, PomodoroPhase.fromKey(phaseRaw), duration, label))
        }
        return Result.success(list)
    }

    fun parseStandardStart(rawBody: String): Result<StandardStartRequest> {
        val obj = try {
            JSONObject(rawBody.ifBlank { "{}" })
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }
        val totalSeconds: Long = if (obj.has("durationSeconds")) {
            obj.optLong("durationSeconds", -1L)
        } else {
            val h = obj.optInt("hours", 0)
            val m = obj.optInt("minutes", 0)
            val s = obj.optInt("seconds", 0)
            if (h < 0 || m < 0 || s < 0 || h > 99 || m > 5999 || s > 5999) {
                return Result.failure(IllegalArgumentException("Invalid hours/minutes/seconds values"))
            }
            h * 3600L + m * 60L + s
        }
        if (totalSeconds !in 1L..(99L * 3600L + 59L * 60L + 59L)) {
            return Result.failure(IllegalArgumentException("Timer duration must be at least 1 second (max 99:59:59)"))
        }
        val label = obj.optString("label", "").trim().take(80)
        val autoSwitch = if (obj.has("autoSwitchPage") && !obj.isNull("autoSwitchPage")) {
            obj.optBoolean("autoSwitchPage")
        } else {
            null
        }
        return Result.success(StandardStartRequest(totalSeconds * 1000L, label, autoSwitch))
    }

    fun parsePomodoroStart(rawBody: String): Result<PomodoroStartRequest> {
        val obj = try {
            JSONObject(rawBody.ifBlank { "{}" })
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }
        val segments = if (obj.has("segments") && !obj.isNull("segments")) {
            val arr = obj.optJSONArray("segments")
                ?: return Result.failure(IllegalArgumentException("'segments' must be a JSON array"))
            parseSegmentsArray(arr).getOrElse { return Result.failure(it) }
        } else {
            null
        }
        val totalMinutes = if (obj.has("totalMinutes") && !obj.isNull("totalMinutes")) {
            val m = obj.optInt("totalMinutes", -1)
            if (m !in PomodoroScheduleBuilder.MIN_TOTAL_MINUTES..PomodoroScheduleBuilder.MAX_TOTAL_MINUTES) {
                return Result.failure(
                    IllegalArgumentException(
                        "'totalMinutes' must be ${PomodoroScheduleBuilder.MIN_TOTAL_MINUTES}..${PomodoroScheduleBuilder.MAX_TOTAL_MINUTES}"
                    )
                )
            }
            m
        } else {
            null
        }
        val label = obj.optString("label", "").trim().take(80)
        val autoSwitch = if (obj.has("autoSwitchPage") && !obj.isNull("autoSwitchPage")) {
            obj.optBoolean("autoSwitchPage")
        } else {
            null
        }
        return Result.success(PomodoroStartRequest(segments, totalMinutes, label, autoSwitch))
    }

    fun settingsToJson(s: TimerSettings): JSONObject = JSONObject().apply {
        put("timerSoundUri", s.timerSoundUri)
        put("pomodoroTransitionSoundUri", s.pomodoroTransitionSoundUri)
        put("pomodoroCompleteSoundUri", s.pomodoroCompleteSoundUri)
        put("timerVolumePercent", s.timerVolumePercent)
        put("pomodoroVolumePercent", s.pomodoroVolumePercent)
        put("autoSwitchOnRemoteStart", s.autoSwitchOnRemoteStart)
        put("pauseOnAlarm", s.pauseOnAlarm)
        put("autoStartPomodoroBreaks", s.autoStartPomodoroBreaks)
    }

    fun parseSettingsPatch(rawBody: String, current: TimerSettings): Result<TimerSettings> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }
        return parseSettingsPatchObject(obj, current)
    }

    fun parseSettingsPatchObject(obj: JSONObject, current: TimerSettings): Result<TimerSettings> {
        val timerSound = parseSoundField(obj, "timerSoundUri", current.timerSoundUri)
            .getOrElse { return Result.failure(it) }
        val pomoTransition = parseSoundField(obj, "pomodoroTransitionSoundUri", current.pomodoroTransitionSoundUri)
            .getOrElse { return Result.failure(it) }
        val pomoComplete = parseSoundField(obj, "pomodoroCompleteSoundUri", current.pomodoroCompleteSoundUri)
            .getOrElse { return Result.failure(it) }

        val timerVol = if (obj.has("timerVolumePercent")) {
            val v = obj.optInt("timerVolumePercent", -1)
            if (v !in 5..100) return Result.failure(IllegalArgumentException("'timerVolumePercent' must be 5..100"))
            v
        } else {
            current.timerVolumePercent
        }
        val pomoVol = if (obj.has("pomodoroVolumePercent")) {
            val v = obj.optInt("pomodoroVolumePercent", -1)
            if (v !in 5..100) return Result.failure(IllegalArgumentException("'pomodoroVolumePercent' must be 5..100"))
            v
        } else {
            current.pomodoroVolumePercent
        }

        val autoSwitch = if (obj.has("autoSwitchOnRemoteStart") && !obj.isNull("autoSwitchOnRemoteStart")) {
            obj.optBoolean("autoSwitchOnRemoteStart")
        } else {
            current.autoSwitchOnRemoteStart
        }
        val pauseOnAlarm = if (obj.has("pauseOnAlarm") && !obj.isNull("pauseOnAlarm")) {
            obj.optBoolean("pauseOnAlarm")
        } else {
            current.pauseOnAlarm
        }
        val autoStartBreaks = if (obj.has("autoStartPomodoroBreaks") && !obj.isNull("autoStartPomodoroBreaks")) {
            obj.optBoolean("autoStartPomodoroBreaks")
        } else {
            current.autoStartPomodoroBreaks
        }

        return Result.success(
            TimerSettings(
                timerSoundUri = timerSound,
                pomodoroTransitionSoundUri = pomoTransition,
                pomodoroCompleteSoundUri = pomoComplete,
                timerVolumePercent = timerVol,
                pomodoroVolumePercent = pomoVol,
                autoSwitchOnRemoteStart = autoSwitch,
                pauseOnAlarm = pauseOnAlarm,
                autoStartPomodoroBreaks = autoStartBreaks
            )
        )
    }

    fun parsePageRequest(rawBody: String): Result<Pair<String, Boolean>> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }
        val page = obj.optString("page", "").trim().lowercase(Locale.US)
        if (page !in VALID_PAGES) {
            return Result.failure(IllegalArgumentException("'page' must be timer, clock, calendar, or media"))
        }
        val wake = obj.optBoolean("wake", true)
        return Result.success(page to wake)
    }

    private fun parseSoundField(obj: JSONObject, key: String, fallback: String): Result<String> {
        if (!obj.has(key)) return Result.success(fallback)
        if (obj.isNull(key)) return Result.success(TimerSettings.SOUND_SILENT)
        val raw = obj.optString(key, "").trim()
        if (raw.isEmpty() ||
            raw.startsWith("builtin:") ||
            raw.startsWith("content://") ||
            raw.startsWith("file://") ||
            raw.startsWith("/")
        ) {
            return Result.success(raw)
        }
        return Result.failure(IllegalArgumentException("'$key' must be empty, builtin:*, content://, file://, or file path"))
    }
}
