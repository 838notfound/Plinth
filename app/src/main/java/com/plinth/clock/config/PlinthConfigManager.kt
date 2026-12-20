package com.plinth.clock.config

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.plinth.clock.alarm.AlarmRepository
import com.plinth.clock.alarm.AlarmScheduler
import com.plinth.clock.ambient.BacklightController
import com.plinth.clock.ambient.BacklightProbeResult
import com.plinth.clock.calendar.CalendarCacheSnapshot
import com.plinth.clock.calendar.CalendarRepository
import com.plinth.clock.calendar.CalendarSyncScheduler
import com.plinth.clock.calendar.GoogleAuthManager
import com.plinth.clock.calendar.GoogleAuthSessionData
import com.plinth.clock.calendar.GoogleSyncClient
import com.plinth.clock.prefs.PlinthPrefs
import com.plinth.clock.server.AlarmWebServer
import com.plinth.clock.server.AlarmWebServerService
import com.plinth.clock.server.SettingsApiCodec
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class PlinthConfigImportSummary(
    val settingsRestored: Boolean,
    val alarmsImported: Int,
    val alarmMode: String,
    val calendarOAuthRestored: Boolean,
    val calendarSessionRestored: Boolean,
    val calendarsRestored: Int,
    val accountEmail: String,
    val accentChanged: Boolean,
    val webServerConfigChanged: Boolean,
    val warnings: List<String>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("settingsRestored", settingsRestored)
        put("alarmsImported", alarmsImported)
        put("alarmMode", alarmMode)
        put("calendarOAuthRestored", calendarOAuthRestored)
        put("calendarSessionRestored", calendarSessionRestored)
        put("calendarsRestored", calendarsRestored)
        put("accountEmail", accountEmail.ifBlank { JSONObject.NULL })
        put("warnings", JSONArray(warnings))
    }
}

object PlinthConfigManager {

    fun exportConfigJson(
        context: Context,
        includeSettings: Boolean = true,
        includeAlarms: Boolean = true,
        includeCalendarSession: Boolean = true
    ): JSONObject {
        val appContext = context.applicationContext
        val appVersion = try {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName ?: ""
        } catch (_: Exception) {
            ""
        }

        val settingsSnapshot = if (includeSettings) {
            SettingsApiCodec.readSnapshotFromDevice(
                context = appContext,
                detectedSysfsPath = BacklightController.getCachedDetectedPath(),
                maxBrightness = BacklightController.getCachedMaxBrightness()
            )
        } else {
            null
        }
        val webPin = if (includeSettings) PlinthPrefs.getWebServerPin(appContext) else null

        val alarms = if (includeAlarms) AlarmRepository(appContext).getAll() else null

        val calendarSession = if (includeCalendarSession) {
            val authData = GoogleAuthManager(appContext).exportSessionData()
            val cachedCalendars = CalendarRepository(appContext).loadSnapshot().calendars
            if (authData != null || cachedCalendars.isNotEmpty()) {
                PlinthCalendarSessionBackup(
                    oauthClientId = authData?.oauthClientId.orEmpty(),
                    oauthClientSecret = authData?.oauthClientSecret.orEmpty(),
                    refreshToken = authData?.refreshToken.orEmpty(),
                    accessToken = authData?.accessToken.orEmpty(),
                    accessTokenExpiresAtMillis = authData?.accessTokenExpiresAtMillis ?: 0L,
                    accountEmail = authData?.accountEmail.orEmpty(),
                    calendars = cachedCalendars
                )
            } else {
                null
            }
        } else {
            null
        }

        return PlinthConfigCodec.exportToJson(
            PlinthConfigExportData(
                appVersion = appVersion,
                exportedAtMillis = System.currentTimeMillis(),
                settings = settingsSnapshot,
                webPin = webPin,
                alarms = alarms,
                calendarSession = calendarSession
            )
        )
    }

    fun inspectConfig(context: Context, rawJson: String): Result<PlinthConfigParseResult> {
        val appContext = context.applicationContext
        val current = SettingsApiCodec.readSnapshotFromDevice(
            context = appContext,
            detectedSysfsPath = BacklightController.getCachedDetectedPath(),
            maxBrightness = BacklightController.getCachedMaxBrightness()
        )
        return PlinthConfigCodec.parseConfig(rawJson, current)
    }

