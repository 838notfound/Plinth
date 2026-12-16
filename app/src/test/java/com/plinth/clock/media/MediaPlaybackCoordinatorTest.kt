package com.plinth.clock.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class MediaPlaybackCoordinatorTest {

    private class FakeClock(var realtimeMs: Long = 10_000L, var wallMs: Long = 1_700_000_000_000L)

    @Test
    fun positionCalculatesFromSystemRealtimeWithoutPollingAndFreezesWhenPaused() {
        val clock = FakeClock(realtimeMs = 1_000L)
        val coordinator = MediaStateCoordinator({ clock.realtimeMs }, { clock.wallMs })

        val payload = MediaApiCodec.parseMediaUpdate(
            rawBody = """
                {
                  "title": "Midnight City",
                  "artist": "M83",
                  "album": "Hurry Up, We're Dreaming",
                  "isPlaying": true,
                  "positionMillis": 30000,
                  "durationMillis": 240000,
                  "playbackSpeed": 1.0
                }
            """.trimIndent(),
            isPatch = false,
            base64Decoder = { Base64.getDecoder().decode(it) }
        ).getOrThrow()

        val initial = coordinator.updateFromClient(payload)
        assertTrue(initial.active)
        assertTrue(initial.isPlaying)
        assertEquals(30_000L, initial.computePositionMillis(clock.realtimeMs))

        // Advance clock 15 seconds with zero network calls
        clock.realtimeMs += 15_000L
        assertEquals(45_000L, coordinator.getState().computePositionMillis(clock.realtimeMs))

        // Local pause freezes at exact computed position
        val (pausedState, pauseCmd) = coordinator.dispatchControlAction(MediaAction.TOGGLE)
        assertEquals("pause", pauseCmd.action)
        assertFalse(pausedState.isPlaying)
        assertEquals(45_000L, pausedState.positionMillis)

        // Clock keeps advancing, paused playback stays frozen
        clock.realtimeMs += 60_000L
        assertEquals(45_000L, coordinator.getState().computePositionMillis(clock.realtimeMs))

        // Local resume starts again from 45_000ms
        val (resumedState, playCmd) = coordinator.dispatchControlAction(MediaAction.TOGGLE)
        assertEquals("play", playCmd.action)
        assertTrue(resumedState.isPlaying)
        clock.realtimeMs += 10_000L
        assertEquals(55_000L, coordinator.getState().computePositionMillis(clock.realtimeMs))
    }

    @Test
    fun positionClampsToTrackDuration() {
        val clock = FakeClock(realtimeMs = 0L)
        val coordinator = MediaStateCoordinator({ clock.realtimeMs }, { clock.wallMs })
        val payload = MediaApiCodec.parseMediaUpdate(
            rawBody = """{"title":"Short","isPlaying":true,"positionMillis":5000,"durationMillis":10000}""",
            isPatch = false,
            base64Decoder = { Base64.getDecoder().decode(it) }
        ).getOrThrow()
        coordinator.updateFromClient(payload)
        clock.realtimeMs = 99_000L
        assertEquals(10_000L, coordinator.getState().computePositionMillis(clock.realtimeMs))
    }

    @Test
    fun sameTrackPatchPreservesArtworkAndTracksCommandSeq() {
        val clock = FakeClock(realtimeMs = 5_000L)
        val coordinator = MediaStateCoordinator({ clock.realtimeMs }, { clock.wallMs })
        val artSample = byteArrayOf(1, 2, 3, 4, 5)
        val b64 = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(artSample)

        val first = MediaApiCodec.parseMediaUpdate(
            rawBody = """{"title":"Track 1","artist":"Artist A","isPlaying":true,"artworkBase64":"$b64"}""",
            isPatch = false,
            base64Decoder = { Base64.getDecoder().decode(it) }
        ).getOrThrow()
        val s1 = coordinator.updateFromClient(first)
        assertTrue(s1.hasArtwork)
        assertNotNull(s1.artworkBytes)

        // Partial pause report omits artworkBase64 — existing cover must remain intact
        val patch = MediaApiCodec.parseMediaUpdate(
            rawBody = """{"isPlaying":false,"positionMillis":12345}""",
            isPatch = true,
            base64Decoder = { Base64.getDecoder().decode(it) }
        ).getOrThrow()
        val s2 = coordinator.updateFromClient(patch)
        assertFalse(s2.isPlaying)
        assertEquals(12_345L, s2.positionMillis)
        assertTrue(s2.hasArtwork)
        assertTrue(s2.artworkBytes!!.contentEquals(artSample))

        // Dispatch controls and inspect command queue
        val (_, c1) = coordinator.dispatchControlAction(MediaAction.NEXT)
        val (_, c2) = coordinator.dispatchControlAction(MediaAction.SEEK, seekPositionMillis = 8000L)
        val pendingAfter0 = coordinator.waitForCommands(afterSeq = 0L, waitMs = 0L)
        assertEquals(listOf(c1.seq, c2.seq), pendingAfter0.map { it.seq })
        assertEquals("next", pendingAfter0[0].action)
        assertEquals("seek", pendingAfter0[1].action)
        assertEquals(8000L, pendingAfter0[1].positionMillis)

        val afterFirst = coordinator.waitForCommands(afterSeq = c1.seq, waitMs = 0L)
        assertEquals(listOf("seek"), afterFirst.map { it.action })

        // Explicit stop clears active media and artwork
        val stop = MediaApiCodec.parseMediaUpdate(
            rawBody = """{"state":"stopped"}""",
            isPatch = false,
            base64Decoder = { Base64.getDecoder().decode(it) }
        ).getOrThrow()
        val cleared = coordinator.updateFromClient(stop)
        assertFalse(cleared.active)
        assertNull(cleared.artworkBytes)
    }

    @Test
    fun codecValidationAndDurationFormatting() {
        assertTrue(
            MediaApiCodec.parseMediaUpdate("""{"artist":"No title"}""", isPatch = false) {
                Base64.getDecoder().decode(it)
            }.isFailure
        )
        assertTrue(
            MediaApiCodec.parseMediaUpdate("""{"title":"Bad","positionMillis":-5}""", isPatch = false) {
                Base64.getDecoder().decode(it)
            }.isFailure
        )
        assertTrue(
            MediaApiCodec.parseMediaUpdate("""{"title":"BadUrl","artworkUrl":"ftp://example.com/a.jpg"}""", isPatch = false) {
                Base64.getDecoder().decode(it)
            }.isFailure
        )
        assertTrue(MediaApiCodec.parseMediaCommand("""{"action":"seek"}""").isFailure)
        assertEquals("seek" to 42_000L, MediaApiCodec.parseMediaCommand("""{"action":"seek","positionMillis":42000}""").getOrThrow())

        assertEquals("0:00", MediaTimeFormatter.formatDurationMillis(0L))
        assertEquals("1:05", MediaTimeFormatter.formatDurationMillis(65_000L))
        assertEquals("1:02:09", MediaTimeFormatter.formatDurationMillis(3_729_000L))
    }
}
