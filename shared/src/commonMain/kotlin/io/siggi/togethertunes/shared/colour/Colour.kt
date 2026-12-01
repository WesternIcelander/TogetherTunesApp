package io.siggi.togethertunes.shared.colour

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// The accent colour and heart colours (port of ../web/src/colour.ts; the algorithm and constants are in
// ../plan/docs/api.md#user-preference-colours). Pure logic: colour conversions, WCAG contrast, and how a
// simple colour gets its lightness in each scheme, so the apps compute exactly the web's colours.
//
// A colour preference is either
// - simple: hue (0–359) and saturation (0–100, HSL). Each scheme gets its own lightness: starting at 50,
//   the lightness moves away from that scheme's background one step at a time until text in that colour
//   reaches 4.5:1 against it.
// - advanced: hue, saturation and brightness (HSB) for light and for dark, used as given.
//
// Rounding follows JavaScript's Math.round (half up), not Kotlin's round (half even), so the channels match.

/** The light or the dark colour scheme. */
enum class Scheme {
    LIGHT,
    DARK,
    ;

    companion object {
        fun of(dark: Boolean): Scheme = if (dark) DARK else LIGHT
    }
}

/** An sRGB colour, channels 0–255. */
data class Rgb(val r: Int, val g: Int, val b: Int) {
    /** `0xRRGGBB`. */
    val packed: Int get() = (r shl 16) or (g shl 8) or b

    /** "#rrggbb". */
    val hex: String get() = Colours.hex(this)

    override fun toString(): String = hex
}

/** HSB (HSV): hue 0–359, saturation and brightness 0–100. */
data class Hsb(val h: Int, val s: Int, val b: Int)

/** HSL (unrounded): hue 0–360, saturation and lightness 0–100. */
data class Hsl(val h: Double, val s: Double, val l: Double)

/** A colour preference (the server's `{mode: "simple", h, s}` or `{mode: "advanced", light, dark}`). */
sealed class ColourPref {
    data class Simple(val h: Int, val s: Int) : ColourPref()

    data class Advanced(val light: Hsb, val dark: Hsb) : ColourPref()
}

/** The colour conversions and the contrast rule (`colour.ts`). */
object Colours {
    /** The backgrounds text is measured against: white, and the lighter of the browsers' dark canvases. */
    val BACKGROUND_LIGHT = Rgb(255, 255, 255)
    val BACKGROUND_DARK = Rgb(0x1c, 0x1b, 0x22)

    /** The contrast text in a colour must reach (WCAG AA for normal text). */
    const val MIN_CONTRAST = 4.5

    /** The web's default accent (its link colours); the apps keep the platform's own tint instead. */
    val DEFAULT_ACCENT_LIGHT = Rgb(0x0b, 0x57, 0xd0)
    val DEFAULT_ACCENT_DARK = Rgb(0x8a, 0xb4, 0xf8)

    /** The opacity of the sidebar's mark on the open view, playlist or room: the accent over the background. */
    const val SIDEBAR_TINT_ALPHA = 0.3

    /** The pink of the liked heart. */
    val PINK = Rgb(0xd8, 0x1b, 0x60)

    /** The web's text colour of each scheme (the preview of the "text" heart option). */
    val TEXT_LIGHT = Rgb(0x1f, 0x1f, 0x1f)
    val TEXT_DARK = Rgb(0xe8, 0xe8, 0xe8)

    /** Preset swatches (simple colours) offered next to the sliders. */
    val SWATCHES: List<ColourPref> = listOf(0, 25, 48, 130, 175, 215, 265, 300, 335).map { ColourPref.Simple(it, 85) }

    fun background(scheme: Scheme): Rgb = if (scheme == Scheme.LIGHT) BACKGROUND_LIGHT else BACKGROUND_DARK

    fun defaultAccent(scheme: Scheme): Rgb = if (scheme == Scheme.LIGHT) DEFAULT_ACCENT_LIGHT else DEFAULT_ACCENT_DARK

    fun text(scheme: Scheme): Rgb = if (scheme == Scheme.LIGHT) TEXT_LIGHT else TEXT_DARK

    /** JavaScript's Math.round (half towards +∞). */
    internal fun jsRound(x: Double): Int = floor(x + 0.5).toInt()

    private fun clamp(x: Double, lo: Double, hi: Double): Double = min(hi, max(lo, x))
    private fun clamp(x: Int, lo: Int, hi: Int): Int = min(hi, max(lo, x))
    private fun channel(x: Double): Int = clamp(jsRound(x * 255), 0, 255)

    /** HSB (h 0–360, s and b 0–100) → sRGB. */
    fun hsbToRgb(h: Double, s: Double, b: Double): Rgb {
        val sv = s / 100
        val v = b / 100
        fun f(n: Int): Double {
            val k = (n + h / 60) % 6
            return v - v * sv * max(0.0, min(min(k, 4 - k), 1.0))
        }
        return Rgb(channel(f(5)), channel(f(3)), channel(f(1)))
    }

    fun hsbToRgb(c: Hsb): Rgb = hsbToRgb(c.h.toDouble(), c.s.toDouble(), c.b.toDouble())

    /** HSL (h 0–360, s and l 0–100) → sRGB. */
    fun hslToRgb(h: Double, s: Double, l: Double): Rgb {
        val sl = s / 100
        val ll = l / 100
        val a = sl * min(ll, 1 - ll)
        fun f(n: Int): Double {
            val k = (n + h / 30) % 12
            return ll - a * max(-1.0, min(min(k - 3, 9 - k), 1.0))
        }
        return Rgb(channel(f(0)), channel(f(8)), channel(f(4)))
    }

    fun hslToRgb(c: Hsl): Rgb = hslToRgb(c.h, c.s, c.l)

