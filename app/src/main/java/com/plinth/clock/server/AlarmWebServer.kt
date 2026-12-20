package com.plinth.clock.server

import android.content.Context
import android.content.Intent
import android.util.Base64
import com.plinth.clock.alarm.AlarmRepository
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.media.MediaAction
import com.plinth.clock.media.MediaApiCodec
import com.plinth.clock.media.MediaPlaybackStore
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
    val query: String = "",
    val bodyBytes: ByteArray = ByteArray(0),
    val payloadTooLarge: Boolean = false
)

data class HttpResponse(
    val statusCode: Int,
    val statusText: String,
    val contentType: String,
    val bodyBytes: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap()
)

class AlarmWebServer(
    private val context: Context,
    private val webHtmlProvider: () -> ByteArray
) {

    private val appContext = context.applicationContext
    private val repository = AlarmRepository(appContext)
    private val managementHandlers = ServerManagementHandlers(appContext)
    private val timerHandlers = TimerApiHandlers(appContext)
    private val acceptExecutor = Executors.newSingleThreadExecutor()
    private val workerExecutor = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var running = false

    @Volatile
    var boundPort: Int = 0
        private set

    fun isRunning(): Boolean = running

    fun start(preferredPort: Int): Int {
        if (running && serverSocket != null) return boundPort

        MediaPlaybackStore.resetWaitAbort()
        val socket = bindPreferredOrFreePort(preferredPort)
        serverSocket = socket
        boundPort = socket.localPort
        running = true

        acceptExecutor.execute {
            while (running) {
                try {
                    val client = socket.accept()
                    workerExecutor.execute { handleClientSocket(client) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
        return boundPort
    }

    fun stop() {
        running = false
        boundPort = 0
        MediaPlaybackStore.wakeAllWaiters()
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun bindPreferredOrFreePort(preferredPort: Int): ServerSocket {
        if (preferredPort > 0) {
            try {
                return ServerSocket(preferredPort).apply { reuseAddress = true }
            } catch (_: BindException) {
                // Fall back to any OS-assigned free port.
            }
        }
        return ServerSocket(0).apply { reuseAddress = true }
    }

    private fun handleClientSocket(socket: Socket) {
        socket.use { client ->
            try {
                client.soTimeout = 10_000
                val req = readHttpRequest(client.getInputStream()) ?: return
                val resp = routeRequest(req)
                writeHttpResponse(client.getOutputStream(), resp)
            } catch (_: Exception) {
            }
        }
    }

    private fun readHttpRequest(rawInput: InputStream): HttpRequest? {
        val input = BufferedInputStream(rawInput)
        val headerBlock = readHeaderLines(input) ?: return null
        if (headerBlock.isEmpty()) return null

        val requestParts = headerBlock[0].split(' ')
        if (requestParts.size < 2) return null
        val method = requestParts[0].trim().uppercase(Locale.US)
        val rawTarget = requestParts[1].trim()
        val path = rawTarget.substringBefore('?')
        val query = rawTarget.substringAfter('?', "")

        val headers = HashMap<String, String>(headerBlock.size)
        for (i in 1 until headerBlock.size) {
            val line = headerBlock[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                val name = line.substring(0, colon).trim().lowercase(Locale.US)
                val value = line.substring(colon + 1).trim()
                headers[name] = value
            }
        }

        val isSoundUpload = method == "POST" && path == "/api/v1/sounds"
        val isConfigImport = (method == "POST" || method == "PUT") && path == "/api/v1/config"
        val maxAllowed = when {
            isSoundUpload -> MAX_UPLOAD_BODY_BYTES
            isConfigImport -> MAX_CONFIG_BODY_BYTES
            else -> MAX_BODY_BYTES
        }
        val rawContentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (rawContentLength < 0 || rawContentLength > maxAllowed) {
            return HttpRequest(
                method = method,
                path = path,
                headers = headers,
                body = "",
                query = query,
                payloadTooLarge = true
            )
        }

        val bodyBytes = if (rawContentLength > 0) {
            val buf = ByteArray(rawContentLength)
            var offset = 0
            while (offset < rawContentLength) {
                val read = input.read(buf, offset, rawContentLength - offset)
                if (read <= 0) break
                offset += read
            }
            if (offset == buf.size) buf else buf.copyOf(offset)
        } else {
            ByteArray(0)
        }

        val contentType = headers["content-type"].orEmpty().lowercase(Locale.US)
        val decodeAsText = bodyBytes.isNotEmpty() && (!isSoundUpload || contentType.contains("application/json"))
        val bodyText = if (decodeAsText) String(bodyBytes, Charsets.UTF_8) else ""

        return HttpRequest(
            method = method,
            path = path,
            headers = headers,
            body = bodyText,
            query = query,
            bodyBytes = bodyBytes,
            payloadTooLarge = false
        )
    }

    private fun readHeaderLines(input: BufferedInputStream): List<String>? {
        val lines = ArrayList<String>()
        val lineBuf = ByteArrayOutputStream(256)
        var totalBytes = 0

        while (totalBytes < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) {
                return if (lines.isEmpty() && lineBuf.size() == 0) null else lines
            }
            totalBytes++
            if (b == '\n'.code) {
                val raw = lineBuf.toByteArray()
                lineBuf.reset()
                val len = if (raw.isNotEmpty() && raw[raw.size - 1] == '\r'.code.toByte()) {
                    raw.size - 1
                } else {
                    raw.size
                }
                val line = String(raw, 0, len, Charsets.US_ASCII)
                if (line.isEmpty()) {
                    return lines
                }
                lines.add(line)
            } else {
                lineBuf.write(b)
            }
        }
        return null
    }

    private fun routeRequest(req: HttpRequest): HttpResponse {
        if (req.method == "OPTIONS") {
            return HttpResponse(204, "No Content", "text/plain; charset=utf-8", ByteArray(0))
        }

        if (req.method == "GET" && (req.path == "/" || req.path == "/index.html")) {
            return HttpResponse(200, "OK", "text/html; charset=utf-8", webHtmlProvider())
        }

        if (!req.path.startsWith("/api/v1/")) {
            return jsonError(404, "Not Found", "not_found", "Unknown endpoint: ${req.path}")
        }

        val configuredPin = PlinthPrefs.getWebServerPin(appContext)
        if (configuredPin.isNotEmpty()) {
            val headerPin = req.headers["x-plinth-pin"]
                ?: req.headers["authorization"]?.removePrefix("Bearer ")?.trim()
                ?: ""
            if (headerPin != configuredPin) {
                return jsonError(401, "Unauthorized", "pin_required", "Valid X-Plinth-Pin header required")
            }
        }

        if (req.payloadTooLarge) {
            return jsonError(413, "Payload Too Large", "payload_too_large", "Request payload exceeds size limit")
        }

        val nowMs = System.currentTimeMillis()
        if (req.method == "GET" && req.path == "/api/v1/status") {
            val next = AlarmScheduler.getNextScheduledAlarm(appContext, nowMs)
            val appVer = try {
                @Suppress("DEPRECATION")
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: ""
            } catch (_: Exception) {
                ""
            }
            val json = JSONObject().apply {
                put("app", "Plinth")
                put("appVersion", appVer)
                put("apiVersion", 1)
                put("serverPort", boundPort)
                put("deviceTimeMillis", nowMs)
                put("timezone", TimeZone.getDefault().id)
                put("use24Hour", PlinthPrefs.use24Hour(appContext))
                put("accentColor", PlinthPrefs.getAccentOption(appContext).key)
                put("defaultSnoozeMinutes", PlinthPrefs.getDefaultSnoozeMinutes(appContext))
                put("defaultVolumeRamp", PlinthPrefs.isDefaultVolumeRamp(appContext))
                put("authRequired", configuredPin.isNotEmpty())
                put("allFilesGranted", StorageAudioHelper.hasStoragePermission(appContext))
                put("soundsFolder", StorageAudioHelper.getAlarmSoundsDirectory(appContext).absolutePath)
                if (next != null) {
                    put(
                        "nextAlarm",
                        JSONObject().apply {
                            put("id", next.alarm.id)
                            put("triggerMillis", next.triggerMillis)
                            put("isSnooze", next.isSnooze)
                            put("label", next.alarm.label)
                        }
                    )
                } else {
                    put("nextAlarm", JSONObject.NULL)
                }
                val media = MediaPlaybackStore.getState()
                put(
                    "media",
                    JSONObject().apply {
                        put("active", media.active)
                        put("isPlaying", media.active && media.isPlaying)
                        put("title", media.title)
                        put("artist", media.artist)
                    }
                )
            }
            return jsonOk(200, "OK", json)
        }

        when (req.path) {
            "/api/v1/settings" -> return when (req.method) {
                "GET" -> managementHandlers.handleGetSettings()
                "PUT", "PATCH" -> managementHandlers.handlePatchSettings(req.body)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/config" -> return when (req.method) {
                "GET" -> managementHandlers.handleExportConfig(parseQueryParams(req.query))
                "POST", "PUT" -> managementHandlers.handleImportConfig(req.body, parseQueryParams(req.query))
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/settings/root/probe" -> return if (req.method == "POST") {
                managementHandlers.handleRootProbe()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/settings/root/test" -> return if (req.method == "POST") {
                managementHandlers.handleRootTest()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/ambient/light" -> return if (req.method == "GET") {
                managementHandlers.handleGetAmbientLight()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use GET")
            }
            "/api/v1/ui/page" -> return when (req.method) {
                "GET" -> timerHandlers.handleGetPage()
                "POST", "PUT", "PATCH" -> timerHandlers.handleSetPage(req.body)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/timer" -> return if (req.method == "GET") {
                timerHandlers.handleGetTimer()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use GET")
            }
            "/api/v1/timer/standard/start" -> return if (req.method == "POST") {
                timerHandlers.handleStartStandard(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/pomodoro/plan" -> return if (req.method == "POST") {
                timerHandlers.handlePlanPomodoro(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/pomodoro/start" -> return if (req.method == "POST") {
                timerHandlers.handleStartPomodoro(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/pomodoro/tree" -> return when (req.method) {
                "PUT", "POST", "PATCH" -> timerHandlers.handleSavePomodoroTree(req.body)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Use PUT or POST")
            }
            "/api/v1/timer/pause" -> return if (req.method == "POST") {
                timerHandlers.handlePause()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/resume" -> return if (req.method == "POST") {
                timerHandlers.handleResume()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/skip" -> return if (req.method == "POST") {
                timerHandlers.handleSkip()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/reset" -> return if (req.method == "POST") {
                timerHandlers.handleReset()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/timer/settings" -> return when (req.method) {
                "GET" -> timerHandlers.handleGetSettings()
                "PUT", "PATCH" -> timerHandlers.handlePatchSettings(req.body)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/timer/sessions" -> return when (req.method) {
                "GET" -> timerHandlers.handleGetSessions()
                "DELETE" -> timerHandlers.handleClearSessions()
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/timer/sessions/export" -> return if (req.method == "GET") {
                timerHandlers.handleExportSessions()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use GET")
            }
            "/api/v1/sounds" -> return when (req.method) {
                "GET" -> managementHandlers.handleListSounds()
                "POST" -> managementHandlers.handleUploadSound(req, parseQueryParams(req.query))
                "DELETE" -> managementHandlers.handleDeleteSound(req, parseQueryParams(req.query))
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
            "/api/v1/calendar/status" -> return if (req.method == "GET") {
                managementHandlers.handleGetCalendarStatus()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use GET")
            }
            "/api/v1/calendar/oauth" -> return if (req.method == "POST" || req.method == "PUT") {
                managementHandlers.handleSaveCalendarOAuth(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/calendar/auth/start" -> return if (req.method == "POST") {
                managementHandlers.handleCalendarAuthStart()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/calendar/auth/complete" -> return if (req.method == "POST") {
                managementHandlers.handleCalendarAuthComplete(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/calendar/auth/disconnect" -> return if (req.method == "POST") {
                managementHandlers.handleCalendarAuthDisconnect()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/calendar/sync" -> return if (req.method == "POST") {
                managementHandlers.handleCalendarSyncNow()
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST")
            }
            "/api/v1/calendar/visible" -> return if (req.method == "PUT" || req.method == "PATCH" || req.method == "POST") {
                managementHandlers.handleUpdateVisibleCalendars(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
        }

        if (req.path == "/api/v1/media") {
            return when (req.method) {
                "GET" -> {
                    val params = parseQueryParams(req.query)
                    val includeArt = params["includeArtwork"] == "1" || params["includeArtwork"] == "true"
                    val state = MediaPlaybackStore.getState()
                    val json = MediaApiCodec.mediaStateToJson(
                        state = state,
                        nowRealtimeMs = MediaPlaybackStore.currentRealtimeMs(),
                        includeArtworkBase64 = includeArt,
                        base64Encoder = { bytes -> Base64.encodeToString(bytes, Base64.NO_WRAP) }
                    )
                    jsonOk(200, "OK", json)
                }
                "POST", "PUT" -> handleMediaUpdate(req.body, isPatch = false)
                "PATCH" -> handleMediaUpdate(req.body, isPatch = true)
                "DELETE" -> {
                    val cleared = MediaPlaybackStore.clearSession()
                    notifyMediaChanged()
                    jsonOk(
                        200,
                        "OK",
                        MediaApiCodec.mediaStateToJson(cleared, MediaPlaybackStore.currentRealtimeMs())
                    )
                }
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
        }

        if (req.path == "/api/v1/media/commands") {
            return if (req.method == "GET") {
                handleGetMediaCommands(req.query)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use GET for /api/v1/media/commands")
            }
        }

        if (req.path == "/api/v1/media/command") {
            return if (req.method == "POST") {
                handlePostMediaCommand(req.body)
            } else {
                jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST for /api/v1/media/command")
            }
        }

        if (req.path == "/api/v1/alarms") {
            return when (req.method) {
                "GET" -> {
                    val arr = JSONArray()
                    for (alarm in repository.getAll()) {
                        arr.put(
                            AlarmApiCodec.alarmToJson(
                                alarm = alarm,
                                nowMillis = nowMs,
                                ringtoneTitle = StorageAudioHelper.resolveSoundTitle(appContext, alarm.ringtoneUri)
                            )
                        )
                    }
                    jsonOk(200, "OK", JSONObject().apply { put("alarms", arr) })
                }
                "POST" -> handleCreateAlarm(req.body, nowMs)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
        }

        val alarmPrefix = "/api/v1/alarms/"
        if (req.path.startsWith(alarmPrefix)) {
            val sub = req.path.removePrefix(alarmPrefix)
            val isToggle = sub.endsWith("/toggle")
            val idStr = if (isToggle) sub.removeSuffix("/toggle") else sub
            val alarmId = idStr.toIntOrNull()
            if (alarmId == null || alarmId <= 0) {
                return jsonError(400, "Bad Request", "invalid_id", "Invalid alarm id")
            }

            if (isToggle) {
                return if (req.method == "POST") {
                    handleToggleAlarm(alarmId, req.body, nowMs)
                } else {
                    jsonError(405, "Method Not Allowed", "method_not_allowed", "Use POST for /toggle")
                }
            }

            return when (req.method) {
                "GET" -> {
                    val alarm = repository.getById(alarmId)
                        ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
                    jsonOk(
                        200,
                        "OK",
                        AlarmApiCodec.alarmToJson(
                            alarm = alarm,
                            nowMillis = nowMs,
                            ringtoneTitle = StorageAudioHelper.resolveSoundTitle(appContext, alarm.ringtoneUri)
                        )
                    )
                }
                "PUT", "PATCH" -> handleUpdateAlarm(alarmId, req.body, nowMs)
                "DELETE" -> handleDeleteAlarm(alarmId)
                else -> jsonError(405, "Method Not Allowed", "method_not_allowed", "Method not allowed")
            }
        }

        return jsonError(404, "Not Found", "not_found", "Unknown API endpoint")
    }

    private fun handleCreateAlarm(body: String, nowMs: Long): HttpResponse {
        val parsed = AlarmApiCodec.parseCreateAlarm(
            rawBody = body,
            defaultSnoozeMinutes = PlinthPrefs.getDefaultSnoozeMinutes(appContext),
            defaultVolumeRamp = PlinthPrefs.isDefaultVolumeRamp(appContext)
        )
        val draft = parsed.getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid request")
        }
        val saved = repository.save(draft)
        AlarmScheduler.scheduleAlarm(appContext, saved, nowMs)
        notifyAlarmsChanged()
        return jsonOk(
            201,
            "Created",
            AlarmApiCodec.alarmToJson(
                alarm = saved,
                nowMillis = nowMs,
                ringtoneTitle = StorageAudioHelper.resolveSoundTitle(appContext, saved.ringtoneUri)
            )
        )
    }

    private fun handleUpdateAlarm(alarmId: Int, body: String, nowMs: Long): HttpResponse {
        val existing = repository.getById(alarmId)
            ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
        val patched = AlarmApiCodec.applyPatchAlarm(existing, body).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid request")
        }
        val saved = repository.save(patched)
        AlarmScheduler.scheduleAlarm(appContext, saved, nowMs)
        notifyAlarmsChanged()
        return jsonOk(
            200,
            "OK",
            AlarmApiCodec.alarmToJson(
                alarm = saved,
                nowMillis = nowMs,
                ringtoneTitle = StorageAudioHelper.resolveSoundTitle(appContext, saved.ringtoneUri)
            )
        )
    }

    private fun handleToggleAlarm(alarmId: Int, body: String, nowMs: Long): HttpResponse {
        val existing = repository.getById(alarmId)
            ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
        val targetEnabled = if (body.isNotBlank()) {
            try {
                val obj = JSONObject(body)
                if (obj.has("enabled")) obj.getBoolean("enabled") else !existing.enabled
            } catch (_: Exception) {
                return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
            }
        } else {
            !existing.enabled
        }
        val updated = repository.setEnabled(alarmId, targetEnabled)
            ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
        AlarmScheduler.scheduleAlarm(appContext, updated, nowMs)
        notifyAlarmsChanged()
        return jsonOk(
            200,
            "OK",
            AlarmApiCodec.alarmToJson(
                alarm = updated,
                nowMillis = nowMs,
                ringtoneTitle = StorageAudioHelper.resolveSoundTitle(appContext, updated.ringtoneUri)
            )
        )
    }

    private fun handleDeleteAlarm(alarmId: Int): HttpResponse {
        repository.getById(alarmId)
            ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
        AlarmScheduler.cancelAlarm(appContext, alarmId)
        repository.delete(alarmId)
        notifyAlarmsChanged()
        return jsonOk(200, "OK", JSONObject().apply { put("deletedId", alarmId) })
    }

    private fun handleMediaUpdate(body: String, isPatch: Boolean): HttpResponse {
        val parsed = MediaApiCodec.parseMediaUpdate(
            rawBody = body,
            isPatch = isPatch,
            base64Decoder = { clean -> Base64.decode(clean, Base64.DEFAULT) }
        ).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid media payload")
        }
        val updated = MediaPlaybackStore.updateFromClient(parsed)
        notifyMediaChanged()
        return jsonOk(
            200,
            "OK",
            MediaApiCodec.mediaStateToJson(updated, MediaPlaybackStore.currentRealtimeMs())
        )
    }

    private fun handleGetMediaCommands(query: String): HttpResponse {
        val params = parseQueryParams(query)
        val afterSeq = params["afterSeq"]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        val waitMs = params["waitMs"]?.toLongOrNull() ?: 0L
        val commands = MediaPlaybackStore.waitForCommands(afterSeq = afterSeq, waitMs = waitMs)
        val payload = MediaApiCodec.commandsToJson(commands, MediaPlaybackStore.getLatestCommandSeq())
        return jsonOk(200, "OK", payload)
    }

    private fun handlePostMediaCommand(body: String): HttpResponse {
        val (wireAction, seekPos) = MediaApiCodec.parseMediaCommand(body).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid command")
        }
        val action = MediaAction.fromWireName(wireAction)
            ?: return jsonError(400, "Bad Request", "validation_error", "Unsupported action")
        val (updatedState, cmd) = MediaPlaybackStore.dispatchControlAction(action, seekPos)
        notifyMediaChanged()
        val payload = JSONObject().apply {
            put(
                "command",
                JSONObject().apply {
                    put("seq", cmd.seq)
                    put("action", cmd.action)
                    put("positionMillis", cmd.positionMillis ?: JSONObject.NULL)
                    put("createdAtMillis", cmd.createdAtMillis)
                }
            )
            put("media", MediaApiCodec.mediaStateToJson(updatedState, MediaPlaybackStore.currentRealtimeMs()))
        }
        return jsonOk(200, "OK", payload)
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val rawKey = if (eq >= 0) pair.substring(0, eq) else pair
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            try {
                val k = URLDecoder.decode(rawKey, "UTF-8")
                val v = URLDecoder.decode(rawVal, "UTF-8")
                if (k.isNotEmpty()) map[k] = v
            } catch (_: Exception) {
            }
        }
        return map
    }

    private fun notifyAlarmsChanged() {
        appContext.sendBroadcast(Intent(ACTION_ALARMS_CHANGED).setPackage(appContext.packageName))
    }

    private fun notifyMediaChanged() {
        appContext.sendBroadcast(Intent(MediaPlaybackStore.ACTION_MEDIA_CHANGED).setPackage(appContext.packageName))
    }

    private fun jsonOk(code: Int, statusText: String, payload: JSONObject): HttpResponse =
        HttpResponse(
            statusCode = code,
            statusText = statusText,
            contentType = "application/json; charset=utf-8",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
        )

    private fun jsonError(
        code: Int,
        statusText: String,
        errorCode: String,
        message: String
    ): HttpResponse {
        val payload = JSONObject().apply {
            put("error", errorCode)
            put("message", message)
        }
        return HttpResponse(
            statusCode = code,
            statusText = statusText,
            contentType = "application/json; charset=utf-8",
            bodyBytes = payload.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private fun writeHttpResponse(out: OutputStream, resp: HttpResponse) {
        val header = StringBuilder()
            .append("HTTP/1.1 ").append(resp.statusCode).append(' ').append(resp.statusText).append("\r\n")
            .append("Content-Type: ").append(resp.contentType).append("\r\n")
            .append("Content-Length: ").append(resp.bodyBytes.size).append("\r\n")
            .append("Access-Control-Allow-Origin: *\r\n")
            .append("Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS\r\n")
            .append("Access-Control-Allow-Headers: Content-Type, Authorization, X-Plinth-Pin, X-Filename\r\n")
            .append("Access-Control-Expose-Headers: Content-Disposition\r\n")
            .append("Cache-Control: no-store\r\n")
        for ((k, v) in resp.extraHeaders) {
            header.append(k).append(": ").append(v).append("\r\n")
        }
        val headerText = header.append("Connection: close\r\n\r\n").toString()
        out.write(headerText.toByteArray(Charsets.US_ASCII))
        if (resp.bodyBytes.isNotEmpty()) {
            out.write(resp.bodyBytes)
        }
        out.flush()
    }

    companion object {
        const val ACTION_ALARMS_CHANGED = "com.plinth.clock.action.ALARMS_CHANGED"
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 512 * 1024
        private const val MAX_CONFIG_BODY_BYTES = 4 * 1024 * 1024
        private const val MAX_UPLOAD_BODY_BYTES = 16 * 1024 * 1024

        fun getLanIpv4Addresses(): List<String> {
            val result = ArrayList<String>()
            try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val host = addr.hostAddress
                            if (!host.isNullOrBlank()) {
                                result.add(host)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return result.distinct()
        }
    }
}
