package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.CallbackReference
import com.sun.jna.Native
import com.sun.jna.Pointer
import io.siggi.togethertunes.shared.offline.MediaReader
import io.siggi.togethertunes.shared.player.MediaSource
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Play while downloading on desktop (PLAN.md A10): mpv reads [MediaSource.Cached] files through the shared range
 * reader ([MediaReader]) over a stream protocol of its own, `ttcache://`, registered with `mpv_stream_cb_add_ro`
 * ([install]) on every mpv instance. The order of the download, the stores and the counting stay in shared; this is
 * only the adapter: open (the reader and its length), read (blocking, on mpv's stream thread, at least one byte once
 * it is here), seek (just the position: the next read asks there), size, close (lets the file go) and cancel (ends
 * the waiting read at once, and every later one: mpv calls it when it gives the stream up).
 *
 * A player [register]s its source before `loadfile` and gets the URI to load; [unregister] once it loads something
 * else. A read that fails (offline, a timeout, the download failed for good) returns -1, which ends the file with
 * an error that the player reports like a failed stream.
 */
object MpvCacheStreams {
    const val PROTOCOL = "ttcache" // not-ui

    /** The largest single read handed to mpv (it asks for its own buffer size, often 128 KiB or more). */
    private const val MAX_READ = 256 * 1024

    private val sources = ConcurrentHashMap<String, MediaSource.Cached>()
    private val streams = ConcurrentHashMap<Long, Stream>()
    private val nextId = AtomicLong(1)

    private class Stream(val reader: MediaReader, val length: Long) {
        @Volatile var position = 0L

        @Volatile var cancelled = false
        var buffer = ByteArray(0)
    }

    /** The URI that opens [source] through its reader (unique per call). */
    fun register(source: MediaSource.Cached): String {
        val uri = "$PROTOCOL://${nextId.getAndIncrement()}/${source.fileName}"
        sources[uri] = source
        return uri
    }

    /** [uri] no longer opens (the player loaded something else). A stream already open goes on until mpv closes it. */
    fun unregister(uri: String) {
        sources.remove(uri)
    }

    /** Registers `ttcache://` on [mpv] (once per instance, before anything is loaded). */
    internal fun install(mpv: Mpv) {
        val r = mpv.library.mpv_stream_cb_add_ro(mpv.rawHandle, PROTOCOL, null, open)
        if (r < 0) throw MpvException(r, "mpv_stream_cb_add_ro: ${mpv.library.mpv_error_string(r)} ($r)")
    }

    /** How many streams are open (tests). */
    internal val openStreams: Int get() = streams.size

    private fun stream(cookie: Pointer?): Stream? = cookie?.let { streams[Pointer.nativeValue(it)] }

    // The callbacks: static, so they are never collected while an mpv instance can call them.

    private val open = LibMpv.StreamOpenFn { _, uriPointer, info ->
        val uri = uriPointer?.getString(0, "UTF-8") ?: return@StreamOpenFn LibMpv.ERROR_LOADING_FAILED
        val source = sources[uri] ?: return@StreamOpenFn LibMpv.ERROR_LOADING_FAILED
        val reader = try {
            runBlocking { source.open() }
        } catch (_: Exception) {
            return@StreamOpenFn LibMpv.ERROR_LOADING_FAILED
        }
        val length = try {
            runBlocking { reader.length() }
        } catch (_: Exception) {
            reader.close()
            return@StreamOpenFn LibMpv.ERROR_LOADING_FAILED
        }
        val id = nextId.getAndIncrement()
        streams[id] = Stream(reader, length)
        val p = Native.POINTER_SIZE.toLong()
        info.setPointer(0, Pointer(id))
        info.setPointer(p, CallbackReference.getFunctionPointer(read))
        info.setPointer(2 * p, CallbackReference.getFunctionPointer(seek))
        info.setPointer(3 * p, CallbackReference.getFunctionPointer(size))
        info.setPointer(4 * p, CallbackReference.getFunctionPointer(close))
        info.setPointer(5 * p, CallbackReference.getFunctionPointer(cancel))
        0
    }

    private val read = LibMpv.StreamReadFn { cookie, buf, nbytes ->
        val s = stream(cookie) ?: return@StreamReadFn -1L
        if (s.cancelled) return@StreamReadFn -1L
        if (s.position >= s.length) return@StreamReadFn 0L
        val want = minOf(nbytes, MAX_READ.toLong(), s.length - s.position).toInt()
        if (want <= 0) return@StreamReadFn 0L
        if (s.buffer.size < want) s.buffer = ByteArray(maxOf(want, 64 * 1024))
        val n = try {
            runBlocking { s.reader.read(s.position, s.buffer, 0, want) }
        } catch (_: Exception) {
            return@StreamReadFn -1L
        }
        if (n < 0) return@StreamReadFn 0L
        buf.write(0, s.buffer, 0, n)
        s.position += n
        n.toLong()
    }

    private val seek = LibMpv.StreamSeekFn { cookie, offset ->
        val s = stream(cookie) ?: return@StreamSeekFn LibMpv.ERROR_GENERIC.toLong()
        if (s.cancelled || offset < 0 || offset > s.length) return@StreamSeekFn LibMpv.ERROR_GENERIC.toLong()
        s.position = offset
        offset
    }

    private val size = LibMpv.StreamSizeFn { cookie -> stream(cookie)?.length ?: LibMpv.ERROR_UNSUPPORTED.toLong() }

    private val close = LibMpv.StreamVoidFn { cookie ->
        val id = cookie?.let { Pointer.nativeValue(it) } ?: return@StreamVoidFn
        streams.remove(id)?.reader?.close()
    }

    private val cancel = LibMpv.StreamVoidFn { cookie ->
        val s = stream(cookie) ?: return@StreamVoidFn
        s.cancelled = true
        s.reader.cancel()
    }
}
