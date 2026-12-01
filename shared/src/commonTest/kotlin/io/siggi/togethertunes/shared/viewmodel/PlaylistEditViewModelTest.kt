package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.EditRequest
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.library.OrderHashAnswer
import io.siggi.togethertunes.shared.library.orderHash
import io.siggi.togethertunes.shared.library.reorder
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An own playlist's (and Liked Songs') edits shown at once and checked against the order hash (`libview.ts` with
 * `playlistedit.ts`), on a fake server that checks `expectHash` as the real one does: a match keeps the rows (an add's
 * rows get their entry ids), a mismatch shows the server's list, a refusal puts the rows back with the server's message
 * and loads the list again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistEditViewModelTest {
    private class Server : LibraryApi {
        var entries = mutableListOf<PlaylistEntry>()
        var likesList = false
        val calls = mutableListOf<String>()
        var gate: CompletableDeferred<Unit>? = null
        var fail: Exception? = null
        /** Another session's change, made before the next edit is applied. */
        var meanwhile: (() -> Unit)? = null
        private var next = 0

        fun detail(): PlaylistWithEntries = if (likesList) {
            PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", entries = entries.toList(), hash = orderHash(entries.map { it.item.id }))
        } else {
            PlaylistWithEntries("p1", "Road trip", entries = entries.toList(), hash = orderHash(entries.map { it.item.id }))
        }

        override suspend fun playlistEdit(playlistId: String, likes: Boolean, request: EditRequest<*>): OrderHashAnswer {
            calls += when (request) {
                is EditRequest.Add -> "add $playlistId ${request.itemIds} before=${request.beforeEntryId}"
                is EditRequest.Move -> "move $playlistId ${request.entryIds} before=${request.beforeEntryId}"
                is EditRequest.Remove -> if (likes) "unlike ${request.itemId}" else "remove $playlistId ${request.entryId}"
            }
            gate?.await()
            fail?.let { throw it }
            meanwhile?.invoke()
            meanwhile = null
            var newIds: List<String>? = null
            when (request) {
                is EditRequest.Add -> {
                    val at = request.beforeEntryId?.let { b -> entries.indexOfFirst { it.id == b } } ?: entries.size
                    val added = request.itemIds.map { PlaylistEntry("s" + ++next, item(it), 100) }
                    entries.addAll(at, added)
                    newIds = added.map { it.id }
                }
                is EditRequest.Move -> {
                    val byId = entries.associateBy { it.id }
                    entries = reorder(entries.map { it.id }, request.entryIds, request.beforeEntryId).map { byId.getValue(it) }.toMutableList()
                }
                is EditRequest.Remove -> entries.removeAll { if (likes) it.item.id == request.itemId else it.id == request.entryId }
            }
            val hash = orderHash(entries.map { it.item.id })
            return if (hash == request.expectHash) {
                OrderHashAnswer(hash, match = true, entryIds = newIds)
            } else {
                OrderHashAnswer(hash, match = false, playlist = detail())
            }
        }

        override suspend fun playlist(id: String): PlaylistWithEntries = detail().also { calls += "playlist $id" }
        override suspend fun likes(): PlaylistWithEntries = detail().also { calls += "likes" }
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int) = CursorPage<LibraryEntry>()
        override suspend fun shows(name: String?) = ShowsResponse()
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw UnsupportedOperationException()
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = throw AssertionError("sent without the hash")
        override suspend fun unlike(itemId: String) = throw AssertionError("sent without the hash")
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            throw AssertionError("sent without the hash")
    }

    private class Host : SongHost {
        val events = mutableListOf<String>()
        override val room: FrameRoom? = null
        override val signedIn = true
        override val canImportLinks = false
        override fun libraryChanged() {
            events += "libraryChanged"
        }
        override fun unliked(itemId: String) {
            events += "unliked $itemId"
        }
    }

    companion object {
        fun item(id: String, title: String = id.uppercase()) = ItemSummary(
            id = id, kind = "audio", title = title, source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1,
        )
    }

    private val scope = TestScope(UnconfinedTestDispatcher())
    private val server = Server().apply {
        entries = mutableListOf(PlaylistEntry("e1", item("i1"), 1), PlaylistEntry("e2", item("i2"), 2), PlaylistEntry("e3", item("i3"), 3))
    }
    private val host = Host()

    private fun vm(route: Route = Route.Playlist("p1")) =
        LibraryListViewModel(route, server, scope, host = host, wallNowMs = { 42 }).also { it.start() }

    private fun LibraryListViewModel.keys() = state.value.rows.map { it.key }
    private fun LibraryListViewModel.titles() = state.value.rows.map { it.title }

    @Test
    fun aMatchKeepsTheRowsShownAtOnce() {
        val vm = vm()
        server.calls.clear()
        val gate = CompletableDeferred<Unit>()
        server.gate = gate
        vm.songs.chooseFor(vm.state.value.rows[0], SongMenuEntry.Song(SongAction.REMOVE_FROM_PLAYLIST), wide = true) { }
        assertEquals(listOf("e2", "e3"), vm.keys(), "shown at once")
        assertEquals("2 songs · 0m", vm.state.value.summary)
        assertTrue(vm.editsPending)
        // a move made while the remove is on its way goes after it
        vm.moveEntries(listOf("e3"), "e2")
        assertEquals(listOf("e3", "e2"), vm.keys())
        gate.complete(Unit)
        server.gate = null
        assertEquals(listOf("remove p1 e1", "move p1 [e3] before=e2"), server.calls, "matched: no reload")
        assertEquals(listOf("e3", "e2"), vm.keys())
        assertEquals(listOf("e3", "e2"), server.entries.map { it.id })
        assertEquals(listOf("libraryChanged"), host.events, "the sidebar's counts follow a remove (not a move)")
        assertTrue(!vm.editsPending)
    }

    @Test
    fun anAddShowsAtOnceTakesItsEntryIdsAndAMoveOfItWaitsForThem() {
        val vm = vm()
        server.calls.clear()
        val gate = CompletableDeferred<Unit>()
        server.gate = gate
        // i1 is known here (a row of the list), i9 isn't: a stand-in with the drag's title until the list loads again
        assertTrue(vm.addEntries(listOf("i1", "i9"), listOf("One", "Nine"), before = "e2"))
        assertEquals(listOf("I1", "I1", "Nine", "I2", "I3"), vm.titles())
        assertEquals("2 songs added.", vm.songs.state.value.notice)
        val local = vm.keys()[2]
        assertTrue(local.startsWith("local:"))
        vm.moveEntries(listOf(local), null)
        assertEquals(listOf("I1", "I1", "I2", "I3", "Nine"), vm.titles())
        gate.complete(Unit)
        server.gate = null
        assertEquals(listOf("add p1 [i1, i9] before=e2", "move p1 [s2] before=null", "playlist p1"), server.calls,
            "the move names the new entry's id; the stand-in makes the list load again")
        assertEquals(listOf("e1", "s1", "e2", "e3", "s2"), vm.keys())
        assertEquals(listOf("libraryChanged"), host.events)
    }

    @Test
    fun aMismatchShowsTheServersList() {
        val vm = vm()
        server.calls.clear()
        // another session added i7 at the end meanwhile
        server.meanwhile = { server.entries.add(PlaylistEntry("x7", item("i7"), 7)) }
        vm.moveEntries(listOf("e1"), null)
        assertEquals(listOf("move p1 [e1] before=null"), server.calls)
        assertEquals(listOf("e2", "e3", "x7", "e1"), vm.keys(), "the server's whole list")
        assertEquals(listOf(1, 2, 3, 4), vm.state.value.rows.map { it.num })
        // later edits go against it
        vm.songs.chooseFor(vm.state.value.rows[2], SongMenuEntry.Song(SongAction.REMOVE_FROM_PLAYLIST), wide = true) { }
        assertEquals("remove p1 x7", server.calls.last())
        assertEquals(listOf("e2", "e3", "e1"), vm.keys())
    }

    @Test
    fun aRefusalPutsTheRowsBackShowsTheServersMessageAndLoadsTheListAgain() {
        val vm = vm()
        server.calls.clear()
        val gate = CompletableDeferred<Unit>()
        server.gate = gate
        server.fail = ApiException(404, "item_not_found", "That song is gone.")
        vm.addEntries(listOf("i8"), listOf("Eight"), before = null)
        vm.moveEntries(listOf("e3"), "e1")
        assertEquals(listOf("I3", "I1", "I2", "Eight"), vm.titles())
        gate.complete(Unit)
        server.gate = null
        server.fail = null
        assertEquals("That song is gone.", vm.songs.state.value.error)
        assertEquals(listOf("add p1 [i8] before=null", "playlist p1"), server.calls, "everything queued is dropped; the list loads again")
        assertEquals(listOf("e1", "e2", "e3"), vm.keys())
        assertEquals(ListLoad.READY, vm.state.value.load, "loaded again in place")
        assertEquals(emptyList(), host.events)
    }

    @Test
    fun likedSongsUnlikesThroughTheLikesAndHoldsEachSongOnce() {
        server.likesList = true
        server.entries = mutableListOf(PlaylistEntry("l1", item("i1"), 1), PlaylistEntry("l2", item("i2"), 2))
        val vm = vm(Route.Liked)
        server.calls.clear()
        vm.songs.chooseFor(vm.state.value.rows[1], SongMenuEntry.Song(SongAction.UNLIKE), wide = true) { }
        assertEquals(listOf("unlike i2"), server.calls)
        assertEquals(listOf("l1"), vm.keys())
        assertEquals(listOf("libraryChanged", "unliked i2"), host.events.sorted())
        // already liked: nothing is sent
        assertTrue(vm.addEntries(listOf("i1"), listOf("One"), before = null))
        assertEquals("Already in Liked Songs.", vm.songs.state.value.notice)
        assertEquals(listOf("unlike i2"), server.calls)
        // several dropped: only the ones not liked yet are sent
        vm.addEntries(listOf("i1", "i5"), listOf("One", "Five"), before = null)
        assertEquals("add likes [i5] before=null", server.calls[1])
        assertEquals(listOf("i1", "i5"), vm.state.value.rows.map { it.itemId })
        assertNull(vm.songs.state.value.error)
    }

    @Test
    fun anotherPersonsPlaylistTakesNoEdits() {
        val vm = LibraryListViewModel(Route.Playlist("p9", room = "r1"), object : LibraryApi by server {
            override suspend fun autoplayPlaylist(room: String, id: String) =
                AutoplayPlaylist(io.siggi.togethertunes.shared.api.model.Actor("user", "u2", "Bob"), server.detail())
        }, scope).also { it.start() }
        assertEquals(false, vm.addEntries(listOf("i1"), emptyList(), null))
        assertEquals(false, vm.removeEntry("e1"))
    }
}
