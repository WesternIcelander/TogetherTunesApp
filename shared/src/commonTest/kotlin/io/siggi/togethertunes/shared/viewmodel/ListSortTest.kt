package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.viewmodel.SortColumn.ADDED
import io.siggi.togethertunes.shared.viewmodel.SortColumn.ALBUM
import io.siggi.togethertunes.shared.viewmodel.SortColumn.ARTIST
import io.siggi.togethertunes.shared.viewmodel.SortColumn.DURATION
import io.siggi.togethertunes.shared.viewmodel.SortColumn.NUM
import io.siggi.togethertunes.shared.viewmodel.SortColumn.TITLE
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The web's `listsort.test.mjs`, ported. */
class ListSortTest {
    private val default = SortState.DEFAULT

    @Test
    fun numAscendingIsTheDefaultAClickSortsASecondFlipsAnotherColumnStartsAscending() {
        assertEquals(SortState(NUM, false), default)
        var s = default
        s = s.next(TITLE)
        assertEquals(SortState(TITLE, false), s)
        s = s.next(TITLE)
        assertEquals(SortState(TITLE, true), s)
        s = s.next(TITLE)
        assertEquals(SortState(TITLE, false), s)
        assertEquals(SortState(ARTIST, false), SortState(TITLE, true).next(ARTIST))
        assertEquals(SortState(NUM, true), default.next(NUM), "# flips too")
        assertEquals(default, SortState(NUM, true).next(NUM))
    }

    @Test
    fun reorderingOnlyOnNumAscending() {
        assertTrue(default.canReorder)
        assertFalse(SortState(NUM, true).canReorder)
        for (c in listOf(TITLE, ARTIST, ALBUM, ADDED, DURATION)) {
            assertFalse(SortState(c, false).canReorder, c.key)
            assertFalse(SortState(c, true).canReorder, c.key)
        }
    }

    @Test
    fun theArrowGoesOnTheSortedHeadingOnly() {
        val s = SortState(ARTIST, true)
        assertEquals("▼", s.arrow(ARTIST))
        assertEquals("▲", SortState(TITLE, false).arrow(TITLE))
        assertEquals("", s.arrow(TITLE))
    }

    @Test
    fun theApiParametersOfThePagedLists() {
        assertEquals(emptyList(), default.params)
        assertEquals(listOf("order" to "desc"), SortState(NUM, true).params)
        assertEquals(listOf("sort" to "title", "order" to "asc"), SortState(TITLE, false).params)
        assertEquals(listOf("sort" to "duration", "order" to "desc"), SortState(DURATION, true).params)
        assertEquals(listOf("sort" to "added", "order" to "asc"), SortState(ADDED, false).params)
    }

    @Test
    fun sortableColumnsSearchResultsHaveNoDateAdded() {
        assertEquals(listOf("num", "title", "artist", "album", "added", "duration"), sortableColumns("songs").map { it.key })
        assertEquals(listOf("num", "title", "artist", "album", "added", "duration"), sortableColumns("playlist").map { it.key })
        assertEquals(listOf("num", "title", "artist", "album", "duration"), sortableColumns("search").map { it.key })
        assertEquals(listOf("#", "Title", "Artist", "Album", "Date added", "Time"), ALL_COLUMNS.map { it.label })
    }

    @Test
    fun rememberedPerListBrokenOrUnknownValuesAreTheDefault() {
        assertEquals("tt.listSort.songs", sortStorageKey("songs"))
        assertEquals("tt.listSort.playlist:p1", sortStorageKey("playlist", "p1"))
        assertEquals("tt.listSort.liked", sortStorageKey("liked", null))
        assertNull(default.serialize())
        for (s in listOf(SortState(TITLE, false), SortState(NUM, true), SortState(DURATION, true))) {
            assertEquals(s, SortState.parse(s.serialize()))
        }
        for (bad in listOf(null, "", "title", "title:up", "size:asc", "TITLE:asc", "5")) {
            assertEquals(default, SortState.parse(bad), bad.toString())
        }
        assertEquals(default, SortState.parse("added:desc", sortableColumns("search")), "not sortable there")
    }

    private data class R(
        val id: String,
        val title: String,
        val artist: String? = null,
        val album: String? = null,
        val durationMs: Long? = null,
        val addedAt: Long? = null,
    )

    @Test
    fun aLoadedListSortsLikeTheServerCaseInsensitiveMissingLastBothWaysTiesInTheOwnOrder() {
        val rows = listOf(
            R("a", "banana", "Zed", "Alpha", 3000, 100),
            R("b", "Apple", album = "beta", addedAt = 200),
            R("c", "cherry", "", "Alpha", 1000, 300),
            R("d", "apple", "ABBA", durationMs = 2000, addedAt = 400),
            R("e", "Éclair", "abba", "Gamma", 2000, 500),
        )
        fun ids(s: SortState) = sortRows(rows, s) { SortFields(it.title, it.artist, it.album, it.durationMs, it.addedAt) }
            .joinToString("") { it.id }
        assertEquals("abcde", ids(default))
        assertEquals("edcba", ids(SortState(NUM, true)))
        assertEquals("bdace", ids(SortState(TITLE, false)), "apple ties keep the own order")
        assertEquals("ecabd", ids(SortState(TITLE, true)))
        assertEquals("deabc", ids(SortState(ARTIST, false)), "missing (none, empty) last")
        assertEquals("adebc", ids(SortState(ARTIST, true)), "missing last descending too")
        assertEquals("acbed", ids(SortState(ALBUM, false)))
        assertEquals("cdeab", ids(SortState(DURATION, false)))
        assertEquals("adecb", ids(SortState(DURATION, true)))
        assertEquals("edcba", ids(SortState(ADDED, true)))
        assertEquals("a", rows[0].id, "the input is unchanged")
    }
}
