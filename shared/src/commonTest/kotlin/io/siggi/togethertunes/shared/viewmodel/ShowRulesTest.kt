package io.siggi.togethertunes.shared.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The web's `shows.test.mjs`, ported. */
class ShowRulesTest {
    private data class Ep(val id: String, override val season: Int?, override val episode: Int) : EpisodePlace

    @Test
    fun orderingAcrossSeasonsNextInTheSeasonElseTheNextSeasonsLowest() {
        val all = listOf(Ep("s2e1", 2, 1), Ep("s1e2", 1, 2), Ep("s1e1", 1, 1), Ep("s0e1", 0, 1))
        assertEquals("s1e2", nextEpisode(all, Episode(1, 1))?.id)
        assertEquals("s2e1", nextEpisode(all, Episode(1, 2))?.id)
        assertEquals("s1e1", nextEpisode(all, Episode(0, 1))?.id)
        assertEquals(listOf("s0e1", "s1e1", "s1e2", "s2e1"), all.sortedWith(::compareEpisodes).map { it.id })
    }

    @Test
    fun gapsAreSkipped() {
        val all = listOf(Ep("s1e1", 1, 1), Ep("s1e4", 1, 4), Ep("s3e2", 3, 2))
        assertEquals("s1e4", nextEpisode(all, Episode(1, 1))?.id)
        assertEquals("s3e2", nextEpisode(all, Episode(1, 4))?.id)
        assertEquals("s3e2", nextEpisode(all, Episode(2, 9))?.id)
    }

    @Test
    fun missingSeasonNumbersComeBeforeEverySeason() {
        val all = listOf(Ep("e1", null, 1), Ep("e3", null, 3), Ep("s0e5", 0, 5))
        assertEquals("e3", nextEpisode(all, Episode(null, 1))?.id)
        assertEquals("s0e5", nextEpisode(all, Episode(null, 3))?.id)
        assertEquals("No season", seasonLabel(null))
        assertEquals("Specials", seasonLabel(0))
        assertEquals("Season 3", seasonLabel(3))
    }

    @Test
    fun nothingNext() {
        val all = listOf(Ep("s1e1", 1, 1), Ep("s1e2", 1, 2))
        assertNull(nextEpisode(all, Episode(1, 2)))
        assertNull(nextEpisode(emptyList<Ep>(), Episode(1, 1)))
        assertNull(nextEpisode(listOf(Ep("dup", 1, 2)), Episode(1, 2)))
    }

    @Test
    fun showKeysAndWhenARoomOffersNextEpisode() {
        assertEquals("the show", showKey("  The SHOW "))
        assertTrue(offersNextEpisode(true, hasCurrent = true, currentMediaType = "show"))
        assertTrue(offersNextEpisode(true, hasCurrent = false))
        assertFalse(offersNextEpisode(true, hasCurrent = true, currentMediaType = "movie"))
        assertFalse(offersNextEpisode(false, hasCurrent = true, currentMediaType = "show"))
    }
}
