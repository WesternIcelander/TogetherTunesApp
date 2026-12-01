package io.siggi.togethertunes.shared.viewmodel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** playingmark.test.mjs on the port: which rows' titles are drawn in the accent. */
class PlayingMarkTest {
    @Test
    fun thePlayingSong() {
        assertEquals(PlayingSong("i1", "e1"), PlayingSong.of("i1", "e1", stopped = false))
        assertNull(PlayingSong.of(null, null, stopped = false))
        assertNull(PlayingSong.of("i1", "e1", stopped = true))
    }

    @Test
    fun whichRowsAreMarked() {
        val p = PlayingSong("i1", "e1")
        assertTrue(p.marks("i1"), "a library / Recents / Earlier row of the item")
        assertFalse(p.marks("i2"))
        assertTrue(p.marks("i1", "e1"), "the queue's Now Playing row")
        assertFalse(p.marks("i1", "e5"), "a later request of the same item")
        assertFalse(p.marks("i2", "e2"))
        val none: PlayingSong? = null
        assertFalse(none.marks("i1"))
    }
}
