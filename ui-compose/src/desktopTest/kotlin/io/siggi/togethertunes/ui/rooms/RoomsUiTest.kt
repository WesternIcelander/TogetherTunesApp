package io.siggi.togethertunes.ui.rooms

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.alone.leaveOffer
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.CreateRoomBody
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.RoomListRules
import io.siggi.togethertunes.shared.viewmodel.RoomsHost
import io.siggi.togethertunes.shared.viewmodel.RoomsViewModel
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.SidebarTab
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import io.siggi.togethertunes.ui.frame.WideFrame
import io.siggi.togethertunes.ui.frame.WideFrameTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The room list in the sidebar, the narrow Rooms pane and the Rooms screen with New Room's form, and Leave's question. */
@OptIn(ExperimentalTestApi::class)
class RoomsUiTest {
    private class FakeApi : RoomsApi {
        val queries = mutableListOf<String?>()
        val created = mutableListOf<CreateRoomBody>()
        override suspend fun rooms(q: String?, cursor: String?, limit: Int): CursorPage<Room> {
            queries += q
            val all = listOf(
                Room("r1", "lounge", "Lounge", Actor("user", "u2", "Bob"), "public", "vote", listeners = 3),
                Room("r2", "secret-den", "Secret den", Actor("user", "u1", "Alice"), "unlisted", "owner", listeners = 0),
            )
            return CursorPage(if (q == null) all else all.filter { it.slug.contains(q) })
        }
        override suspend fun create(body: CreateRoomBody): Room {
            created += body
            return Room("r9", "party", body.name, Actor("user", "u1", "Alice"), body.visibility, body.controlMode)
        }
    }

    private class Host : RoomsHost {
        override val me = Me(kind = "user", id = "u1", username = "alice", permissions = listOf("rooms.create"))
        val navigated = mutableListOf<Route>()
        val created = mutableListOf<Room>()
        override fun isThisRoom(ref: String) = ref == "lounge"
        override fun navigate(route: Route) {
            navigated += route
        }
        override fun created(room: Room) {
            created += room
        }
        val links = mutableListOf<String>()
        override fun openLink(link: String): String? {
            links += link
            return if (link.contains("elsewhere")) "Not here" else null
        }
    }

    private class Actions(val rec: WideFrameTest.Recorder, override val rooms: RoomsViewModel) : FrameActions by rec {
        val answers = mutableListOf<LeaveChoice?>()
        override fun leaveAnswer(choice: LeaveChoice?) {
            answers += choice
        }
    }

