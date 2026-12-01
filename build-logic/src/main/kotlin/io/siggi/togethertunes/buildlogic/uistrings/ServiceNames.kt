package io.siggi.togethertunes.buildlogic.uistrings

/**
 * Names of online services and products that the app's own UI strings must never contain
 * (CLAUDE.md, "No third-party product or service names in the apps"). Matching is case-insensitive.
 *
 * Distinctive names match anywhere, also inside a longer word ("youtubeLink", "YouTube's").
 * Names that are short or are ordinary words match only as a whole word, so "stats" or
 * "formats" don't trip "ATS".
 */
object ServiceNames {
    private val ANYWHERE = listOf(
        "YouTube", "youtu.be", "Spotify", "SoundCloud", "Deezer", "Bandcamp", "Vimeo",
        "Dailymotion", "Mixcloud", "Audiomack", "Qobuz", "TikTok", "Instagram", "Facebook",
        "Netflix", "VRChat", "VRCDN", "Truck Simulator", "Discord",
    )

    /**
     * Names a literal may contain when its line carries `// ui-allow: <name>`, and only in that feature's files (the
     * file name contains the name): Discord, for the Discord status setting and its first-time question (Siggi,
     * 2026-11-29; PLAN.md A9).
     */
    val ALLOWABLE: Set<String> = setOf("Discord")

    /** Whether `// ui-allow: [name]` may exempt [name] in the file named [fileName]. */
    fun allowedIn(name: String, fileName: String): Boolean =
        ALLOWABLE.any { it.equals(name, ignoreCase = true) } && fileName.contains(name, ignoreCase = true)

    private val WHOLE_WORD = listOf(
        "TIDAL", "Apple Music", "Amazon Music", "YT Music", "Pandora", "Napster", "Twitch",
        "ETS2", "ETS 2", "ATS", "Euro Truck", "American Truck",
    )

    private class Name(val display: String, val regex: Regex)

    private val names: List<Name> =
        ANYWHERE.map { Name(it, Regex(Regex.escape(it).spaces(), RegexOption.IGNORE_CASE)) } +
            WHOLE_WORD.map {
                Name(it, Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(it).spaces() + "(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE))
            }

    /** A space in a name also matches a non-breaking space or several spaces. */
    private fun String.spaces(): String = replace(" ", "\\E[\\s\\u00A0]+\\Q")

    /** Every name found in [text], in list order. */
    fun findIn(text: String): List<String> = names.filter { it.regex.containsMatchIn(text) }.map { it.display }
}
