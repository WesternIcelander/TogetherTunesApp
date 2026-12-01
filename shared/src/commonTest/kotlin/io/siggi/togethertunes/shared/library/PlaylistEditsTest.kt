package io.siggi.togethertunes.shared.library

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The web's `playlistedit.test.mjs` (server `src/test/resources/web-tests/`), ported case by case. Runs on every target. */
class PlaylistEditsTest {
    private fun row(key: String, itemId: String, entryId: String? = key) = EditEntry(key, entryId, itemId, Unit)
    private fun keys(list: List<EditEntry<Unit>>) = list.map { it.key }
    private fun local(e: PlaylistEdits<Unit>, itemId: String) = EditEntry(e.localKey(), null, itemId, Unit)

    @Test
    fun theOrderHashMatchesTheServers() {
        // The same vector as the server's PlaylistsApiTest.orderHashTestVector (api.md "Playlist order hash").
        assertEquals("13a46c2adb3aefaa82db13c20adaf1a6b74dbf2400a22cc49b67aefd47dd177a", orderHash(listOf("item-1", "item-2", "item-1")))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", orderHash(emptyList()))
        assertNotEquals(orderHash(listOf("a", "b")), orderHash(listOf("b", "a")), "order counts")
        // UTF-8 (shasum -a 256 of "é\nä").
        assertEquals("a7bb32c0876f7239992bafb70e346baf904b13b278ad28641b82e65ec7c9dce6", orderHash(listOf("é", "ä")))
        assertEquals(orderHash(listOf("a\nb")), orderHash(listOf("a", "b")), "joined with a line feed")
    }

    @Test
    fun reorderMovesAsTheServerDoes() {
        assertEquals(listOf("d", "c", "a", "b"), reorder(listOf("a", "b", "c", "d"), listOf("d", "c"), "a"))
        assertEquals(listOf("b", "c", "d", "a"), reorder(listOf("a", "b", "c", "d"), listOf("a"), null))
        assertEquals(listOf("a", "b", "c", "d"), reorder(listOf("a", "b", "c", "d"), listOf("b"), "b"))
        assertEquals(listOf("a", "b", "c"), reorder(listOf("a", "b", "c"), listOf("a", "b"), "b"))
    }

    @Test
    fun applyOpAddsMovesRemovesAndRefusesWhatNoLongerApplies() {
        val list = listOf(row("a", "x"), row("b", "y"))
        assertEquals(listOf("a", "n", "b"), keys(applyOp(list, EditOp.Add(listOf(row("n", "z", null)), "b"))!!))
        assertEquals(listOf("a", "b", "n"), keys(applyOp(list, EditOp.Add(listOf(row("n", "z", null)), null))!!))
        assertNull(applyOp(list, EditOp.Add(listOf(row("n", "z")), "gone")))
        assertNull(applyOp(list, EditOp.Add(listOf(row("n", "x")), null), unique = true))
        assertEquals(listOf("a", "b", "n"), keys(applyOp(list, EditOp.Add(listOf(row("n", "x")), null), unique = false)!!))
        assertEquals(listOf("b", "a"), keys(applyOp(list, EditOp.Move(listOf("b"), "a"))!!))
        assertNull(applyOp(list, EditOp.Move<Unit>(listOf("gone"), null)))
        assertEquals(listOf("b"), keys(applyOp(list, EditOp.Remove("a"))!!))
        assertNull(applyOp(list, EditOp.Remove<Unit>("gone")))
    }

    @Test
    fun aChangeIsShownAtOnceAndSentWithTheHashAfterwardsAMatchConfirmsIt() {
        val e = PlaylistEdits(listOf(row("e1", "x"), row("e2", "y")))
        assertTrue(e.apply(EditOp.Remove("e1")))
        assertEquals(listOf("e2"), keys(e.shown))
        assertEquals(listOf("e1", "e2"), keys(e.confirmed))
        val r = assertIs<EditRequest.Remove<Unit>>(e.next())
        assertEquals("e1", r.entryId)
        assertEquals("x", r.itemId)
        assertEquals(orderHash(listOf("y")), r.expectHash)
        e.matched()
        assertEquals(listOf("e2"), keys(e.confirmed))
        assertEquals(0, e.pending)
        assertNull(e.next())
    }

