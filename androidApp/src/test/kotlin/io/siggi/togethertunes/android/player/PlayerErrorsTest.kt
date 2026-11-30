package io.siggi.togethertunes.android.player

import androidx.media3.common.PlaybackException
import io.siggi.togethertunes.shared.player.PlayerError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PlayerErrorsTest {
    private fun kind(code: Int, status: Int? = null, file: Boolean = false) = playerErrorFor(code, status, file, "X").kind

    @Test
    fun aRefusedRequestKeepsItsStatus() {
        val e = playerErrorFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, false, "ERROR_CODE_IO_BAD_HTTP_STATUS")
        assertEquals(PlayerError(PlayerError.Kind.HTTP, 403, "HTTP 403"), e)
        assertEquals(404, playerErrorFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404, false, "").httpStatus)
    }

    @Test
    fun networkFailures() {
        assertEquals(PlayerError.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertEquals(PlayerError.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertEquals(PlayerError.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED))
        assertEquals(PlayerError.Kind.NETWORK, kind(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        assertEquals(PlayerError.Kind.HTTP, kind(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
        assertEquals(PlayerError.Kind.HTTP, kind(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE))
    }

    @Test
    fun fileFailures() {
        assertEquals(PlayerError.Kind.FILE, kind(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, file = true))
        assertEquals(PlayerError.Kind.FILE, kind(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, file = true))
        assertEquals(PlayerError.Kind.FILE, kind(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, file = true))
        assertEquals(PlayerError.Kind.FILE, kind(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
    }

    @Test
    fun decodingAndOtherFailures() {
        assertEquals(PlayerError.Kind.DECODE, kind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
        assertEquals(PlayerError.Kind.DECODE, kind(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertEquals(PlayerError.Kind.DECODE, kind(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertEquals(PlayerError.Kind.DECODE, kind(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertEquals(PlayerError.Kind.OTHER, kind(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertEquals(PlayerError.Kind.OTHER, kind(PlaybackException.ERROR_CODE_UNSPECIFIED))
        assertEquals(PlayerError.Kind.OTHER, kind(PlaybackException.ERROR_CODE_DRM_UNSPECIFIED))
    }

    @Test
    fun theMessageIsTheCodeNameWithoutAUrl() {
        val e = playerErrorFor(PlaybackException.ERROR_CODE_DECODING_FAILED, null, false, "ERROR_CODE_DECODING_FAILED")
        assertEquals("ERROR_CODE_DECODING_FAILED", e.message)
        assertNull(e.httpStatus)
    }
}
