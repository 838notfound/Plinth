package com.plinth.clock.ambient

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.plinth.clock.prefs.PlinthPrefs
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class SuCommandResult(
    val success: Boolean,
    val output: String,
    val timedOut: Boolean = false
)

data class BacklightProbeResult(
    val rootAvailable: Boolean,
    val detectedPath: String?,
    val maxBrightness: Int,
    val currentBrightness: Int?
)

/**
 * Controls LCD hardware backlight via a single persistent interactive `su` shell session.
 * Reusing one long-lived `su` process avoids repeated root-manager toast popups
 * ("granted superuser rights") on every blackout, proximity wake, or restore transition.
 */
object BacklightController {

    private const val SU_TIMEOUT_MS = 2000L
    private const val ROOT_RETRY_COOLDOWN_MS = 5000L
    private const val DEFAULT_MAX_BRIGHTNESS = 255
    private const val SAFE_MIN_RESTORE_RATIO = 0.25f

    private val suExecutor by lazy { Executors.newSingleThreadExecutor() }
    private val readerExecutor by lazy { Executors.newSingleThreadExecutor() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val commandSeq = AtomicLong(0L)

    // Persistent `su` process state — accessed exclusively on suExecutor.
    private var shellProcess: Process? = null
    private var shellWriter: BufferedWriter? = null
    private var shellReader: BufferedReader? = null
    private var lastRootFailureTimeMs: Long = 0L

    @Volatile
    private var isHardwareZero = false

    @Volatile
    private var cachedOriginalBrightness: Int? = null

    @Volatile
    private var activeSysfsPath: String? = null

    @Volatile
    private var activeMaxBrightness: Int = DEFAULT_MAX_BRIGHTNESS

    @Volatile
    private var activeTestRunnable: Runnable? = null

    fun isBacklightCurrentlyZero(): Boolean = isHardwareZero

    fun getCachedDetectedPath(): String? = activeSysfsPath

    fun getCachedMaxBrightness(): Int = activeMaxBrightness

    fun safeRestoreValue(cachedOriginal: Int?, maxBrightness: Int): Int {
        val validMax = maxBrightness.coerceAtLeast(1)
        if (cachedOriginal != null && cachedOriginal > 0) {
            return cachedOriginal.coerceIn(1, validMax)
        }
        return (validMax * SAFE_MIN_RESTORE_RATIO).roundToInt().coerceIn(1, validMax)
    }

    fun computeWakeBrightnessValue(wakePercent: Int, maxBrightness: Int): Int {
        val validMax = maxBrightness.coerceAtLeast(1)
        val clampedPct = wakePercent.coerceIn(1, 50)
        return ((validMax * clampedPct) / 100f).roundToInt().coerceIn(1, validMax)
    }

    internal fun parseSentinelLines(lines: List<String>, sentinelPrefix: String): SuCommandResult {
        val outputLines = ArrayList<String>(lines.size)
        var exitCode = -1
        for (line in lines) {
            if (line.startsWith(sentinelPrefix)) {
                exitCode = line.removePrefix(sentinelPrefix).trim().toIntOrNull() ?: -1
                break
            }
            outputLines.add(line)
        }
        return SuCommandResult(
            success = exitCode == 0,
            output = outputLines.joinToString("\n").trim()
        )
    }

    /**
     * Pre-opens and caches the single persistent root shell + sysfs path when root mode is enabled,
     * so subsequent blackout transitions execute with zero new `su` invocations.
     */
    fun warmUpIfEnabled(context: Context) {
        val appContext = context.applicationContext
        if (!PlinthPrefs.isRootBacklightEnabled(appContext)) return
        suExecutor.execute {
            probeSync(appContext, forceRetry = false)
        }
    }

    fun probeBacklightAsync(
        context: Context,
        forceRetry: Boolean = false,
        onResult: (BacklightProbeResult) -> Unit
    ) {
        val appContext = context.applicationContext
        suExecutor.execute {
            val result = probeSync(appContext, forceRetry = forceRetry)
            mainHandler.post { onResult(result) }
        }
    }

    fun closePersistentShellAsync() {
        suExecutor.execute {
            closeShellLocked()
            activeSysfsPath = null
        }
    }

    fun turnBacklightOff(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appContext = context.applicationContext
        suExecutor.execute {
            val probe = probeSync(appContext, forceRetry = false)
            if (!probe.rootAvailable || probe.detectedPath.isNullOrBlank()) {
                mainHandler.post { onComplete?.invoke(false) }
                return@execute
            }

            // Never overwrite a valid non-zero original brightness if already dimmed to 0.
            if (!isHardwareZero) {
                val readValue = probe.currentBrightness
                if (readValue != null && readValue > 0) {
                    cachedOriginalBrightness = readValue
                } else if (cachedOriginalBrightness == null || cachedOriginalBrightness!! <= 0) {
                    val lastStored = PlinthPrefs.getLastCachedBrightness(appContext)
                    cachedOriginalBrightness =
                        if (lastStored > 0) lastStored else safeRestoreValue(null, probe.maxBrightness)
                }
            }

            activeSysfsPath = probe.detectedPath
            activeMaxBrightness = probe.maxBrightness

            val written = writeBrightnessSync(probe.detectedPath, 0)
            if (written) {
                isHardwareZero = true
                PlinthPrefs.setBacklightForcedZero(appContext, true, cachedOriginalBrightness)
            }
            mainHandler.post { onComplete?.invoke(written) }
        }
    }

    fun setWakeBrightness(
        context: Context,
        wakePercent: Int,
        onComplete: ((Boolean) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        suExecutor.execute {
            val path = resolvePathSync(appContext, forceRetry = false)
            if (path == null) {
                mainHandler.post { onComplete?.invoke(false) }
                return@execute
            }
            val max = activeMaxBrightness.takeIf { activeSysfsPath == path && it > 0 }
                ?: readMaxBrightnessSync(path).also { activeMaxBrightness = it }
            activeSysfsPath = path

            val targetValue = computeWakeBrightnessValue(wakePercent, max)
            val written = writeBrightnessSync(path, targetValue)
            if (written) {
                isHardwareZero = false
            }
            mainHandler.post { onComplete?.invoke(written) }
        }
    }

    fun restoreOriginalBrightness(context: Context, onComplete: ((Boolean) -> Unit)? = null) {
        val appContext = context.applicationContext
        cancelPendingTestTimer()
        suExecutor.execute {
            val ok = restoreSync(appContext)
            mainHandler.post { onComplete?.invoke(ok) }
        }
    }

    /**
     * Mandatory failsafe invoked when an alarm fires or on startup if a previous session left
     * hardware backlight forced to zero.
     */
    fun forceRestoreOnAlarm(context: Context) {
        val appContext = context.applicationContext
        if (!PlinthPrefs.isRootBacklightEnabled(appContext) &&
            !isHardwareZero &&
            !PlinthPrefs.isBacklightForcedZero(appContext)
        ) {
            return
        }
        cancelPendingTestTimer()
        suExecutor.execute {
            restoreSync(appContext)
        }
    }

    fun restoreIfStuckZeroOnStartup(context: Context) {
        val appContext = context.applicationContext
        if (!PlinthPrefs.isBacklightForcedZero(appContext)) return
        suExecutor.execute {
            restoreSync(appContext)
        }
    }

    /**
     * Safely writes 0 to the backlight sysfs node for 3 seconds, then guarantees restoration.
     */
    fun runThreeSecondTest(
        context: Context,
        onFinished: (Boolean, String?) -> Unit
    ) {
        val appContext = context.applicationContext
        cancelPendingTestTimer()
        suExecutor.execute {
            val probe = probeSync(appContext, forceRetry = true)
            if (!probe.rootAvailable) {
                mainHandler.post { onFinished(false, "Root (su) access unavailable") }
                return@execute
            }
            val path = probe.detectedPath
            if (path.isNullOrBlank()) {
                mainHandler.post { onFinished(false, "No writable backlight sysfs node found") }
                return@execute
            }

            val restoreTarget = safeRestoreValue(probe.currentBrightness, probe.maxBrightness)
            cachedOriginalBrightness = restoreTarget
            activeSysfsPath = path
            activeMaxBrightness = probe.maxBrightness

            val offOk = writeBrightnessSync(path, 0)
            if (!offOk) {
                mainHandler.post { onFinished(false, "Failed writing 0 to $path") }
                return@execute
            }
            isHardwareZero = true
            PlinthPrefs.setBacklightForcedZero(appContext, true, restoreTarget)

            mainHandler.post {
                val restoreTask = Runnable {
                    activeTestRunnable = null
                    suExecutor.execute {
                        val restored = writeBrightnessSync(path, restoreTarget)
                        isHardwareZero = false
                        PlinthPrefs.setBacklightForcedZero(appContext, false)
                        cachedOriginalBrightness = null
                        mainHandler.post { onFinished(restored, path) }
                    }
                }
                activeTestRunnable = restoreTask
                mainHandler.postDelayed(restoreTask, 3000L)
            }
        }
    }

    fun cancelPendingTestTimer() {
        activeTestRunnable?.let { mainHandler.removeCallbacks(it) }
        activeTestRunnable = null
    }

    private fun restoreSync(appContext: Context): Boolean {
        val path = resolvePathSync(appContext, forceRetry = false) ?: return false
        val max = activeMaxBrightness.takeIf { activeSysfsPath == path && it > 0 }
            ?: readMaxBrightnessSync(path).also { activeMaxBrightness = it }
        val cached = cachedOriginalBrightness
            ?: PlinthPrefs.getLastCachedBrightness(appContext).takeIf { it > 0 }
        val restoreVal = safeRestoreValue(cached, max)
        val ok = writeBrightnessSync(path, restoreVal)
        isHardwareZero = false
        cachedOriginalBrightness = null
        PlinthPrefs.setBacklightForcedZero(appContext, false)
        return ok
    }

    /**
     * Resolves root status, sysfs node, max_brightness, and current brightness in minimal
     * shell roundtrips using the single persistent `su` process.
     */
    private fun probeSync(appContext: Context, forceRetry: Boolean): BacklightProbeResult {
        if (!ensureShellOpenLocked(forceRetry)) {
            return BacklightProbeResult(
                rootAvailable = false,
                detectedPath = null,
                maxBrightness = DEFAULT_MAX_BRIGHTNESS,
                currentBrightness = null
            )
        }

        val manualOverride = PlinthPrefs.getRootSysfsPath(appContext)
        val cached = activeSysfsPath

        val probeScript = when {
            manualOverride.isNotBlank() -> {
                val qPath = shellQuote(manualOverride)
                val qMax = shellQuote("${File(manualOverride).parent ?: ""}/max_brightness")
                """
                if [ -e $qPath ] && [ -w $qPath ]; then
                  echo "PATH:$manualOverride"
                  if [ -r $qMax ]; then echo "MAX:$(cat $qMax 2>/dev/null)"; fi
                  echo "CUR:$(cat $qPath 2>/dev/null)"
                fi
                """.trimIndent()
            }
            !cached.isNullOrBlank() -> {
                val qPath = shellQuote(cached)
                val qMax = shellQuote("${File(cached).parent ?: ""}/max_brightness")
                """
                if [ -e $qPath ] && [ -w $qPath ]; then
                  echo "PATH:$cached"
                  if [ -r $qMax ]; then echo "MAX:$(cat $qMax 2>/dev/null)"; fi
                  echo "CUR:$(cat $qPath 2>/dev/null)"
                fi
                """.trimIndent()
            }
            else -> {
                """
                for p in /sys/class/leds/lcd-backlight/brightness /sys/class/backlight/*/brightness /sys/class/leds/*backlight*/brightness; do
                  if [ -e "${'$'}p" ] && [ -w "${'$'}p" ]; then
                    echo "PATH:${'$'}p"
                    d="${'$'}{p%/*}"
                    if [ -r "${'$'}d/max_brightness" ]; then echo "MAX:${'$'}(cat "${'$'}d/max_brightness" 2>/dev/null)"; fi
                    echo "CUR:${'$'}(cat "${'$'}p" 2>/dev/null)"
                    break
                  fi
                done
                """.trimIndent()
            }
        }

        val res = runInPersistentShellLocked(probeScript, forceRetry = forceRetry)
        var foundPath: String? = null
        var maxVal = DEFAULT_MAX_BRIGHTNESS
        var curVal: Int? = null

        for (line in res.output.lineSequence()) {
            when {
                line.startsWith("PATH:") -> foundPath = line.removePrefix("PATH:").trim().ifBlank { null }
                line.startsWith("MAX:") -> {
                    val parsed = line.removePrefix("MAX:").trim().toIntOrNull()
                    if (parsed != null && parsed > 0) maxVal = parsed
                }
                line.startsWith("CUR:") -> curVal = line.removePrefix("CUR:").trim().toIntOrNull()
            }
        }

        if (foundPath != null) {
            activeSysfsPath = foundPath
            activeMaxBrightness = maxVal
        } else if (manualOverride.isBlank()) {
            activeSysfsPath = null
        }

        return BacklightProbeResult(
            rootAvailable = true,
            detectedPath = foundPath,
            maxBrightness = maxVal,
            currentBrightness = curVal
        )
    }

    private fun resolvePathSync(appContext: Context, forceRetry: Boolean): String? {
        val manualOverride = PlinthPrefs.getRootSysfsPath(appContext)
        if (manualOverride.isBlank() && !activeSysfsPath.isNullOrBlank()) {
            if (ensureShellOpenLocked(forceRetry)) {
                return activeSysfsPath
            }
            return null
        }
        return probeSync(appContext, forceRetry).detectedPath
    }

    private fun readMaxBrightnessSync(brightnessPath: String): Int {
        val parent = File(brightnessPath).parent ?: return DEFAULT_MAX_BRIGHTNESS
        val maxPath = "$parent/max_brightness"
        val res = runInPersistentShellLocked("cat ${shellQuote(maxPath)} 2>/dev/null", forceRetry = false)
        val parsed = res.output.trim().toIntOrNull()
        return if (res.success && parsed != null && parsed > 0) parsed else DEFAULT_MAX_BRIGHTNESS
    }

    private fun writeBrightnessSync(path: String, value: Int): Boolean {
        val clamped = value.coerceAtLeast(0)
        val res = runInPersistentShellLocked("echo $clamped > ${shellQuote(path)}", forceRetry = false)
        return res.success
    }

    private fun shellQuote(arg: String): String =
        "'" + arg.replace("'", "'\\''") + "'"

    private fun ensureShellOpenLocked(forceRetry: Boolean): Boolean {
        val currentProc = shellProcess
        if (currentProc != null && isProcessAliveCompat(currentProc) &&
            shellWriter != null && shellReader != null
        ) {
            return true
        }
        closeShellLocked()

        val now = System.currentTimeMillis()
        if (!forceRetry && lastRootFailureTimeMs > 0L && (now - lastRootFailureTimeMs) < ROOT_RETRY_COOLDOWN_MS) {
            return false
        }

        return try {
            val proc = ProcessBuilder("su")
                .redirectErrorStream(true)
                .start()
            val writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
            val reader = BufferedReader(InputStreamReader(proc.inputStream))

            shellProcess = proc
            shellWriter = writer
            shellReader = reader

            val verify = runCommandOnCurrentStreamsLocked("id", SU_TIMEOUT_MS)
            if (verify.success && verify.output.contains("uid=0")) {
                lastRootFailureTimeMs = 0L
                true
            } else {
                lastRootFailureTimeMs = System.currentTimeMillis()
                closeShellLocked()
                false
            }
        } catch (_: Exception) {
            lastRootFailureTimeMs = System.currentTimeMillis()
            closeShellLocked()
            false
        }
    }

    private fun runInPersistentShellLocked(
        command: String,
        forceRetry: Boolean,
        timeoutMs: Long = SU_TIMEOUT_MS
    ): SuCommandResult {
        if (!ensureShellOpenLocked(forceRetry)) {
            return SuCommandResult(success = false, output = "")
        }
        val first = runCommandOnCurrentStreamsLocked(command, timeoutMs)
        if (!first.timedOut && isShellStreamsHealthy()) {
            return first
        }
        // Shell died or timed out mid-command; attempt one clean reopen.
        closeShellLocked()
        if (!ensureShellOpenLocked(forceRetry = true)) {
            return first
        }
        return runCommandOnCurrentStreamsLocked(command, timeoutMs)
    }

    private fun runCommandOnCurrentStreamsLocked(command: String, timeoutMs: Long): SuCommandResult {
        val writer = shellWriter ?: return SuCommandResult(success = false, output = "")
        val reader = shellReader ?: return SuCommandResult(success = false, output = "")

        val seq = commandSeq.incrementAndGet()
        val sentinelPrefix = "__PLINTH_END_${seq}__:"

        return try {
            writer.write("(\n")
            writer.write(command)
            writer.write("\n)\n")
            writer.write("__plinth_rc=$?\n")
            writer.write("echo \"${sentinelPrefix}\${__plinth_rc}\"\n")
            writer.flush()

            val readFuture = readerExecutor.submit(Callable {
                val lines = ArrayList<String>()
                while (true) {
                    val line = reader.readLine() ?: break
                    lines.add(line)
                    if (line.startsWith(sentinelPrefix)) {
                        break
                    }
                }
                lines
            })

            val lines = readFuture.get(timeoutMs, TimeUnit.MILLISECONDS)
            if (lines.none { it.startsWith(sentinelPrefix) }) {
                closeShellLocked()
                SuCommandResult(success = false, output = lines.joinToString("\n").trim())
            } else {
                parseSentinelLines(lines, sentinelPrefix)
            }
        } catch (_: java.util.concurrent.TimeoutException) {
            closeShellLocked()
            SuCommandResult(success = false, output = "", timedOut = true)
        } catch (_: Exception) {
            closeShellLocked()
            SuCommandResult(success = false, output = "")
        }
    }

    private fun isShellStreamsHealthy(): Boolean {
        val proc = shellProcess ?: return false
        return isProcessAliveCompat(proc) && shellWriter != null && shellReader != null
    }

    private fun closeShellLocked() {
        try {
            shellWriter?.write("exit\n")
            shellWriter?.flush()
        } catch (_: Exception) {
        }
        try {
            shellWriter?.close()
        } catch (_: Exception) {
        }
        try {
            shellReader?.close()
        } catch (_: Exception) {
        }
        destroyProcessSafely(shellProcess)
        shellWriter = null
        shellReader = null
        shellProcess = null
    }

    private fun isProcessAliveCompat(process: Process): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            process.isAlive
        } else {
            try {
                process.exitValue()
                false
            } catch (_: IllegalThreadStateException) {
                true
            }
        }
    }

    private fun destroyProcessSafely(process: Process?) {
        if (process == null) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.destroyForcibly()
            } else {
                process.destroy()
            }
        } catch (_: Exception) {
        }
    }
}