    /** sRGB → HSL (unrounded). */
    fun rgbToHsl(rgb: Rgb): Hsl {
        val r = rgb.r / 255.0
        val g = rgb.g / 255.0
        val b = rgb.b / 255.0
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2
        val d = mx - mn
        var h = 0.0
        if (d > 0) {
            h = when (mx) {
                r -> ((g - b) / d) % 6
                g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            }
            h *= 60
            if (h < 0) h += 360
        }
        val s = if (d == 0.0) 0.0 else d / (1 - abs(2 * l - 1))
        return Hsl(h, s * 100, l * 100)
    }

    /** HSL → HSB, rounded to whole numbers (hue 0–359), the form the advanced picker holds. */
    fun hslToHsb(c: Hsl): Hsb {
        val s = c.s / 100
        val l = c.l / 100
        val b = l + s * min(l, 1 - l)
        val sb = if (b == 0.0) 0.0 else 2 * (1 - l / b)
        return Hsb(jsRound(c.h) % 360, jsRound(sb * 100), jsRound(b * 100))
    }

    /** HSB → HSL (unrounded). */
    fun hsbToHsl(c: Hsb): Hsl {
        val s = c.s / 100.0
        val b = c.b / 100.0
        val l = b * (1 - s / 2)
        val sl = if (l == 0.0 || l == 1.0) 0.0 else (b - l) / min(l, 1 - l)
        return Hsl(c.h.toDouble(), sl * 100, l * 100)
    }

    fun hex(rgb: Rgb): String =
        "#" + listOf(rgb.r, rgb.g, rgb.b).joinToString("") { it.toString(16).padStart(2, '0') }

    private val HEX = Regex("^#([0-9a-fA-F]{2})([0-9a-fA-F]{2})([0-9a-fA-F]{2})$")

    /** "#rrggbb" → sRGB (null when it isn't one). */
    fun parseHex(s: String): Rgb? {
        val m = HEX.matchEntire(s) ?: return null
        return Rgb(m.groupValues[1].toInt(16), m.groupValues[2].toInt(16), m.groupValues[3].toInt(16))
    }

    /** A simple colour with the hue and saturation of [hexLight] (where the custom picker starts). */
    fun simpleFromHex(hexLight: String): ColourPref {
        val hsl = rgbToHsl(parseHex(hexLight) ?: Rgb(0, 0, 0))
        return ColourPref.Simple(jsRound(hsl.h) % 360, jsRound(hsl.s))
    }

    /** WCAG relative luminance. */
    fun luminance(rgb: Rgb): Double {
        fun lin(c: Int): Double {
            val v = c / 255.0
            return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * lin(rgb.r) + 0.7152 * lin(rgb.g) + 0.0722 * lin(rgb.b)
    }

    /** WCAG contrast ratio (1–21). */
    fun contrast(a: Rgb, b: Rgb): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /**
     * The whole lightness, starting at [start] and moving one step at a time away from the scheme's background,
     * at which hsl(h, s, l) reaches [MIN_CONTRAST] against it; [start] itself when it already does.
     */
    fun readableLightness(h: Int, s: Int, start: Int, scheme: Scheme): Int {
        val bg = background(scheme)
        val step = if (scheme == Scheme.LIGHT) -1 else 1
        var l = clamp(start, 0, 100)
        while (l in 1..99 && contrast(hslToRgb(h.toDouble(), s.toDouble(), l.toDouble()), bg) < MIN_CONTRAST) l += step
        return l
    }

    /** A simple colour in a scheme, as HSL (lightness from [readableLightness], starting at 50). */
    fun simpleHsl(h: Int, s: Int, scheme: Scheme): Hsl =
        Hsl(h.toDouble(), s.toDouble(), readableLightness(h, s, 50, scheme).toDouble())

    /** The sRGB a colour preference gives in a scheme. */
    fun rgb(c: ColourPref, scheme: Scheme): Rgb = when (c) {
        is ColourPref.Simple -> hslToRgb(simpleHsl(c.h, c.s, scheme))
        is ColourPref.Advanced -> hsbToRgb(if (scheme == Scheme.LIGHT) c.light else c.dark)
    }

    /** The contrast of a colour against a scheme's background. */
    fun contrastOf(c: ColourPref, scheme: Scheme): Double = contrast(rgb(c, scheme), background(scheme))

    /** The same colour as an advanced one (simple → the derived values of each scheme). */
    fun toAdvanced(c: ColourPref): ColourPref.Advanced = when (c) {
        is ColourPref.Advanced -> c
        is ColourPref.Simple -> ColourPref.Advanced(
            hslToHsb(simpleHsl(c.h, c.s, Scheme.LIGHT)),
            hslToHsb(simpleHsl(c.h, c.s, Scheme.DARK)),
        )
    }

    /** An advanced colour as a simple one: the light scheme's hue and (HSL) saturation. */
    fun toSimple(c: ColourPref): ColourPref.Simple = when (c) {
        is ColourPref.Simple -> c
        is ColourPref.Advanced -> ColourPref.Simple(c.light.h, jsRound(hsbToHsl(c.light).s))
    }

    /** [c] at [alpha] over [over] (each channel rounded), e.g. the sidebar's tint over the background. */
    fun blend(c: Rgb, alpha: Double, over: Rgb): Rgb = Rgb(
        jsRound(c.r * alpha + over.r * (1 - alpha)),
        jsRound(c.g * alpha + over.g * (1 - alpha)),
        jsRound(c.b * alpha + over.b * (1 - alpha)),
    )

    /** "4.2:1" (never rounded up to the limit). */
    fun formatContrast(ratio: Double): String {
        val tenths = floor(ratio * 10).toInt()
        return "" + tenths / 10 + "." + tenths % 10 + ":1"
    }
}
