package io.siggi.togethertunes.shared.colour

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

// The appearance preferences of `GET /api/me/settings` (`accent`, `heartLiked`, `heartUnliked`, `logo`;
// ../plan/docs/api.md#user-preference-colours) and what they give each colour scheme. The parsing is
// colour.ts's: a value that isn't understood is the default, as on the web.

/** A heart's colour preference. */
sealed class HeartPref {
    /** The scheme's text colour. */
    data object Text : HeartPref()

    /** [Colours.PINK]. */
    data object Pink : HeartPref()

    /** The accent shown (the platform's tint while the accent is the default). */
    data object Accent : HeartPref()

    data class Custom(val colour: ColourPref) : HeartPref()
}

/** The logo style. */
enum class LogoPref(val wire: String) {
    /** The colour logo, never tinted. */
    DEFAULT("default"),

    /** The flat logo drawn in the accent colour. */
    FLAT("flat"),
}

/** The Appearance preference (`theme`): follow the system, or always light or dark. */
enum class ThemePref(val wire: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    /** Whether the app draws dark, given whether the system is dark now. */
    fun dark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        /** A wire value; anything else is [SYSTEM] (`prefs.ts parseTheme`). */
        fun parse(v: JsonElement?): ThemePref {
            val p = v as? JsonPrimitive
            if (p == null || !p.isString) return SYSTEM
            return entries.firstOrNull { it.wire == p.content } ?: SYSTEM
        }
    }
}

/** How one of the apps' colours is drawn. */
enum class ColourRole {
    /** The scheme's text colour (Compose `onSurface`, SwiftUI `.primary`). */
    TEXT,

    /** The platform's own accent (the system tint on Apple, Material's primary on Android and desktop). */
    PLATFORM_ACCENT,

    /** [ThemeColour.rgb]. */
    RGB,
}

/** A colour of the apps in one scheme: a role, and the colour when the role is [ColourRole.RGB]. */
data class ThemeColour(val role: ColourRole, val rgb: Rgb? = null) {
    companion object {
        val TEXT = ThemeColour(ColourRole.TEXT)
        val PLATFORM_ACCENT = ThemeColour(ColourRole.PLATFORM_ACCENT)

        fun of(rgb: Rgb) = ThemeColour(ColourRole.RGB, rgb)
    }
}

/** What the preferences give one scheme. */
data class SchemeColours(
    val scheme: Scheme,
    /** The accent: [ColourRole.PLATFORM_ACCENT] for the default, else its colour. */
    val accent: ThemeColour,
    /** The filled (liked) heart. */
    val heartLiked: ThemeColour,
    /** The empty heart. */
    val heartUnliked: ThemeColour,
    /** The flat logo in [accent] instead of the colour logo. */
    val flatLogo: Boolean,
) {
    /** A custom accent replaces the platform's. */
    val customAccent: Boolean get() = accent.role == ColourRole.RGB
}

