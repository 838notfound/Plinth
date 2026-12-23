package com.plinth.clock.timer

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import com.plinth.clock.R
import com.plinth.clock.alarm.StorageAudioHelper
import java.io.File
import java.io.FileInputStream
import kotlin.math.pow

/**
 * Plays transition chimes (one-shot) and completion rings (optionally looping until dismissed)
 * for timers and Pomodoro sessions. Uses transient ducking audio focus so music dips gently
 * and alarms always take priority.
 */
object TimerAudioPlayer {

    private var activePlayer: MediaPlayer? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null

    @Synchronized
    fun playSound(
        context: Context,
        soundSpec: String,
        volumePercent: Int,
        fallbackRawRes: Int = R.raw.pomodoro_transition,
        loop: Boolean = false
    ): Boolean {
        stop()
        if (soundSpec.isEmpty()) {
            // Explicitly silent.
            return false
        }

        val appContext = context.applicationContext
        val linearVol = (volumePercent.coerceIn(0, 100) / 100f).pow(1.4f).coerceIn(0.02f, 1.0f)

        val candidates = ArrayList<Any>()
        when (soundSpec) {
            TimerSettings.BUILTIN_TIMER_CHIME -> candidates.add(R.raw.timer_chime)
            TimerSettings.BUILTIN_POMODORO_TRANSITION -> candidates.add(R.raw.pomodoro_transition)
            TimerSettings.BUILTIN_POMODORO_COMPLETE -> candidates.add(R.raw.pomodoro_complete)
            else -> {
                val uri = if (soundSpec.startsWith("/")) {
                    Uri.fromFile(File(soundSpec))
                } else {
                    Uri.parse(soundSpec)
                }
                candidates.add(uri)
            }
        }
        if (fallbackRawRes !in candidates) {
            candidates.add(fallbackRawRes)
        }

        requestDuckingFocus(appContext)
        for (source in candidates) {
            if (tryPlaySource(appContext, source, linearVol, loop)) {
                return true
            }
        }
        abandonFocus()
        return false
    }

    @Synchronized
    fun stop() {
        activePlayer?.let { player ->
            try {
                if (player.isPlaying) {
                    player.stop()
                }
            } catch (_: Exception) {
            }
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
        activePlayer = null
        abandonFocus()
    }

    fun resolveSoundTitle(context: Context, soundSpec: String): String = when (soundSpec) {
        TimerSettings.SOUND_SILENT -> context.getString(R.string.alarm_sound_silent)
        TimerSettings.BUILTIN_TIMER_CHIME -> context.getString(R.string.timer_sound_builtin_timer)
        TimerSettings.BUILTIN_POMODORO_TRANSITION -> context.getString(R.string.timer_sound_builtin_pomo_transition)
        TimerSettings.BUILTIN_POMODORO_COMPLETE -> context.getString(R.string.timer_sound_builtin_pomo_complete)
        else -> StorageAudioHelper.resolveSoundTitle(context, soundSpec)
    }

    private fun tryPlaySource(context: Context, source: Any, volume: Float, loop: Boolean): Boolean {
        val player = MediaPlayer()
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            player.setAudioAttributes(attrs)
            when (source) {
                is Int -> {
                    val afd = context.resources.openRawResourceFd(source) ?: return false
                    afd.use {
                        player.setDataSource(it.fileDescriptor, it.startOffset, it.length)
                    }
                }
                is Uri -> {
                    val filePath = if ("file".equals(source.scheme, ignoreCase = true)) source.path else null
                    if (!filePath.isNullOrBlank()) {
                        FileInputStream(File(filePath)).use { fis ->
                            player.setDataSource(fis.fd)
                        }
                    } else {
                        player.setDataSource(context, source)
                    }
                }
                else -> return false
            }
            player.isLooping = loop
            player.prepare()
            player.setVolume(volume, volume)
            player.setOnCompletionListener { finished ->
                synchronized(this@TimerAudioPlayer) {
                    if (activePlayer === finished) {
                        activePlayer = null
                        abandonFocus()
                    }
                    try {
                        finished.release()
                    } catch (_: Exception) {
                    }
                }
            }
            player.setOnErrorListener { failed, _, _ ->
                synchronized(this@TimerAudioPlayer) {
                    if (activePlayer === failed) {
                        activePlayer = null
                        abandonFocus()
                    }
                    try {
                        failed.release()
                    } catch (_: Exception) {
                    }
                }
                true
            }
            player.start()
            activePlayer = player
            true
        } catch (_: Exception) {
            try {
                player.release()
            } catch (_: Exception) {
            }
            false
        }
    }

    private fun requestDuckingFocus(context: Context) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun abandonFocus() {
        val am = audioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(null)
        }
    }
}
