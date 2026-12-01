package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomYou
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The room list: the rooms with listener counts, the search (debounced, the server's order kept), Load more, and New Room's form. */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomsViewModelTest {
    private fun room(id: String, slug: String, name: String, listeners: Int? = 0, role: String? = null, owner: Actor = Actor("user", "u2", "Bob")) =
        Room(id, slug, name, owner, "public", "vote", you = RoomYou(role = role), listeners = listeners)

    private class FakeApi : RoomsApi {
        val calls = mutableListOf<Pair<String?, String?>>()
        val pages = HashMap<Pair<String?, String?>, CursorPage<Room>>()
        var gate: CompletableDeferred<Unit>? = null
        var fail: ApiException? = null
        var createFail: ApiException? = null
        val created = mutableListOf<CreateRoomBody>()

        override suspend fun rooms(q: String?, cursor: String?, limit: Int): CursorPage<Room> {
            calls += q to cursor
            val g = gate
            if (g != null && q == "slow") g.await()
            fail?.let { throw it }
            return pages[q to cursor] ?: CursorPage()
        }

        override suspend fun create(body: CreateRoomBody): Room {
            createFail?.let { throw it }
            created += body
            return Room("new1", body.slug ?: "party", body.name, Actor("user", "u1", "Alice"), body.visibility, body.controlMode)
        }
    }

    private class Host : RoomsHost {
        override var me: Me? = Me(kind = "user", id = "u1", username = "alice", permissions = listOf("rooms.create"))
        var open: String? = null
        val navigated = mutableListOf<Route>()
        val createdRooms = mutableListOf<Room>()
        override fun isThisRoom(ref: String) = ref == open
        override fun navigate(route: Route) {
            navigated += route
        }
        override fun created(room: Room) {
            createdRooms += room
        }
        val links = mutableListOf<String>()
        var linkProblem: String? = null
        override fun openLink(link: String): String? {
            links += link
            return linkProblem
        }
    }

    private class Env(test: TestScope) {
        val api = FakeApi()
        val host = Host()
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        val vm = RoomsViewModel(api, scope, host)
    }

    @Test
    fun theListWithListenerCountsAndTheRoomOpenHere() = runTest {
        val env = Env(this)
        assertEquals(RoomsViewModel.LOADING, env.vm.state.value.status)
        env.api.pages[null to null] = CursorPage(listOf(
            room("r1", "lounge", "Lounge", listeners = 3, role = "owner", owner = Actor("user", "u1", "Alice")),
            room("r2", "", "Quiet", listeners = null, owner = Actor("guest", "g1", "Gus", isGuest = true)),
        ))
        env.host.open = "lounge"
        env.vm.load()
        val s = env.vm.state.value
        assertNull(s.status)
        assertEquals(listOf("Lounge", "Quiet"), s.rows.map { it.name })
        assertEquals(RoomRow("r1", "Lounge", Route.Room("lounge"), "Alice", false, "Public", "Vote", "Owner", 3, current = true), s.rows[0])
        assertEquals(Route.Room("r2"), s.rows[1].route, "a room without a slug by its id")
        assertEquals(0, s.rows[1].listeners, "no count: nobody")
        assertTrue(s.rows[1].ownerIsGuest)
        assertEquals("", s.rows[1].role)
        assertFalse(s.rows[1].current)
        assertFalse(s.more)
        assertTrue(s.canCreate)
        assertEquals(RoomsViewModel.INTRO_USER, s.intro)
        // the room open here changes
        env.host.open = "r2"
        env.vm.redraw()
        assertEquals(listOf(false, true), env.vm.state.value.rows.map { it.current })
        env.scope.cancel()
    }

    @Test
    fun openLinkOpensAPastedLinkOrSaysWhyNot() = runTest {
        val env = Env(this)
        assertNull(env.vm.state.value.openLink)
        env.vm.editOpenLink("ignored while closed")
        assertNull(env.vm.state.value.openLink)
        env.vm.showOpenLink()
        assertEquals(OpenLinkForm(), env.vm.state.value.openLink)
        // Nothing pasted: asked for a link.
        env.vm.submitOpenLink()
        assertEquals(RoomsViewModel.LINK_REQUIRED, env.vm.state.value.openLink?.error)
        assertTrue(env.host.links.isEmpty())
        // A link the app can't open: the dialog stays with the reason, which goes once the link changes.
        env.host.linkProblem = "Not a link"
        env.vm.editOpenLink("https://elsewhere.example/rooms/x")
        assertNull(env.vm.state.value.openLink?.error)
        env.vm.submitOpenLink()
        assertEquals(OpenLinkForm("https://elsewhere.example/rooms/x", "Not a link"), env.vm.state.value.openLink)
        env.vm.editOpenLink("https://tunes.example/rooms/lounge")
        assertEquals(OpenLinkForm("https://tunes.example/rooms/lounge"), env.vm.state.value.openLink)
        // One that opens: the dialog closes.
        env.host.linkProblem = null
        env.vm.submitOpenLink()
        assertNull(env.vm.state.value.openLink)
        assertEquals(listOf("https://elsewhere.example/rooms/x", "https://tunes.example/rooms/lounge"), env.host.links)
        // Cancel.
        env.vm.showOpenLink()
        env.vm.closeOpenLink()
        assertNull(env.vm.state.value.openLink)
        env.scope.cancel()
    }

    @Test
    fun theSearchRunsAfterTypingStopsAndKeepsTheServersOrder() = runTest {
        val env = Env(this)
        env.vm.load()
        assertEquals(RoomListRules.NO_ROOMS_YET, env.vm.state.value.status)
        // an unlisted room's exact link name: the server puts it first
        env.api.pages["secret-den" to null] = CursorPage(listOf(room("r9", "secret-den", "Secret den"), room("r3", "den", "The den")))
        env.vm.setQuery("secret")
        env.vm.setQuery("secret-den")
        assertEquals("secret-den", env.vm.state.value.query)
        advanceTimeBy(RoomsViewModel.DEBOUNCE_MS - 1)
        runCurrent()
        assertEquals(listOf<Pair<String?, String?>>(null to null), env.api.calls, "nothing before 250 ms")
        advanceTimeBy(2)
        runCurrent()
        assertEquals("secret-den" to null, env.api.calls.last())
        assertEquals(2, env.api.calls.size, "only the last text was searched")
        assertEquals(listOf("Secret den", "The den"), env.vm.state.value.rows.map { it.name })
        // nothing found
        env.vm.setQuery("zzz")
        advanceTimeBy(RoomsViewModel.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals(RoomListRules.NO_ROOM_MATCHES, env.vm.state.value.status)
        assertTrue(env.vm.state.value.rows.isEmpty())
        env.scope.cancel()
    }

    @Test
    fun anAnswerForAnOlderSearchIsDropped() = runTest {
        val env = Env(this)
        env.api.gate = CompletableDeferred()
        env.api.pages["slow" to null] = CursorPage(listOf(room("r1", "slow", "Slow")))
        env.api.pages["fast" to null] = CursorPage(listOf(room("r2", "fast", "Fast")))
        env.vm.setQuery("slow")
        advanceTimeBy(RoomsViewModel.DEBOUNCE_MS + 1)
        runCurrent()
        env.vm.setQuery("fast")
        advanceTimeBy(RoomsViewModel.DEBOUNCE_MS + 1)
        runCurrent()
        assertEquals(listOf("Fast"), env.vm.state.value.rows.map { it.name })
        env.api.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf("Fast"), env.vm.state.value.rows.map { it.name }, "the slow answer came too late")
        env.scope.cancel()
    }

    @Test
    fun loadMoreAddsTheNextPageAndErrorsShow() = runTest {
        val env = Env(this)
        env.api.pages[null to null] = CursorPage(listOf(room("r1", "a", "A")), nextCursor = "c1")
        env.api.pages[null to "c1"] = CursorPage(listOf(room("r2", "b", "B")))
        env.vm.load()
        assertTrue(env.vm.state.value.more)
        env.vm.loadMore()
        assertEquals(listOf("A", "B"), env.vm.state.value.rows.map { it.name })
        assertFalse(env.vm.state.value.more)
        assertFalse(env.vm.state.value.loadingMore)
        env.api.fail = ApiException(500, "server_error", "Something broke")
        env.vm.load()
        assertEquals("Something broke", env.vm.state.value.status)
        assertEquals(listOf("A", "B"), env.vm.state.value.rows.map { it.name }, "the rows stay")
        env.scope.cancel()
    }

    @Test
    fun newRoomIsOnlyForUsersWhoMayCreateRooms() = runTest {
        val env = Env(this)
        env.host.me = Me(kind = "user", id = "u1", permissions = emptyList())
        env.vm.load()
        assertFalse(env.vm.state.value.canCreate)
        assertEquals(RoomsViewModel.INTRO_USER, env.vm.state.value.intro)
        env.host.me = Me(kind = "guest", id = "g1")
        env.vm.redraw()
        assertEquals(RoomsViewModel.INTRO_OTHERS, env.vm.state.value.intro)
        env.scope.cancel()
    }

    @Test
    fun theFormIsCheckedSentAndHandedToTheFrame() = runTest {
        val env = Env(this)
        env.vm.load()
        env.vm.openNewRoom()
        assertEquals(listOf<Route>(Route.Rooms), env.host.navigated)
        assertEquals(1, env.vm.state.value.focusCreate)
        val f0 = env.vm.state.value.form
        assertEquals("unlisted", f0.visibility, "the web's default")
        assertEquals("vote", f0.controlMode)
        // no name
        env.vm.create()
        assertEquals(RoomsViewModel.NAME_REQUIRED, env.vm.state.value.form.errors[CreateRoomField.NAME])
        assertTrue(env.api.created.isEmpty())
        // the link name is checked as it is typed
        env.vm.editForm(name = "Party", slug = "a b")
        assertEquals(null, env.vm.state.value.form.errors[CreateRoomField.NAME], "typing a name clears its error")
        assertTrue(CreateRoomField.SLUG in env.vm.state.value.form.errors)
        env.vm.create()
        assertTrue(env.api.created.isEmpty())
        // the server's field error
        env.vm.editForm(slug = "Party-Time", visibility = "public", controlMode = "open")
        assertTrue(env.vm.state.value.form.errors.isEmpty())
        env.api.createFail = ApiException(409, "slug_taken", "That link name is taken")
        env.vm.create()
        assertEquals("That link name is taken", env.vm.state.value.form.errors[CreateRoomField.SLUG])
        assertFalse(env.vm.state.value.form.busy)
        // a form-wide error
        env.api.createFail = ApiException(403, "forbidden", "Not allowed")
        env.vm.create()
        assertEquals("Not allowed", env.vm.state.value.form.error)
        // created: handed to the frame, the form empty again, the list reloaded
        env.api.createFail = null
        val before = env.api.calls.size
        env.vm.create()
        assertEquals(listOf(CreateRoomBody("Party", "party-time", "public", "open")), env.api.created)
        assertEquals("Party", env.host.createdRooms.single().name)
        assertEquals(NewRoomForm(), env.vm.state.value.form)
        assertEquals(before + 1, env.api.calls.size)
        env.scope.cancel()
    }
}
