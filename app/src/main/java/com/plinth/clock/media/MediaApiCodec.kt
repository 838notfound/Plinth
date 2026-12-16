package com.plinth.clock.media

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object MediaApiCodec {

    private const val MAX_ARTWORK_BYTES = 384 * 1024

    fun parseMediaUpdate(
        rawBody: String,
        isPatch: Boolean,
        base64Decoder: (String) -> ByteArray?
    ): Result<MediaUpdatePayload> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }

        val stateStr = if (obj.has("state") && !obj.isNull("state")) {
            obj.optString("state", "").trim().lowercase(Locale.US)
        } else {
            null
        }
        if (stateStr != null && stateStr !in setOf("playing", "paused", "stopped")) {
            return Result.failure(IllegalArgumentException("'state' must be playing, paused, or stopped"))
        }

        val activeExplicit = if (obj.has("active")) obj.optBoolean("active", true) else null
        val active = when {
            activeExplicit == false || stateStr == "stopped" -> false
            else -> true
        }

        if (!active) {
            return Result.success(
                MediaUpdatePayload(
                    isPatch = isPatch,
                    active = false,
                    isPlaying = false,
                    title = "",
                    artist = "",
                    album = "",
                    sourceApp = "",
                    durationMillis = 0L,
                    positionMillis = 0L,
                    playbackSpeed = 0f,
                    artworkBytes = null,
                    artworkUrl = "",
                    artworkOmitted = false,
                    clearArtwork = true
                )
            )
        }

        val title = if (obj.has("title")) obj.optString("title", "").trim().take(200) else null
        if (!isPatch && title.isNullOrBlank()) {
            return Result.failure(IllegalArgumentException("'title' is required when reporting media"))
        }

        val isPlaying: Boolean? = when (stateStr) {
            "playing" -> true
            "paused" -> false
            else -> when {
                obj.has("isPlaying") -> obj.optBoolean("isPlaying", false)
                !isPatch -> true
                else -> null
            }
        }

        val artist = if (obj.has("artist")) obj.optString("artist", "").trim().take(200) else null
        val album = if (obj.has("album")) obj.optString("album", "").trim().take(200) else null
        val sourceApp = if (obj.has("sourceApp")) obj.optString("sourceApp", "").trim().take(80) else null

        val durationMillis = if (obj.has("durationMillis") && !obj.isNull("durationMillis")) {
            val v = obj.optLong("durationMillis", -1L)
            if (v < 0L) return Result.failure(IllegalArgumentException("'durationMillis' must be >= 0"))
            v
        } else {
            null
        }

        val positionMillis = if (obj.has("positionMillis") && !obj.isNull("positionMillis")) {
            val v = obj.optLong("positionMillis", -1L)
            if (v < 0L) return Result.failure(IllegalArgumentException("'positionMillis' must be >= 0"))
            v
        } else {
            null
        }

        val playbackSpeed = if (obj.has("playbackSpeed") && !obj.isNull("playbackSpeed")) {
            val spd = obj.optDouble("playbackSpeed", Double.NaN).toFloat()
            if (spd.isNaN() || spd < 0f || spd > 4.0f) {
                return Result.failure(IllegalArgumentException("'playbackSpeed' must be 0.0..4.0"))
            }
            spd
        } else {
            null
        }

        val hasArtBase64Key = obj.has("artworkBase64")
        val hasArtUrlKey = obj.has("artworkUrl")
        val artworkOmitted = !hasArtBase64Key && !hasArtUrlKey

        var decodedBytes: ByteArray? = null
        var clearArtwork = false

        if (hasArtBase64Key) {
            if (obj.isNull("artworkBase64")) {
                clearArtwork = true
            } else {
                val rawB64 = obj.optString("artworkBase64", "").trim()
                if (rawB64.isEmpty()) {
                    clearArtwork = true
                } else {
                    val clean = rawB64.substringAfter("base64,", rawB64).trim()
                    val decoded = try {
                        base64Decoder(clean)
                    } catch (_: Exception) {
                        null
                    }
                    if (decoded == null || decoded.isEmpty()) {
                        return Result.failure(IllegalArgumentException("'artworkBase64' is invalid base64"))
                    }
                    if (decoded.size > MAX_ARTWORK_BYTES) {
                        return Result.failure(IllegalArgumentException("'artworkBase64' exceeds 384 KB limit"))
                    }
                    decodedBytes = decoded
                }
            }
        }

        val artworkUrl = if (hasArtUrlKey) {
            if (obj.isNull("artworkUrl")) {
                if (!hasArtBase64Key || clearArtwork) clearArtwork = true
                ""
            } else {
                val url = obj.optString("artworkUrl", "").trim().take(1024)
                if (url.isNotEmpty() && !url.startsWith("http://") && !url.startsWith("https://")) {
                    return Result.failure(IllegalArgumentException("'artworkUrl' must use http:// or https://"))
                }
                if (url.isEmpty() && (!hasArtBase64Key || clearArtwork)) {
                    clearArtwork = true
                }
                url
            }
        } else {
            null
        }

        return Result.success(
            MediaUpdatePayload(
                isPatch = isPatch,
                active = true,
                isPlaying = isPlaying,
                title = title,
                artist = artist,
                album = album,
                sourceApp = sourceApp,
                durationMillis = durationMillis,
                positionMillis = positionMillis,
                playbackSpeed = playbackSpeed,
                artworkBytes = decodedBytes,
                artworkUrl = artworkUrl,
                artworkOmitted = artworkOmitted,
                clearArtwork = clearArtwork && decodedBytes == null && artworkUrl.isNullOrEmpty()
            )
        )
    }

    fun parseMediaCommand(rawBody: String): Result<Pair<String, Long?>> {
        val obj = try {
            JSONObject(rawBody)
        } catch (_: Exception) {
            return Result.failure(IllegalArgumentException("Invalid JSON body"))
        }

        val action = MediaAction.fromWireName(obj.optString("action", ""))
            ?: return Result.failure(
                IllegalArgumentException("'action' must be play, pause, toggle, previous, next, or seek")
            )

        val positionMillis = if (action == MediaAction.SEEK) {
            if (!obj.has("positionMillis") || obj.isNull("positionMillis")) {
                return Result.failure(IllegalArgumentException("'positionMillis' is required for seek"))
            }
            val pos = obj.optLong("positionMillis", -1L)
            if (pos < 0L) {
                return Result.failure(IllegalArgumentException("'positionMillis' must be >= 0"))
            }
            pos
        } else {
            null
        }

        return Result.success(action.wireName to positionMillis)
    }

    fun mediaStateToJson(
        state: MediaPlaybackState,
        nowRealtimeMs: Long,
        includeArtworkBase64: Boolean = false,
        base64Encoder: ((ByteArray) -> String)? = null
    ): JSONObject {
        val computedPos = state.computePositionMillis(nowRealtimeMs)
        val stateLabel = when {
            !state.active -> "stopped"
            state.isPlaying -> "playing"
            else -> "paused"
        }
        return JSONObject().apply {
            put("active", state.active)
            put("isPlaying", state.active && state.isPlaying)
            put("state", stateLabel)
            put("title", state.title)
            put("artist", state.artist)
            put("album", state.album)
            put("sourceApp", state.sourceApp)
            put("durationMillis", state.durationMillis)
            put("positionMillis", computedPos)
            put("reportedPositionMillis", state.positionMillis)
            put("playbackSpeed", state.playbackSpeed.toDouble())
            put("hasArtwork", state.hasArtwork)
            put("artworkUrl", state.artworkUrl.ifBlank { JSONObject.NULL })
            put("artworkRevision", state.artworkRevision)
            put("updatedAtMillis", state.updatedAtWallMs)
            if (includeArtworkBase64 && state.artworkBytes != null && base64Encoder != null) {
                put("artworkBase64", base64Encoder(state.artworkBytes))
            }
        }
    }

    fun commandsToJson(commands: List<MediaCommand>, latestSeq: Long): JSONObject {
        val arr = JSONArray()
        for (cmd in commands) {
            arr.put(
                JSONObject().apply {
                    put("seq", cmd.seq)
                    put("action", cmd.action)
                    put("positionMillis", cmd.positionMillis ?: JSONObject.NULL)
                    put("createdAtMillis", cmd.createdAtMillis)
                }
            )
        }
        return JSONObject().apply {
            put("latestSeq", latestSeq)
            put("commands", arr)
        }
    }
}
