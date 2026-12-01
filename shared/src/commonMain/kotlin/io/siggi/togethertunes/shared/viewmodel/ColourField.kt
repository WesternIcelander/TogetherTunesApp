package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.ColourRole
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.Hsb
import io.siggi.togethertunes.shared.colour.Rgb
import io.siggi.togethertunes.shared.colour.Scheme
import io.siggi.togethertunes.shared.colour.ThemeColour

// The colour settings in Settings → Preferences (the web's `colourpicker.ts`): the accent and the two hearts. Each is
// a choice of its options plus Custom; Custom offers the preset swatches, Simple (hue and saturation; a readable
// brightness per scheme) and Advanced (HSB for light and for dark, used as given, with a contrast warning below
// 4.5:1). A preview shows the colour on the light and the dark background. The platforms draw [ColourFieldState]
// with their own controls; sliders preview while dragging and save when let go.

/** The three colour settings. */
enum class ColourFieldKind(val label: String, val defaultOption: String, val help: String?) {
    ACCENT(
        "Accent colour", ColourFields.DEFAULT,
        "Links, selected tabs and highlights, the sliders, focus rings and the play buttons. Simple keeps a hue and" +
            " saturation and picks a readable brightness for light and dark mode; Advanced sets each mode yourself.",
    ),
    HEART_LIKED("Liked heart", "pink", null), // not-ui (option value)
    HEART_UNLIKED("Empty heart", "text", null), // not-ui (option value)
}

/** A colour setting's value: one of its named options, or a colour. */
sealed class ColourValue {
    data class Named(val option: String) : ColourValue()

    data class Custom(val colour: ColourPref) : ColourValue()
}

/** A slider of the custom picker; [scheme] null: Simple's (both schemes). */
enum class ColourSlider(val label: String, val max: Int, val scheme: Scheme?) {
    H("Hue", 359, null),
    S("Saturation", 100, null),
    LIGHT_H("Hue", 359, Scheme.LIGHT),
    LIGHT_S("Saturation", 100, Scheme.LIGHT),
    LIGHT_B("Brightness", 100, Scheme.LIGHT),
    DARK_H("Hue", 359, Scheme.DARK),
    DARK_S("Saturation", 100, Scheme.DARK),
    DARK_B("Brightness", 100, Scheme.DARK),
}

/** One slider and its value. */
data class SliderState(val slider: ColourSlider, val value: Int) {
    val label: String get() = slider.label
    val max: Int get() = slider.max
}

/** A preset swatch: its colour in the light scheme (the button's), and its label. */
data class ColourSwatch(val index: Int, val light: Rgb, val label: String)

/** What a colour setting shows. */
data class ColourFieldState(
    val kind: ColourFieldKind,
    /** The named options with their labels, then Custom. */
    val options: List<PrefOption>,
    /** The option chosen ([ColourFields.CUSTOM] for a colour). */
    val selected: String,
    /** The colour shown while Custom is chosen (the dragged one while a slider moves). */
    val colour: ColourPref?,
    /** The sliders of the mode shown (Simple: hue and saturation; Advanced: light, then dark). */
    val sliders: List<SliderState>,
    val previewLight: ThemeColour,
    val previewDark: ThemeColour,
    val warningLight: String?,
    val warningDark: String?,
) {
    val label: String get() = kind.label
    val help: String? get() = kind.help
    val custom: Boolean get() = colour != null
    val advanced: Boolean get() = colour is ColourPref.Advanced
    val swatches: List<ColourSwatch> get() = ColourFields.swatches
    val modes: List<PrefOption> get() = ColourFields.MODES
    val mode: String get() = if (advanced) ColourFields.ADVANCED else ColourFields.SIMPLE

    /** The light scheme's sliders, then the dark scheme's (Advanced); empty in Simple. */
    fun schemeSliders(scheme: Scheme): List<SliderState> = sliders.filter { it.slider.scheme == scheme }
}

object ColourFields {
    const val DEFAULT = "default" // not-ui (option value)
    const val CUSTOM = "custom" // not-ui (option value)
    const val SIMPLE = "simple" // not-ui (mode value)
    const val ADVANCED = "advanced" // not-ui (mode value)
    const val DEFAULT_BUTTON = "Default"
    const val LIGHT = "Light"
    const val DARK = "Dark"
    const val LIGHT_MODE = "Light mode"
    const val DARK_MODE = "Dark mode"
    const val SAMPLE_TEXT = "Sample text"
    const val COLOUR_MODE = "Colour mode"
    const val PRESETS = "Preset colours"

