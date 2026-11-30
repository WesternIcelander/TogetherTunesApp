package io.siggi.togethertunes.shared.player

// Which of a factory's players is shown and which is heard, for the platforms that crossfade between
// several players of their own (ExoPlayer on Android, libmpv on desktop).

/** What [pickVideo] and [pickMain] know about a player. */
data class PlayerCandidate(val loaded: Boolean, val hasVideo: Boolean, val playing: Boolean, val gain: Double)

/**
 * Which player's picture to show: the loaded video player that is playing loudest (a paused one counts below
 * every playing one, so a paused room still shows its picture), or null. Ties go to the first (the older).
 */
fun pickVideo(players: List<PlayerCandidate>): Int? = loudest(players) { it.loaded && it.hasVideo }

/** Which player is heard: the loaded player playing loudest (paused ones below), video or not, or null. */
fun pickMain(players: List<PlayerCandidate>): Int? = loudest(players) { it.loaded }

private inline fun loudest(players: List<PlayerCandidate>, eligible: (PlayerCandidate) -> Boolean): Int? {
    var best: Int? = null
    var bestScore = Double.NEGATIVE_INFINITY
    players.forEachIndexed { i, p ->
        if (!eligible(p)) return@forEachIndexed
        val score = if (p.playing) p.gain else -1.0
        if (score > bestScore) {
            best = i
            bestScore = score
        }
    }
    return best
}
