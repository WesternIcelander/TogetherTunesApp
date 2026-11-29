package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport

/**
 * Renders an [Mpv] instance's video through libmpv's software render API (`MPV_RENDER_API_TYPE_SW`).
 *
 * mpv's update callback only wakes a dedicated render thread (the callback must not call the render API). That
 * thread asks `mpv_render_context_update` whether a new frame is due, renders it as `bgr0` straight into the pixels
 * of a Skia [Bitmap] (no intermediate buffer), copies it into an immutable Skia [Image] and hands that to [onFrame].
 * mpv times the frames to the audio clock itself (`BLOCK_FOR_TARGET_TIME`, on by default): the render call waits
 * until the frame's display time, which is why it runs on its own thread.
 *
 * The frame size follows [targetSize] (called before each frame, e.g. the video size or the view's pixel size);
 * mpv scales and letterboxes into it.
 *
 * Create it after `vo=libmpv` is set and the instance is initialized, but before a file plays.
 */
class MpvSoftwareRenderer(
    private val mpv: Mpv,
    private val targetSize: () -> Pair<Int, Int>?,
    private val onFrame: (Image) -> Unit,
) : AutoCloseable {
    private val lib = mpv.library
    private val ctx: Pointer
    private val thread: Thread
    @Volatile private var running = true
    @Volatile private var pending = true

    /** Frames rendered, and the time spent in `mpv_render_context_render` plus the copy (for the stats). */
    val framesRendered = AtomicLong()
    val renderNanos = AtomicLong()

    // Kept in a field: JNA callbacks must stay strongly reachable while mpv may call them.
    private val updateCallback = LibMpv.RenderUpdateCallback {
        pending = true
        LockSupport.unpark(thread)
    }

    // Native strings and params that live as long as the context.
    private val apiType = Memory(8).apply { setString(0, LibMpv.RENDER_API_TYPE_SW, "US-ASCII") }
    private val format = Memory(8).apply { setString(0, "bgr0", "US-ASCII") }

    init {
        val params = MpvRenderParams(LibMpv.RENDER_PARAM_API_TYPE to apiType)
        val ref = PointerByReference()
        val result = lib.mpv_render_context_create(ref, mpv.rawHandle, params.memory)
        if (result < 0) throw MpvException(result, "mpv_render_context_create: ${lib.mpv_error_string(result)}")
        ctx = ref.value
        thread = Thread({ renderLoop() }, "mpv-render").apply { isDaemon = true }
        lib.mpv_render_context_set_update_callback(ctx, updateCallback, null)
        thread.start()
    }

    private fun renderLoop() {
        var bitmap: Bitmap? = null
        val size = Memory(8)
        val stride = Memory(Native.SIZE_T_SIZE.toLong())
        while (running) {
            if (!pending) {
                LockSupport.park(this)
                continue
            }
            pending = false
            val flags = lib.mpv_render_context_update(ctx)
            if (flags and LibMpv.RENDER_UPDATE_FRAME == 0L) continue
            val (w, h) = targetSize()?.takeIf { it.first > 0 && it.second > 0 } ?: continue
            val start = System.nanoTime()
            if (bitmap == null || bitmap.width != w || bitmap.height != h) {
                bitmap?.close()
                bitmap = Bitmap().apply {
                    allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.OPAQUE))
                }
            }
            val pixels = bitmap.peekPixels() ?: continue
            size.setInt(0, w)
            size.setInt(4, h)
            if (Native.SIZE_T_SIZE == 8) stride.setLong(0, bitmap.rowBytes.toLong()) else stride.setInt(0, bitmap.rowBytes)
            val params = MpvRenderParams(
                LibMpv.RENDER_PARAM_SW_SIZE to size,
                LibMpv.RENDER_PARAM_SW_FORMAT to format,
                LibMpv.RENDER_PARAM_SW_STRIDE to stride,
                LibMpv.RENDER_PARAM_SW_POINTER to Pointer(pixels.addr),
            )
            val result = lib.mpv_render_context_render(ctx, params.memory)
            pixels.close()
            if (result < 0) continue
            // "bgr0": the 4th byte is undefined, which the OPAQUE alpha type ignores.
            bitmap.notifyPixelsChanged()
            val image = Image.makeFromBitmap(bitmap) // copies: the bitmap is mutable and reused
            renderNanos.addAndGet(System.nanoTime() - start)
            framesRendered.incrementAndGet()
            onFrame(image)
        }
        bitmap?.close()
    }

    /** Frees the render context. Must happen before [Mpv.close]. */
    override fun close() {
        if (!running) return
        lib.mpv_render_context_set_update_callback(ctx, null, null)
        running = false
        LockSupport.unpark(thread)
        thread.join(2000)
        lib.mpv_render_context_free(ctx)
    }
}

/**
 * A NULL-terminated `mpv_render_param[]`: `{ enum mpv_render_param_type type; void *data; }` per entry, 16 bytes on
 * 64-bit platforms.
 */
internal class MpvRenderParams(vararg params: Pair<Int, Pointer>) {
    private val entrySize = 2L * Native.POINTER_SIZE
    val memory = Memory(entrySize * (params.size + 1)).apply {
        clear()
        params.forEachIndexed { i, (type, data) ->
            setInt(i * entrySize, type)
            setPointer(i * entrySize + Native.POINTER_SIZE, data)
        }
    }
}
