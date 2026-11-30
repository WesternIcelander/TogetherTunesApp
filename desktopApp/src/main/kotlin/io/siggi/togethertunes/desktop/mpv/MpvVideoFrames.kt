package io.siggi.togethertunes.desktop.mpv

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.jetbrains.skia.Image
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hands the frames of an [MpvSoftwareRenderer] (render thread) to Compose (UI thread).
 *
 * Each frame is a separate Skia [Image] (native memory, about 3.7 MB at 720p). They aren't left to the garbage
 * collector, which wouldn't notice that much native memory: the UI thread closes every frame older than the one it
 * just drew, since the UI only ever moves forward. (Closing only drops the Java handle's reference; a picture still
 * holding the image keeps it alive in Skia.) A player whose picture isn't shown at the moment (the preload, the
 * outgoing side of a crossfade) has nobody drawing its frames, so [publish] also closes everything but the newest
 * [KEEP] frames; the UI only ever takes the newest one, so it never draws one of those.
 */
class MpvVideoFrames {
    private class Frame(val seq: Long, val skia: Image, val bitmap: ImageBitmap)

    private val queue = ConcurrentLinkedQueue<Frame>()
    @Volatile private var latest: Frame? = null
    private val nextSeq = java.util.concurrent.atomic.AtomicLong()

    /** Frames below this sequence number were published before the last [clear]. */
    @Volatile private var clearedBelow = 0L

    /** Bumped for every new frame; reading it in a draw scope makes Compose redraw. */
    internal val version = mutableLongStateOf(0L)

    /** Frames drawn by the UI (for the stats). */
    @Volatile var framesDrawn = 0L
        private set

    /** Called by the render thread. */
    fun publish(image: Image) {
        val frame = Frame(nextSeq.getAndIncrement(), image, image.toComposeImageBitmap())
        queue.add(frame)
        latest = frame
        version.longValue = frame.seq
        while (true) {
            val head = queue.peek() ?: break
            if (head.seq > frame.seq - KEEP) break
            if (queue.remove(head)) head.skia.close()
        }
    }

    /**
     * Shows nothing until the next frame (a new source was loaded, or the player was emptied). The frames held are
     * closed by the UI's next draw, by the next [publish] or by [close].
     */
    fun clear() {
        clearedBelow = nextSeq.get()
        latest = null
        version.longValue = -(++clears)
    }

    @Volatile private var clears = 0L

    /** UI thread: the frame to draw now, after closing every older one. */
    internal fun takeLatestForDraw(): ImageBitmap? {
        val frame = latest ?: run {
            val below = clearedBelow
            while (true) {
                val head = queue.peek() ?: break
                if (head.seq >= below) break
                if (queue.remove(head)) head.skia.close()
            }
            return null
        }
        while (true) {
            val head = queue.peek() ?: break
            if (head.seq >= frame.seq) break
            if (queue.remove(head)) head.skia.close()
        }
        framesDrawn++
        return frame.bitmap
    }

    /** Closes every frame still held. Call after the renderer has stopped. */
    fun close() {
        latest = null
        while (true) queue.poll()?.skia?.close() ?: break
    }
}

private const val KEEP = 3L

/** Draws the latest frame of [frames], scaled to fit with black bars. */
@Composable
fun MpvVideo(frames: MpvVideoFrames, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawRect(Color.Black)
        frames.version.longValue // redraw on every new frame
        val image = frames.takeLatestForDraw() ?: return@Canvas
        val scale = min(size.width / image.width, size.height / image.height)
        val w = image.width * scale
        val h = image.height * scale
        val offset = Offset((size.width - w) / 2, (size.height - h) / 2)
        drawImage(
            image,
            dstOffset = IntOffset(offset.x.roundToInt(), offset.y.roundToInt()),
            dstSize = IntSize(w.roundToInt(), h.roundToInt()),
        )
    }
}
