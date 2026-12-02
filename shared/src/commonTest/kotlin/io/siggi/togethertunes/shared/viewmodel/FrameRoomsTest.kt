package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.alone.AloneFixture
import io.siggi.togethertunes.shared.alone.AwayInRoom
import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.LeaveChoice
import io.siggi.togethertunes.shared.alone.RoomSwitcher
import io.siggi.togethertunes.shared.alone.currentId
import io.siggi.togethertunes.shared.alone.leaveOffer
import io.siggi.togethertunes.shared.alone.song
import io.siggi.togethertunes.shared.alone.waitingIds
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.AloneFrameRoom
import io.siggi.togethertunes.shared.frame.AloneMedia
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.LocalFrameRooms
import io.siggi.togethertunes.shared.frame.QueueOutcome
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The frame with local alone mode and room switching ([LocalFrameRooms] on a real [io.siggi.togethertunes.shared.alone.AloneSession]
 * and fake rooms): alone when no room is open, joining sets it aside, Leave asks fork or restore (Cancel keeps
 * the room), a deleted room asks without Cancel, New Room moves the local song and queue in, and the room the
 * app was in is joined again at start.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FrameRoomsTest {
    private class FakeApi : FrameApi {
        override suspend fun me() = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice", permissions = listOf("rooms.create"))
        override suspend fun playlists() = listOf(Playlist("likes", "Liked Songs", builtin = "likes"))
        override suspend fun uncategorizedCount() = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String) = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String) = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
    }

    private class FakeRoomsApi : RoomsApi {
        var rooms = listOf(Room("r1", "lounge", "Lounge", Actor("user", "u2", "Bob"), "public", "open", listeners = 4))
        override suspend fun rooms(q: String?, cursor: String?, limit: Int) = CursorPage(rooms)
        override suspend fun create(body: CreateRoomBody) = Room("r9", "party", body.name, Actor("user", "u1", "Alice"), body.visibility, body.controlMode)
    }

    /** A room that answers like an open-mode room where the user may skip (`queue.add`, `next`, `pause`, `seek`). */
    private class FakeRoom(override val ref: String, initial: RoomState?) : FrameRoom {
        override val state = MutableStateFlow(initial)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override val link = MutableStateFlow(RoomLink.LIVE)
        /** The offline fork's copy while [link] isn't live. */
        var copy: AloneCopy? = null
        override fun forkCopy(): AloneCopy? = copy
        val sent = mutableListOf<JsonObject>()
        var closed = false
        var clock = 50_000.0
        private var n = 0

        override fun serverNow() = clock
        override suspend fun send(msg: JsonObject): Boolean {
            request(msg)
            return true
        }
        override suspend fun request(msg: JsonObject): JsonObject {
            sent += msg
            val s = state.value ?: return JsonObject(emptyMap())
            when (msg["type"]!!.jsonPrimitive.content) {
                "queue.add" -> {
                    val id = "e${++n}"
                    val item = song(msg["itemId"]!!.jsonPrimitive.content)
                    state.value = if (s.current == null) {
                        s.copy(version = s.version + 1, current = CurrentEntry(id, item = item), timeline = Timeline(TimelineState.PLAYING, id, clock.toLong(), 0))
                    } else {
                        s.copy(version = s.version + 1, queue = s.queue + WaitingEntry(id, item = item))
                    }
                    return buildJsonObject { put("entryId", id) }
                }
                "pause" -> state.value = s.copy(version = s.version + 1, timeline = s.timeline.copy(state = TimelineState.PAUSED))
                "seek" -> state.value = s.copy(version = s.version + 1, timeline = s.timeline.copy(anchorPositionMs = msg["positionMs"]!!.jsonPrimitive.long))
            }
            return JsonObject(emptyMap())
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() {
            closed = true
        }

        fun types() = sent.map { it["type"]!!.jsonPrimitive.content }
    }

    private fun roomState(slug: String, name: String, current: Boolean = true) = RoomState(
        version = 3,
        room = RoomInfo(id = "id-$slug", slug = slug, name = name, controlMode = "open", you = RoomStateYou(identified = true, canSkip = true, canRequest = true)),
        timeline = if (current) Timeline(TimelineState.PLAYING, "c1", anchorServerMs = 40_000, anchorPositionMs = 1_000) else Timeline(TimelineState.IDLE),
        current = if (current) CurrentEntry("c1", item = song("roomsong", durationMs = 200_000)) else null,
        queue = if (current) listOf(WaitingEntry("w1", item = song("req1")), WaitingEntry("w2", item = song("auto1"), section = "autoplay")) else emptyList(),
    )

    private class Env(test: TestScope, val store: MemoryKeyValueStore = MemoryKeyValueStore(), val f: AloneFixture = AloneFixture(store = store)) {
        // the background scope: the local playback's ticks never keep the test from ending
        val scope = CoroutineScope(test.backgroundScope.coroutineContext + Job(test.backgroundScope.coroutineContext[Job]) + UnconfinedTestDispatcher(test.testScheduler))
        val roomsApi = FakeRoomsApi()
        val opened = mutableListOf<FakeRoom>()
        val alones = mutableListOf<AloneFrameRoom>()
        var nextState: (String) -> RoomState? = { null }
        val players = FakePlayerFactory(f.clock)
        val local = LocalFrameRooms(f.session, store, { ref -> FakeRoom(ref, nextState(ref)).also { opened += it } }, "window-1", scope) { s ->
            val media = AloneMedia(ChosenSourceResolver { _, chosen -> MediaSource.Url("https://tunes.example" + chosen.url) })
            AloneFrameRoom(s, players, { media }, scope, now = { f.clock.now }).also { it.start(); alones += it }
        }

        val offline = MutableStateFlow(false)

        fun vm(start: Route = Route.Songs) = FrameViewModel(
            api = FakeApi(),
            rooms = { error("rooms open through LocalFrameRooms") },
            scope = scope,
            nav = Navigator(start),
            roomsApi = roomsApi,
            localRooms = local,
            tickMs = 0,
            offline = offline,
        )
    }

    @Test
    fun aloneWhenNoRoomIsOpenAndJoiningSetsItAside() = runTest {
        val env = Env(this)
        env.f.session.add(listOf(song("a"), song("b")))
        val vm = env.vm()
        vm.start()
        val alone = vm.state.value
        assertEquals(FrameViewModel.ON_YOUR_OWN, alone.panel?.title)
        assertFalse(alone.panel!!.canLeave, "nothing to leave alone")
        assertEquals("Song a", alone.player.title)
        assertEquals(PlayerControls.CONTROLS, alone.player.controls)
        assertEquals(listOf("Song b"), alone.panel!!.requests.map { it.title })
        vm.leave()
        assertNull(vm.state.value.leave, "Leave does nothing alone")
        assertTrue(env.players.players.isNotEmpty(), "local playback runs on the platform's player")

        // the player bar acts on the local state
        vm.playPause()
        assertEquals(TimelineState.PAUSED, env.f.session.currentTimeline.state)
        vm.playPause()
        assertEquals(TimelineState.PLAYING, env.f.session.currentTimeline.state)
        vm.next()
        assertEquals("b", env.f.session.currentId)
        vm.previous()
        assertEquals("a", env.f.session.currentId)
        // adding a song alone: Play now and Add to Queue on the local queue
        val summary = ItemSummary("c", "audio", "Song c", source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)
        assertEquals(QueueOutcome.PLAYING, vm.currentRoom!!.queueItem(summary, DoubleClickAction.PLAY_NOW))
        assertEquals("c", env.f.session.currentId)
        assertEquals(QueueOutcome.ADDED, vm.currentRoom!!.queueItem(summary.copy(id = "d"), DoubleClickAction.QUEUE))
        assertEquals("d", env.f.session.waitingIds.last())
        assertTrue(env.opened.isEmpty(), "nothing went to a server room")

        // a room's view joins it: the local state is set aside (paused, saved)
        vm.navigate(Route.Room("lounge"))
        val room = env.opened.single()
        assertEquals("lounge", room.ref)
        assertTrue(vm.currentRoom === room)
        assertEquals(TimelineState.PAUSED, env.f.session.currentTimeline.state)
        assertEquals(AwayInRoom("lounge", "Lounge", resumePlaying = true), env.local.away)
        assertNotNull(env.store.get(RoomSwitcher.KEY_AWAY))
        room.state.value = roomState("lounge", "Lounge")
        val inRoom = vm.state.value
        assertEquals("Lounge", inRoom.panel?.title)
        assertTrue(inRoom.panel!!.canLeave)
        assertEquals("Song roomsong", inRoom.player.title)
        assertTrue(inRoom.sidebar.rooms.single().current)
        assertEquals(4, inRoom.sidebar.rooms.single().listeners)
        env.scope.cancel()
    }

    @Test
    fun offlineTheBannerWaitsOutBlipsAndTheRoomsForkCanBeLeftForAloneMode() = runTest {
        val env = Env(this)
        env.f.session.add(listOf(song("mine")))
        env.nextState = { ref -> roomState(ref, "Lounge") }
        val vm = env.vm(Route.Room("lounge"))
        vm.start()
        val room = env.opened.single()
        assertNull(vm.state.value.connection)

        // A blip: the server unreachable for 2 s, no banner.
        env.offline.value = true
        advanceTimeBy(2_000)
        runCurrent()
        assertNull(vm.state.value.connection)
        env.offline.value = false
        advanceTimeBy(10_000)
        runCurrent()
        assertNull(vm.state.value.connection, "short blips don't flicker the banner")

        // Lost for good: the room's fork plays at once (marked as reconnecting), the banner after a few seconds.
        env.offline.value = true
        room.link.value = RoomLink.RECONNECTING
        room.state.value = room.state.value!!.copy(room = room.state.value!!.room.copy(you = RoomStateYou(identified = true)))
        val forked = assertNotNull(vm.state.value.connection)
        assertFalse(forked.banner)
        assertEquals(FrameViewModel.RECONNECTING, forked.roomText)
        assertTrue(forked.switchToAlone)
        assertEquals(PlayerControls.LISTENER, vm.state.value.player.controls, "the fork is read-only")
        advanceTimeBy(FrameViewModel.OFFLINE_BANNER_DELAY_MS)
        runCurrent()
        val shown = assertNotNull(vm.state.value.connection)
        assertTrue(shown.banner)
        assertEquals("You're offline. Playing what's on this device.", shown.bannerText)

        // The fork ran out.
        room.link.value = RoomLink.WAITING
        assertEquals("Waiting for the connection…", vm.state.value.connection?.roomText)

        // "Switch to alone mode": the room is left, alone mode starts with the fork's song and queue.
        room.copy = AloneCopy(song("roomsong", durationMs = 200_000), positionMs = 30_000, playing = true, queue = listOf(song("req1"), song("auto1")))
        vm.switchToAlone()
        assertTrue(room.closed)
        assertNull(env.local.away, "not rejoined once the connection is back")
        assertEquals(FrameViewModel.ON_YOUR_OWN, vm.state.value.panel?.title)
        assertEquals("roomsong", env.f.session.currentId)
        assertEquals(listOf("req1", "auto1"), env.f.session.waitingIds)
        assertEquals(RoomLink.LIVE, vm.state.value.connection?.room, "alone mode never waits for the server")
        assertTrue(vm.state.value.connection!!.banner, "still offline")

        // Back online: the banner goes, and no room is joined again.
        env.offline.value = false
        runCurrent()
        assertNull(vm.state.value.connection)
        assertEquals(1, env.opened.size)
        env.scope.cancel()
    }

    @Test
    fun switchToAloneDoesNothingWhileTheRoomIsLive() = runTest {
        val env = Env(this)
        env.nextState = { ref -> roomState(ref, "Lounge") }
        val vm = env.vm(Route.Room("lounge"))
        vm.start()
        val room = env.opened.single()
        vm.switchToAlone()
        assertFalse(room.closed)
        assertEquals("Lounge", vm.state.value.panel?.title)
        env.scope.cancel()
    }

    @Test
    fun leaveAsksForkOrRestoreAndCancelKeepsTheRoom() = runTest {
        val env = Env(this)
        env.f.session.add(listOf(song("a"), song("b")))
        env.nextState = { ref -> roomState(ref, "Lounge") }
        val vm = env.vm(Route.Room("lounge"))
        vm.start()
        val room = env.opened.single()
        assertEquals("Lounge", vm.state.value.panel?.title)
        vm.leave()
        assertEquals(leaveOffer("Lounge", deleted = false), vm.state.value.leave)
        vm.leaveAnswer(null)
        assertNull(vm.state.value.leave)
        assertFalse(room.closed, "Cancel keeps the room")
        // restore: what played before, playing again
        vm.leave()
        vm.leaveAnswer(LeaveChoice.RESTORE)
        assertTrue(room.closed)
        assertNull(vm.state.value.leave)
        assertEquals(FrameViewModel.ON_YOUR_OWN, vm.state.value.panel?.title)
        assertEquals("a", env.f.session.currentId)
        assertEquals(TimelineState.PLAYING, env.f.session.currentTimeline.state)
        assertNull(env.local.away)
        assertEquals(Route.Room("lounge"), vm.nav.state.value.route, "the room's view stays (with Join)")
        assertFalse(vm.isThisRoom("lounge"))

        // fork: the room's song, position and requests come along
        vm.join("lounge")
        val again = env.opened.last()
        again.clock = 52_000.0
        vm.leave()
        vm.leaveAnswer(LeaveChoice.FORK)
        assertEquals("roomsong", env.f.session.currentId)
        assertEquals(13_000.0, env.f.session.positionMs())
        assertEquals(listOf("req1"), env.f.session.waitingIds, "the manually added section only")
        assertEquals("Song roomsong", vm.state.value.player.title)
        env.scope.cancel()
    }

    @Test
    fun aDeletedRoomAsksWithoutCancel() = runTest {
        val env = Env(this)
        env.nextState = { ref -> roomState(ref, "Lounge") }
        val vm = env.vm(Route.Room("lounge"))
        vm.start()
        val room = env.opened.single()
        room.state.value = null
        room.stopped.value = "room_deleted"
        val q = vm.state.value.leave
        assertEquals(leaveOffer("Lounge", deleted = true), q)
        assertFalse(q!!.cancellable)
        vm.leaveAnswer(null)
        assertEquals(q, vm.state.value.leave, "no Cancel")
        vm.leaveAnswer(LeaveChoice.FORK)
        assertEquals("roomsong", env.f.session.currentId, "the room's last state is forked")
        assertEquals(FrameViewModel.ON_YOUR_OWN, vm.state.value.panel?.title)
        env.scope.cancel()
    }

    @Test
    fun newRoomMovesTheLocalSongAndQueueIn() = runTest {
        val env = Env(this)
        env.f.session.add(listOf(song("a"), song("b")))
        env.f.advance(5_000.0)
        env.nextState = { ref -> RoomState(1, RoomInfo(id = "r9", slug = ref, name = "Party", controlMode = "open"), Timeline(TimelineState.IDLE)) }
        val vm = env.vm()
        vm.start()
        vm.roomsList.openNewRoom()
        assertEquals(Route.Rooms, vm.nav.state.value.route)
        vm.roomsList.editForm(name = "Party")
        vm.roomsList.create()
        val room = env.opened.single()
        assertEquals("party", room.ref)
        assertEquals(listOf("queue.add", "queue.add", "seek"), room.types(), "the playing song first, then the queue, then its position")
        assertEquals(listOf("a", "b"), room.sent.filter { it["type"]!!.jsonPrimitive.content == "queue.add" }.map { it["itemId"]!!.jsonPrimitive.content })
        assertEquals(5_000L, room.sent.last()["positionMs"]!!.jsonPrimitive.long)
        assertEquals(Route.Room("party"), vm.nav.state.value.route)
        assertTrue(vm.isThisRoom("party"))
        assertEquals("Party", vm.state.value.panel?.title)
        assertEquals("Song a", vm.state.value.player.title)
        assertNull(env.f.session.currentEntry, "the local state is the room's now")
        assertTrue(env.f.session.waitingIds.isEmpty())
        assertNull(vm.state.value.error)
        // leaving with restore later brings back nothing
        vm.leave()
        vm.leaveAnswer(LeaveChoice.RESTORE)
        assertNull(env.f.session.currentEntry)
        assertEquals(FrameViewModel.NOTHING_PLAYING, vm.state.value.player.title)
        env.scope.cancel()
    }

    @Test
    fun theRoomTheAppWasInIsJoinedAgainAtStart() = runTest {
        val store = MemoryKeyValueStore()
        val first = Env(this, store)
        first.f.session.add(listOf(song("a")))
        first.nextState = { ref -> roomState(ref, "Lounge") }
        val vm1 = first.vm()
        vm1.start()
        vm1.navigate(Route.Room("lounge"))
        vm1.close()
        first.scope.cancel()

        // the next start: the same store, a new session read from it
        val second = Env(this, store)
        second.nextState = { ref -> roomState(ref, "Lounge") }
        val vm2 = second.vm()
        vm2.start()
        assertEquals("lounge", second.opened.single().ref)
        assertEquals("Lounge", vm2.state.value.panel?.title)
        vm2.leave()
        vm2.leaveAnswer(LeaveChoice.RESTORE)
        assertEquals("a", second.f.session.currentId)
        assertEquals(TimelineState.PLAYING, second.f.session.currentTimeline.state, "it played when the room was joined")
        second.scope.cancel()
    }
}
