package com.plinth.clock.media

import android.os.SystemClock

open class MediaStateCoordinator(
    private val realtimeMsProvider: () -> Long,
    private val wallMsProvider: () -> Long
) {
    private val stateLock = Any()
    private val commandLock = Object()

    private var currentState = MediaPlaybackState()
    private var nextCommandSeq = 1L
    private val commandQueue = ArrayDeque<MediaCommand>(MAX_QUEUED_COMMANDS)

    fun currentRealtimeMs(): Long = realtimeMsProvider()

    fun getState(): MediaPlaybackState = synchronized(stateLock) { currentState }

    fun getLatestCommandSeq(): Long = synchronized(commandLock) { nextCommandSeq - 1L }

    fun updateFromClient(payload: MediaUpdatePayload): MediaPlaybackState {
        val nowRt = realtimeMsProvider()
        val nowWall = wallMsProvider()
        return synchronized(stateLock) {
            if (!payload.active) {
                val cleared = MediaPlaybackState(
                    active = false,
                    isPlaying = false,
                    updatedAtWallMs = nowWall,
                    artworkRevision = currentState.artworkRevision + 1
                )
                currentState = cleared
                cleared
            } else {
                val prev = currentState
                val nextTitle = payload.title ?: prev.title
                val nextArtist = payload.artist ?: prev.artist
                val nextAlbum = payload.album ?: prev.album
                val nextSource = payload.sourceApp ?: prev.sourceApp
                val sameTrack = prev.active &&
                    prev.title == nextTitle &&
                    prev.artist == nextArtist

                val resolvedPlaying = payload.isPlaying ?: (prev.active && prev.isPlaying)
                val resolvedDuration = payload.durationMillis ?: if (payload.isPatch || sameTrack) prev.durationMillis else 0L
                val rawPos = payload.positionMillis ?: if (payload.isPatch && prev.active) {
                    prev.computePositionMillis(nowRt)
                } else {
                    0L
                }
                val resolvedPos = if (resolvedDuration > 0L) rawPos.coerceIn(0L, resolvedDuration) else rawPos.coerceAtLeast(0L)
                val resolvedSpeed = payload.playbackSpeed ?: when {
                    !resolvedPlaying -> 0f
                    payload.isPatch && prev.playbackSpeed > 0f -> prev.playbackSpeed
                    else -> 1.0f
                }

                var nextArtBytes: ByteArray? = null
                var nextArtUrl = ""
                var artChanged = false

                when {
                    payload.artworkBytes != null -> {
                        nextArtBytes = payload.artworkBytes
                        nextArtUrl = payload.artworkUrl ?: ""
                        artChanged = !(prev.artworkBytes?.contentEquals(nextArtBytes) ?: false)
                    }
                    !payload.artworkUrl.isNullOrBlank() -> {
                        nextArtBytes = null
                        nextArtUrl = payload.artworkUrl
                        artChanged = prev.artworkBytes != null || prev.artworkUrl != nextArtUrl
                    }
                    payload.clearArtwork -> {
                        nextArtBytes = null
                        nextArtUrl = ""
                        artChanged = prev.hasArtwork
                    }
                    payload.artworkOmitted && (payload.isPatch || sameTrack) -> {
                        nextArtBytes = prev.artworkBytes
                        nextArtUrl = prev.artworkUrl
                    }
                    else -> {
                        artChanged = prev.hasArtwork
                    }
                }

                val updated = MediaPlaybackState(
                    active = true,
                    isPlaying = resolvedPlaying,
                    title = nextTitle,
                    artist = nextArtist,
                    album = nextAlbum,
                    sourceApp = nextSource,
                    durationMillis = resolvedDuration,
                    positionMillis = resolvedPos,
                    playbackSpeed = resolvedSpeed,
                    anchorRealtimeMs = nowRt,
                    updatedAtWallMs = nowWall,
                    artworkBytes = nextArtBytes,
                    artworkUrl = nextArtUrl,
                    artworkRevision = if (artChanged) prev.artworkRevision + 1 else prev.artworkRevision
                )
                currentState = updated
                updated
            }
        }
    }

    fun clearSession(): MediaPlaybackState {
        val nowWall = wallMsProvider()
        return synchronized(stateLock) {
            val cleared = MediaPlaybackState(
                active = false,
                isPlaying = false,
                updatedAtWallMs = nowWall,
                artworkRevision = currentState.artworkRevision + 1
            )
            currentState = cleared
            cleared
        }
    }

    fun dispatchControlAction(
        requestedAction: MediaAction,
        seekPositionMillis: Long? = null
    ): Pair<MediaPlaybackState, MediaCommand> {
        val nowRt = realtimeMsProvider()
        val nowWall = wallMsProvider()

        val effectiveWireAction: String
        val updatedState = synchronized(stateLock) {
            val prev = currentState
            val livePos = prev.computePositionMillis(nowRt)
            val resolvedAction = if (requestedAction == MediaAction.TOGGLE) {
                if (prev.active && prev.isPlaying) MediaAction.PAUSE else MediaAction.PLAY
            } else {
                requestedAction
            }
            effectiveWireAction = resolvedAction.wireName

            val next = if (!prev.active) {
                prev
            } else {
                when (resolvedAction) {
                    MediaAction.PLAY -> prev.copy(
                        isPlaying = true,
                        positionMillis = livePos,
                        playbackSpeed = if (prev.playbackSpeed > 0f) prev.playbackSpeed else 1.0f,
                        anchorRealtimeMs = nowRt,
                        updatedAtWallMs = nowWall
                    )
                    MediaAction.PAUSE -> prev.copy(
                        isPlaying = false,
                        positionMillis = livePos,
                        playbackSpeed = 0f,
                        anchorRealtimeMs = nowRt,
                        updatedAtWallMs = nowWall
                    )
                    MediaAction.SEEK -> {
                        val target = (seekPositionMillis ?: livePos).let { p ->
                            if (prev.durationMillis > 0L) p.coerceIn(0L, prev.durationMillis) else p.coerceAtLeast(0L)
                        }
                        prev.copy(
                            positionMillis = target,
                            anchorRealtimeMs = nowRt,
                            updatedAtWallMs = nowWall
                        )
                    }
                    MediaAction.PREVIOUS, MediaAction.NEXT, MediaAction.TOGGLE -> prev
                }
            }
            currentState = next
            next
        }

        val command = synchronized(commandLock) {
            val cmd = MediaCommand(
                seq = nextCommandSeq++,
                action = effectiveWireAction,
                positionMillis = if (effectiveWireAction == MediaAction.SEEK.wireName) seekPositionMillis else null,
                createdAtMillis = nowWall
            )
            while (commandQueue.size >= MAX_QUEUED_COMMANDS) {
                commandQueue.removeFirst()
            }
            commandQueue.addLast(cmd)
            commandLock.notifyAll()
            cmd
        }

        return updatedState to command
    }

    fun waitForCommands(afterSeq: Long, waitMs: Long): List<MediaCommand> {
        val boundedWaitMs = waitMs.coerceIn(0L, MAX_LONG_POLL_MS)
        synchronized(commandLock) {
            var matching = commandQueue.filter { it.seq > afterSeq }
            if (matching.isNotEmpty() || boundedWaitMs <= 0L) {
                return matching
            }

            val deadline = realtimeMsProvider() + boundedWaitMs
            while (true) {
                val remaining = deadline - realtimeMsProvider()
                if (remaining <= 0L) break
                try {
                    commandLock.wait(remaining)
                } catch (_: InterruptedException) {
                    break
                }
                matching = commandQueue.filter { it.seq > afterSeq }
                if (matching.isNotEmpty()) {
                    return matching
                }
                // Guard against synthetic clock / wakeServer calls without new commands:
                if (waitAborted) break
            }
            return commandQueue.filter { it.seq > afterSeq }
        }
    }

    @Volatile
    private var waitAborted = false

    fun resetWaitAbort() {
        synchronized(commandLock) {
            waitAborted = false
        }
    }

    fun wakeAllWaiters() {
        synchronized(commandLock) {
            waitAborted = true
            commandLock.notifyAll()
        }
    }

    companion object {
        private const val MAX_QUEUED_COMMANDS = 64
        const val MAX_LONG_POLL_MS = 30_000L
    }
}

object MediaPlaybackStore : MediaStateCoordinator(
    realtimeMsProvider = { SystemClock.elapsedRealtime() },
    wallMsProvider = { System.currentTimeMillis() }
) {
    const val ACTION_MEDIA_CHANGED = "com.plinth.clock.action.MEDIA_CHANGED"
}