    @Test
    fun aMoveToWhereTheRowsAlreadyAreChangesNothing() {
        val e = PlaylistEdits(listOf(row("e1", "x"), row("e2", "y")))
        assertFalse(e.apply(EditOp.Move(listOf("e1"), "e2")))
        assertEquals(0, e.pending)
    }

    @Test
    fun changesAreQueuedAMoveOfARowNotYetAddedWaitsForTheAddsEntryId() {
        val e = PlaylistEdits(listOf(row("e1", "x"), row("e2", "y")))
        val n1 = local(e, "z")
        val n2 = local(e, "x")
        assertNotEquals(n1.key, n2.key)
        assertTrue(e.apply(EditOp.Add(listOf(n1, n2), "e2")))
        assertTrue(e.apply(EditOp.Move(listOf(n2.key), "e1")))
        assertTrue(e.apply(EditOp.Remove(n1.key)))
        assertEquals(listOf(n2.key, "e1", "e2"), keys(e.shown))
        val add = assertIs<EditRequest.Add<Unit>>(e.next())
        assertEquals(listOf("z", "x"), add.itemIds)
        assertEquals("e2", add.beforeEntryId)
        assertEquals(orderHash(listOf("x", "z", "x", "y")), add.expectHash)
        e.matched(listOf("n1", "n2"))
        val move = assertIs<EditRequest.Move<Unit>>(e.next())
        assertEquals(listOf("n2"), move.entryIds)
        assertEquals("e1", move.beforeEntryId)
        assertEquals(orderHash(listOf("x", "x", "z", "y")), move.expectHash)
        e.matched()
        val remove = assertIs<EditRequest.Remove<Unit>>(e.next())
        assertEquals("n1", remove.entryId)
        assertEquals(orderHash(listOf("x", "x", "y")), remove.expectHash)
        e.matched()
        assertEquals(keys(e.shown), keys(e.confirmed))
        assertEquals(listOf("n2", "e1", "e2"), e.confirmed.map { it.entryId })
    }

    @Test
    fun noMatchTheServersListIsShownWithTheChangesStillQueuedOnTopWhereTheyApply() {
        val e = PlaylistEdits(listOf(row("e1", "x"), row("e2", "y"), row("e3", "z")))
        e.apply(EditOp.Remove("e1"))
        e.apply(EditOp.Move(listOf("e3"), "e2"))
        e.apply(EditOp.Remove("e2"))
        e.next()
        // Meanwhile another session removed e2 and added w at the end.
        e.replaced(listOf(row("e3", "z"), row("e4", "w")))
        assertEquals(listOf("e3", "e4"), keys(e.confirmed))
        // The move (before e2) and the remove of e2 no longer apply: dropped.
        assertEquals(listOf("e3", "e4"), keys(e.shown))
        assertEquals(0, e.pending)
    }

    @Test
    fun theServersListKeepsTheLocalKeysOfRowsAlreadyAnswered() {
        val e = PlaylistEdits(listOf(row("e1", "x")))
        val n = local(e, "z")
        e.apply(EditOp.Add(listOf(n), null))
        e.apply(EditOp.Remove("e1"))
        e.apply(EditOp.Move(listOf(n.key), null))
        e.next()
        e.matched(listOf("n1"))
        e.next()
        e.replaced(listOf(row("e0", "q"), row("n1", "z")))
        assertEquals(listOf("e0", n.key), keys(e.confirmed))
        assertEquals(listOf("e0", n.key), keys(e.shown))
    }

    @Test
    fun aRefusedChangeDropsEverythingQueuedAndShowsWhatTheServerWasKnownToHave() {
        val e = PlaylistEdits(listOf(row("e1", "x")))
        e.apply(EditOp.Remove("e1"))
        e.failed()
        assertEquals(0, e.pending)
        assertEquals(listOf("e1"), keys(e.shown))
    }

    @Test
    fun likedSongsHoldsEachItemOnce() {
        val e = PlaylistEdits(listOf(row("e1", "x")), unique = true)
        assertFalse(e.apply(EditOp.Add(listOf(local(e, "x")), null)))
        assertTrue(e.apply(EditOp.Add(listOf(local(e, "y")), "e1")))
        assertEquals(listOf("y", "x"), e.shown.map { it.itemId })
    }
}
