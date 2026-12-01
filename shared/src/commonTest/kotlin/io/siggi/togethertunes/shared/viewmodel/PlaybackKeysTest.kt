package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.nav.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaybackKeysTest {
    @Test
    fun theKeysAndTheirModifiers() {
        assertEquals(PlaybackKey.PLAY_PAUSE, PlaybackKeys.of(KeyName.SPACE, command = false, alt = false, shift = false))
        assertNull(PlaybackKeys.of(KeyName.SPACE, command = true, alt = false, shift = false))
        assertNull(PlaybackKeys.of(KeyName.SPACE, command = false, alt = false, shift = true))
        assertEquals(PlaybackKey.NEXT, PlaybackKeys.of(KeyName.RIGHT, command = true, alt = false, shift = false))
        assertEquals(PlaybackKey.PREVIOUS, PlaybackKeys.of(KeyName.LEFT, command = true, alt = false, shift = false))
        assertNull(PlaybackKeys.of(KeyName.LEFT, command = false, alt = false, shift = false), "a plain arrow moves the focus")
        assertNull(PlaybackKeys.of(KeyName.RIGHT, command = true, alt = false, shift = true), "selects text")
        assertEquals(PlaybackKey.VOLUME_UP, PlaybackKeys.of(KeyName.UP, command = true, alt = false, shift = false))
        assertEquals(PlaybackKey.VOLUME_DOWN, PlaybackKeys.of(KeyName.DOWN, command = true, alt = false, shift = false))
        assertEquals(PlaybackKey.MUTE, PlaybackKeys.of(KeyName.DOWN, command = true, alt = true, shift = false))
        assertNull(PlaybackKeys.of(KeyName.UP, command = true, alt = true, shift = false))
    }

    @Test
    fun enabledByRightsAndTheVolume() {
        val controls = PlayerBarState("t", Route.Songs, "a", hasRoom = true, controls = PlayerControls.CONTROLS, volume = 50)
        val listener = controls.copy(controls = PlayerControls.LISTENER)
        val alone = controls.copy(hasRoom = false)
        for (k in listOf(PlaybackKey.PLAY_PAUSE, PlaybackKey.NEXT, PlaybackKey.PREVIOUS)) {
            assertTrue(PlaybackKeys.enabled(k, controls))
            assertFalse(PlaybackKeys.enabled(k, listener))
            assertFalse(PlaybackKeys.enabled(k, alone))
        }
        assertTrue(PlaybackKeys.enabled(PlaybackKey.MUTE, listener))
        assertTrue(PlaybackKeys.enabled(PlaybackKey.VOLUME_UP, listener))
        assertFalse(PlaybackKeys.enabled(PlaybackKey.VOLUME_UP, listener.copy(volume = 100)))
        assertFalse(PlaybackKeys.enabled(PlaybackKey.VOLUME_DOWN, listener.copy(volume = 0)))
        assertEquals(60, PlaybackKeys.volumeAfter(PlaybackKey.VOLUME_UP, 50))
        assertEquals(100, PlaybackKeys.volumeAfter(PlaybackKey.VOLUME_UP, 95))
        assertEquals(0, PlaybackKeys.volumeAfter(PlaybackKey.VOLUME_DOWN, 5))
        assertEquals(FrameViewModel.PLAY, PlaybackKeys.label(PlaybackKey.PLAY_PAUSE, controls))
        assertEquals(FrameViewModel.PAUSE, PlaybackKeys.label(PlaybackKey.PLAY_PAUSE, controls.copy(playing = true)))
        assertEquals(FrameViewModel.UNMUTE, PlaybackKeys.label(PlaybackKey.MUTE, controls.copy(muted = true)))
        assertEquals("Increase Volume", PlaybackKeys.label(PlaybackKey.VOLUME_UP, controls))
    }
}
