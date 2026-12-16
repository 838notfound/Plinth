package com.plinth.clock.alarm

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.plinth.clock.R
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class AlarmSoundOption(
    val uri: String?,
    val title: String,
    val category: String,
    val sizeBytes: Long = 0L,
    val relativePath: String = ""
)

data class AvailableSoundsResult(
    val allFilesGranted: Boolean,
    val soundsFolder: String,
    val systemDefaults: List<AlarmSoundOption>,
    val systemTones: List<AlarmSoundOption>,
    val uploadedFiles: List<AlarmSoundOption>,
    val storageFiles: List<AlarmSoundOption>
)

object StorageAudioHelper {

    const val MAX_UPLOAD_BYTES = 15 * 1024 * 1024
    private const val MAX_STORAGE_SCAN_FILES = 300
    private const val MAX_SCAN_DEPTH = 5

    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "ogg", "wav", "m4a", "aac", "flac", "opus", "mid", "midi", "amr", "3gp"
    )

    fun hasStoragePermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            readOk && writeOk
        }
    }

    fun buildAllFilesAccessIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        }
    }

    fun buildFallbackAllFilesAccessIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        } else {
            Intent(Settings.ACTION_SETTINGS)
        }
    }

    fun getAlarmSoundsDirectory(context: Context): File {
        if (hasStoragePermission(context)) {
            @Suppress("DEPRECATION")
            val sharedRoot = Environment.getExternalStorageDirectory()
            if (sharedRoot != null) {
                val candidate = File(sharedRoot, "Plinth/Alarms")
                if ((candidate.exists() && candidate.isDirectory && candidate.canWrite()) ||
                    candidate.mkdirs()
                ) {
                    return candidate
                }
            }
        }
        val fallbackBase = context.getExternalFilesDir(Environment.DIRECTORY_ALARMS)
            ?: File(context.filesDir, "alarm_sounds")
        if (!fallbackBase.exists()) {
            fallbackBase.mkdirs()
        }
        return fallbackBase
    }

    fun resolveSoundTitle(context: Context, uriStr: String?): String {
        if (uriStr == null) return context.getString(R.string.alarm_sound_default)
        if (uriStr.isEmpty()) return context.getString(R.string.alarm_sound_silent)

        if (uriStr.startsWith("file://") || uriStr.startsWith("/")) {
            val path = if (uriStr.startsWith("file://")) Uri.parse(uriStr).path else uriStr
            val name = path?.let { File(it).name }?.takeIf { it.isNotBlank() }
            if (name != null) return name
        }

        return try {
            val uri = Uri.parse(uriStr)
            val ringtone = RingtoneManager.getRingtone(context, uri)
            val rtTitle = ringtone?.getTitle(context)?.takeIf { it.isNotBlank() }
            if (rtTitle != null) return rtTitle

            queryDisplayName(context, uri) ?: uri.lastPathSegment?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.alarm_sound_default)
        } catch (_: Exception) {
            context.getString(R.string.alarm_sound_default)
        }
    }

    fun listAvailableSounds(context: Context): AvailableSoundsResult {
        val defaults = listOf(
            AlarmSoundOption(
                uri = null,
                title = context.getString(R.string.alarm_sound_default),
                category = "default"
            ),
            AlarmSoundOption(
                uri = "",
                title = context.getString(R.string.alarm_sound_silent),
                category = "silent"
            )
        )

        val systemTones = ArrayList<AlarmSoundOption>()
        try {
            val rm = RingtoneManager(context).apply { setType(RingtoneManager.TYPE_ALARM) }
            rm.cursor?.use { cursor ->
                while (cursor.moveToNext()) {
                    val pos = cursor.position
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX)?.trim().orEmpty()
                    val uri = rm.getRingtoneUri(pos)?.toString() ?: continue
                    if (title.isNotEmpty()) {
                        systemTones.add(
                            AlarmSoundOption(
                                uri = uri,
                                title = title,
                                category = "system"
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }

        val soundsDir = getAlarmSoundsDirectory(context)
        val uploadedList = ArrayList<AlarmSoundOption>()
        val seenCanonicalPaths = HashSet<String>()

        if (soundsDir.exists() && soundsDir.isDirectory) {
            val files = soundsDir.listFiles()?.sortedBy { it.name.lowercase(Locale.US) }.orEmpty()
            for (f in files) {
                if (!f.isFile || !isAudioFile(f.name)) continue
                val canonical = safeCanonicalPath(f)
                seenCanonicalPaths.add(canonical)
                uploadedList.add(
                    AlarmSoundOption(
                        uri = Uri.fromFile(f).toString(),
                        title = f.name,
                        category = "uploaded",
                        sizeBytes = f.length(),
                        relativePath = "Plinth/Alarms/${f.name}"
                    )
                )
            }
        }

        val storageFiles = ArrayList<AlarmSoundOption>()
        val permissionGranted = hasStoragePermission(context)
        if (permissionGranted) {
            @Suppress("DEPRECATION")
            val extRoot = Environment.getExternalStorageDirectory()
            if (extRoot != null && extRoot.exists() && extRoot.isDirectory) {
                scanDirectoryForAudio(
                    root = extRoot,
                    dir = extRoot,
                    depth = 0,
                    seenPaths = seenCanonicalPaths,
                    out = storageFiles
                )
            }
            storageFiles.sortBy { it.title.lowercase(Locale.US) }
        }

        return AvailableSoundsResult(
            allFilesGranted = permissionGranted,
            soundsFolder = soundsDir.absolutePath,
            systemDefaults = defaults,
            systemTones = systemTones,
            uploadedFiles = uploadedList,
            storageFiles = storageFiles
        )
    }

    fun saveUploadedAudio(
        context: Context,
        rawFileName: String,
        bytes: ByteArray
    ): Result<AlarmSoundOption> {
        if (bytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Uploaded audio file is empty"))
        }
        if (bytes.size > MAX_UPLOAD_BYTES) {
            return Result.failure(IllegalArgumentException("Audio file exceeds 15 MB limit"))
        }

        val sanitized = sanitizeAudioFileName(rawFileName)
        val ext = sanitized.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext !in AUDIO_EXTENSIONS) {
            return Result.failure(
                IllegalArgumentException("Unsupported audio format: .$ext")
            )
        }

        val dir = getAlarmSoundsDirectory(context)
        if (!dir.exists() && !dir.mkdirs()) {
            return Result.failure(IllegalStateException("Could not create folder ${dir.absolutePath}"))
        }

        val targetFile = resolveUniqueTargetFile(dir, sanitized)
        return try {
            FileOutputStream(targetFile).use { out ->
                out.write(bytes)
                out.flush()
            }
            try {
                MediaScannerConnection.scanFile(
                    context.applicationContext,
                    arrayOf(targetFile.absolutePath),
                    null,
                    null
                )
            } catch (_: Exception) {
            }
            Result.success(
                AlarmSoundOption(
                    uri = Uri.fromFile(targetFile).toString(),
                    title = targetFile.name,
                    category = "uploaded",
                    sizeBytes = targetFile.length(),
                    relativePath = "Plinth/Alarms/${targetFile.name}"
                )
            )
        } catch (e: Exception) {
            Result.failure(IllegalStateException("Failed saving audio file: ${e.message}"))
        }
    }

    fun saveUploadedFromUri(context: Context, sourceUri: Uri): Result<AlarmSoundOption> {
        val rawName = queryDisplayName(context, sourceUri)
            ?: sourceUri.lastPathSegment
            ?: "custom_alarm.mp3"
        val bytes = try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_UPLOAD_BYTES) {
                        return Result.failure(IllegalArgumentException("Selected audio exceeds 15 MB limit"))
                    }
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            } ?: return Result.failure(IllegalStateException("Unable to open selected audio file"))
        } catch (e: Exception) {
            return Result.failure(IllegalStateException("Failed reading file: ${e.message}"))
        }
        return saveUploadedAudio(context, rawName, bytes)
    }

    fun deleteUploadedSound(context: Context, uriOrName: String): Result<String> {
        val clean = uriOrName.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Missing sound file name or URI"))
        }
        val dir = getAlarmSoundsDirectory(context)
        val dirCanonical = safeCanonicalPath(dir)

        val candidate = if (clean.startsWith("file://") || clean.startsWith("/")) {
            val rawPath = if (clean.startsWith("file://")) Uri.parse(clean).path.orEmpty() else clean
            File(rawPath)
        } else {
            File(dir, File(clean).name)
        }

        val candidateCanonical = safeCanonicalPath(candidate)
        if (!candidateCanonical.startsWith("$dirCanonical${File.separator}")) {
            return Result.failure(IllegalArgumentException("Can only delete files inside Plinth alarm folder"))
        }
        if (!candidate.exists() || !candidate.isFile) {
            return Result.failure(IllegalArgumentException("File not found"))
        }
        return if (candidate.delete()) {
            Result.success(candidate.name)
        } else {
            Result.failure(IllegalStateException("Could not delete ${candidate.name}"))
        }
    }

    internal fun sanitizeAudioFileName(rawName: String): String {
        val baseOnly = File(rawName.trim().ifBlank { "alarm_sound.mp3" }).name
        val cleaned = baseOnly
            .replace(Regex("[^A-Za-z0-9._\\- ()]"), "_")
            .trim()
            .trimStart('.')
            .ifBlank { "alarm_sound.mp3" }
        return if (cleaned.contains('.')) cleaned else "$cleaned.mp3"
    }

    private fun resolveUniqueTargetFile(dir: File, sanitizedName: String): File {
        val initial = File(dir, sanitizedName)
        if (!initial.exists()) return initial
        val dot = sanitizedName.lastIndexOf('.')
        val stem = if (dot > 0) sanitizedName.substring(0, dot) else sanitizedName
        val ext = if (dot > 0) sanitizedName.substring(dot) else ""
        for (i in 1..999) {
            val candidate = File(dir, "${stem}_$i$ext")
            if (!candidate.exists()) return candidate
        }
        return File(dir, "${stem}_${System.currentTimeMillis()}$ext")
    }

    private fun scanDirectoryForAudio(
        root: File,
        dir: File,
        depth: Int,
        seenPaths: MutableSet<String>,
        out: MutableList<AlarmSoundOption>
    ) {
        if (depth > MAX_SCAN_DEPTH || out.size >= MAX_STORAGE_SCAN_FILES) return
        val children = try {
            dir.listFiles()
        } catch (_: SecurityException) {
            null
        } ?: return

        val rootPath = root.absolutePath.trimEnd(File.separatorChar)
        for (child in children) {
            if (out.size >= MAX_STORAGE_SCAN_FILES) break
            val name = child.name
            if (name.startsWith(".")) continue
            if (child.isDirectory) {
                if (depth == 0 && name.equals("Android", ignoreCase = true)) continue
                scanDirectoryForAudio(root, child, depth + 1, seenPaths, out)
            } else if (child.isFile && isAudioFile(name)) {
                val canonical = safeCanonicalPath(child)
                if (seenPaths.add(canonical)) {
                    val rel = child.absolutePath.removePrefix(rootPath).trimStart(File.separatorChar)
                    out.add(
                        AlarmSoundOption(
                            uri = Uri.fromFile(child).toString(),
                            title = name,
                            category = "storage",
                            sizeBytes = child.length(),
                            relativePath = rel
                        )
                    )
                }
            }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun isAudioFile(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in AUDIO_EXTENSIONS
    }

    private fun safeCanonicalPath(file: File): String {
        return try {
            file.canonicalPath
        } catch (_: Exception) {
            file.absolutePath
        }
    }
}
