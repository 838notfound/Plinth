package com.plinth.clock.media

import java.util.Locale

enum class MediaAction(val wireName: String) {
    PLAY("play"),
    PAUSE("pause"),
    TOGGLE("toggle"),
    PREVIOUS("previous"),
    NEXT("next"),
    SEEK("seek");

    companion object {
        fun fromWireName(raw: String?): MediaAction? = when (raw?.trim()?.lowercase(Locale.US)) {
            "play" -> PLAY
            "pause" -> PAUSE
            "toggle", "play_pause" -> TOGGLE
            "previous", "prev" -> PREVIOUS
            "next" -> NEXT
            "seek" -> SEEK
            else -> null
        }
    }
}

data class MediaCommand(
    val seq: Long,
    val action: String,
    val positionMillis: Long? = null,
    val createdAtMillis: Long
)

data class MediaPlaybackState(
    val active: Boolean = false,
    val isPlaying: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val sourceApp: String = "",
    val durationMillis: Long = 0L,
    val positionMillis: Long = 0L,
    val playbackSpeed: Float = 1.0f,
    val anchorRealtimeMs: Long = 0L,
    val updatedAtWallMs: Long = 0L,
    val artworkBytes: ByteArray? = null,
    val artworkUrl: String = "",
    val artworkRevision: Int = 0
) {
    val hasArtwork: Boolean
        get() = (artworkBytes != null && artworkBytes.isNotEmpty()) || artworkUrl.isNotBlank()

    fun computePositionMillis(nowRealtimeMs: Long): Long {
        if (!active) return 0L
        val base = positionMillis.coerceAtLeast(0L)
        if (!isPlaying) {
            return if (durationMillis > 0L) base.coerceIn(0L, durationMillis) else base
        }
        val elapsed = (nowRealtimeMs - anchorRealtimeMs).coerceAtLeast(0L)
        val speed = if (playbackSpeed > 0f) playbackSpeed else 1.0f
        val calculated = base + (elapsed * speed).toLong()
        return if (durationMillis > 0L) calculated.coerceIn(0L, durationMillis) else calculated
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MediaPlaybackState) return false
        return active == other.active &&
            isPlaying == other.isPlaying &&
            title == other.title &&
            artist == other.artist &&
            album == other.album &&
            sourceApp == other.sourceApp &&
            durationMillis == other.durationMillis &&
            positionMillis == other.positionMillis &&
            playbackSpeed == other.playbackSpeed &&
            anchorRealtimeMs == other.anchorRealtimeMs &&
            updatedAtWallMs == other.updatedAtWallMs &&
            artworkUrl == other.artworkUrl &&
            artworkRevision == other.artworkRevision &&
            (artworkBytes?.contentEquals(other.artworkBytes) ?: (other.artworkBytes == null))
    }

    override fun hashCode(): Int {
        var result = active.hashCode()
        result = 31 * result + isPlaying.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + artist.hashCode()
        result = 31 * result + album.hashCode()
        result = 31 * result + sourceApp.hashCode()
        result = 31 * result + durationMillis.hashCode()
        result = 31 * result + positionMillis.hashCode()
        result = 31 * result + playbackSpeed.hashCode()
        result = 31 * result + anchorRealtimeMs.hashCode()
        result = 31 * result + updatedAtWallMs.hashCode()
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        result = 31 * result + artworkUrl.hashCode()
        result = 31 * result + artworkRevision
        return result
    }
}

data class MediaUpdatePayload(
    val isPatch: Boolean,
    val active: Boolean,
    val isPlaying: Boolean?,
    val title: String?,
    val artist: String?,
    val album: String?,
    val sourceApp: String?,
    val durationMillis: Long?,
    val positionMillis: Long?,
    val playbackSpeed: Float?,
    val artworkBytes: ByteArray?,
    val artworkUrl: String?,
    val artworkOmitted: Boolean,
    val clearArtwork: Boolean
)

object MediaTimeFormatter {
    fun formatDurationMillis(millis: Long): String {
        val totalSeconds = (millis.coerceAtLeast(0L) / 1000L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }
}
