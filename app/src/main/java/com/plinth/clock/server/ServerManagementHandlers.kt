package com.plinth.clock.server

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.plinth.clock.alarm.AlarmSoundOption
import com.plinth.clock.alarm.StorageAudioHelper
import com.plinth.clock.ambient.AmbientLightScale
import com.plinth.clock.ambient.AmbientLightState
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.ambient.BacklightProbeResult
import com.plinth.clock.calendar.CalendarRepository
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleAuthManager
import com.plinth.clock.calendar.GoogleOAuthConfig
import com.plinth.clock.calendar.GoogleOAuthParser
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.calendar.PendingAuthSession
import com.plinth.clock.config.PlinthConfigCodec
import com.plinth.clock.config.PlinthConfigManager
import com.plinth.clock.prefs.PlinthPrefs
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal class ServerManagementHandlers(private val appContext: Context) {

    private data class RemoteAuthEntry(
        val session: PendingAuthSession,
        val createdAtMs: Long
    )

    private val authSessionLock = Any()
    private val pendingAuthSessions = LinkedHashMap<String, RemoteAuthEntry>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun handleGetSettings(): HttpResponse {
        val snap = SettingsApiCodec.readSnapshotFromDevice(
            context = appContext,
            detectedSysfsPath = BacklightController.getCachedDetectedPath(),
            maxBrightness = BacklightController.getCachedMaxBrightness()
        )
        return jsonOk(200, "OK", SettingsApiCodec.snapshotToJson(snap))
    }

    fun handlePatchSettings(rawBody: String): HttpResponse {
        val current = SettingsApiCodec.readSnapshotFromDevice(
            context = appContext,
            detectedSysfsPath = BacklightController.getCachedDetectedPath(),
            maxBrightness = BacklightController.getCachedMaxBrightness()
        )
        val parsed = SettingsApiCodec.parseSettingsPatch(rawBody, current).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid settings payload")
        }

        var finalSnapshot = parsed.updated
        if (parsed.rootEnablingRequested) {
            val prevOverride = current.rootSysfsPathOverride
            PlinthPrefs.setRootSysfsPath(appContext, finalSnapshot.rootSysfsPathOverride)
            val probe = probeRootBlocking(forceRetry = true)
            if (probe == null || !probe.rootAvailable) {
                PlinthPrefs.setRootSysfsPath(appContext, prevOverride)
                return jsonError(400, "Bad Request", "root_unavailable", "Could not obtain su root access")
            }
            finalSnapshot = finalSnapshot.copy(
                detectedSysfsPath = probe.detectedPath,
                maxBrightness = probe.maxBrightness
            )
        } else if (finalSnapshot.rootEnabled &&
            finalSnapshot.rootSysfsPathOverride != current.rootSysfsPathOverride
        ) {
            PlinthPrefs.setRootSysfsPath(appContext, finalSnapshot.rootSysfsPathOverride)
            val probe = probeRootBlocking(forceRetry = true)
            if (probe != null) {
                finalSnapshot = finalSnapshot.copy(
                    detectedSysfsPath = if (probe.rootAvailable) probe.detectedPath else null,
                    maxBrightness = probe.maxBrightness
                )
            }
        }

        SettingsApiCodec.writeSnapshotToDevice(appContext, finalSnapshot, parsed.newWebPin)

        if (parsed.calendarConfigChanged) {
            CalendarSyncScheduler.scheduleOrCancel(appContext)
        }
        notifySettingsChanged()
        if (parsed.alarmScheduleConfigChanged) {
            appContext.sendBroadcast(Intent(AlarmWebServer.ACTION_ALARMS_CHANGED).setPackage(appContext.packageName))
        }
        if (parsed.webServerConfigChanged) {
            mainHandler.postDelayed({ AlarmWebServerService.restartIfEnabled(appContext) }, 250L)
        }

        return jsonOk(200, "OK", SettingsApiCodec.snapshotToJson(finalSnapshot))
    }

    fun handleExportConfig(queryParams: Map<String, String>): HttpResponse {
        val includeSettings = parseFlagParam(queryParams["includeSettings"], defaultValue = true)
        val includeAlarms = parseFlagParam(queryParams["includeAlarms"], defaultValue = true)
        val includeCalendarSession = parseFlagParam(queryParams["includeCalendarSession"], defaultValue = true)
        val download = parseFlagParam(queryParams["download"], defaultValue = false)

        val payload = PlinthConfigManager.exportConfigJson(
            context = appContext,
            includeSettings = includeSettings,
            includeAlarms = includeAlarms,
            includeCalendarSession = includeCalendarSession
        )
        val headers = if (download) {
            val filename = PlinthConfigCodec.buildDefaultFilename()
            mapOf("Content-Disposition" to "attachment; filename=\"$filename\"")
        } else {
            emptyMap()
        }
        return HttpResponse(
            statusCode = 200,
            statusText = "OK",
            contentType = "application/json; charset=utf-8",
            bodyBytes = payload.toString(2).toByteArray(Charsets.UTF_8),
            extraHeaders = headers
        )
    }

    fun handleImportConfig(rawBody: String, queryParams: Map<String, String>): HttpResponse {
        val modeOverride = queryParams["mode"]
        val summary = PlinthConfigManager.importConfigBlocking(
            context = appContext,
            rawJson = rawBody,
            modeOverride = modeOverride,
            triggerCalendarSync = parseFlagParam(queryParams["syncCalendar"], defaultValue = true)
        ).getOrElse {
            return jsonError(400, "Bad Request", "validation_error", it.message ?: "Invalid .plconf payload")
        }
        return jsonOk(200, "OK", summary.toJson())
    }

    private fun parseFlagParam(raw: String?, defaultValue: Boolean): Boolean {
        if (raw.isNullOrBlank()) return defaultValue
        return when (raw.trim().lowercase(Locale.US)) {
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> defaultValue
        }
    }

    fun handleRootProbe(): HttpResponse {
        val probe = probeRootBlocking(forceRetry = true)
            ?: return jsonError(504, "Gateway Timeout", "probe_timeout", "Root probe timed out")
        val payload = JSONObject().apply {
            put("rootAvailable", probe.rootAvailable)
            put("detectedSysfsPath", probe.detectedPath ?: JSONObject.NULL)
            put("maxBrightness", probe.maxBrightness)
            put("currentBrightness", probe.currentBrightness ?: JSONObject.NULL)
            put("sysfsPathOverride", PlinthPrefs.getRootSysfsPath(appContext))
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleGetAmbientLight(): HttpResponse {
        val reading = AmbientLightState.sampleOnceBlocking(appContext, maxAgeMs = 2_500L, timeoutMs = 1_200L)
        val now = System.currentTimeMillis()
        val luxVal = reading.lux
        val payload = JSONObject().apply {
            put("sensorAvailable", reading.sensorAvailable)
            put("sensorName", reading.sensorName)
            put("maxRange", reading.maxRange.toDouble())
            if (luxVal != null) {
                put("lux", (Math.round(luxVal * 10.0) / 10.0))
                put("description", AmbientLightScale.describeLux(luxVal))
            } else {
                put("lux", JSONObject.NULL)
                put("description", if (reading.sensorAvailable) "Waiting for sensor" else "No light sensor")
            }
            put("timestampMillis", reading.timestampMillis)
            put("ageMillis", if (reading.timestampMillis > 0L) (now - reading.timestampMillis).coerceAtLeast(0L) else JSONObject.NULL)
            put("lightBlackoutEnabled", PlinthPrefs.isLightBlackoutEnabled(appContext))
            put("turnOffLux", PlinthPrefs.getLightOffLux(appContext))
            put("turnOnLux", PlinthPrefs.getLightOnLux(appContext))
            put("debounceSeconds", PlinthPrefs.getLightDebounceSeconds(appContext))
            put("isDark", AmbientLightState.isDark())
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleRootTest(): HttpResponse {
        val latch = CountDownLatch(1)
        var testSuccess = false
        var detailMsg: String? = null
        BacklightController.runThreeSecondTest(appContext) { ok, detail ->
            testSuccess = ok
            detailMsg = detail
            latch.countDown()
        }
        val completed = try {
            latch.await(7, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        if (!completed) {
            return jsonError(504, "Gateway Timeout", "test_timeout", "Backlight test timed out")
        }
        val payload = JSONObject().apply {
            put("success", testSuccess)
            put("detail", detailMsg ?: "")
            put("detectedSysfsPath", BacklightController.getCachedDetectedPath() ?: JSONObject.NULL)
            put("maxBrightness", BacklightController.getCachedMaxBrightness())
        }
        return if (testSuccess) {
            jsonOk(200, "OK", payload)
        } else {
            jsonError(400, "Bad Request", "root_test_failed", detailMsg ?: "Backlight test failed")
        }
    }

    fun handleListSounds(): HttpResponse {
        val result = StorageAudioHelper.listAvailableSounds(appContext)
        val payload = JSONObject().apply {
            put("allFilesGranted", result.allFilesGranted)
            put("soundsFolder", result.soundsFolder)
            put("systemDefaults", soundListToJson(result.systemDefaults))
            put("systemTones", soundListToJson(result.systemTones))
            put("uploadedFiles", soundListToJson(result.uploadedFiles))
            put("storageFiles", soundListToJson(result.storageFiles))
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleUploadSound(req: HttpRequest, queryParams: Map<String, String>): HttpResponse {
        val contentType = req.headers["content-type"].orEmpty().lowercase(Locale.US)
        val rawNameFromHeader = req.headers["x-filename"]
        val rawNameFromQuery = queryParams["filename"]

        val fileName: String
        val audioBytes: ByteArray

        if (contentType.contains("application/json")) {
            val obj = try {
                JSONObject(req.body)
            } catch (_: Exception) {
                return jsonError(400, "Bad Request", "validation_error", "Invalid JSON upload body")
            }
            fileName = obj.optString("filename", rawNameFromQuery ?: rawNameFromHeader ?: "alarm.mp3")
            val b64 = obj.optString("dataBase64", "").substringAfter("base64,").trim()
            if (b64.isEmpty()) {
                return jsonError(400, "Bad Request", "validation_error", "'dataBase64' is required")
            }
            audioBytes = try {
                Base64.decode(b64, Base64.DEFAULT)
            } catch (_: Exception) {
                return jsonError(400, "Bad Request", "validation_error", "Invalid base64 audio payload")
            }
        } else {
            fileName = rawNameFromQuery ?: rawNameFromHeader ?: "alarm.mp3"
            audioBytes = req.bodyBytes
        }

        val saved = StorageAudioHelper.saveUploadedAudio(appContext, fileName, audioBytes).getOrElse {
            return jsonError(400, "Bad Request", "upload_error", it.message ?: "Failed saving audio")
        }
        return jsonOk(201, "Created", soundToJson(saved))
    }

    fun handleDeleteSound(req: HttpRequest, queryParams: Map<String, String>): HttpResponse {
        var target = queryParams["uri"] ?: queryParams["filename"]
        if (target.isNullOrBlank() && req.body.isNotBlank()) {
            try {
                val obj = JSONObject(req.body)
                target = obj.optString("uri", obj.optString("filename", ""))
            } catch (_: Exception) {
            }
        }
        val deletedName = StorageAudioHelper.deleteUploadedSound(appContext, target.orEmpty()).getOrElse {
            return jsonError(400, "Bad Request", "delete_error", it.message ?: "Could not delete audio")
        }
        return jsonOk(200, "OK", JSONObject().apply { put("deletedFilename", deletedName) })
    }

    fun handleGetCalendarStatus(): HttpResponse {
        return jsonOk(200, "OK", buildCalendarStatusJson())
    }

    fun handleSaveCalendarOAuth(rawBody: String): HttpResponse {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
        }
        val auth = GoogleAuthManager(appContext)
        val config = if (obj.has("credentialsJson") && !obj.isNull("credentialsJson")) {
            val rawJson = obj.optString("credentialsJson", "")
            GoogleOAuthParser.parseClientCredentialsJson(rawJson)
                ?: return jsonError(
                    400,
                    "Bad Request",
                    "validation_error",
                    "Could not parse Desktop App client_id and client_secret from JSON"
                )
        } else {
            val cid = obj.optString("clientId", "").trim()
            val secret = obj.optString("clientSecret", "").trim()
            if (cid.isEmpty() || secret.isEmpty()) {
                return jsonError(400, "Bad Request", "validation_error", "'clientId' and 'clientSecret' are required")
            }
            GoogleOAuthConfig(clientId = cid, clientSecret = secret)
        }

        auth.saveOAuthConfig(config)
        notifySettingsChanged()
        return jsonOk(200, "OK", buildCalendarStatusJson())
    }

    fun handleCalendarAuthStart(): HttpResponse {
        val auth = GoogleAuthManager(appContext)
        val config = auth.getOAuthConfig()
            ?: return jsonError(
                400,
                "Bad Request",
                "oauth_unconfigured",
                "Configure Google Cloud OAuth client credentials first"
            )
        val session = auth.buildManualAuthSession(config)
        val sessionId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        synchronized(authSessionLock) {
            pruneExpiredAuthSessionsLocked(now)
            pendingAuthSessions[sessionId] = RemoteAuthEntry(session = session, createdAtMs = now)
        }
        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("authUrl", session.authUrl)
            put("redirectUri", session.redirectUri)
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleCalendarAuthComplete(rawBody: String): HttpResponse {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
        }
        val sessionId = obj.optString("sessionId", "").trim()
        val redirectInput = obj.optString("redirectInput", "").trim()
        val autoSync = obj.optBoolean("autoSync", true)
        if (sessionId.isEmpty() || redirectInput.isEmpty()) {
            return jsonError(400, "Bad Request", "validation_error", "'sessionId' and 'redirectInput' are required")
        }

        val entry = synchronized(authSessionLock) {
            pruneExpiredAuthSessionsLocked(System.currentTimeMillis())
            pendingAuthSessions[sessionId]
        } ?: return jsonError(
            400,
            "Bad Request",
            "auth_session_expired",
            "Auth session not found or expired; generate a new sign-in URL"
        )

        val auth = GoogleAuthManager(appContext)
        val email = auth.completeManualAuthSync(entry.session, redirectInput).getOrElse {
            return jsonError(400, "Bad Request", "auth_failed", it.message ?: "Google sign-in failed")
        }

        synchronized(authSessionLock) {
            pendingAuthSessions.remove(sessionId)
        }
        CalendarSyncScheduler.scheduleOrCancel(appContext)

        var syncJson: JSONObject? = null
        if (autoSync) {
            val res = GoogleSyncClient(appContext).syncNowBlocking()
            syncJson = JSONObject().apply {
                put("success", res.success)
                put("itemCount", res.itemCount)
                put("calendarCount", res.calendarCount)
                put("warningMessage", res.warningMessage ?: JSONObject.NULL)
                put("errorMessage", res.errorMessage ?: JSONObject.NULL)
            }
        }
        notifySettingsChanged()

        val payload = JSONObject().apply {
            put("accountEmail", email)
            put("syncResult", syncJson ?: JSONObject.NULL)
            put("status", buildCalendarStatusJson())
        }
        return jsonOk(200, "OK", payload)
    }

    fun handleCalendarAuthDisconnect(): HttpResponse {
        GoogleAuthManager(appContext).signOut()
        CalendarRepository(appContext).clearCache()
        CalendarSyncScheduler.scheduleOrCancel(appContext)
        appContext.sendBroadcast(Intent(GoogleSyncClient.ACTION_CALENDAR_UPDATED).setPackage(appContext.packageName))
        notifySettingsChanged()
        return jsonOk(200, "OK", buildCalendarStatusJson())
    }

    fun handleCalendarSyncNow(): HttpResponse {
        val res = GoogleSyncClient(appContext).syncNowBlocking()
        notifySettingsChanged()
        val resJson = JSONObject().apply {
            put("success", res.success)
            put("itemCount", res.itemCount)
            put("calendarCount", res.calendarCount)
            put("warningMessage", res.warningMessage ?: JSONObject.NULL)
            put("errorMessage", res.errorMessage ?: JSONObject.NULL)
        }
        val payload = JSONObject().apply {
            put("result", resJson)
            put("status", buildCalendarStatusJson())
        }
        return if (res.success) {
            jsonOk(200, "OK", payload)
        } else {
            jsonError(400, "Bad Request", "sync_failed", res.errorMessage ?: "Sync failed")
        }
    }

    fun handleUpdateVisibleCalendars(rawBody: String): HttpResponse {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return jsonError(400, "Bad Request", "validation_error", "Invalid JSON body")
        }

        val hiddenSet: Set<String> = when {
            obj.has("visibleCalendarIds") && !obj.isNull("visibleCalendarIds") -> {
                val arr = obj.optJSONArray("visibleCalendarIds")
                    ?: return jsonError(400, "Bad Request", "validation_error", "'visibleCalendarIds' must be an array")
                val visible = HashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id.isNotEmpty()) visible.add(id)
                }
                val known = CalendarRepository(appContext).loadSnapshot().calendars.map { it.id }
                known.filterNot { visible.contains(it) }.toSet()
            }
            obj.has("hiddenCalendarIds") && !obj.isNull("hiddenCalendarIds") -> {
                val arr = obj.optJSONArray("hiddenCalendarIds")
                    ?: return jsonError(400, "Bad Request", "validation_error", "'hiddenCalendarIds' must be an array")
                val hidden = HashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val id = arr.optString(i, "").trim()
                    if (id.isNotEmpty()) hidden.add(id)
                }
                hidden
            }
            else -> return jsonError(
                400,
                "Bad Request",
                "validation_error",
                "Provide 'visibleCalendarIds' or 'hiddenCalendarIds'"
            )
        }

        PlinthPrefs.setHiddenCalendarIds(appContext, hiddenSet)
        val syncNow = obj.optBoolean("syncNow", true)
        if (syncNow && GoogleAuthManager(appContext).isSignedIn()) {
            GoogleSyncClient(appContext).syncNowBlocking()
        }
        notifySettingsChanged()
        return jsonOk(200, "OK", buildCalendarStatusJson())
    }

    private fun buildCalendarStatusJson(): JSONObject {
        val auth = GoogleAuthManager(appContext)
        val oauthConfig = auth.getOAuthConfig()
        val snapshot = CalendarRepository(appContext).loadSnapshot()
        val hiddenIds = PlinthPrefs.getHiddenCalendarIds(appContext)

        val calArr = JSONArray()
        for (cal in snapshot.calendars) {
            calArr.put(
                JSONObject().apply {
                    put("id", cal.id)
                    put("summary", cal.summary)
                    put("colorHex", cal.colorHex)
                    put("isPrimary", cal.isPrimary)
                    put("visible", !hiddenIds.contains(cal.id))
                }
            )
        }

        val preview = oauthConfig?.clientId?.let { cid ->
            if (cid.length > 26) cid.take(24) + "…" else cid
        }

        return JSONObject().apply {
            put("oauthConfigured", oauthConfig != null)
            put("oauthClientIdPreview", preview ?: JSONObject.NULL)
            put("signedIn", auth.isSignedIn())
            put("accountEmail", auth.getConnectedEmail().ifBlank { JSONObject.NULL })
            put("lastSyncMillis", snapshot.lastSyncMillis)
            put("lastSyncStatus", snapshot.lastSyncStatus)
            put("itemCount", snapshot.items.size)
            put("calendars", calArr)
            put("hiddenCalendarIds", JSONArray(hiddenIds.sorted()))
        }
    }

    private fun probeRootBlocking(forceRetry: Boolean): BacklightProbeResult? {
        val latch = CountDownLatch(1)
        var probeResult: BacklightProbeResult? = null
        BacklightController.probeBacklightAsync(appContext, forceRetry = forceRetry) { res ->
            probeResult = res
            latch.countDown()
        }
        return if (try {
                latch.await(4, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                false
            }
        ) {
            probeResult
        } else {
            null
        }
    }

    private fun pruneExpiredAuthSessionsLocked(nowMs: Long) {
        val iter = pendingAuthSessions.entries.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (nowMs - e.value.createdAtMs > AUTH_SESSION_TTL_MS) {
                iter.remove()
            }
        }
        while (pendingAuthSessions.size >= MAX_AUTH_SESSIONS) {
            val oldestKey = pendingAuthSessions.keys.firstOrNull() ?: break
            pendingAuthSessions.remove(oldestKey)
        }
    }

    private fun soundListToJson(items: List<AlarmSoundOption>): JSONArray {
        val arr = JSONArray()
        for (item in items) {
            arr.put(soundToJson(item))
        }
        return arr
    }

    private fun soundToJson(item: AlarmSoundOption): JSONObject {
        return JSONObject().apply {
            put("uri", item.uri ?: JSONObject.NULL)
            put("title", item.title)
            put("category", item.category)
            put("sizeBytes", item.sizeBytes)
            put("relativePath", item.relativePath)
        }
    }

    private fun notifySettingsChanged() {
        appContext.sendBroadcast(Intent(SettingsApiCodec.ACTION_SETTINGS_CHANGED).setPackage(appContext.packageName))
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

    companion object {
        private const val AUTH_SESSION_TTL_MS = 15 * 60_000L
        private const val MAX_AUTH_SESSIONS = 8
    }
}
