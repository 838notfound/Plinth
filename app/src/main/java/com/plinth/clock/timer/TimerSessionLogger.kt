package com.plinth.clock.timer

import android.content.Context
import android.os.Environment
import com.plinth.clock.alarm.StorageAudioHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persists every timer and Pomodoro session into a single unified JSON file
 * (`plinth-timer-sessions.json`), including pause intervals, pause counts/durations,
 * and skip details (whether skipped and how many active seconds elapsed before skipping).
 *
 * Updates both the app-private store and the user-accessible Plinth/Exports copy in place
 * so multiple timestamped files are never created.
 */
object TimerSessionLogger {

    const val UNIFIED_EXPORT_FILENAME = "plinth-timer-sessions.json"
    private const val LEGACY_FILENAME = "timer_sessions.json"
    private const val MAX_RECORDS = 5000
    private val fileLock = Any()

    fun getPrimaryLogFile(context: Context): File =
        File(context.applicationContext.filesDir, UNIFIED_EXPORT_FILENAME)

    fun getExportsDirectory(context: Context): File {
        if (StorageAudioHelper.hasStoragePermission(context)) {
            @Suppress("DEPRECATION")
            val root = Environment.getExternalStorageDirectory()
            if (root != null) {
                val dir = File(root, "Plinth/Exports")
                if ((dir.exists() && dir.isDirectory && dir.canWrite()) || dir.mkdirs()) {
                    return dir
                }
            }
        }
        val fallback = File(context.applicationContext.getExternalFilesDir(null) ?: context.filesDir, "exports")
        if (!fallback.exists()) {
            fallback.mkdirs()
        }
        return fallback
    }

    fun getUnifiedExportFile(context: Context): File =
        File(getExportsDirectory(context), UNIFIED_EXPORT_FILENAME)

    fun appendRecord(context: Context, record: TimerSessionRecord) {
        synchronized(fileLock) {
            val primary = getPrimaryLogFile(context)
            val records = loadRecordsLocked(context, primary).toMutableList()
            records.add(record)
            val trimmed = if (records.size > MAX_RECORDS) {
                records.takeLast(MAX_RECORDS)
            } else {
                records
            }
            val json = buildWrapperJsonString(trimmed, System.currentTimeMillis())
            writeAtomicLocked(primary, json)
            mirrorToExportLocked(context, json)
        }
    }

    fun loadAllRecords(context: Context): List<TimerSessionRecord> {
        synchronized(fileLock) {
            return loadRecordsLocked(context, getPrimaryLogFile(context))
        }
    }

    fun getRecordCount(context: Context): Int = synchronized(fileLock) {
        loadRecordsLocked(context, getPrimaryLogFile(context)).size
    }

    fun clearAllRecords(context: Context) {
        synchronized(fileLock) {
            val json = buildWrapperJsonString(emptyList(), System.currentTimeMillis())
            writeAtomicLocked(getPrimaryLogFile(context), json)
            mirrorToExportLocked(context, json)
        }
    }

    fun buildExportJsonString(context: Context, exportedAtMs: Long = System.currentTimeMillis()): String {
        val records = loadAllRecords(context)
        return buildWrapperJsonString(records, exportedAtMs)
    }

