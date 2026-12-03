package io.siggi.togethertunes.desktop.player

import io.siggi.togethertunes.desktop.mpv.LibMpv
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.ReadyState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Playing without an audio device: the platform's `ao` lists end in `null`, mpv's `MPV_ERROR_AO_INIT_FAILED` is
 * [PlayerError.Kind.AUDIO_OUTPUT], and (on real libmpv, with an output that can't start: `pcm` writing into a folder
 * that doesn't exist) a list ending in `null` plays in time where the output alone fails the file.
 */
class MpvAudioOutputTest {
    @Test
    fun eachPlatformsOutputsEndInNull() {
        assertEquals("wasapi,null", defaultAudioOutputs("Windows 10"))
        assertEquals("wasapi,null", defaultAudioOutputs("Windows 11"))
        assertEquals("pipewire,pulse,alsa,null", defaultAudioOutputs("Linux"))
        assertEquals("coreaudio,null", defaultAudioOutputs("Mac OS X"))
        assertNull(defaultAudioOutputs("FreeBSD"), "mpv's own default elsewhere")
    }

    @Test
    fun anOutputThatCantStartIsItsOwnError() {
        val url = mpvPlayerError(LibMpv.ERROR_AO_INIT_FAILED, LibMpv.END_FILE_REASON_ERROR, null, local = false)
        assertEquals(PlayerError.Kind.AUDIO_OUTPUT, url.kind)
        assertEquals("mpv: audio output initialization failed (reason 4)", url.message)
        // Not a local file's fault either.
        assertEquals(
            PlayerError.Kind.AUDIO_OUTPUT,
            mpvPlayerError(LibMpv.ERROR_AO_INIT_FAILED, LibMpv.END_FILE_REASON_ERROR, null, local = true).kind,
        )
        // The others as before.
        assertEquals(PlayerError.Kind.NETWORK, mpvPlayerError(LibMpv.ERROR_LOADING_FAILED, 4, null, local = false).kind)
        assertEquals(PlayerError.Kind.FILE, mpvPlayerError(LibMpv.ERROR_LOADING_FAILED, 4, null, local = true).kind)
        assertEquals(PlayerError.Kind.DECODE, mpvPlayerError(LibMpv.ERROR_UNKNOWN_FORMAT, 4, null, local = false).kind)
        val http = mpvPlayerError(LibMpv.ERROR_LOADING_FAILED, 4, 403, local = false)
        assertEquals(PlayerError.Kind.HTTP, http.kind)
        assertEquals(403, http.httpStatus)
        assertEquals(PlayerError.Kind.OTHER, mpvPlayerError(LibMpv.ERROR_GENERIC, 4, null, local = false).kind)
    }

    private fun harness(ao: String) = PlayerHarness(
        MpvPlayerOptions(
            audioOutput = ao,
            hwdec = "no",
            extra = mapOf(
                "ao-pcm-file" to File(TestMedia.dir, "no-such-folder/out.wav").absolutePath,
                "ao-null-buffer" to "0.02",
            ),
            initialUnpauseLeadMs = 8.0,
        ),
    )

    @Test
    fun withoutAWorkingOutputTheFileFailsAsAudioOutput() {
        harness("pcm").use { h ->
            val p = h.newPlayer()
            h.on { p.load(MediaSource.File(TestMedia.audio.absolutePath)) }
            h.waitFor("the output error") { p.error != null }
            assertEquals(PlayerError.Kind.AUDIO_OUTPUT, h.on { p.error!!.kind })
        }
    }

    @Test
    fun aListEndingInNullPlaysInTimeWithoutAWorkingOutput() {
        harness("pcm,null").use { h ->
            val p = h.newPlayer() as MpvPlatformPlayer
            h.on { p.load(MediaSource.File(TestMedia.audio.absolutePath)) }
            h.waitFor("ready") { p.readyState == ReadyState.READY }
            assertEquals("null", h.on { p.mpvProperty("current-ao") })
            h.on { p.play() }
            val from = h.on { p.positionMs }
            val t0 = System.nanoTime()
            Thread.sleep(1500)
            val moved = h.on { p.positionMs } - from
            val elapsed = (System.nanoTime() - t0) / 1e6
            assertNull(h.on { p.error })
            assertTrue(moved > elapsed - 200 && moved < elapsed + 200, "moved $moved ms in $elapsed ms")
        }
    }
}
