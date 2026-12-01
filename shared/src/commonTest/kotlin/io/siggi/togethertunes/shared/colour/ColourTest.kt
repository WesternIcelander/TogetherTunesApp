package io.siggi.togethertunes.shared.colour

import io.siggi.togethertunes.shared.colour.Colours.contrast
import io.siggi.togethertunes.shared.colour.Colours.hslToRgb
import io.siggi.togethertunes.shared.colour.Colours.parseHex
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The cases of the web's `colour.test.mjs` (and the examples in api.md), on the port. */
class ColourTest {
    private val light = Scheme.LIGHT
    private val dark = Scheme.DARK

    @Test
    fun conversions() {
        assertEquals(Rgb(255, 0, 0), Colours.hsbToRgb(0.0, 100.0, 100.0))
        assertEquals(Rgb(64, 128, 64), Colours.hsbToRgb(120.0, 50.0, 50.0))
        assertEquals(Rgb(255, 255, 255), Colours.hsbToRgb(240.0, 0.0, 100.0))
        assertEquals(Rgb(0, 0, 0), Colours.hsbToRgb(359.0, 100.0, 0.0))
        assertEquals(Rgb(0, 0, 255), hslToRgb(240.0, 100.0, 50.0))
        assertEquals(Rgb(128, 128, 0), hslToRgb(60.0, 100.0, 25.0))
        assertEquals(Rgb(255, 255, 255), hslToRgb(0.0, 0.0, 100.0))
        val hsl = Colours.rgbToHsl(Rgb(0, 128, 128))
        assertEquals(180, hsl.h.roundToInt())
        assertEquals(100, hsl.s.roundToInt())
        assertEquals(25, hsl.l.roundToInt())
        assertEquals(Hsb(240, 50, 100), Colours.hslToHsb(Hsl(240.0, 100.0, 75.0)))
        assertEquals(Hsb(0, 0, 0), Colours.hslToHsb(Hsl(0.0, 0.0, 0.0)))
        val back = Colours.hsbToHsl(Hsb(240, 50, 100))
        assertEquals(75, back.l.roundToInt())
        assertEquals(100, back.s.roundToInt())
        assertEquals("#0b57d0", Colours.hex(Rgb(11, 87, 208)))
        assertEquals(Rgb(11, 87, 208), parseHex("#0B57d0"))
        assertNull(parseHex("blue"))
        assertEquals(0x0b57d0, Rgb(11, 87, 208).packed)
    }

    @Test
    fun luminanceAndContrast() {
        assertEquals(0.0, Colours.luminance(Rgb(0, 0, 0)))
        assertEquals(1.0, Colours.luminance(Rgb(255, 255, 255)))
        assertEquals(21.0, contrast(Rgb(255, 255, 255), Rgb(0, 0, 0)))
        assertEquals(21.0, contrast(Rgb(0, 0, 0), Rgb(255, 255, 255)))
        assertTrue(abs(contrast(Rgb(118, 118, 118), Rgb(255, 255, 255)) - 4.54) < 0.01)
        assertTrue(contrast(Colours.DEFAULT_ACCENT_LIGHT, Colours.BACKGROUND_LIGHT) >= 4.5)
        assertTrue(contrast(Colours.DEFAULT_ACCENT_DARK, Colours.BACKGROUND_DARK) >= 4.5)
        assertEquals(Rgb(255, 255, 255), Colours.BACKGROUND_LIGHT)
        assertEquals(Rgb(0x1c, 0x1b, 0x22), Colours.BACKGROUND_DARK)
        assertEquals(4.5, Colours.MIN_CONTRAST)
    }