    val MODES = listOf(PrefOption(SIMPLE, "Simple: hue and saturation"), PrefOption(ADVANCED, "Advanced: light and dark mode separately"))

    val swatches: List<ColourSwatch> = Colours.SWATCHES.mapIndexed { i, sw ->
        val hue = (sw as? ColourPref.Simple)?.h ?: 0
        ColourSwatch(i, Colours.rgb(sw, Scheme.LIGHT), "Preset colour, hue $hue")
    }

    /** The named options of [kind] (Custom comes after them). */
    fun options(kind: ColourFieldKind): List<PrefOption> = when (kind) {
        ColourFieldKind.ACCENT -> listOf(PrefOption(DEFAULT, "Default"))
        else -> HeartChoice.entries.filter { it != HeartChoice.CUSTOM }.map { PrefOption(heartWire(it), it.label) }
    } + PrefOption(CUSTOM, HeartChoice.CUSTOM.label)

    private fun heartWire(c: HeartChoice): String = when (c) {
        HeartChoice.TEXT -> "text" // not-ui
        HeartChoice.PINK -> "pink" // not-ui
        HeartChoice.ACCENT -> "accent" // not-ui
        HeartChoice.CUSTOM -> CUSTOM
    }

    /** [kind]'s stored value in [a]. */
    fun valueOf(kind: ColourFieldKind, a: AppearancePrefs): ColourValue = when (kind) {
        ColourFieldKind.ACCENT -> a.accent?.let { ColourValue.Custom(it) } ?: ColourValue.Named(DEFAULT)
        ColourFieldKind.HEART_LIKED -> heartValue(a.heartLiked)
        ColourFieldKind.HEART_UNLIKED -> heartValue(a.heartUnliked)
    }

    private fun heartValue(h: HeartPref): ColourValue = when (h) {
        HeartPref.Text -> ColourValue.Named("text") // not-ui
        HeartPref.Pink -> ColourValue.Named("pink") // not-ui
        HeartPref.Accent -> ColourValue.Named("accent") // not-ui
        is HeartPref.Custom -> ColourValue.Custom(h.colour)
    }

    private fun heartPref(v: ColourValue, fallback: HeartPref): HeartPref = when (v) {
        is ColourValue.Custom -> HeartPref.Custom(v.colour)
        is ColourValue.Named -> when (v.option) {
            "text" -> HeartPref.Text // not-ui
            "pink" -> HeartPref.Pink // not-ui
            "accent" -> HeartPref.Accent // not-ui
            else -> fallback
        }
    }

    /** [a] with [kind] set to [v]. */
    fun withValue(a: AppearancePrefs, kind: ColourFieldKind, v: ColourValue): AppearancePrefs = when (kind) {
        ColourFieldKind.ACCENT -> a.copy(accent = (v as? ColourValue.Custom)?.colour)
        ColourFieldKind.HEART_LIKED -> a.copy(heartLiked = heartPref(v, HeartPref.Pink))
        ColourFieldKind.HEART_UNLIKED -> a.copy(heartUnliked = heartPref(v, HeartPref.Text))
    }

    /** A named option's colour in [scheme] (the preview): the accent's default is the platform's tint. */
    fun optionColour(kind: ColourFieldKind, option: String, a: AppearancePrefs, scheme: Scheme): ThemeColour {
        if (kind == ColourFieldKind.ACCENT) return ThemeColour.PLATFORM_ACCENT
        val probe = AppearancePrefs(accent = a.accent, heartLiked = heartPref(ColourValue.Named(option), HeartPref.Text))
        return probe.colours(scheme).heartLiked
    }

