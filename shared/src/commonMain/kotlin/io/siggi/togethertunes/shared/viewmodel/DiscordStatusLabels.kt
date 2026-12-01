package io.siggi.togethertunes.shared.viewmodel

// The Discord status's texts (PLAN.md A9): the Settings switch and the first-time question. "Discord" is the one
// service name the app may show (Siggi, 2026-11-29), and only in these literals, each marked `// ui-allow: Discord`
// (checkUiStrings honours the marker only in this feature's files, whose names contain "Discord").
object DiscordStatusLabels {
    /** The Settings switch (desktop only, when the application ID is set). */
    const val SETTING = "Show what's playing on Discord" // ui-allow: Discord

    /** The switch's and the question's hint. */
    const val HINT = "Your Discord friends see the title, artist and artwork." // ui-allow: Discord

    /** The first-time question, asked once when Discord is first seen. */
    const val PROMPT_TITLE = "Show what's playing on Discord?" // ui-allow: Discord

    const val SHOW = "Show"

    const val DONT_SHOW = "Don't show"
}
