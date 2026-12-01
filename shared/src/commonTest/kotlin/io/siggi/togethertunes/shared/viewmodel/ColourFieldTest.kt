package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.Hsb
import io.siggi.togethertunes.shared.colour.Rgb
import io.siggi.togethertunes.shared.colour.Scheme
import io.siggi.togethertunes.shared.colour.ThemeColour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The colour settings (`colourpicker.ts`): options, Custom's start, swatches, Simple ↔ Advanced, sliders, previews and warnings. */
class ColourFieldTest {
    @Test
    fun theOptionsAndTheirPreviews() {
        assertEquals(listOf("Default", "Custom"), ColourFields.options(ColourFieldKind.ACCENT).map { it.label })
        assertEquals(listOf("Text colour", "Pink", "Match accent", "Custom"), ColourFields.options(ColourFieldKind.HEART_LIKED).map { it.label })
        val a = AppearancePrefs.DEFAULT
        val accent = ColourFields.state(ColourFieldKind.ACCENT, a)
        assertEquals("default", accent.selected)
        assertFalse(accent.custom)
        assertEquals(ThemeColour.PLATFORM_ACCENT, accent.previewLight)
        val liked = ColourFields.state(ColourFieldKind.HEART_LIKED, a)
        assertEquals("pink", liked.selected)
        assertEquals(ThemeColour.of(Colours.PINK), liked.previewDark)
        assertEquals(ThemeColour.TEXT, ColourFields.state(ColourFieldKind.HEART_UNLIKED, a).previewLight)
        // Match accent previews the accent shown: the platform's, or the custom one per scheme.
        val withAccent = a.copy(accent = ColourPref.Simple(60, 100), heartLiked = HeartPref.Accent)
        val heart = ColourFields.state(ColourFieldKind.HEART_LIKED, withAccent)
        assertEquals("accent", heart.selected)
        assertEquals(ThemeColour.of(Colours.parseHex("#7a7a00")!!), heart.previewLight)
        assertEquals(ThemeColour.of(Colours.parseHex("#ffff00")!!), heart.previewDark)
        assertEquals("Accent colour", accent.label)
        assertEquals(listOf("Liked heart", "Empty heart"), listOf(ColourFieldKind.HEART_LIKED.label, ColourFieldKind.HEART_UNLIKED.label))
    }

    @Test
    fun customStartsFromTheColourShown() {
        val a = AppearancePrefs.DEFAULT
        // Pink's light hue and saturation.
        assertEquals(ColourValue.Custom(Colours.simpleFromHex("#d81b60")), ColourFields.choose(ColourFieldKind.HEART_LIKED, a, ColourFields.CUSTOM))
        // The accent's default: the web's default accent.
        assertEquals(ColourValue.Custom(Colours.simpleFromHex(Colours.hex(Colours.DEFAULT_ACCENT_LIGHT))), ColourFields.choose(ColourFieldKind.ACCENT, a, ColourFields.CUSTOM))
        // A colour already chosen stays.
        val custom = a.copy(accent = ColourPref.Simple(10, 20))
        assertEquals(ColourValue.Custom(ColourPref.Simple(10, 20)), ColourFields.choose(ColourFieldKind.ACCENT, custom, ColourFields.CUSTOM))
        assertEquals(ColourValue.Named("text"), ColourFields.choose(ColourFieldKind.HEART_LIKED, a, "text"))
        // Setting it back.
        assertEquals(HeartPref.Text, ColourFields.withValue(a, ColourFieldKind.HEART_LIKED, ColourValue.Named("text")).heartLiked)
        assertNull(ColourFields.withValue(custom, ColourFieldKind.ACCENT, ColourValue.Named("default")).accent)
    }

    @Test
    fun swatchesModesAndSliders() {
        assertEquals(Colours.SWATCHES.size, ColourFields.swatches.size)
        assertEquals("Preset colour, hue 215", ColourFields.swatches[5].label)
        assertEquals(Colours.SWATCHES[2], ColourFields.swatch(ColourPref.Simple(1, 1), 2))
        // Advanced stays Advanced with the swatch's derived values.
        val adv = ColourFields.swatch(ColourPref.Advanced(Hsb(0, 0, 0), Hsb(0, 0, 0)), 2)
        assertEquals(Colours.toAdvanced(Colours.SWATCHES[2]), adv)
        // Simple → Advanced starts from the derived values; back keeps the light hue and saturation.
        val simple = ColourPref.Simple(60, 100)
        val toAdv = ColourFields.mode(simple, advanced = true)
        assertEquals(Colours.toAdvanced(simple), toAdv)
        assertEquals(Colours.toSimple(toAdv), ColourFields.mode(toAdv, advanced = false))
        // Sliders.
        assertEquals(ColourPref.Simple(200, 100), ColourFields.slide(simple, ColourSlider.H, 200))
        assertEquals(ColourPref.Simple(60, 100), ColourFields.slide(simple, ColourSlider.S, 400))
        val a2 = ColourFields.slide(ColourPref.Advanced(Hsb(1, 2, 3), Hsb(4, 5, 6)), ColourSlider.DARK_B, 90)
        assertEquals(ColourPref.Advanced(Hsb(1, 2, 3), Hsb(4, 5, 90)), a2)
        val st = ColourFields.state(ColourFieldKind.ACCENT, AppearancePrefs(accent = a2))
        assertTrue(st.advanced)
        assertEquals(listOf(1, 2, 3), st.schemeSliders(Scheme.LIGHT).map { it.value })
        assertEquals(listOf(4, 5, 90), st.schemeSliders(Scheme.DARK).map { it.value })
        assertEquals(listOf("Hue", "Saturation"), ColourFields.state(ColourFieldKind.ACCENT, AppearancePrefs(accent = simple)).sliders.map { it.label })
    }

    @Test
    fun advancedWarnsBelowTheContrastButSimpleNever() {
        // Nearly white on the light background, nearly black on the dark one.
        val bad = ColourPref.Advanced(Hsb(0, 0, 98), Hsb(0, 0, 5))
        val st = ColourFields.state(ColourFieldKind.ACCENT, AppearancePrefs(accent = bad))
        assertNotNull(st.warningLight)
        assertTrue(st.warningLight!!.startsWith("Light mode: contrast"))
        assertNotNull(st.warningDark)
        assertEquals(ThemeColour.of(Colours.hsbToRgb(Hsb(0, 0, 98))), st.previewLight)
        val simple = ColourFields.state(ColourFieldKind.ACCENT, AppearancePrefs(accent = ColourPref.Simple(60, 100)))
        assertNull(simple.warningLight)
        assertNull(simple.warningDark)
    }

    @Test
    fun aDraftOnlyMovesThePreview() {
        val a = AppearancePrefs(accent = ColourPref.Simple(0, 100))
        val st = ColourFields.state(ColourFieldKind.ACCENT, a, draft = ColourPref.Simple(120, 100))
        assertEquals(120, st.sliders.first().value)
        assertEquals(ThemeColour.of(Colours.rgb(ColourPref.Simple(120, 100), Scheme.LIGHT)), st.previewLight)
        assertTrue(st.previewLight.rgb != Rgb(0, 0, 0))
    }
}
