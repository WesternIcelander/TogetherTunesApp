package io.siggi.togethertunes.ui.frame

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.RoomPanelApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.RoomPanel
import io.siggi.togethertunes.shared.viewmodel.queueMoveRefusal
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The right panel (wide) and This Room / Now Playing (narrow) on the shared frame with a fake room: the queue's
 * buttons and menus, suggestions, vote to skip, Next episode, Resume autoplay, the moderation menu with the
 * timeout question, a double-click on a tab heading, dragging the queue by control mode, and the read-only state.
 */
@OptIn(ExperimentalTestApi::class)
class RoomPanelUiTest {
    private val me = Actor("user", "u1", "Alice")
    private val bob = Actor("user", "u2", "Bob")
    private val guest = Actor("guest", "g1", "Gus", isGuest = true)

    private class FakeApi : FrameApi {
        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = emptyList()
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
    }

    private class FakePanelApi : RoomPanelApi {
        val calls = mutableListOf<String>()
        override suspend fun playHistory(limit: Int): List<PlayHistoryEntry> = emptyList()
        override suspend fun memberRole(roomId: String, userId: String): String = "member"
        override suspend fun setMemberRole(roomId: String, userId: String, role: String) {
            calls += "setRole $userId $role"
        }
        override suspend fun restrict(roomId: String, person: Actor, durationMs: Long?) {
            calls += "restrict ${person.id} $durationMs"
        }
        override suspend fun disableUser(userId: String) {
            calls += "disable $userId"
        }
    }

    private class FakeRoom(override val ref: String) : FrameRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override val actor = MutableStateFlow<Actor?>(null)
        override val ingest = MutableStateFlow<Map<String, IngestStatus>>(emptyMap())
        val sent = mutableListOf<JsonObject>()
        var refuse: ApiException? = null
        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean {
            sent += msg
            return true
        }
        override suspend fun request(msg: JsonObject): JsonObject {
            refuse?.let { throw it }
            sent += msg
            return JsonObject(emptyMap())
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit
        fun types() = sent.map { it["type"]!!.jsonPrimitive.content }
    }

    private fun item(id: String, mediaType: String = "song", source: String = "upload") = RoomItem(
        id = id, kind = "audio", title = "Song $id", artist = "Band", mediaType = mediaType, source = source,
    )

    private val owner = RoomStateYou(role = "owner", identified = true, canVote = true, canRequest = true, canRequestLibrary = true,
        canYoutube = true, canSkip = true, canModerate = true, canResumeAutoplay = true)