    /**
     * Synchronizes and returns the single unified export JSON file (updating it in place).
     */
    fun exportToDeviceFile(context: Context): Result<File> {
        return synchronized(fileLock) {
            try {
                val records = loadRecordsLocked(context, getPrimaryLogFile(context))
                val json = buildWrapperJsonString(records, System.currentTimeMillis())
                writeAtomicLocked(getPrimaryLogFile(context), json)
                val outFile = getUnifiedExportFile(context)
                writeAtomicLocked(outFile, json)
                Result.success(outFile)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    internal fun buildWrapperJsonString(records: List<TimerSessionRecord>, updatedAtMs: Long): String {
        val root = JSONObject().apply {
            put("app", "Plinth")
            put("schemaVersion", 2)
            put("updatedAtMillis", updatedAtMs)
            put("count", records.size)
            put("sessions", recordsToJsonArray(records))
        }
        return root.toString(2)
    }

    fun recordsToJsonArray(records: List<TimerSessionRecord>): JSONArray {
        val arr = JSONArray()
        for (r in records) {
            val pausesArr = JSONArray()
            for (p in r.pauses) {
                pausesArr.put(
                    JSONObject().apply {
                        put("pausedAtMillis", p.pausedAtMillis)
                        put("resumedAtMillis", p.resumedAtMillis ?: JSONObject.NULL)
                        put("durationSeconds", p.durationSeconds)
                    }
                )
            }
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("kind", r.kind)
                    put("phase", r.phase)
                    put("label", r.label)
                    put("plannedDurationSeconds", r.plannedDurationSeconds)
                    put("actualDurationSeconds", r.actualDurationSeconds)
                    put("elapsedWallSeconds", r.elapsedWallSeconds)
                    put("startedAtMillis", r.startedAtMillis)
                    put("endedAtMillis", r.endedAtMillis)
                    put("outcome", r.outcome)
                    put("skipped", r.skipped)
                    put("skippedAtSeconds", r.skippedAtSeconds ?: JSONObject.NULL)
                    put("remainingSecondsAtEnd", r.remainingSecondsAtEnd)
                    put("pauseCount", r.pauseCount)
                    put("totalPausedSeconds", r.totalPausedSeconds)
                    put("pauses", pausesArr)
                    put("scheduleId", r.scheduleId)
                    put("segmentIndex", r.segmentIndex)
                    put("totalSegments", r.totalSegments)
                }
            )
        }
        return arr
    }

    private fun mirrorToExportLocked(context: Context, json: String) {
        try {
            val outFile = getUnifiedExportFile(context)
            writeAtomicLocked(outFile, json)
        } catch (_: Exception) {
            // App-private primary file remains intact even if shared storage is temporarily unavailable.
        }
    }

    private fun loadRecordsLocked(context: Context, primaryFile: File): List<TimerSessionRecord> {
        val sourceFile = when {
            primaryFile.exists() -> primaryFile
            else -> {
                val legacy = File(context.applicationContext.filesDir, LEGACY_FILENAME)
                if (legacy.exists()) legacy else return emptyList()
            }
        }
        return try {
            val raw = sourceFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = if (raw.trimStart().startsWith("{")) {
                JSONObject(raw).optJSONArray("sessions") ?: JSONArray()
            } else {
                JSONArray(raw)
            }
            val list = ArrayList<TimerSessionRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val outcome = obj.optString("outcome", "completed")
                val planned = obj.optInt("plannedDurationSeconds", 0)
                val actual = obj.optInt("actualDurationSeconds", 0)
                val skipped = if (obj.has("skipped")) obj.optBoolean("skipped") else outcome == "skipped"
                val skippedAt = when {
                    obj.has("skippedAtSeconds") && !obj.isNull("skippedAtSeconds") -> obj.optInt("skippedAtSeconds")
                    skipped -> actual
                    else -> null
                }
                val pauses = ArrayList<PauseInterval>()
                val pausesArr = obj.optJSONArray("pauses")
                if (pausesArr != null) {
                    for (j in 0 until pausesArr.length()) {
                        val pObj = pausesArr.optJSONObject(j) ?: continue
                        val resumed = if (pObj.has("resumedAtMillis") && !pObj.isNull("resumedAtMillis")) {
                            pObj.optLong("resumedAtMillis")
                        } else {
                            null
                        }
                        pauses.add(
                            PauseInterval(
                                pausedAtMillis = pObj.optLong("pausedAtMillis", 0L),
                                resumedAtMillis = resumed,
                                durationSeconds = pObj.optInt("durationSeconds", 0)
                            )
                        )
                    }
                }
                val totalPaused = if (obj.has("totalPausedSeconds")) {
                    obj.optInt("totalPausedSeconds", 0)
                } else {
                    pauses.sumOf { it.durationSeconds }
                }
                val pauseCount = if (obj.has("pauseCount")) {
                    obj.optInt("pauseCount", pauses.size)
                } else {
                    pauses.size
                }
                val remainingEnd = if (obj.has("remainingSecondsAtEnd")) {
                    obj.optInt("remainingSecondsAtEnd", 0)
                } else if (outcome == "completed") {
                    0
                } else {
                    (planned - actual).coerceAtLeast(0)
                }
                val elapsedWall = if (obj.has("elapsedWallSeconds")) {
                    obj.optInt("elapsedWallSeconds", actual + totalPaused)
                } else {
                    actual + totalPaused
                }
                list.add(
                    TimerSessionRecord(
                        id = obj.optString("id", ""),
                        kind = obj.optString("kind", "standard"),
                        phase = obj.optString("phase", "timer"),
                        label = obj.optString("label", ""),
                        plannedDurationSeconds = planned,
                        actualDurationSeconds = actual,
                        elapsedWallSeconds = elapsedWall,
                        startedAtMillis = obj.optLong("startedAtMillis", 0L),
                        endedAtMillis = obj.optLong("endedAtMillis", 0L),
                        outcome = outcome,
                        skipped = skipped,
                        skippedAtSeconds = skippedAt,
                        remainingSecondsAtEnd = remainingEnd,
                        pauseCount = pauseCount,
                        totalPausedSeconds = totalPaused,
                        pauses = pauses,
                        scheduleId = obj.optString("scheduleId", ""),
                        segmentIndex = obj.optInt("segmentIndex", 0),
                        totalSegments = obj.optInt("totalSegments", 1)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeAtomicLocked(file: File, json: String) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${file.name}.tmp")
        tmp.writeText(json, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(json, Charsets.UTF_8)
            tmp.delete()
        }
    }
}
