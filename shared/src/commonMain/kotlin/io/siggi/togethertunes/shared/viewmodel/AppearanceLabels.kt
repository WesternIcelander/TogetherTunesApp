package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.Colours
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.colour.Scheme

// The wording of the accent, heart and logo preferences (colour.ts's labels), for the settings screens (A8).

/** A heart's choices in the settings: a fixed option, or Custom ([HeartChoice.CUSTOM]). */
enum class HeartChoice(val label: String) {
    TEXT("Text colour"),
    PINK("Pink"),
    ACCENT("Match accent"),
    CUSTOM("Custom"),
    ;

    companion object {
        fun of(p: HeartPref): HeartChoice = when (p) {
            HeartPref.Text -> TEXT
            HeartPref.Pink -> PINK
            HeartPref.Accent -> ACCENT
            is HeartPref.Custom -> CUSTOM
        }
    }
}

object AppearanceLabels {
    /** The logo's choices. */
    fun logoLabel(p: LogoPref): String = when (p) {
        LogoPref.DEFAULT -> "Colour logo"
        LogoPref.FLAT -> "Flat logo in the accent colour"
    }

    /** The warning the advanced picker shows for a scheme, or null when the colour is readable there. */
    fun contrastWarning(c: ColourPref, scheme: Scheme): String? {
        val ratio = Colours.contrastOf(c, scheme)
        if (ratio >= Colours.MIN_CONTRAST) return null
        return (if (scheme == Scheme.LIGHT) "Light" else "Dark") + " mode: contrast " + Colours.formatContrast(ratio) +
            ", below 4.5:1. Text in this colour may be hard to read."
    }
}
