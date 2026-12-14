package com.plinth.clock.server

import android.content.Context
import android.content.Intent
import com.plinth.clock.alarm.AlarmRepository
import com.plinth.clock.alarm.AlarmScheduler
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
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors

data class HttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String
)

data class HttpResponse(
    val statusCode: Int,
    val statusText: String,
    val contentType: String,
    val bodyBytes: ByteArray
)

class AlarmWebServer(
    private val context: Context,
    private val webHtmlProvider: () -> ByteArray
) {

    private val appContext = context.applicationContext
    private val repository = AlarmRepository(appContext)
    private val acceptExecutor = Executors.newSingleThreadExecutor()
    private val workerExecutor = Executors.newFixedThreadPool(8)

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

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(buf, offset, contentLength - offset)
                if (read <= 0) break
                offset += read
            }
            String(buf, 0, offset, Charsets.UTF_8)
        } else {
            ""
        }
        return HttpRequest(method = method, path = path, headers = headers, body = body)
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

        val nowMs = System.currentTimeMillis()
        if (req.method == "GET" && req.path == "/api/v1/status") {
            val next = AlarmScheduler.getNextScheduledAlarm(appContext, nowMs)
            val json = JSONObject().apply {
                put("app", "Plinth")
                put("apiVersion", 1)
                put("serverPort", boundPort)
                put("deviceTimeMillis", nowMs)
                put("timezone", TimeZone.getDefault().id)
                put("use24Hour", PlinthPrefs.use24Hour(appContext))
                put("defaultSnoozeMinutes", PlinthPrefs.getDefaultSnoozeMinutes(appContext))
                put("defaultVolumeRamp", PlinthPrefs.isDefaultVolumeRamp(appContext))
                put("authRequired", configuredPin.isNotEmpty())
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
            }
            return jsonOk(200, "OK", json)
        }

        if (req.path == "/api/v1/alarms") {
            return when (req.method) {
                "GET" -> {
                    val arr = JSONArray()
                    for (alarm in repository.getAll()) {
                        arr.put(AlarmApiCodec.alarmToJson(alarm, nowMs))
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
                    jsonOk(200, "OK", AlarmApiCodec.alarmToJson(alarm, nowMs))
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
        return jsonOk(201, "Created", AlarmApiCodec.alarmToJson(saved, nowMs))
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
        return jsonOk(200, "OK", AlarmApiCodec.alarmToJson(saved, nowMs))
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
        return jsonOk(200, "OK", AlarmApiCodec.alarmToJson(updated, nowMs))
    }

    private fun handleDeleteAlarm(alarmId: Int): HttpResponse {
        repository.getById(alarmId)
            ?: return jsonError(404, "Not Found", "alarm_not_found", "Alarm $alarmId not found")
        AlarmScheduler.cancelAlarm(appContext, alarmId)
        repository.delete(alarmId)
        notifyAlarmsChanged()
        return jsonOk(200, "OK", JSONObject().apply { put("deletedId", alarmId) })
    }

    private fun notifyAlarmsChanged() {
        appContext.sendBroadcast(Intent(ACTION_ALARMS_CHANGED).setPackage(appContext.packageName))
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
            .append("Access-Control-Allow-Headers: Content-Type, Authorization, X-Plinth-Pin\r\n")
            .append("Cache-Control: no-store\r\n")
            .append("Connection: close\r\n\r\n")
            .toString()
        out.write(header.toByteArray(Charsets.US_ASCII))
        if (resp.bodyBytes.isNotEmpty()) {
            out.write(resp.bodyBytes)
        }
        out.flush()
    }

    companion object {
        const val ACTION_ALARMS_CHANGED = "com.plinth.clock.action.ALARMS_CHANGED"
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024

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