    @Test
    fun simpleColoursReachTheContrastFrom50() {
        data class Case(val h: Int, val s: Int, val ll: Int, val lhex: String, val dl: Int, val dhex: String)
        val cases = listOf(
            Case(60, 100, 24, "#7a7a00", 50, "#ffff00"),
            Case(180, 100, 25, "#008080", 50, "#00ffff"),
            Case(240, 100, 50, "#0000ff", 73, "#7575ff"),
            Case(217, 90, 50, "#0d65f2", 59, "#3880f5"),
            Case(0, 0, 46, "#757575", 52, "#858585"),
            Case(120, 80, 30, "#0f8a0f", 50, "#19e619"),
        )
        for (c in cases) {
            val pref = ColourPref.Simple(c.h, c.s)
            assertEquals(c.ll.toDouble(), Colours.simpleHsl(c.h, c.s, light).l, "light L of ${c.h}/${c.s}")
            assertEquals(c.dl.toDouble(), Colours.simpleHsl(c.h, c.s, dark).l, "dark L of ${c.h}/${c.s}")
            assertEquals(c.lhex, Colours.rgb(pref, light).hex)
            assertEquals(c.dhex, Colours.rgb(pref, dark).hex)
            assertTrue(Colours.contrastOf(pref, light) >= 4.5)
            assertTrue(Colours.contrastOf(pref, dark) >= 4.5)
            if (c.ll < 50) assertTrue(contrast(hslToRgb(c.h.toDouble(), c.s.toDouble(), c.ll + 1.0), Colours.BACKGROUND_LIGHT) < 4.5)
            if (c.dl > 50) assertTrue(contrast(hslToRgb(c.h.toDouble(), c.s.toDouble(), c.dl - 1.0), Colours.BACKGROUND_DARK) < 4.5)
        }
        for (h in 0 until 360 step 7) {
            for (s in 0..100 step 10) {
                val pref = ColourPref.Simple(h, s)
                assertTrue(Colours.contrastOf(pref, light) >= 4.5, "$h/$s")
                assertTrue(Colours.contrastOf(pref, dark) >= 4.5, "$h/$s")
            }
        }
        assertEquals(69, Colours.readableLightness(240, 100, 80, light), "starts at the given lightness, not at 50")
        assertEquals(30, Colours.readableLightness(240, 100, 30, light), "already readable: unchanged")
    }

    @Test
    fun advancedColoursAreUsedAsGiven() {
        val c = ColourPref.Advanced(Hsb(60, 100, 100), Hsb(240, 100, 40))
        assertEquals("#ffff00", Colours.rgb(c, light).hex)
        assertEquals("#000066", Colours.rgb(c, dark).hex)
        assertEquals("1.0:1", Colours.formatContrast(Colours.contrastOf(c, light)))
        val ok = ColourPref.Advanced(Hsb(0, 0, 0), Hsb(0, 0, 100))
        assertTrue(Colours.contrastOf(ok, light) >= 4.5)
        assertTrue(Colours.contrastOf(ok, dark) >= 4.5)
        assertEquals("4.4:1", Colours.formatContrast(4.49), "never rounds up to the limit")
        assertEquals("21.0:1", Colours.formatContrast(21.0))
    }

    @Test
    fun simpleToAdvancedAndBack() {
        assertEquals(
            ColourPref.Advanced(Hsb(240, 100, 100), Hsb(240, 54, 100)),
            Colours.toAdvanced(ColourPref.Simple(240, 100)),
        )
        for ((h, s) in listOf(217 to 90, 60 to 100, 335 to 85)) {
            val simple = ColourPref.Simple(h, s)
            val adv = Colours.toAdvanced(simple)
            for (scheme in Scheme.entries) {
                val a = Colours.rgb(simple, scheme)
                val b = Colours.rgb(adv, scheme)
                assertTrue(abs(a.r - b.r) <= 3 && abs(a.g - b.g) <= 3 && abs(a.b - b.b) <= 3, "$scheme $h: $a vs $b")
            }
        }
        val adv = ColourPref.Advanced(Hsb(200, 50, 100), Hsb(10, 10, 10))
        assertEquals(ColourPref.Simple(200, 100), Colours.toSimple(adv))
        assertSame(adv, Colours.toAdvanced(adv))
        val simple = ColourPref.Simple(1, 2)
        assertSame(simple, Colours.toSimple(simple))
        assertEquals(ColourPref.Simple(338, 78), Colours.simpleFromHex("#d81b60"))
    }

    @Test
    fun theSidebarTintKeepsTheTextReadable() {
        for (scheme in Scheme.entries) {
            val text = Colours.text(scheme)
            val bg = Colours.background(scheme)
            val accents = mutableListOf(Colours.defaultAccent(scheme))
            for (h in 0 until 360 step 15) for (s in listOf(30, 60, 85, 100)) accents += Colours.rgb(ColourPref.Simple(h, s), scheme)
            for (rgb in accents) {
                val tint = Colours.blend(rgb, Colours.SIDEBAR_TINT_ALPHA, bg)
                assertTrue(contrast(text, tint) >= Colours.MIN_CONTRAST, "$scheme $rgb")
                assertTrue(contrast(tint, bg) > 1.2, "$scheme $rgb tint visible")
            }
        }
    }

    @Test
    fun jsRoundingIsHalfUp() {
        assertEquals(3, Colours.jsRound(2.5))
        assertEquals(-2, Colours.jsRound(-2.5))
        assertEquals(1, Colours.jsRound(0.5))
    }
}
