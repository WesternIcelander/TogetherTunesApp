package io.siggi.togethertunes.shared.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The profile picture crop: `avatarcrop.test.mjs` ported. */
class AvatarCropTest {
    private val m = AvatarCrop

    @Test
    fun fitTheWholeImageFitsSmallImagesAreEnlarged() {
        assertEquals(0.5, m.fitScale(800, 500, 400.0, 400.0))
        assertEquals(0.5, m.fitScale(500, 800, 400.0, 400.0))
        assertEquals(4.0, m.fitScale(100, 50, 400.0, 400.0))
        assertEquals(1.0, m.fitScale(0, 50, 400.0, 400.0))
    }

    @Test
    fun initialCropTheLargestCentredSquare() {
        assertEquals(Crop(150, 0, 500), m.initialCrop(800, 500))
        assertEquals(Crop(0, 150, 500), m.initialCrop(500, 800))
        assertEquals(Crop(0, 0, 300), m.initialCrop(301, 300))
        assertEquals(Crop(0, 0, 64), m.initialCrop(64, 64))
    }

    @Test
    fun minimumSize() {
        assertEquals(32, m.minSize(800, 500))
        assertEquals(20, m.minSize(20, 500))
    }

    @Test
    fun clampWholePixelsInsideTheImage() {
        assertEquals(Crop(0, 0, 500), m.clampCrop(-10.0, 600.0, 1000.0, 800, 500))
        assertEquals(Crop(768, 468, 32), m.clampCrop(790.0, 490.0, 5.0, 800, 500))
        assertEquals(Crop(10, 21, 101), m.clampCrop(10.4, 20.6, 100.5, 800, 500))
    }

    @Test
    fun moveByTheDragNeverOutOfTheImage() {
        val start = Crop(150, 0, 500)
        assertEquals(Crop(250, 0, 500), m.moveCrop(start, 100.0, 0.0, 800, 500))
        assertEquals(Crop(300, 0, 500), m.moveCrop(start, 1000.0, 50.0, 800, 500))
        assertEquals(Crop(0, 0, 500), m.moveCrop(start, -1000.0, -50.0, 800, 500))
        assertEquals(Crop(130, 60, 100), m.moveCrop(Crop(100, 100, 100), 30.0, -40.0, 800, 500))
    }

    @Test
    fun resizeFromTheBottomRightCorner() {
        val start = Crop(100, 100, 200)
        assertEquals(Crop(100, 100, 250), m.resizeCorner(start, CropCorner.SE, 50.0, 50.0, 800, 500))
        assertEquals(Crop(100, 100, 250), m.resizeCorner(start, CropCorner.SE, 100.0, 0.0, 800, 500))
        assertEquals(Crop(100, 100, 400), m.resizeCorner(start, CropCorner.SE, 1000.0, 1000.0, 800, 500))
        assertEquals(Crop(100, 100, 32), m.resizeCorner(start, CropCorner.SE, -1000.0, -1000.0, 800, 500))
    }

    @Test
    fun resizeFromTheOtherCorners() {
        val start = Crop(100, 100, 200)
        assertEquals(Crop(50, 50, 250), m.resizeCorner(start, CropCorner.NW, -50.0, -50.0, 800, 500))
        assertEquals(Crop(0, 0, 300), m.resizeCorner(start, CropCorner.NW, -1000.0, -1000.0, 800, 500))
        assertEquals(Crop(160, 160, 140), m.resizeCorner(start, CropCorner.NW, 60.0, 60.0, 800, 500))
        assertEquals(Crop(100, 60, 240), m.resizeCorner(start, CropCorner.NE, 40.0, -40.0, 800, 500))
        assertEquals(Crop(100, 0, 300), m.resizeCorner(start, CropCorner.NE, 1000.0, -1000.0, 800, 500))
        assertEquals(Crop(60, 100, 240), m.resizeCorner(start, CropCorner.SW, -40.0, 40.0, 800, 500))
        assertEquals(Crop(0, 100, 300), m.resizeCorner(start, CropCorner.SW, -1000.0, 1000.0, 800, 500))
    }

    @Test
    fun everyResizeStaysSquareAndInside() {
        for (corner in CropCorner.entries) {
            for ((dx, dy) in listOf(-999.0 to -999.0, 999.0 to 999.0, -999.0 to 999.0, 999.0 to -999.0, 3.0 to 7.0, -13.0 to 2.0)) {
                val c = m.resizeCorner(Crop(37, 12, 77), corner, dx, dy, 300, 120)
                assertTrue(c.x >= 0 && c.y >= 0 && c.x + c.size <= 300 && c.y + c.size <= 120, "$corner $dx $dy $c")
                assertTrue(c.size >= 32, "$c")
            }
        }
    }

    @Test
    fun keysMoveAndResize() {
        val c = Crop(100, 100, 200)
        assertEquals(5, m.keyStep(800, 500))
        assertEquals(1, m.keyStep(40, 40))
        assertEquals(Crop(105, 100, 200), m.keyCrop(c, CropKey.RIGHT, false, 800, 500))
        assertEquals(Crop(95, 100, 200), m.keyCrop(c, CropKey.LEFT, false, 800, 500))
        assertEquals(Crop(100, 95, 200), m.keyCrop(c, CropKey.UP, false, 800, 500))
        assertEquals(Crop(100, 105, 200), m.keyCrop(c, CropKey.DOWN, false, 800, 500))
        assertEquals(Crop(95, 95, 210), m.keyCrop(c, CropKey.RIGHT, true, 800, 500))
        assertEquals(Crop(105, 105, 190), m.keyCrop(c, CropKey.UP, true, 800, 500))
        assertEquals(Crop(0, 0, 500), m.keyCrop(Crop(0, 0, 500), CropKey.DOWN, true, 800, 500))
        assertEquals(Crop(0, 0, 100), m.keyCrop(Crop(0, 0, 100), CropKey.LEFT, false, 800, 500))
    }

    @Test
    fun hitTestCornersInsideAndOutside() {
        val c = Crop(100, 100, 200)
        assertEquals(CropGrab.Corner(CropCorner.NW), m.hitTest(c, 0.5, 52.0, 48.0, 12.0))
        assertEquals(CropGrab.Corner(CropCorner.NE), m.hitTest(c, 0.5, 150.0, 50.0, 12.0))
        assertEquals(CropGrab.Corner(CropCorner.SW), m.hitTest(c, 0.5, 45.0, 155.0, 12.0))
        assertEquals(CropGrab.Corner(CropCorner.SE), m.hitTest(c, 0.5, 160.0, 160.0, 12.0))
        assertEquals(CropGrab.Move, m.hitTest(c, 0.5, 100.0, 100.0, 12.0))
        assertNull(m.hitTest(c, 0.5, 10.0, 10.0, 12.0))
        assertNull(m.hitTest(c, 0.5, 170.0, 100.0, 12.0))
    }

    @Test
    fun uploadSizeAndText() {
        assertEquals(300, m.uploadSize(Crop(0, 0, 300)))
        assertEquals(512, m.uploadSize(Crop(0, 0, 2000)))
        assertEquals("30 by 30 pixels at 1, 2 of 40 by 50", m.cropText(Crop(1, 2, 30), 40, 50))
    }
}
