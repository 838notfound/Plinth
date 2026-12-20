package com.plinth.clock.server

import android.content.Context
import com.plinth.clock.timer.PomodoroScheduleBuilder
import com.plinth.clock.timer.TimerApiCodec
import com.plinth.clock.timer.TimerEngine
import com.plinth.clock.timer.TimerSessionLogger
import com.plinth.clock.timer.TimerTimeFormatter
import org.json.JSONObject

internal class TimerApiHandlers(private val appContext: Context) {

    fun handleGetTimer(): HttpResponse = jsonOk(200, "OK", buildSnapshotJson())

    fun handleStartStandard(rawBody: String): HttpResponse {
        val req = TimerApiCodec.parseStandardStart(rawBody).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid timer start payload")
        }
        val snap = TimerEngine.startStandardTimer(
            context = appContext,
            durationMillis = req.durationMillis,
            label = req.label,
            fromRemote = true,
            autoSwitchOverride = req.autoSwitchPage
        )
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handlePlanPomodoro(rawBody: String): HttpResponse {
        val obj = try {
            JSONObject(rawBody.ifBlank { "{}" })
        } catch (_: Exception) {
            return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
        }
        val totalMinutes = obj.optInt("totalMinutes", -1)
        if (totalMinutes !in PomodoroScheduleBuilder.MIN_TOTAL_MINUTES..PomodoroScheduleBuilder.MAX_TOTAL_MINUTES) {
            return jsonError(
                400,
                "Bad Request",
                "validation_error",
                "'totalMinutes' must be ${PomodoroScheduleBuilder.MIN_TOTAL_MINUTES}..${PomodoroScheduleBuilder.MAX_TOTAL_MINUTES}"
            )
        }
        val segments = PomodoroScheduleBuilder.buildFromTotalMinutes(totalMinutes)
        val payload = JSONObject().apply {
            put("totalMinutes", totalMinutes)
            put("formula", TimerTimeFormatter.formatPomodoroFormula(segments))
            put("segments", TimerApiCodec.segmentsToJsonArray(segments))
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleStartPomodoro(rawBody: String): HttpResponse {
        val req = TimerApiCodec.parsePomodoroStart(rawBody).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid pomodoro start payload")
        }
        val snap = TimerEngine.startPomodoro(
            context = appContext,
            segments = req.segments,
            totalMinutes = req.totalMinutes,
            label = req.label,
            fromRemote = true,
            autoSwitchOverride = req.autoSwitchPage
        )
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handleSavePomodoroTree(rawBody: String): HttpResponse {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
        }
        val arr = obj.optJSONArray("segments")
            ?: return jsonError(400, "Bad Request", "validation_error", "'segments' array is required")
        val segments = TimerApiCodec.parseSegmentsArray(arr).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid segments")
        }
        val snap = TimerEngine.savePomodoroTree(appContext, segments)
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handlePause(): HttpResponse {
        val snap = TimerEngine.pause(appContext)
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handleResume(): HttpResponse {
        val snap = TimerEngine.resume(appContext)
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handleSkip(): HttpResponse {
        val snap = TimerEngine.skipCurrent(appContext)
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handleReset(): HttpResponse {
        val snap = TimerEngine.reset(appContext)
        return jsonOk(200, "OK", TimerApiCodec.snapshotToJson(snap, TimerEngine.currentRealtimeMs(), TimerEngine.getCurrentPage()))
    }

    fun handleGetSettings(): HttpResponse {
        val settings = TimerEngine.getSnapshot(appContext).settings
        return jsonOk(200, "OK", TimerApiCodec.settingsToJson(settings))
    }

    fun handlePatchSettings(rawBody: String): HttpResponse {
        val current = TimerEngine.getSnapshot(appContext).settings
        val updated = TimerApiCodec.parseSettingsPatch(rawBody, current).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid timer settings")
        }
        val snap = TimerEngine.updateSettings(appContext, updated)
        return jsonOk(200, "OK", TimerApiCodec.settingsToJson(snap.settings))
    }

    fun handleGetSessions(): HttpResponse {
        val records = TimerSessionLogger.loadAllRecords(appContext)
        val payload = JSONObject().apply {
            put("count", records.size)
            put("sessions", TimerSessionLogger.recordsToJsonArray(records))
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleExportSessions(): HttpResponse {
        val json = TimerSessionLogger.buildExportJsonString(appContext)
        return HttpResponse(
            statusCode = 200,
            statusText = "OK",
            contentType = "application/json; charset=utf-8",
            bodyBytes = json.toByteArray(Charsets.UTF_8),
            extraHeaders = mapOf("Content-Disposition" to "attachment; filename=\"plinth-timer-sessions.json\"")
        )
    }

    fun handleClearSessions(): HttpResponse {
        TimerSessionLogger.clearAllRecords(appContext)
        TimerEngine.notifySessionCountChanged(appContext)
        return jsonOk(200, "OK", JSONObject().put("cleared", true).put("count", 0))
    }

    fun handleGetPage(): HttpResponse {
        return jsonOk(200, "OK", JSONObject().put("page", TimerEngine.getCurrentPage()))
    }

    fun handleSetPage(rawBody: String): HttpResponse {
        val (page, wake) = TimerApiCodec.parsePageRequest(rawBody).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid page payload")
        }
        TimerEngine.requestSwitchPage(appContext, page, wake)
        return jsonOk(200, "OK", JSONObject().put("page", page).put("wake", wake))
    }

    private fun buildSnapshotJson(): JSONObject =
        TimerApiCodec.snapshotToJson(
            TimerEngine.getSnapshot(appContext),
            TimerEngine.currentRealtimeMs(),
            TimerEngine.getCurrentPage()
        )

    private fun jsonOk(code: Int, statusText: String, payload: JSONObject): HttpResponse =
        HttpResponse(
            statusCode = code,
            statusText = statusText,
            contentType = "application/json; charset=utf-8",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
        )

    private fun jsonError(code: Int, statusText: String, errorCode: String, message: String): HttpResponse =
        jsonOk(code, statusText, JSONObject().put("error", errorCode).put("message", message))
}
