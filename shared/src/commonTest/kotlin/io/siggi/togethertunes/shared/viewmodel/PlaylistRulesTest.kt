package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplaySelection
import io.siggi.togethertunes.shared.api.model.SelectedPlaylist
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The playlist rules, ported with the web's test cases: `interactions.test.mjs` (playlist clicks, the playlist
 * menu, names typed in a prompt), `panels.test.mjs` (autoplay selections) and `dragdrop.test.mjs` (where a drop
 * lands, what a drag carries, no-op moves, the order body); [applyMove] is the server's move rule.
 */
class PlaylistRulesTest {
    private val none = Mods.NONE
    private val ctrl = Mods(ctrl = true)
    private val cmd = Mods(meta = true)
    private val shift = Mods(shift = true)

    @Test
    fun playlistClicksPlainOpensCtrlOrCmdTogglesWhileARoomIsOpen() {
        assertEquals(PlaylistClick.OPEN, playlistClick(none, true))
        assertEquals(PlaylistClick.TOGGLE, playlistClick(ctrl, true))
        assertEquals(PlaylistClick.TOGGLE, playlistClick(cmd, true))
        assertEquals(PlaylistClick.OPEN, playlistClick(ctrl, false))
        assertEquals(PlaylistClick.OPEN, playlistClick(shift, true))
    }

    @Test
    fun playlistMenuAutoplayChoicesWithARoomRenameAndDeleteForOwnPlaylists() {
        assertEquals(
            listOf(PlaylistAction.USE, PlaylistAction.ONLY, PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE),
            playlistMenu(roomOpen = true, selected = false, builtin = false),
        )
        assertEquals(
            listOf(PlaylistAction.STOP_USING, PlaylistAction.ONLY, PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE),
            playlistMenu(roomOpen = true, selected = true, builtin = false),
        )
        assertEquals(listOf(PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE), playlistMenu(roomOpen = false, selected = false, builtin = false))
        // Liked Songs can be used for autoplay but never renamed or deleted
        assertEquals(listOf(PlaylistAction.USE, PlaylistAction.ONLY, PlaylistAction.OPEN), playlistMenu(roomOpen = true, selected = false, builtin = true))
        assertEquals("Use only this one for autoplay", PlaylistAction.ONLY.label)
        assertEquals("Rename…", PlaylistAction.RENAME.label)
        assertEquals(
            listOf("Use for autoplay", "Stop using for autoplay", "Use only this one for autoplay", "Open", "Rename…", "Delete…"),
            PlaylistAction.entries.map { it.label },
        )
    }

    @Test
    fun playlistNamesTypedInAPrompt() {
        assertNull(playlistNameInput(null))
        assertNull(playlistNameInput("   "))
        assertEquals("Mix", playlistNameInput("  Mix "))
        assertNull(playlistNameInput("Mix", "Mix"))
        assertEquals("Mix 2", playlistNameInput(" Mix 2", "Mix"))
    }

    @Test
    fun autoplaySelectionsMyDotsAndOthersPlaylists() {
        val sel = listOf(
            AutoplaySelection(Actor("user", "u1", "Me"), listOf(SelectedPlaylist("p1", "Gaming", 3))),
            AutoplaySelection(Actor("user", "u2", "Leif"), listOf(SelectedPlaylist("p2", "Lofi", 1), SelectedPlaylist("p3", "K-Pop", 2))),
        )
        assertEquals(setOf("p1"), mySelectedPlaylists(sel, "u1"))
        assertEquals(listOf("Leif" to "Lofi", "Leif" to "K-Pop"), othersAutoplay(sel, "u1").map { it.owner to it.name })
        assertEquals(3, othersAutoplay(sel, null).size)
        assertEquals(OthersAutoplay("Leif", "u2", "p2", "Lofi"), othersAutoplay(sel, "u1")[0])
        // a guest with the same id is someone else
        val guest = listOf(AutoplaySelection(Actor("guest", "u1", "Guest"), listOf(SelectedPlaylist("g1", "Guest mix"))))
        assertEquals(emptySet(), mySelectedPlaylists(guest, "u1"))
        assertEquals(1, othersAutoplay(guest, "u1").size)
    }

    @Test
    fun whereADropLandsInAList() {
        val keys = listOf("a", "b", "c")
        assertEquals("b", dropBefore(keys, "b", false))
        assertEquals("c", dropBefore(keys, "b", true))
        assertNull(dropBefore(keys, "c", true))
        assertEquals("a", dropBefore(keys, "a", false))
        assertNull(dropBefore(keys, null, false))
        assertNull(dropBefore(keys, "zz", false))
    }

    @Test
    fun aDragCarriesTheSelectionWhenItStartsOnASelectedRow() {
        val sel = setOf("c", "a")
        assertEquals(listOf("a", "c"), draggedKeys({ it in sel }, listOf("a", "b", "c"), "c"))
        assertEquals(listOf("b"), draggedKeys({ it in sel }, listOf("a", "b", "c"), "b"))
        assertEquals(listOf("a"), draggedKeys({ false }, listOf("a"), "a"))
    }

    @Test
    fun movesThatChangeNothingAreNoticed() {
        val order = listOf("a", "b", "c", "d")
        assertTrue(moveIsNoop(order, listOf("b"), "c"))
        assertTrue(moveIsNoop(order, listOf("b"), "b"))
        assertTrue(moveIsNoop(order, listOf("b", "c"), "d"))
        assertTrue(moveIsNoop(order, listOf("b", "c"), "c"))
        assertTrue(moveIsNoop(order, listOf("d"), null))
        assertFalse(moveIsNoop(order, listOf("b"), "a"))
        assertFalse(moveIsNoop(order, listOf("b"), null))
        assertFalse(moveIsNoop(order, listOf("c", "b"), "d"))
        assertFalse(moveIsNoop(order, listOf("x"), null))
        assertTrue(moveIsNoop(order, emptyList(), null))
    }

    @Test
    fun playlistOrderBody() {
        assertEquals(listOf("p2") to "p1", playlistOrderBody("p2", "p1"))
        assertEquals(listOf("p2") to null, playlistOrderBody("p2", null))
        assertEquals(listOf("p2") to null, playlistOrderBody("p2", "p2"))
    }

    @Test
    fun movesAsTheServerDoesThem() {
        val order = listOf("a", "b", "c", "d")
        assertEquals(listOf("c", "a", "b", "d"), applyMove(order, listOf("c"), "a"))
        assertEquals(listOf("b", "c", "d", "a"), applyMove(order, listOf("a"), null))
        assertEquals(listOf("a", "d", "b", "c"), applyMove(order, listOf("d"), "b"))
        // several, in the order given
        assertEquals(listOf("d", "a", "b", "c"), applyMove(order, listOf("d"), "a"))
        assertEquals(listOf("a", "d", "b", "c"), applyMove(order, listOf("d", "b"), "c"))
        // before one of the moved ones: before the next one that isn't moved
        assertEquals(listOf("a", "c", "b", "d"), applyMove(order, listOf("c", "b"), "b"))
        assertEquals(listOf("a", "d", "b"), applyMove(listOf("a", "b", "d"), listOf("d", "x"), "b"), "unknown ids are left out")
        assertEquals(order, applyMove(order, listOf("b"), "c"))
        assertEquals(listOf("b", "c", "a", "d"), applyMove(order, listOf("a"), "d"))
    }
}
