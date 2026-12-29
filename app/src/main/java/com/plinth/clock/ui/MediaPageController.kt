package com.plinth.clock.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import androidx.core.content.ContextCompat
import com.plinth.clock.R
import com.plinth.clock.databinding.PageMediaBinding
import com.plinth.clock.media.MediaAction
import com.plinth.clock.media.MediaPlaybackState
import com.plinth.clock.media.MediaTimeFormatter
import com.plinth.clock.prefs.PlinthPrefs
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MediaPageController(
    private val context: Context,
    private val binding: PageMediaBinding,
    private val onAction: (MediaAction, Long?) -> Unit,
    private val onClear: () -> Unit
) {

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var accentColor: Int = ContextCompat.getColor(context, PlinthPrefs.getAccentOption(context).colorRes)
    private var currentState = MediaPlaybackState()
    private var isUserSeeking = false
    private var loadedArtworkKey: String = ""
    private var cachedBitmap: Bitmap? = null

    init {
        binding.btnMediaPrev.setOnClickListener {
            if (currentState.active) onAction(MediaAction.PREVIOUS, null)
        }
        binding.btnMediaPlayPause.setOnClickListener {
            if (currentState.active) onAction(MediaAction.TOGGLE, null)
        }
        binding.btnMediaNext.setOnClickListener {
            if (currentState.active) onAction(MediaAction.NEXT, null)
        }
        binding.btnMediaClear.setOnClickListener {
            onClear()
        }

        binding.seekMediaProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser && currentState.active && currentState.durationMillis > 0L) {
                    val previewMs = (progress / 1000.0 * currentState.durationMillis).toLong()
                    binding.textMediaElapsed.text = MediaTimeFormatter.formatDurationMillis(previewMs)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isUserSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val dur = currentState.durationMillis
                val progress = seekBar?.progress ?: 0
                isUserSeeking = false
                if (currentState.active && dur > 0L) {
                    val targetMs = (progress / 1000.0 * dur).toLong().coerceIn(0L, dur)
                    onAction(MediaAction.SEEK, targetMs)
                }
            }
        })

        applyAccent(accentColor)
        render(currentState, nowRealtimeMs = 0L)
    }

    fun applyAccent(color: Int) {
        accentColor = color
        binding.btnMediaPlayPause.imageTintList = ColorStateList.valueOf(color)
        val frame = binding.btnMediaPlayPause.background.mutate() as? GradientDrawable
        val strokePx = (1 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        frame?.setStroke(strokePx, color)
        binding.seekMediaProgress.progressTintList = ColorStateList.valueOf(color)
        binding.seekMediaProgress.thumbTintList = ColorStateList.valueOf(color)
        if (currentState.active && currentState.isPlaying) {
            binding.textMediaStatusBadge.setTextColor(color)
        }
    }

    fun applyCornerRadius(radiusPx: Float) {
        CornerStyleHelper.apply(binding.btnMediaPlayPause, radiusPx)
        CornerStyleHelper.apply(binding.mediaArtFrame, radiusPx)
    }

    fun render(state: MediaPlaybackState, nowRealtimeMs: Long) {
        currentState = state
        val mutedColor = ContextCompat.getColor(context, R.color.plinth_text_muted)
        val primaryColor = ContextCompat.getColor(context, R.color.plinth_text_primary)
        val disabledColor = ContextCompat.getColor(context, R.color.plinth_text_disabled)

        if (!state.active) {
            binding.textMediaStatusBadge.setText(R.string.media_status_waiting)
            binding.textMediaStatusBadge.setTextColor(mutedColor)
            binding.textMediaSource.text = ""
            binding.btnMediaClear.visibility = View.GONE

            binding.textMediaFullTitle.setText(R.string.media_empty_title)
            binding.textMediaFullArtist.setText(R.string.media_empty_subtitle)
            binding.textMediaFullAlbum.visibility = View.GONE

            binding.seekMediaProgress.isEnabled = false
            binding.seekMediaProgress.progress = 0
            binding.textMediaElapsed.setText(R.string.media_time_unknown)
            binding.textMediaDuration.setText(R.string.media_time_unknown)

            binding.btnMediaPlayPause.setImageResource(R.drawable.ic_play_arrow)
            binding.btnMediaPlayPause.isEnabled = false
            binding.btnMediaPrev.isEnabled = false
            binding.btnMediaNext.isEnabled = false
            binding.btnMediaPlayPause.alpha = 0.45f
            binding.btnMediaPrev.alpha = 0.35f
            binding.btnMediaNext.alpha = 0.35f
            binding.btnMediaPlayPause.imageTintList = ColorStateList.valueOf(disabledColor)

            clearArtworkView()
            return
        }

        binding.btnMediaClear.visibility = View.VISIBLE
        binding.btnMediaPlayPause.isEnabled = true
        binding.btnMediaPrev.isEnabled = true
        binding.btnMediaNext.isEnabled = true
        binding.btnMediaPlayPause.alpha = 1.0f
        binding.btnMediaPrev.alpha = 1.0f
        binding.btnMediaNext.alpha = 1.0f
        binding.btnMediaPlayPause.imageTintList = ColorStateList.valueOf(accentColor)

        if (state.isPlaying) {
            binding.textMediaStatusBadge.setText(R.string.media_status_playing)
            binding.textMediaStatusBadge.setTextColor(accentColor)
            binding.btnMediaPlayPause.setImageResource(R.drawable.ic_pause)
        } else {
            binding.textMediaStatusBadge.setText(R.string.media_status_paused)
            binding.textMediaStatusBadge.setTextColor(mutedColor)
            binding.btnMediaPlayPause.setImageResource(R.drawable.ic_play_arrow)
        }

        binding.textMediaSource.text = if (state.sourceApp.isNotBlank()) "· ${state.sourceApp}" else ""
        binding.textMediaFullTitle.text = state.title.ifBlank { context.getString(R.string.media_empty_title) }
        binding.textMediaFullArtist.text = state.artist.ifBlank { "" }
        binding.textMediaFullArtist.visibility = if (state.artist.isBlank()) View.GONE else View.VISIBLE
        binding.textMediaFullAlbum.text = state.album
        binding.textMediaFullAlbum.visibility = if (state.album.isBlank()) View.GONE else View.VISIBLE

        binding.btnMediaPrev.imageTintList = ColorStateList.valueOf(primaryColor)
        binding.btnMediaNext.imageTintList = ColorStateList.valueOf(primaryColor)

        updateProgressOnly(state, nowRealtimeMs)
        syncArtwork(state)
    }

    fun updateProgressOnly(state: MediaPlaybackState, nowRealtimeMs: Long) {
        currentState = state
        if (!state.active || isUserSeeking) return

        val dur = state.durationMillis
        val pos = state.computePositionMillis(nowRealtimeMs)
        binding.textMediaElapsed.text = MediaTimeFormatter.formatDurationMillis(pos)
        if (dur > 0L) {
            binding.seekMediaProgress.isEnabled = true
            val progress = ((pos.toDouble() / dur.toDouble()) * 1000.0).toInt().coerceIn(0, 1000)
            binding.seekMediaProgress.progress = progress
            binding.textMediaDuration.text = MediaTimeFormatter.formatDurationMillis(dur)
        } else {
            binding.seekMediaProgress.isEnabled = false
            binding.seekMediaProgress.progress = 0
            binding.textMediaDuration.setText(R.string.media_time_unknown)
        }
    }

    private fun clearArtworkView() {
        loadedArtworkKey = ""
        cachedBitmap = null
        binding.imgMediaAlbumArt.setImageDrawable(null)
        binding.imgMediaAlbumArt.visibility = View.GONE
        binding.imgMediaArtPlaceholder.visibility = View.VISIBLE
    }

    private fun syncArtwork(state: MediaPlaybackState) {
        val bytes = state.artworkBytes
        val url = state.artworkUrl
        if ((bytes == null || bytes.isEmpty()) && url.isBlank()) {
            clearArtworkView()
            return
        }

        val key = "${state.artworkRevision}|$url"
        if (key == loadedArtworkKey && cachedBitmap != null) {
            return
        }
        loadedArtworkKey = key

        ioExecutor.execute {
            val decoded = when {
                bytes != null && bytes.isNotEmpty() -> decodeSampledBytes(bytes, 512)
                url.isNotBlank() -> fetchAndDecodeUrl(url, 512)
                else -> null
            }
            mainHandler.post {
                if (loadedArtworkKey != key) return@post
                if (decoded != null) {
                    cachedBitmap = decoded
                    binding.imgMediaAlbumArt.setImageBitmap(decoded)
                    binding.imgMediaAlbumArt.visibility = View.VISIBLE
                    binding.imgMediaArtPlaceholder.visibility = View.GONE
                } else {
                    clearArtworkView()
                }
            }
        }
    }

    private fun decodeSampledBytes(bytes: ByteArray, maxDimPx: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val sample = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimPx)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }

    private fun fetchAndDecodeUrl(rawUrl: String, maxDimPx: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return null
            val baos = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ART_DOWNLOAD_BYTES) return null
                    baos.write(buf, 0, read)
                }
            }
            decodeSampledBytes(baos.toByteArray(), maxDimPx)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, maxDimPx: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        var halfW = width / 2
        var halfH = height / 2
        while ((halfW / sample) >= maxDimPx || (halfH / sample) >= maxDimPx) {
            sample *= 2
        }
        return sample
    }

    companion object {
        private const val MAX_ART_DOWNLOAD_BYTES = 1024 * 1024
    }
}