    private fun state(controlMode: String = "owner", you: RoomStateYou = owner) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = controlMode, you = you,
            autoplayStopped = AutoplayStopped(1, "nobody", 120)),
        timeline = Timeline("playing", "c1"),
        current = CurrentEntry("c1", item = item("ep", mediaType = "show")),
        queue = listOf(
            WaitingEntry("e1", item = item("i1"), votes = 2),
            WaitingEntry("e2", item = item("i2")),
            WaitingEntry("e3", item = item("i3", source = "youtube"), status = "failed", addedBy = me),
            WaitingEntry("a1", item = item("i4"), section = "autoplay"),
        ),
        suggestions = listOf(WaitingEntry("s1", item = item("i5"), addedBy = bob)),
        skipVotes = if (controlMode == "vote") SkipVotes("c1", 1, 3) else null,
        presence = Presence(listening = 3, people = listOf(PresentPerson(me), PresentPerson(bob, "remote"), PresentPerson(guest))),
    )

    private class Env {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val panelApi = FakePanelApi()
        val rooms = mutableListOf<FakeRoom>()
        val vm = FrameViewModel(
            api = FakeApi(),
            rooms = { ref -> FakeRoom(ref).also { rooms += it } },
            scope = scope,
            nav = Navigator(Route.Songs),
            tickMs = 0,
            panelApi = panelApi,
        )
    }

    private fun open(env: Env, s: RoomState): FakeRoom {
        env.vm.start()
        env.vm.navigate(Route.Room("lounge"))
        val r = env.rooms.last()
        r.actor.value = me
        r.state.value = s
        env.vm.navigate(Route.Songs)
        return r
    }

    @Test
    fun theQueueTabsButtonsAndMenus() = runDesktopComposeUiTest(width = 1400, height = 1100) {
        val env = Env()
        val room = open(env, state())
        val actions = frameActions(env.vm)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            TogetherTunesTheme { WideFrame(st, { PlayerProgressStub }, nav.route, actions, video = {}) }
        }
        // suggestions above for the owner, with Accept / Reject
        onNodeWithText("Suggestions (1)").assertIsDisplayed()
        assertTrue(top("entry.s:s1") < top("entry.now:c1"), "suggestions above Now Playing")
        onNodeWithTag("entry.accept.s:s1").performClick()
        onNodeWithTag("entry.reject.s:s1").performClick()
        // Now Playing: skip, Next episode (a show episode); no vote-skip outside vote mode
        onNodeWithTag("entry.skip.now:c1").performClick()
        onNodeWithTag("panel.nextEpisode").performClick()
        // Requests: ×, the failed entry's Failed and Retry; From Playlist: ↑ and the stopped notice with Resume
        onNodeWithTag("entry.remove.q:e2").performClick()
        onNodeWithTag("entry.status.q:e3", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("entry.retry.q:e3").performClick()
        list().performScrollToNode(hasTestTag("entry.q:a1"))
        onNodeWithTag("panel.autoplayStopped").assertIsDisplayed()
        onNodeWithText("Autoplay stopped: nobody was here for 2 h.").assertIsDisplayed()
        onNodeWithTag("panel.resumeAutoplay").performClick()
        onNodeWithTag("entry.request.q:a1").performClick()
        assertEquals(
            listOf("suggest.accept", "suggest.reject", "next", "queue.nextEpisode", "queue.remove", "queue.retry", "autoplay.resume", "queue.request"),
            room.types(),
        )
        // the ⋯ menu (and a right-click) offers the rest: Open shows the item
        onNodeWithTag("entry.more.q:a1").performClick()
        onNodeWithTag("entry.menu.OPEN").performClick()
        assertEquals(Route.Item("i4"), env.vm.nav.state.value.route)
        screenshot("panel-queue-owner.png")

        // a double-click on a tab heading opens the room view
        onNodeWithTag("panel.tab.RECENTS").performMouseInput { doubleClick() }
        waitForIdle()
        assertEquals(Route.Room("lounge"), env.vm.nav.state.value.route)
        assertEquals(PanelTab.RECENTS, env.vm.state.value.panel?.tab)
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun voteModeTheMenuPinsAndDraggingIsRefused() = runDesktopComposeUiTest(width = 1400, height = 1100) {
        val env = Env()
        val room = open(env, state("vote"))
        val actions = frameActions(env.vm)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            TogetherTunesTheme { WideFrame(st, { PlayerProgressStub }, nav.route, actions, video = {}) }
        }
        onNodeWithTag("panel.voteSkip").performClick()
        onNodeWithTag("entry.vote.q:e1").performClick()
        onNodeWithTag("entry.q:e1").performMouseInput { rightClick(center) }
        onNodeWithTag("entry.menu.PIN").performClick()
        assertEquals(listOf("voteSkip", "vote", "queue.pin"), room.types())
        // votes order the queue: no dragging, the rows only open
        drag("entry.q:e1", "entry.q:e2")
        assertEquals(3, room.sent.size)
        assertEquals(Route.Songs, env.vm.nav.state.value.route)
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun dragReordersTheQueueWhereAllowed() = runDesktopComposeUiTest(width = 1400, height = 1100) {
        val env = Env()
        val room = open(env, state())
        val actions = frameActions(env.vm)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            TogetherTunesTheme { WideFrame(st, { PlayerProgressStub }, nav.route, actions, video = {}) }
        }
        drag("entry.q:e1", "entry.q:e3", lowerHalf = true)
        waitUntil(timeoutMillis = 3000) { room.types().contains("queue.move") }
        val move = room.sent.last()
        assertEquals("[\"e1\"]", move["entryIds"].toString())
        assertEquals("null", move["beforeEntryId"].toString())
        assertEquals("manual", move["section"]!!.jsonPrimitive.content)
        // banned: read-only, the queue doesn't move
        room.state.value = state(you = owner.copy(restriction = RoomRestriction("ban")))
        waitForIdle()
        onNodeWithTag("panel.readOnly").assertIsDisplayed()
        onNodeWithText("You are banned here: you can listen, nothing else").assertIsDisplayed()
        val before = room.sent.size
        drag("entry.q:e1", "entry.q:e3", lowerHalf = true)
        assertEquals(before, room.sent.size)
        screenshot("panel-read-only.png")
        assertTrue(queueMoveRefusal(room.state.value!!).isNotEmpty())
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun theRoomTabsPeopleAndTheModerationMenu() = runDesktopComposeUiTest(width = 1400, height = 1100) {
        val env = Env()
        open(env, state())
        val actions = frameActions(env.vm)
        env.vm.selectPanelTab(PanelTab.ROOM)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            TogetherTunesTheme { WideFrame(st, { PlayerProgressStub }, nav.route, actions, video = {}) }
        }
        onNodeWithTag("panel.manage").assertIsDisplayed()
        onNodeWithTag("person.letter.user:u2", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("person.guest.guest:g1", useUnmergedTree = true).assertIsDisplayed()
        // no ⋯ for oneself
        assertEquals(0, onAllTags("person.more.user:u1"))
        onNodeWithTag("person.more.user:u2").performClick()
        onNodeWithTag("person.menu.ADD_MODERATOR").assertIsDisplayed()
        onNodeWithTag("person.menu.TIMEOUT").performClick()
        onNodeWithTag("person.dialog.text", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("person.dialog.field").performTextClearance()
        onNodeWithTag("person.dialog.field").performTextInput("later")
        onNodeWithTag("person.dialog.ok").performClick()
        onNodeWithText(RoomPanel.badDuration("later")).assertIsDisplayed()
        screenshot("panel-timeout.png")
        onNodeWithTag("person.dialog.field").performTextClearance()
        onNodeWithTag("person.dialog.field").performTextInput("2h")
        onNodeWithTag("person.dialog.ok").performClick()
        waitUntil { env.panelApi.calls.isNotEmpty() }
        assertEquals(listOf("restrict u2 7200000"), env.panelApi.calls)
        // a guest: right-click opens the menu; Ban asks first
        onNodeWithTag("person.guest:g1").performMouseInput { rightClick(center) }
        onNodeWithTag("person.menu.BAN").performClick()
        onNodeWithTag("person.dialog.cancel").performClick()
        assertEquals(1, env.panelApi.calls.size)
        onNodeWithTag("person.more.guest:g1").performClick()
        onNodeWithTag("person.menu.BAN").performClick()
        onNodeWithTag("person.dialog.ok").performClick()
        waitUntil { env.panelApi.calls.size == 2 }
        assertEquals("restrict g1 null", env.panelApi.calls.last())
        onNodeWithTag("panel.manage").performClick()
        assertEquals(Route.RoomManage("lounge"), env.vm.nav.state.value.route)
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun narrowThisRoomAndUpNext() = runDesktopComposeUiTest(width = 420, height = 900) {
        val env = Env()
        val room = open(env, state("vote"))
        val actions = frameActions(env.vm)
        env.vm.setNarrow(true)
        env.vm.selectTab(MobileTab.ROOM)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            TogetherTunesTheme { NarrowFrame(st, { PlayerProgressStub }, nav, actions, video = {}) }
        }
        onNodeWithTag("narrow.leave").assertIsDisplayed()
        onNodeWithTag("narrow.list").performScrollToNode(hasTestTag("entry.vote.q:e1"))
        onNodeWithTag("entry.vote.q:e1").performClick()
        onNodeWithTag("narrow.list").performScrollToNode(hasTestTag("person.user:u2"))
        onNodeWithTag("person.more.user:u2").performClick()
        onNodeWithTag("person.menu.TIMEOUT").assertIsDisplayed()
        screenshot("narrow-this-room.png")
        assertEquals(listOf("vote"), room.types())
        env.vm.close()
        env.scope.cancel()
    }

    private fun DesktopComposeUiTest.list() = onNodeWithTag("panel.list")

    private fun DesktopComposeUiTest.top(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.top

    private fun DesktopComposeUiTest.onAllTags(tag: String) =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    /** Drags [from] with the mouse onto [to]'s upper (or lower) half. */
    private fun DesktopComposeUiTest.drag(from: String, to: String, lowerHalf: Boolean = false) {
        val a = onNodeWithTag(from).fetchSemanticsNode().boundsInRoot
        val b = onNodeWithTag(to).fetchSemanticsNode().boundsInRoot
        val target = if (lowerHalf) b.top + b.height * 3 / 4 else b.top + b.height / 4
        val dy = target - (a.top + a.height / 2)
        onNodeWithTag(from).performMouseInput {
            moveTo(Offset(width / 3f, height / 2f))
            press()
            for (i in 1..10) moveBy(Offset(0f, dy / 10))
            release()
        }
        waitForIdle()
    }

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }

    private companion object {
        val PlayerProgressStub = io.siggi.togethertunes.shared.viewmodel.PlayerProgress()
    }
}
