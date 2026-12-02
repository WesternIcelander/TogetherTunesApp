package io.siggi.togethertunes.android.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import io.siggi.togethertunes.shared.offline.MediaReadCancelledException
import io.siggi.togethertunes.shared.offline.MediaReadException
import io.siggi.togethertunes.shared.offline.MediaReader
import io.siggi.togethertunes.shared.player.MediaSource
import kotlinx.coroutines.runBlocking
import java.io.InterruptedIOException

/**
 * Play while downloading on Android (PLAN.md A10): an ExoPlayer [DataSource] over the shared range reader
 * ([MediaReader]) for a [MediaSource.Cached] file, instead of ExoPlayer's own `SimpleCache`, so there is one store
 * format on every platform and the order, the stores and the counting stay in shared.
 *
 * Runs on ExoPlayer's loading thread, which may block: [open] opens a reader and asks for the length (the server's
 * first answer when nothing of the file is here yet), [read] waits for its bytes like a slow stream. ExoPlayer
 * cancels a load (a seek away, a new source, a release) by interrupting that thread: the waiting read's coroutine is
 * cancelled (its urgency goes away) and the read ends with [InterruptedIOException]. [close] lets the file go; the
 * download goes on in background order. A failed read (offline, a timeout, the download failed for good) is a
 * network error for the player's error handling.
 */
@OptIn(UnstableApi::class)
class MediaReaderDataSource(private val source: MediaSource.Cached) : BaseDataSource(true) {
    private var reader: MediaReader? = null
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val r = blocking { source.open() }
        reader = r
        val length = blocking { r.length() }
        if (dataSpec.position > length) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        position = dataSpec.position
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, length - position) else length - position
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val r = reader ?: throw DataSourceException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        val n = blocking { r.read(position, buffer, offset, minOf(length.toLong(), remaining).toInt()) }
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader?.close()
        reader = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }

    /** Runs [block] on this (loading) thread; an interrupt cancels it. */
    private fun <T> blocking(block: suspend () -> T): T = try {
        runBlocking { block() }
    } catch (e: InterruptedException) {
        throw InterruptedIOException("The read was cancelled").also { it.initCause(e) } // not-ui
    } catch (e: MediaReadCancelledException) {
        throw InterruptedIOException("The read was cancelled").also { it.initCause(e) } // not-ui
    } catch (e: MediaReadException) {
        throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
    }

    /** Makes a [MediaReaderDataSource] of [source] for each of ExoPlayer's loads. */
    class Factory(private val source: MediaSource.Cached) : DataSource.Factory {
        override fun createDataSource(): DataSource = MediaReaderDataSource(source)
    }

    companion object {
        /** The URI ExoPlayer names the file by (only for its logs and the extractor's guesses: the name's extension). */
        fun uriOf(source: MediaSource.Cached): Uri =
            Uri.parse("ttcache://" + source.ref.itemId + "/v" + source.ref.mediaVersion + "/" + source.ref.fileName) // not-ui
    }
}
