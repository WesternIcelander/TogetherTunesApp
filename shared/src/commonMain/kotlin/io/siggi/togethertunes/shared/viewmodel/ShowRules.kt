package io.siggi.togethertunes.shared.viewmodel

// Shows (media-types.md "Next episode"), ported from the web's DOM-free `shows.ts`: the episode order the
// server uses (season, none first, then episode), the next episode, the season labels, the show key and
// when a room offers "Next episode". The server decides what is queued (`queue.nextEpisode`); this mirrors
// its rules.

/** Where an episode sits; [season] null: no season number. */
interface EpisodePlace {
    val season: Int?
    val episode: Int
}

/** An [EpisodePlace] on its own. */
data class Episode(override val season: Int?, override val episode: Int) : EpisodePlace

/** Episodes in order: no season first, then seasons 0, 1, ..., then episode numbers. */
fun compareEpisodes(a: EpisodePlace, b: EpisodePlace): Int {
    val sa = a.season ?: -1
    val sb = b.season ?: -1
    if (sa != sb) return sa - sb
    return a.episode - b.episode
}

/** The key show names match by: trimmed, lower case. */
fun showKey(name: String): String = name.trim().lowercase()

/**
 * The episode after [current] among [candidates] (same show assumed): the lowest higher episode of the
 * same season (gaps skipped), else the lowest episode of the next season that exists; null when there's none.
 */
fun <E : EpisodePlace> nextEpisode(candidates: List<E>, current: EpisodePlace): E? {
    var best: E? = null
    for (c in candidates) {
        if (compareEpisodes(c, current) <= 0) continue
        if (best == null || compareEpisodes(c, best) < 0) best = c
    }
    return best
}

/** "Season 2", "Specials" for season 0, "No season" when there is none. */
fun seasonLabel(season: Int?): String = when (season) {
    null -> "No season"
    0 -> "Specials"
    else -> "Season $season"
}

/**
 * Whether a room shows **Next episode**: to the owner and moderators, when the current entry is a show
 * episode ([currentMediaType]), or when nothing is current ([hasCurrent] false; the server then uses the
 * entry that played last).
 */
fun offersNextEpisode(canModerate: Boolean, hasCurrent: Boolean, currentMediaType: String? = null): Boolean =
    canModerate && (!hasCurrent || currentMediaType == "show")