    private fun state(tab: SidebarTab = SidebarTab.ROOMS, leave: io.siggi.togethertunes.shared.alone.LeaveOffer? = null) = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(tab = tab),
        panel = null,
        player = PlayerBarState("Nothing playing", Route.Rooms, ""),
        leave = leave,
    )

    private val progress = PlayerProgress()

    @Test
    fun openLinkInTheSidebarsRoomsTabTakesAPastedLink() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = Host()
        val vm = RoomsViewModel(FakeApi(), scope, host, debounceMs = 0)
        vm.load()
        val actions = Actions(WideFrameTest.Recorder(), vm)
        setContent { TogetherTunesTheme { WideFrame(state(), { progress }, Route.Songs, actions, video = {}) } }
        onNodeWithTag("sidebar.rooms.openLink").performClick()
        onNodeWithTag("openLink.field").assertIsDisplayed()
        onNodeWithText(RoomsViewModel.OPEN_LINK_HINT).assertIsDisplayed()
        // One that can't be opened: the reason under the field, the dialog stays.
        onNodeWithTag("openLink.field").performTextInput("https://elsewhere.example/rooms/x")
        onNodeWithTag("openLink.open").performClick()
        onNodeWithText("Not here").assertIsDisplayed()
        vm.editOpenLink("https://tunes.example/rooms/lounge")
        waitForIdle()
        onNodeWithTag("openLink.open").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("openLink").fetchSemanticsNodes().size, "closed once it opened")
        assertEquals(listOf("https://elsewhere.example/rooms/x", "https://tunes.example/rooms/lounge"), host.links)
        // Cancel
        onNodeWithTag("sidebar.rooms.openLink").performClick()
        onNodeWithTag("openLink.cancel").performClick()
        waitForIdle()
        assertEquals(null, vm.state.value.openLink)
        scope.cancel()
    }

    @Test
    fun theSidebarsRoomsTabSearchesAndNewRoomOpensTheForm() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val api = FakeApi()
        val host = Host()
        val vm = RoomsViewModel(api, scope, host, debounceMs = 0)
        vm.load()
        val actions = Actions(WideFrameTest.Recorder(), vm)
        var route by mutableStateOf<Route>(Route.Songs)
        setContent { TogetherTunesTheme { WideFrame(state(), { progress }, route, actions, video = {}) } }
        onNodeWithTag("sidebar.rooms.newRoom").assertIsDisplayed()
        onNodeWithTag("sidebar.room.r1").assertIsDisplayed()
        onNodeWithText("3").assertIsDisplayed()
        onNodeWithTag("sidebar.room.r1").performClick()
        assertEquals("navigate /rooms/lounge", actions.rec.calls.last())
        // an unlisted room's exact link name finds it
        onNodeWithTag("sidebar.rooms.search").performTextInput("secret-den")
        waitUntil { api.queries.lastOrNull() == "secret-den" }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("sidebar.room.r1").fetchSemanticsNodes().size)
        onNodeWithTag("sidebar.room.r2").assertIsDisplayed()

        // New Room: the Rooms screen with the form
        onNodeWithTag("sidebar.rooms.newRoom").performClick()
        assertEquals(listOf<Route>(Route.Rooms), host.navigated)
        route = Route.Rooms
        waitForIdle()
        onNodeWithTag("rooms.form").assertIsDisplayed()
        onNodeWithText(RoomsViewModel.INTRO_USER).assertIsDisplayed()
        onNodeWithTag("roomsScreen.room.r2").assertIsDisplayed()
        onNodeWithTag("rooms.form.create").performClick()
        onNodeWithText(RoomsViewModel.NAME_REQUIRED).assertIsDisplayed()
        onNodeWithTag("rooms.form.name").performTextInput("Party")
        onNodeWithTag("rooms.form.slug").performTextInput("a b")
        waitForIdle()
        onNodeWithText(RoomListRules.slugProblem("a b")!!).assertIsDisplayed()
        vm.editForm(slug = "")
        onNodeWithTag("rooms.form.visibility").performClick()
        onNodeWithTag("rooms.form.visibility.public").performClick()
        onNodeWithTag("rooms.form.create").performClick()
        waitUntil { host.created.isNotEmpty() }
        assertEquals(listOf(CreateRoomBody("Party", null, "public", "vote")), api.created)
        assertEquals("Party", host.created.single().name)
        scope.cancel()
    }

    @Test
    fun theNarrowRoomsPaneListsAndSearches() = runDesktopComposeUiTest(width = 400, height = 800) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val api = FakeApi()
        val vm = RoomsViewModel(api, scope, Host(), debounceMs = 0)
        vm.load()
        val actions = Actions(WideFrameTest.Recorder(), vm)
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.ROOM)
        setContent { TogetherTunesTheme { NarrowFrame(state(), { progress }, nav.state.value, actions, video = {}) } }
        onNodeWithTag("narrow.rooms.newRoom").assertIsDisplayed()
        onNodeWithTag("narrow.room.r1").assertIsDisplayed()
        onNodeWithTag("narrow.rooms.search").performTextInput("lounge")
        waitUntil { api.queries.lastOrNull() == "lounge" }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("narrow.room.r2").fetchSemanticsNodes().size)
        onNodeWithTag("narrow.room.r1").performClick()
        assertEquals("navigate /rooms/lounge", actions.rec.calls.last())
        scope.cancel()
    }

    @Test
    fun leaveAsksForkOrRestoreAndADeletedRoomHasNoCancel() = runDesktopComposeUiTest(width = 1280, height = 800) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val actions = Actions(WideFrameTest.Recorder(), RoomsViewModel(FakeApi(), scope, Host()))
        var s by mutableStateOf(state(SidebarTab.LIBRARY, leaveOffer("Lounge", deleted = false)))
        setContent { TogetherTunesTheme { WideFrame(s, { progress }, Route.Songs, actions, video = {}) } }
        onNodeWithText("Leave “Lounge” and play on your own. What do you want to play?").assertIsDisplayed()
        onNodeWithTag("leave.cancel").performClick()
        onNodeWithTag("leave.fork").performClick()
        onNodeWithTag("leave.restore").performClick()
        assertEquals(listOf(null, LeaveChoice.FORK, LeaveChoice.RESTORE), actions.answers)
        s = state(SidebarTab.LIBRARY, leaveOffer("Lounge", deleted = true))
        waitForIdle()
        onNodeWithTag("leave.question").assertIsDisplayed()
        assertTrue(onAllNodesWithTag("leave.cancel").fetchSemanticsNodes().isEmpty())
        s = state(SidebarTab.LIBRARY)
        waitForIdle()
        assertTrue(onAllNodesWithTag("leave.question").fetchSemanticsNodes().isEmpty())
        scope.cancel()
    }
}