    /**
     * Imports a .plconf JSON payload synchronously (call off the main thread when root probing
     * or calendar sync might run).
     */
    fun importConfigBlocking(
        context: Context,
        rawJson: String,
        modeOverride: String? = null,
        triggerCalendarSync: Boolean = true
    ): Result<PlinthConfigImportSummary> {
        val appContext = context.applicationContext
        val current = SettingsApiCodec.readSnapshotFromDevice(
            context = appContext,
            detectedSysfsPath = BacklightController.getCachedDetectedPath(),
            maxBrightness = BacklightController.getCachedMaxBrightness()
        )
        val parsed = PlinthConfigCodec.parseConfig(rawJson, current).getOrElse {
            return Result.failure(it)
        }

        val resolvedMode = when (modeOverride?.trim()?.lowercase(java.util.Locale.US)) {
            PlinthConfigCodec.IMPORT_MODE_MERGE -> PlinthConfigCodec.IMPORT_MODE_MERGE
            PlinthConfigCodec.IMPORT_MODE_REPLACE -> PlinthConfigCodec.IMPORT_MODE_REPLACE
            else -> parsed.requestedImportMode ?: PlinthConfigCodec.IMPORT_MODE_REPLACE
        }

        val warnings = ArrayList<String>()
        var settingsRestored = false
        var accentChanged = false
        var webServerConfigChanged = false

        val settingsPatch = parsed.settingsPatch
        if (settingsPatch != null) {
            var targetSnapshot = settingsPatch.updated
            accentChanged = targetSnapshot.accentColor != current.accentColor
            webServerConfigChanged = settingsPatch.webServerConfigChanged

            if (targetSnapshot.rootEnabled && !current.rootEnabled) {
                val prevOverride = current.rootSysfsPathOverride
                PlinthPrefs.setRootSysfsPath(appContext, targetSnapshot.rootSysfsPathOverride)
                val probe = probeRootBlocking(appContext)
                if (probe == null || !probe.rootAvailable) {
                    PlinthPrefs.setRootSysfsPath(appContext, prevOverride)
                    targetSnapshot = targetSnapshot.copy(rootEnabled = false)
                    warnings.add("Root access unavailable on this device; root backlight off was left disabled")
                } else {
                    targetSnapshot = targetSnapshot.copy(
                        detectedSysfsPath = probe.detectedPath,
                        maxBrightness = probe.maxBrightness
                    )
                }
            }

            SettingsApiCodec.writeSnapshotToDevice(appContext, targetSnapshot, settingsPatch.newWebPin)
            settingsRestored = true
        }

        var alarmsImported = 0
        val importedAlarms = parsed.alarms
        if (importedAlarms != null) {
            val repo = AlarmRepository(appContext)
            if (resolvedMode == PlinthConfigCodec.IMPORT_MODE_REPLACE) {
                for (existing in repo.getAll()) {
                    AlarmScheduler.cancelAlarm(appContext, existing.id)
                }
                val saved = repo.replaceAll(importedAlarms)
                alarmsImported = saved.size
            } else {
                val added = repo.mergeAll(importedAlarms)
                alarmsImported = added.size
            }
            AlarmScheduler.rescheduleAll(appContext)
        } else if (settingsRestored) {
            AlarmScheduler.rescheduleAll(appContext)
        }

        var oauthRestored = false
        var sessionRestored = false
        var calendarsRestored = 0
        var accountEmail = ""

        val calBackup = parsed.calendarSession
        if (calBackup != null) {
            val auth = GoogleAuthManager(appContext)
            if (calBackup.hasOAuthCredentials() || calBackup.hasSessionToken() || calBackup.accountEmail.isNotBlank()) {
                auth.importSessionData(
                    data = GoogleAuthSessionData(
                        oauthClientId = calBackup.oauthClientId,
                        oauthClientSecret = calBackup.oauthClientSecret,
                        refreshToken = calBackup.refreshToken,
                        accessToken = calBackup.accessToken,
                        accessTokenExpiresAtMillis = calBackup.accessTokenExpiresAtMillis,
                        accountEmail = calBackup.accountEmail
                    ),
                    replaceTokens = calBackup.hasSessionToken() || calBackup.accountEmail.isNotBlank()
                )
                oauthRestored = calBackup.hasOAuthCredentials()
                sessionRestored = calBackup.hasOAuthCredentials() && calBackup.hasSessionToken()
                accountEmail = calBackup.accountEmail
            }
            if (calBackup.calendars.isNotEmpty()) {
                val calRepo = CalendarRepository(appContext)
                val existing = calRepo.loadSnapshot()
                if (resolvedMode == PlinthConfigCodec.IMPORT_MODE_REPLACE || existing.calendars.isEmpty()) {
                    val preservedItems = if (existing.calendars.isNotEmpty()) existing.items else emptyList()
                    calRepo.saveSnapshot(
                        CalendarCacheSnapshot(
                            calendars = calBackup.calendars,
                            items = preservedItems,
                            lastSyncMillis = existing.lastSyncMillis,
                            lastSyncStatus = existing.lastSyncStatus
                        )
                    )
                    calendarsRestored = calBackup.calendars.size
                }
            }
        }

        CalendarSyncScheduler.scheduleOrCancel(appContext)
        if (sessionRestored && triggerCalendarSync) {
            GoogleSyncClient(appContext).syncNowAsync()
        }

        appContext.sendBroadcast(Intent(SettingsApiCodec.ACTION_SETTINGS_CHANGED).setPackage(appContext.packageName))
        if (importedAlarms != null || settingsRestored) {
            appContext.sendBroadcast(Intent(AlarmWebServer.ACTION_ALARMS_CHANGED).setPackage(appContext.packageName))
        }
        if (calBackup != null) {
            appContext.sendBroadcast(Intent(GoogleSyncClient.ACTION_CALENDAR_UPDATED).setPackage(appContext.packageName))
        }
        if (webServerConfigChanged) {
            Handler(Looper.getMainLooper()).postDelayed(
                { AlarmWebServerService.restartIfEnabled(appContext) },
                250L
            )
        }

        return Result.success(
            PlinthConfigImportSummary(
                settingsRestored = settingsRestored,
                alarmsImported = alarmsImported,
                alarmMode = resolvedMode,
                calendarOAuthRestored = oauthRestored,
                calendarSessionRestored = sessionRestored,
                calendarsRestored = calendarsRestored,
                accountEmail = accountEmail,
                accentChanged = accentChanged,
                webServerConfigChanged = webServerConfigChanged,
                warnings = warnings
            )
        )
    }

    private fun probeRootBlocking(context: Context): BacklightProbeResult? {
        val latch = CountDownLatch(1)
        var probeResult: BacklightProbeResult? = null
        BacklightController.probeBacklightAsync(context, forceRetry = true) { res ->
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
}
