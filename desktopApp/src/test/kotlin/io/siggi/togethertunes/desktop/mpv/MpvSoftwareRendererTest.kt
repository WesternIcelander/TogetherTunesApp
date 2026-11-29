package io.siggi.togethertunes.desktop.mpv

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Runs real libmpv (skipped where it isn't installed): plays a generated test pattern (`av://lavfi:`, no file needed)
 * without sound output and checks that the software renderer delivers non-black frames of the requested size, and
 * that properties, commands and observed properties work.
 */
class MpvSoftwareRendererTest {
    private fun newMpv(): Mpv {
        val loaded = LibMpvLocator.loadOrNull()
        assumeTrue(loaded != null, "libmpv not installed")
        return Mpv(loaded!!.lib).apply {
            setOption("vo", "libmpv")
            setOption("ao", "null")
            setOption("terminal", "no")
            setOption("keep-open", "yes")
            initialize()
        }
    }

    @Test
    fun rendersFramesOfTheTargetSize() {
        val mpv = newMpv()
        val got = AtomicReference<Image>()
        val frames = CountDownLatch(10)
        val renderer = MpvSoftwareRenderer(mpv, { 320 to 180 }) { image ->
            got.getAndSet(image)?.close()
            frames.countDown()
        }
        val loaded = CountDownLatch(1)
        mpv.addEventListener { id, _ -> if (id == LibMpv.EVENT_FILE_LOADED) loaded.countDown() }
        mpv.startEventLoop()
        try {
            mpv.command("loadfile", "av://lavfi:testsrc2=size=640x360:rate=30")
            assertTrue(loaded.await(10, TimeUnit.SECONDS), "file loaded")
            assertTrue(frames.await(10, TimeUnit.SECONDS), "10 frames rendered")
            val image = assertNotNull(got.get())
            assertEquals(320, image.width)
            assertEquals(180, image.height)
            val bitmap = Bitmap.makeFromImage(image)
            var bright = 0
            for (y in 0 until 180 step 10) for (x in 0 until 320 step 10) {
                val c = bitmap.getColor(x, y)
                if ((c shr 16 and 0xff) + (c shr 8 and 0xff) + (c and 0xff) > 150) bright++
            }
            assertTrue(bright > 50, "the test pattern is visible ($bright bright samples)")
            bitmap.close()
            assertEquals(640L, mpv.getLong("width"))
        } finally {
            renderer.close()
            mpv.close()
            got.get()?.close()
        }
    }

    @Test
    fun propertiesCommandsAndObservers() {
        val mpv = newMpv()
        val positions = CountDownLatch(3)
        val pauseSeen = CountDownLatch(1)
        mpv.observe("time-pos", LibMpv.FORMAT_DOUBLE) { if (it is Double) positions.countDown() }
        mpv.observe("pause", LibMpv.FORMAT_FLAG) { if (it == true) pauseSeen.countDown() }
        val renderer = MpvSoftwareRenderer(mpv, { 64 to 36 }) { it.close() }
        mpv.startEventLoop()
        try {
            mpv.command("loadfile", "av://lavfi:testsrc2=size=320x180:rate=30")
            assertTrue(positions.await(10, TimeUnit.SECONDS), "time-pos observed")
            mpv.setProperty("speed", 1.05)
            assertEquals(1.05, mpv.getDouble("speed")!!, 1e-9)
            mpv.setProperty("pause", true)
            assertTrue(pauseSeen.await(5, TimeUnit.SECONDS), "pause observed")
            assertEquals(true, mpv.getFlag("pause"))
            assertEquals("yes", mpv.getString("pause"))
            mpv.setProperty("volume", "50")
            assertEquals(50.0, mpv.getDouble("volume")!!, 1e-9)
        } finally {
            renderer.close()
            mpv.close()
        }
    }
}
