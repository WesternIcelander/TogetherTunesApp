package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplaySelection
import io.siggi.togethertunes.shared.api.model.AutoplaySelections
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.SelectedPlaylist
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.PlaylistApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Library tab's playlist management in the frame, on a fake server and room: the rows with Liked Songs, the
 * autoplay dots of the room open here (dot, Ctrl / Cmd-click, double-click, long press), the others' autoplay
 * playlists, the menu, New / Rename / Delete with their questions, and the sidebar order.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaylistManagerTest {
    private class Server : FrameApi, PlaylistApi {
        val calls = mutableListOf<String>()
        var playlists = listOf(
            Playlist("likes", "Liked Songs", builtin = "likes"),
            Playlist("p1", "Road trip"),
            Playlist("p2", "Focus"),
            Playlist("p3", "Gym"),
        )
        /** The selections per user id (alice is u1). */
        val selected = linkedMapOf("u1" to mutableListOf("p1"), "u2" to mutableListOf("b1"))
        var fail: ApiException? = null
        var failOrder: ApiException? = null
        private var next = 10

        private fun check() {
            fail?.let { throw it }
        }

        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = playlists.also { calls += "playlists" }
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        override suspend fun create(name: String): Playlist {
            calls += "create $name"
            check()
            val p = Playlist("p" + next++, name)
            playlists = playlists.take(1) + p + playlists.drop(1)
            return p
        }

        override suspend fun rename(id: String, name: String) {
            calls += "rename $id $name"
            check()
            playlists = playlists.map { if (it.id == id) it.copy(name = name) else it }
        }

        override suspend fun delete(id: String) {
            calls += "delete $id"
            check()
            playlists = playlists.filter { it.id != id }
        }

        override suspend fun order(ids: List<String>, before: String?) {
            calls += "order $ids before=$before"
            failOrder?.let { throw it }
            val byId = playlists.associateBy { it.id }
            playlists = playlists.take(1) + applyMove(playlists.drop(1).map { it.id }, ids, before).map { byId.getValue(it) }
        }

        override suspend fun autoplay(room: String): AutoplaySelections = listing(room).also { calls += "autoplay $room" }

        override suspend fun setAutoplay(room: String, playlistId: String, on: Boolean): AutoplaySelections {
            calls += (if (on) "select " else "deselect ") + "$room $playlistId"
            check()
            val mine = selected.getValue("u1")
            if (on && playlistId !in mine) mine += playlistId
            if (!on) mine -= playlistId
            return listing(room)
        }

        override suspend fun setOnlyAutoplay(room: String, playlistIds: List<String>): AutoplaySelections {
            calls += "only $room $playlistIds"
            check()
            selected["u1"] = playlistIds.toMutableList()
            return listing(room)
        }

        private fun listing(room: String) = AutoplaySelections(
            roomId = room,
            canSelect = true,
            selections = listOf(
                AutoplaySelection(Actor("user", "u1", "Alice"), selected.getValue("u1").map { id -> SelectedPlaylist(id, playlists.first { it.id == id }.name) }),
                AutoplaySelection(Actor("user", "u2", "Bob"), selected.getValue("u2").map { SelectedPlaylist(it, "Bob's mix") }),
            ),
        )
    }

    private class FakeRoom(override val ref: String) : FrameRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject = JsonObject(emptyMap())
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
    }

    private class Env(test: TestScope) {
        val server = Server()
        val rooms = mutableListOf<FakeRoom>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        var now = 0.0
        val availability = MutableStateFlow(io.siggi.togethertunes.shared.offline.Availability.ONLINE)
        val vm = FrameViewModel(
            api = server,
            rooms = { ref -> FakeRoom(ref).also { rooms += it } },
            scope = scope,
            nav = Navigator(Route.Songs),
            initialUser = FrameUser("u1", "Alice", "alice"),
            tickMs = 0,
            playlistApi = server,
            nowMs = { now },
            availability = availability,
        ).also { it.start() }
        val pm get() = vm.playlistManager
        val sidebar get() = vm.state.value.sidebar

        fun joinLounge(): FakeRoom {
            vm.navigate(Route.Room("lounge"))
            val r = rooms.last()
            r.state.value = RoomState(1, RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = "open"), Timeline("idle"))
            return r
        }

        fun likes() = sidebar.library.first { it.route == Route.Liked }.playlist
        fun dots() = sidebar.playlists.associate { it.id to it.autoplay }
    }

    @Test
    fun withoutARoomThePlaylistsOpenAndHaveNoDots() = runTest {
        val env = Env(this)
        val s = env.sidebar
        assertTrue(s.newPlaylist)
        assertEquals(listOf("Road trip", "Focus", "Gym"), s.playlists.map { it.name })
        assertTrue(s.playlists.all { it.draggable && it.autoplay == null && !it.builtin })
        val likes = assertNotNull(env.likes())
        assertEquals("Liked Songs", likes.name)
        assertEquals(Route.Liked, likes.route)
        assertTrue(likes.builtin)
        assertFalse(likes.draggable)
        assertNull(likes.hint)
        assertEquals(emptyList(), s.others)
        assertFalse(env.server.calls.any { it.startsWith("autoplay") }, "no room, no selections")

        // a click opens; Ctrl-click and a quick second click too (no room to toggle in)
        env.pm.click("p2")
        assertEquals(Route.Playlist("p2"), env.vm.nav.state.value.route)
        assertTrue(env.sidebar.playlists.first { it.id == "p2" }.selected)
        env.pm.click("p2", Mods(ctrl = true))
        env.pm.click("likes")
        env.now += 100
        env.pm.click("likes")
        assertEquals(Route.Liked, env.vm.nav.state.value.route)
        assertTrue(assertNotNull(env.likes()).selected)
        // a long press opens the menu: Open, Rename…, Delete… (Liked Songs: Open)
        env.pm.longPress("p1")
        assertEquals(PlaylistMenuState("p1", "Road trip", listOf(PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE)), env.sidebar.playlistMenu)
        env.pm.choose(PlaylistAction.OPEN)
        assertNull(env.sidebar.playlistMenu)
        assertEquals(Route.Playlist("p1"), env.vm.nav.state.value.route)
        env.pm.openMenu("likes")
        assertEquals(listOf(PlaylistAction.OPEN), env.sidebar.playlistMenu?.actions)
        env.pm.closeMenu()
        assertNull(env.sidebar.playlistMenu)
        env.scope.cancel()
    }

    @Test
    fun theDotsCtrlClickDoubleClickAndLongPressInTheRoomOpenHere() = runTest {
        val env = Env(this)
        val room = env.joinLounge()
        assertTrue("autoplay r1" in env.server.calls)
        assertEquals(mapOf("p1" to true, "p2" to false, "p3" to false), env.dots())
        assertEquals(false, env.likes()?.autoplay)
        val p1 = env.sidebar.playlists[0]
        assertEquals("Stop using Road trip for autoplay", p1.dotLabel)
        assertEquals("Stop using for autoplay", p1.dotHint)
        assertEquals("Selected for autoplay in this room. Double-click: the only one for autoplay; Ctrl/Cmd-click: toggle for autoplay", p1.hint)
        assertEquals("Use Focus for autoplay", env.sidebar.playlists[1].dotLabel)
        assertEquals("Double-click: the only one for autoplay; Ctrl/Cmd-click: toggle for autoplay", env.sidebar.playlists[1].hint)
        // the others' playlists, readable with ?room=
        assertEquals(listOf(OthersAutoplayRow("b1", "Bob's mix", "Bob", Route.Playlist("b1", "r1"))), env.sidebar.others)
        assertEquals("Bob's mix · Bob", env.sidebar.others[0].label)

        // the dot toggles
        env.pm.toggle("p2")
        assertEquals("select r1 p2", env.server.calls.last())
        assertEquals(true, env.dots()["p2"])
        env.pm.toggle("p1")
        assertEquals("deselect r1 p1", env.server.calls.last())
        assertEquals(false, env.dots()["p1"])
        // Ctrl / Cmd-click toggles and doesn't open
        val route = env.vm.nav.state.value.route
        env.pm.click("likes", Mods(meta = true))
        assertEquals("select r1 likes", env.server.calls.last())
        assertEquals(true, env.likes()?.autoplay)
        assertEquals(route, env.vm.nav.state.value.route)
        // double-click: the first click opens, the second makes it the only one
        env.pm.click("p3")
        assertEquals(Route.Playlist("p3"), env.vm.nav.state.value.route)
        env.now += 250
        env.pm.click("p3")
        assertEquals("only r1 [p3]", env.server.calls.last())
        assertEquals(mapOf("p1" to false, "p2" to false, "p3" to true), env.dots())
        assertEquals(false, env.likes()?.autoplay)
        assertEquals(listOf("Bob's mix"), env.sidebar.others.map { it.name }, "other people's selections stay")
        // two clicks too far apart: both open
        val before = env.server.calls.size
        env.pm.click("p2")
        env.now += 400
        env.pm.click("p2")
        assertEquals(before, env.server.calls.size)
        // a long press toggles on touch
        env.pm.longPress("p2")
        assertEquals("select r1 p2", env.server.calls.last())
        // the menu with the room's choices
        env.pm.openMenu("p2")
        assertEquals(
            listOf(PlaylistAction.STOP_USING, PlaylistAction.ONLY, PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE),
            env.sidebar.playlistMenu?.actions,
        )
        env.pm.choose(PlaylistAction.ONLY)
        assertEquals("only r1 [p2]", env.server.calls.last())
        env.pm.openMenu("likes")
        assertEquals(listOf(PlaylistAction.USE, PlaylistAction.ONLY, PlaylistAction.OPEN), env.sidebar.playlistMenu?.actions)
        env.pm.choose(PlaylistAction.USE)
        assertEquals("select r1 likes", env.server.calls.last())
        // a refusal shows under the playlists until the next action succeeds
        env.server.fail = ApiException(403, "forbidden", "You can't pick autoplay playlists in this room.")
        env.pm.toggle("p3")
        assertEquals("You can't pick autoplay playlists in this room.", env.sidebar.playlistError)
        env.server.fail = null
        env.pm.toggle("p3")
        assertNull(env.sidebar.playlistError)

        // leaving: no dots, no others
        env.vm.leave()
        assertTrue(env.sidebar.playlists.all { it.autoplay == null })
        assertEquals(emptyList(), env.sidebar.others)
        assertEquals(null, env.likes()?.autoplay)
        room.close()
        env.scope.cancel()
    }

    @Test
    fun newRenameAndDeleteAskFirst() = runTest {
        val env = Env(this)
        // + New Playlist: the name, then the new playlist opens
        env.pm.newPlaylist()
        var d = assertNotNull(env.sidebar.playlistDialog)
        assertEquals(PlaylistDialog(PlaylistDialog.Kind.NEW, "Name of the new playlist", okLabel = "Create"), d)
        assertTrue(d.input)
        assertTrue(d.cancel)
        assertFalse(d.danger)
        env.pm.cancelDialog()
        assertNull(env.sidebar.playlistDialog)
        env.pm.newPlaylist()
        env.pm.submitDialog("   ")
        assertFalse(env.server.calls.any { it.startsWith("create") }, "a blank name creates nothing")
        env.pm.newPlaylist()
        env.pm.submitDialog("  Mix ")
        assertEquals("create Mix", env.server.calls.last { it.startsWith("create") })
        assertEquals(Route.Playlist("p10"), env.vm.nav.state.value.route)
        assertEquals(listOf("Mix", "Road trip", "Focus", "Gym"), env.sidebar.playlists.map { it.name })
        assertEquals("Mix", env.vm.title(Route.Playlist("p10")))
        // a refused create says why in an alert
        env.server.fail = ApiException(409, "too_many_playlists", "You have too many playlists.")
        env.pm.newPlaylist()
        env.pm.submitDialog("More")
        d = assertNotNull(env.sidebar.playlistDialog)
        assertEquals(PlaylistDialog.Kind.ALERT, d.kind)
        assertEquals("You have too many playlists.", d.text)
        assertEquals("OK", d.okLabel)
        assertFalse(d.cancel)
        env.pm.submitDialog()
        assertNull(env.sidebar.playlistDialog)
        env.server.fail = null

        // Rename…: the old name to start with; unchanged renames nothing
        env.pm.openMenu("p2")
        env.pm.choose(PlaylistAction.RENAME)
        d = assertNotNull(env.sidebar.playlistDialog)
        assertEquals(PlaylistDialog(PlaylistDialog.Kind.RENAME, "Rename the playlist", "Focus", "Rename", "p2"), d)
        env.pm.submitDialog(" Focus ")
        assertFalse(env.server.calls.any { it.startsWith("rename") })
        env.pm.rename("p2")
        env.pm.submitDialog("Deep focus")
        assertEquals("rename p2 Deep focus", env.server.calls.last { it.startsWith("rename") })
        assertEquals("Deep focus", env.sidebar.playlists.first { it.id == "p2" }.name)
        env.pm.rename("likes")
        assertNull(env.sidebar.playlistDialog, "Liked Songs can't be renamed")
        env.server.fail = ApiException(404, "playlist_not_found", "Playlist not found")
        env.pm.rename("p3")
        env.pm.submitDialog("Lifting")
        assertEquals("Playlist not found", env.sidebar.playlistError)
        env.server.fail = null

        // Delete…: the question, then the playlist goes; shown, All My Songs instead (and it's out of the history)
        env.vm.navigate(Route.Playlist("p3"))
        env.pm.openMenu("p3")
        env.pm.choose(PlaylistAction.DELETE)
        d = assertNotNull(env.sidebar.playlistDialog)
        assertEquals("Delete the playlist \"Gym\"? The songs stay in your library.", d.text)
        assertEquals("Delete", d.okLabel)
        assertTrue(d.danger)
        assertFalse(d.input)
        env.pm.submitDialog()
        assertTrue("delete p3" in env.server.calls)
        assertEquals(Route.Songs, env.vm.nav.state.value.route)
        assertFalse(Route.Playlist("p3") in env.vm.nav.state.value.history)
        assertNull(env.sidebar.playlistError)
        assertEquals(listOf("Mix", "Road trip", "Deep focus"), env.sidebar.playlists.map { it.name })
        env.scope.cancel()
    }

    @Test
    fun aNativeMenuIsBuiltWithoutOpeningAndChoosesOnlyWhatItHasNow() = runTest {
        val env = Env(this)
        // without a room: Open, Rename…, Delete… (Liked Songs: Open); nothing opens in the shared state
        assertEquals(listOf(PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE), env.pm.menuFor("p2")?.actions)
        assertEquals(PlaylistMenuState("likes", "Liked Songs", listOf(PlaylistAction.OPEN)), env.pm.menuFor("likes"))
        assertNull(env.pm.menuFor("nope"))
        assertNull(env.sidebar.playlistMenu)
        env.pm.chooseFor("p2", PlaylistAction.OPEN)
        assertEquals(Route.Playlist("p2"), env.vm.nav.state.value.route)
        env.pm.chooseFor("p2", PlaylistAction.RENAME)
        assertEquals(PlaylistDialog.Kind.RENAME, env.sidebar.playlistDialog?.kind)
        assertEquals("Focus", env.sidebar.playlistDialog?.value)
        env.pm.cancelDialog()
        // an action the menu doesn't have now does nothing (a menu built while a room was open)
        val calls = env.server.calls.size
        env.pm.chooseFor("p2", PlaylistAction.USE)
        env.pm.chooseFor("likes", PlaylistAction.DELETE)
        assertEquals(calls, env.server.calls.size)
        assertNull(env.sidebar.playlistDialog)
        // with a room: the autoplay choices
        val room = env.joinLounge()
        assertEquals(listOf(PlaylistAction.USE, PlaylistAction.ONLY, PlaylistAction.OPEN, PlaylistAction.RENAME, PlaylistAction.DELETE), env.pm.menuFor("p2")?.actions)
        env.pm.chooseFor("p2", PlaylistAction.USE)
        assertEquals("select r1 p2", env.server.calls.last())
        assertEquals(true, env.dots()["p2"])
        assertEquals(PlaylistAction.STOP_USING, env.pm.menuFor("p2")?.actions?.first())
        env.pm.chooseFor("p3", PlaylistAction.ONLY)
        assertEquals("only r1 [p3]", env.server.calls.last())
        assertNull(env.sidebar.playlistMenu)
        room.close()
        env.scope.cancel()
    }

    @Test
    fun offlineNewRenameDeleteReorderAndLikesAreRefused() = runTest {
        val env = Env(this)
        env.availability.value = io.siggi.togethertunes.shared.offline.Availability(offline = true)
        val before = env.server.calls.size
        for (ask in listOf({ env.pm.newPlaylist() }, { env.pm.rename("p2") }, { env.pm.delete("p2") })) {
            ask()
            val d = assertNotNull(env.sidebar.playlistDialog)
            assertEquals(PlaylistDialog.Kind.ALERT, d.kind)
            assertEquals("You're offline.", d.text)
            env.pm.submitDialog()
            assertNull(env.sidebar.playlistDialog)
        }
        env.pm.move("p3", "p1")
        assertEquals("You're offline.", env.sidebar.playlistError)
        assertEquals(listOf("p1", "p2", "p3"), env.sidebar.playlists.map { it.id }, "nothing moved")
        env.vm.toggleLike("i1")
        assertEquals(before, env.server.calls.size, "nothing was sent")
        // online again: it works as before
        env.availability.value = io.siggi.togethertunes.shared.offline.Availability.ONLINE
        env.pm.move("p3", "p1")
        assertEquals("order [p3] before=p1", env.server.calls.first { it.startsWith("order") })
        env.scope.cancel()
    }

    @Test
    fun thePlaylistsDragIntoANewOrder() = runTest {
        val env = Env(this)
        assertEquals(listOf("p1", "p2", "p3"), env.pm.order)
        // shown at once, saved, and loaded again
        env.pm.move("p3", "p1")
        assertEquals("order [p3] before=p1", env.server.calls.first { it.startsWith("order") })
        assertEquals(listOf("p3", "p1", "p2"), env.sidebar.playlists.map { it.id })
        assertEquals("playlists", env.server.calls.last())
        env.pm.move("p3", null)
        assertEquals("order [p3] before=null", env.server.calls.last { it.startsWith("order") })
        assertEquals(listOf("p1", "p2", "p3"), env.sidebar.playlists.map { it.id })
        // no-ops send nothing; Liked Songs doesn't move
        val n = env.server.calls.size
        env.pm.move("p1", "p2")
        env.pm.move("p3", null)
        env.pm.move("likes", "p1")
        assertEquals(n, env.server.calls.size)
        // a refusal: the error, and the server's order back
        env.server.failOrder = ApiException(409, "before_playlist_not_found", "That playlist is gone.")
        env.pm.move("p1", null)
        assertEquals("That playlist is gone.", env.sidebar.playlistError)
        assertEquals(listOf("p1", "p2", "p3"), env.sidebar.playlists.map { it.id })
        env.scope.cancel()
    }
}
