package com.plinth.clock.timer

import android.content.Context
import android.os.Environment
import com.plinth.clock.alarm.StorageAudioHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persists completed, skipped, and cancelled timer / Pomodoro sessions as JSON.
 * Supports exporting standalone timestamped JSON files to Plinth/Exports (or app files fallback)
 * as well as streaming JSON directly via HTTP API or SAF CreateDocument.
 */
object TimerSessionLogger {

    private const val SESSIONS_FILE_NAME = "timer_sessions.json"
    private const val MAX_RECORDS = 5000
    private val fileLock = Any()

    fun getPrimaryLogFile(context: Context): File =
        File(context.applicationContext.filesDir, SESSIONS_FILE_NAME)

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

    fun appendRecord(context: Context, record: TimerSessionRecord) {
        synchronized(fileLock) {
            val file = getPrimaryLogFile(context)
            val records = loadRecordsLocked(file).toMutableList()
            records.add(record)
            val trimmed = if (records.size > MAX_RECORDS) {
                records.takeLast(MAX_RECORDS)
            } else {
                records
            }
            writeRecordsLocked(file, trimmed)
        }
    }

    fun loadAllRecords(context: Context): List<TimerSessionRecord> {
        synchronized(fileLock) {
            return loadRecordsLocked(getPrimaryLogFile(context))
        }
    }

    fun getRecordCount(context: Context): Int = synchronized(fileLock) {
        loadRecordsLocked(getPrimaryLogFile(context)).size
    }

    fun clearAllRecords(context: Context) {
        synchronized(fileLock) {
            writeRecordsLocked(getPrimaryLogFile(context), emptyList())
        }
    }

    fun buildExportJsonString(context: Context, exportedAtMs: Long = System.currentTimeMillis()): String {
        val records = loadAllRecords(context)
        val root = JSONObject().apply {
            put("app", "Plinth")
            put("schemaVersion", 1)
            put("exportedAtMillis", exportedAtMs)
            put("count", records.size)
            put("sessions", recordsToJsonArray(records))
        }
        return root.toString(2)
    }

    fun exportToDeviceFile(context: Context): Result<File> {
        return try {
            val dir = getExportsDirectory(context)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "plinth-sessions-$stamp.json")
            outFile.writeText(buildExportJsonString(context), Charsets.UTF_8)
            Result.success(outFile)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun recordsToJsonArray(records: List<TimerSessionRecord>): JSONArray {
        val arr = JSONArray()
        for (r in records) {
            arr.put(
                JSONObject().apply {
                    put("id", r.id)
                    put("kind", r.kind)
                    put("phase", r.phase)
                    put("label", r.label)
                    put("plannedDurationSeconds", r.plannedDurationSeconds)
                    put("actualDurationSeconds", r.actualDurationSeconds)
                    put("startedAtMillis", r.startedAtMillis)
                    put("endedAtMillis", r.endedAtMillis)
                    put("outcome", r.outcome)
                    put("scheduleId", r.scheduleId)
                    put("segmentIndex", r.segmentIndex)
                    put("totalSegments", r.totalSegments)
                }
            )
        }
        return arr
    }

    private fun loadRecordsLocked(file: File): List<TimerSessionRecord> {
        if (!file.exists()) return emptyList()
        return try {
            val raw = file.readText(Charsets.UTF_8)
            if (raw.isBlank()) return emptyList()
            val arr = if (raw.trimStart().startsWith("{")) {
                JSONObject(raw).optJSONArray("sessions") ?: JSONArray()
            } else {
                JSONArray(raw)
            }
            val list = ArrayList<TimerSessionRecord>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                list.add(
                    TimerSessionRecord(
                        id = obj.optString("id", ""),
                        kind = obj.optString("kind", "standard"),
                        phase = obj.optString("phase", "timer"),
                        label = obj.optString("label", ""),
                        plannedDurationSeconds = obj.optInt("plannedDurationSeconds", 0),
                        actualDurationSeconds = obj.optInt("actualDurationSeconds", 0),
                        startedAtMillis = obj.optLong("startedAtMillis", 0L),
                        endedAtMillis = obj.optLong("endedAtMillis", 0L),
                        outcome = obj.optString("outcome", "completed"),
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

    private fun writeRecordsLocked(file: File, records: List<TimerSessionRecord>) {
        val wrapper = JSONObject().apply {
            put("app", "Plinth")
            put("schemaVersion", 1)
            put("updatedAtMillis", System.currentTimeMillis())
            put("count", records.size)
            put("sessions", recordsToJsonArray(records))
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(wrapper.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.writeText(wrapper.toString(2), Charsets.UTF_8)
            tmp.delete()
        }
    }
}