/** The appearance preferences; [accent] null is `"default"`. [theme] is the Appearance (light, dark or the system's). */
data class AppearancePrefs(
    val accent: ColourPref? = null,
    val heartLiked: HeartPref = HeartPref.Pink,
    val heartUnliked: HeartPref = HeartPref.Text,
    val logo: LogoPref = LogoPref.DEFAULT,
    val theme: ThemePref = ThemePref.SYSTEM,
) {
    /** The colours in [scheme]. */
    fun colours(scheme: Scheme): SchemeColours {
        val accentColour = accent?.let { ThemeColour.of(Colours.rgb(it, scheme)) } ?: ThemeColour.PLATFORM_ACCENT
        fun heart(h: HeartPref): ThemeColour = when (h) {
            HeartPref.Text -> ThemeColour.TEXT
            HeartPref.Pink -> ThemeColour.of(Colours.PINK)
            HeartPref.Accent -> accentColour
            is HeartPref.Custom -> ThemeColour.of(Colours.rgb(h.colour, scheme))
        }
        return SchemeColours(scheme, accentColour, heart(heartLiked), heart(heartUnliked), logo == LogoPref.FLAT)
    }

    fun colours(dark: Boolean): SchemeColours = colours(Scheme.of(dark))

    /** The five keys as the server writes them (`PATCH /api/me/settings`, and the offline copy). */
    fun toJson(): JsonObject = JsonObject(
        mapOf(
            KEY_THEME to JsonPrimitive(theme.wire),
            KEY_ACCENT to (accent?.let(::colourJson) ?: JsonPrimitive("default")),
            KEY_HEART_LIKED to heartJson(heartLiked),
            KEY_HEART_UNLIKED to heartJson(heartUnliked),
            KEY_LOGO to JsonPrimitive(logo.wire),
        ),
    )

    companion object {
        const val KEY_ACCENT = "accent"
        const val KEY_HEART_LIKED = "heartLiked"
        const val KEY_HEART_UNLIKED = "heartUnliked"
        const val KEY_LOGO = "logo"
        const val KEY_THEME = "theme"

        /** Nothing set: the platform's accent, a pink liked heart, a text-coloured empty heart, the colour logo. */
        val DEFAULT = AppearancePrefs()

        /** The preferences in a settings answer (missing or unknown values are the defaults). */
        fun parse(settings: JsonObject): AppearancePrefs = AppearancePrefs(
            accent = parseColour(settings[KEY_ACCENT]),
            heartLiked = parseHeart(settings[KEY_HEART_LIKED], HeartPref.Pink),
            heartUnliked = parseHeart(settings[KEY_HEART_UNLIKED], HeartPref.Text),
            logo = parseLogo(settings[KEY_LOGO]),
            theme = ThemePref.parse(settings[KEY_THEME]),
        )

        /** A colour in the server's shape, or null when [v] isn't one (exactly three keys, whole numbers in range). */
        fun parseColour(v: JsonElement?): ColourPref? {
            val o = v as? JsonObject ?: return null
            if (o.size != 3) return null
            return when ((o["mode"] as? JsonPrimitive)?.takeIf { it.isString }?.content) {
                "simple" -> {
                    val h = whole(o["h"], 359) ?: return null
                    val s = whole(o["s"], 100) ?: return null
                    ColourPref.Simple(h, s)
                }
                "advanced" -> {
                    val light = parseHsb(o["light"]) ?: return null
                    val dark = parseHsb(o["dark"]) ?: return null
                    ColourPref.Advanced(light, dark)
                }
                else -> null
            }
        }

        fun parseHeart(v: JsonElement?, fallback: HeartPref): HeartPref {
            val p = v as? JsonPrimitive
            if (p != null && p.isString) {
                when (p.content) {
                    "text" -> return HeartPref.Text
                    "pink" -> return HeartPref.Pink
                    "accent" -> return HeartPref.Accent
                }
            }
            return parseColour(v)?.let { HeartPref.Custom(it) } ?: fallback
        }

        fun parseLogo(v: JsonElement?): LogoPref {
            val p = v as? JsonPrimitive
            return if (p != null && p.isString && p.content == "flat") LogoPref.FLAT else LogoPref.DEFAULT
        }

        fun colourJson(c: ColourPref): JsonObject = when (c) {
            is ColourPref.Simple -> JsonObject(mapOf("mode" to JsonPrimitive("simple"), "h" to JsonPrimitive(c.h), "s" to JsonPrimitive(c.s)))
            is ColourPref.Advanced -> JsonObject(mapOf("mode" to JsonPrimitive("advanced"), "light" to hsbJson(c.light), "dark" to hsbJson(c.dark)))
        }

        fun heartJson(h: HeartPref): JsonElement = when (h) {
            HeartPref.Text -> JsonPrimitive("text")
            HeartPref.Pink -> JsonPrimitive("pink")
            HeartPref.Accent -> JsonPrimitive("accent")
            is HeartPref.Custom -> colourJson(h.colour)
        }

        private fun hsbJson(c: Hsb) = JsonObject(mapOf("h" to JsonPrimitive(c.h), "s" to JsonPrimitive(c.s), "b" to JsonPrimitive(c.b)))

        private fun parseHsb(v: JsonElement?): Hsb? {
            val o = v as? JsonObject ?: return null
            if (o.size != 3) return null
            val h = whole(o["h"], 359) ?: return null
            val s = whole(o["s"], 100) ?: return null
            val b = whole(o["b"], 100) ?: return null
            return Hsb(h, s, b)
        }

        /** A whole number 0..[max] (JavaScript's `Number.isInteger`: 3.0 counts, "3" and 3.5 don't). */
        private fun whole(v: JsonElement?, max: Int): Int? {
            val p = v as? JsonPrimitive ?: return null
            if (p.isString) return null
            val d = p.doubleOrNull ?: return null
            if (d < 0 || d > max || d != kotlin.math.floor(d)) return null
            return d.toInt()
        }
    }
}
