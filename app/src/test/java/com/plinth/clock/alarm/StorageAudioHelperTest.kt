package com.plinth.clock.alarm

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageAudioHelperTest {

    @Test
    fun sanitizeAudioFileName_stripsTraversalAndInvalidChars() {
        assertEquals("morning_chime.mp3", StorageAudioHelper.sanitizeAudioFileName("../../morning:chime.mp3"))
        assertEquals("wake_tone.mp3", StorageAudioHelper.sanitizeAudioFileName("wake_tone"))
        assertEquals("alarm_sound.mp3", StorageAudioHelper.sanitizeAudioFileName("   "))
    }
}