    /** What [kind] shows for [a]; [draft] is the colour a slider is dragging (the preview follows it). */
    fun state(kind: ColourFieldKind, a: AppearancePrefs, draft: ColourPref? = null): ColourFieldState {
        val stored = valueOf(kind, a)
        val colour = draft ?: (stored as? ColourValue.Custom)?.colour
        fun preview(scheme: Scheme): ThemeColour = if (colour != null) {
            ThemeColour.of(Colours.rgb(colour, scheme))
        } else {
            optionColour(kind, (stored as ColourValue.Named).option, a, scheme)
        }
        val adv = colour as? ColourPref.Advanced
        return ColourFieldState(
            kind = kind,
            options = options(kind),
            selected = if (colour != null) CUSTOM else (stored as ColourValue.Named).option,
            colour = colour,
            sliders = sliders(colour),
            previewLight = preview(Scheme.LIGHT),
            previewDark = preview(Scheme.DARK),
            warningLight = adv?.let { AppearanceLabels.contrastWarning(it, Scheme.LIGHT) },
            warningDark = adv?.let { AppearanceLabels.contrastWarning(it, Scheme.DARK) },
        )
    }

    private fun sliders(c: ColourPref?): List<SliderState> = when (c) {
        null -> emptyList()
        is ColourPref.Simple -> listOf(SliderState(ColourSlider.H, c.h), SliderState(ColourSlider.S, c.s))
        is ColourPref.Advanced -> listOf(
            SliderState(ColourSlider.LIGHT_H, c.light.h), SliderState(ColourSlider.LIGHT_S, c.light.s), SliderState(ColourSlider.LIGHT_B, c.light.b),
            SliderState(ColourSlider.DARK_H, c.dark.h), SliderState(ColourSlider.DARK_S, c.dark.s), SliderState(ColourSlider.DARK_B, c.dark.b),
        )
    }

    /**
     * The value after choosing [option]: a named one as it is; Custom keeps a colour already chosen, else starts from
     * the colour shown now (its light-mode hue and saturation).
     */
    fun choose(kind: ColourFieldKind, a: AppearancePrefs, option: String): ColourValue {
        if (option != CUSTOM) return ColourValue.Named(option)
        val current = valueOf(kind, a)
        if (current is ColourValue.Custom) return current
        val shown = optionColour(kind, (current as ColourValue.Named).option, a, Scheme.LIGHT)
        val rgb = when (shown.role) {
            ColourRole.TEXT -> Colours.TEXT_LIGHT
            ColourRole.PLATFORM_ACCENT -> Colours.DEFAULT_ACCENT_LIGHT
            ColourRole.RGB -> shown.rgb ?: Colours.TEXT_LIGHT
        }
        return ColourValue.Custom(Colours.simpleFromHex(Colours.hex(rgb)))
    }

    /** A swatch chosen: its colour, kept Advanced (the swatch's derived values) when Advanced is on. */
    fun swatch(current: ColourPref?, index: Int): ColourPref {
        val sw = Colours.SWATCHES[index.coerceIn(0, Colours.SWATCHES.size - 1)]
        return if (current is ColourPref.Advanced) Colours.toAdvanced(sw) else sw
    }

    /** Simple ↔ Advanced: Advanced starts from Simple's derived values; Simple keeps the light hue and saturation. */
    fun mode(current: ColourPref, advanced: Boolean): ColourPref = if (advanced) Colours.toAdvanced(current) else Colours.toSimple(current)

    /** [current] with [slider] at [value] (clamped to the slider's range). */
    fun slide(current: ColourPref, slider: ColourSlider, value: Int): ColourPref {
        val v = value.coerceIn(0, slider.max)
        return when (current) {
            is ColourPref.Simple -> when (slider) {
                ColourSlider.H -> current.copy(h = v)
                ColourSlider.S -> current.copy(s = v)
                else -> current
            }
            is ColourPref.Advanced -> {
                fun Hsb.with(s: ColourSlider): Hsb = when (s) {
                    ColourSlider.LIGHT_H, ColourSlider.DARK_H -> copy(h = v)
                    ColourSlider.LIGHT_S, ColourSlider.DARK_S -> copy(s = v)
                    ColourSlider.LIGHT_B, ColourSlider.DARK_B -> copy(b = v)
                    else -> this
                }
                when (slider.scheme) {
                    Scheme.LIGHT -> current.copy(light = current.light.with(slider))
                    Scheme.DARK -> current.copy(dark = current.dark.with(slider))
                    null -> current
                }
            }
        }
    }
}
