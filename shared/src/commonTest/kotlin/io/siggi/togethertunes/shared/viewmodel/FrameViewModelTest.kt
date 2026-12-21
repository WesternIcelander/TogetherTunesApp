package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.OverlaySettings
import io.siggi.togethertunes.shared.api.model.OverlayLayout
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.OverlayLayoutApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The frame view model on a fake server and fake rooms: the account and its menu, the sidebar, the panel
 * of the room open here (and "On your own" alone), the player bar by rights, mute, volume, the menu, the
 * heart, the seek bar, and opening rooms from routes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FrameViewModelTest {
    private class FakeApi : FrameApi {
        var me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        var playlists = listOf(
            Playlist("likes", "Liked Songs", builtin = "likes"),
            Playlist("p1", "Road trip"),
            Playlist("p2", "Focus"),
        )
        var uncategorized = 3
        var rooms = listOf(
            Room("r1", "lounge", "Lounge", Actor("user", "u1", "Alice"), "public", "open", listeners = 2),
            Room("r2", "", "Quiet", Actor("user", "u2", "Bob"), "private", "owner"),
        )
        val liked = HashMap<String, Boolean>()
        var failLike: ApiException? = null
        val calls = mutableListOf<String>()

        override suspend fun me(): Me = me.also { calls += "me" }
        override suspend fun playlists(): List<Playlist> = playlists.also { calls += "playlists" }
        override suspend fun uncategorizedCount(): Int = uncategorized
        override suspend fun rooms(): List<Room> = rooms.also { calls += "rooms" }
        override suspend fun liked(itemId: String): Boolean = (liked[itemId] == true).also { calls += "liked $itemId" }
        override suspend fun setLiked(itemId: String, liked: Boolean) {
            failLike?.let { throw it }
            calls += "setLiked $itemId $liked"
            this.liked[itemId] = liked
        }
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = mapOf("Authorization" to "Bearer t")
    }

    private class FakeRoom(override val ref: String) : FrameRoom {
        override val state = MutableStateFlow<RoomState?>(null)
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        override val holderMuted = MutableStateFlow<Boolean?>(null)
        override val remoteMutes = kotlinx.coroutines.flow.MutableSharedFlow<Boolean>(extraBufferCapacity = 8)
        override val devices = MutableStateFlow<io.siggi.togethertunes.shared.room.DeviceList?>(null)
        var focuses = 0
        var refuse: ApiException? = null
        val reportedMutes = mutableListOf<Boolean>()
        var moves = 0
        var now = 0.0
        var connected = true
        val sent = mutableListOf<JsonObject>()
        var gain: Pair<Double, Boolean>? = null
        var closed = false
        var holds = 0
        override var localAutoplay: io.siggi.togethertunes.shared.frame.LocalAutoplay? = null
        override val link = MutableStateFlow(io.siggi.togethertunes.shared.room.RoomLink.LIVE)

        override fun serverNow(): Double = now
        override suspend fun send(msg: JsonObject): Boolean {
            if (!connected) return false
            sent += msg
            return true
        }
        override suspend fun request(msg: JsonObject): JsonObject {
            sent += msg
            refuse?.let { throw it }
            return JsonObject(emptyMap())
        }
        override fun focusWindow() {
            focuses++
        }
        override fun setAudioOnly(on: Boolean) {
            audioOnly.value = on
        }
        override fun setRequestsOnly(on: Boolean) {
            mode.value = if (on) RoomMode.REMOTE else RoomMode.LISTEN
        }
        override fun setVolume(gain: Double, muted: Boolean) {
            this.gain = gain to muted
        }
        override fun onForeground() = Unit
        override fun reportMuted(muted: Boolean) {
            reportedMutes += muted
        }
        override fun moveSoundHere() {
            moves++
            soundHolder.value = SoundHolder.HERE
            loadsMedia.value = true
        }
        override fun holdSound() {
            holds++
            loadsMedia.value = false
        }
        override fun close() {
            closed = true
        }

        fun types() = sent.map { it["type"]!!.jsonPrimitive.content }
    }

    private class Env(val test: TestScope) {
        val api = FakeApi()
        val opened = mutableListOf<FakeRoom>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        val prefs = MemoryKeyValueStore()
        var logOuts = 0
        var debugs = 0
        var fullscreens = 0
        val layouts = mutableListOf<String>()
        var layout: OverlayLayout? = null

        fun vm(start: Route = Route.Songs, tickMs: Long = 0, overlay: Boolean = false, wallNow: () -> Double = { 0.0 }) = FrameViewModel(
            api = api,
            rooms = { ref -> FakeRoom(ref).also { opened += it } },
            scope = scope,
            nav = Navigator(start),
            prefs = prefs,
            initialUser = FrameUser("u1", "Alice (saved)", "alice"),
            tickMs = tickMs,
            onLogOut = { logOuts++ },
            onDebug = { debugs++ },
            onFullscreen = { fullscreens++ },
            wallNowMs = wallNow,
            overlayApi = if (overlay) OverlayLayoutApi { id -> layouts += id; layout ?: throw ApiException(404, "room_not_found", "Not found") } else null,
        )
    }

    private fun item(id: String, title: String = "Song $id", kind: String = "audio", duration: Long = 200_000) = RoomItem(
        id = id, kind = kind, title = title, artist = "Band", durationMs = duration, coverUrl = "/media/$id/v/1/cover.jpg",
        audioUrl = "/media/$id/v/1/audio.m4a", videoUrl = if (kind == "video") "/media/$id/v/1/mezz.mp4" else null,
    )

    private fun state(
        you: RoomStateYou = RoomStateYou(identified = true, canSkip = true, canRequest = true),
        current: CurrentEntry? = CurrentEntry("e1", item = item("i1")),
        timeline: Timeline = Timeline(TimelineState.PLAYING, "e1", anchorServerMs = 1_000, anchorPositionMs = 10_000),
        alone: Boolean = false,
        settings: RoomSettings = RoomSettings(),
    ) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = "open", alone = alone, you = you, settings = settings),
        timeline = timeline,
        current = current,
        queue = listOf(
            WaitingEntry("e2", item = item("i2")),
            WaitingEntry("e3", item = item("i3"), section = "autoplay"),
        ),
        history = listOf(RoomHistoryEntry("e0", state = "skipped", item = item("i0"))),
        presence = Presence(listening = 1, remote = 1, people = listOf(PresentPerson(Actor("user", "u2", "Bob"), mode = "remote"))),
    )

    @Test
    fun theAccountTheSidebarAndNoRoom() = runTest {
        val env = Env(this)
        val vm = env.vm()
        assertEquals("Alice (saved)", vm.state.value.user?.name, "the saved name until /api/me answers")
        vm.start()
        val s = vm.state.value
        assertEquals(FrameUser("u1", "Alice", "alice"), s.user)
        assertEquals(listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.DEBUG, AccountAction.LOG_OUT), s.accountMenu)
        assertEquals(LIBRARY_LINKS.map { it.label }, s.sidebar.library.map { it.label })
        assertEquals(3, s.sidebar.library.first { it.route == Route.Uncategorized }.count)
        assertNull(s.sidebar.library.first { it.route == Route.Songs }.count)
        assertTrue(s.sidebar.library.first { it.route == Route.Songs }.selected)
        assertEquals(listOf("Road trip", "Focus"), s.sidebar.playlists.map { it.name }, "Liked Songs is its own entry")
        assertEquals(Route.Playlist("p1"), s.sidebar.playlists[0].route)
        assertEquals(listOf("Lounge", "Quiet"), s.sidebar.rooms.map { it.name })
        assertEquals(Route.Room("lounge"), s.sidebar.rooms[0].route)
        assertEquals(Route.Room("r2"), s.sidebar.rooms[1].route, "a room without a slug by its id")
        assertEquals(2, s.sidebar.rooms[0].listeners)
        assertNull(s.sidebar.roomsStatus)
        // no room: no panel, and the player bar says so
        assertNull(s.panel)
        assertEquals(FrameViewModel.NOT_IN_A_ROOM, s.player.title)
        assertEquals(FrameViewModel.JOIN_A_ROOM, s.player.artist)
        assertEquals(Route.Rooms, s.player.titleRoute)
        assertFalse(s.player.hasRoom)
        assertFalse(s.player.heart)
        assertFalse(s.player.menu.first { it.kind == PlayerMenuKind.AUDIO_ONLY }.enabled)
        assertFalse(s.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.enabled)

        // nothing uncategorized: no count
        env.api.uncategorized = 0
        vm.refreshLibrary()
        assertNull(vm.state.value.sidebar.library.first { it.route == Route.Uncategorized }.count)
        vm.navigate(Route.Playlist("p2"))
        assertTrue(vm.state.value.sidebar.playlists[1].selected)
        assertFalse(vm.state.value.sidebar.library.first { it.route == Route.Songs }.selected)
        env.scope.cancel()
    }

    @Test
    fun theAccountMenuNavigatesLogsOutAndOpensDebug() = runTest {
        val env = Env(this)
        val vm = env.vm()
        vm.start()
        vm.account(AccountAction.ENCODES)
        assertEquals(Route.Encodes, vm.nav.state.value.route)
        vm.account(AccountAction.INVITES)
        assertEquals(Route.Account("invites"), vm.nav.state.value.route)
        vm.account(AccountAction.DEBUG)
        vm.account(AccountAction.LOG_OUT)
        assertEquals(1, env.debugs)
        assertEquals(1, env.logOuts)
        vm.search("  hello ")
        assertEquals(Route.Search("hello"), vm.nav.state.value.route)
        assertTrue(vm.openLink("https://tunes.example/liked", "https://tunes.example"))
        assertEquals(Route.Liked, vm.nav.state.value.route)
        assertFalse(vm.openLink("https://elsewhere.example/liked", "https://tunes.example"))
        assertTrue(vm.back())
        assertEquals(Route.Search("hello"), vm.nav.state.value.route)
        env.scope.cancel()
    }

    @Test
    fun theHeadersBackAndForwardButtonsAndTheirMenus() = runTest {
        val env = Env(this)
        val vm = env.vm()
        vm.start()
        var h = vm.state.value.history
        assertFalse(h.canGoBack)
        assertFalse(h.canGoForward)
        assertEquals("Back", h.backLabel)
        assertEquals("Forward", h.forwardLabel)
        vm.navigate(Route.Liked)
        vm.navigate(Route.Movies)
        assertEquals(listOf(HistoryMenuEntry("Liked Songs", -1), HistoryMenuEntry("All My Songs", -2)), vm.historyMenu(forward = false))
        assertTrue(vm.go(-2))
        h = vm.state.value.history
        assertFalse(h.canGoBack)
        assertTrue(h.canGoForward)
        assertEquals(listOf(HistoryMenuEntry("Liked Songs", 1), HistoryMenuEntry("Movies", 2)), vm.historyMenu(forward = true))
        assertTrue(vm.forward())
        assertEquals(Route.Liked, vm.nav.state.value.route)
        assertTrue(vm.state.value.history.canGoBack)
        assertTrue(vm.forward())
        assertFalse(vm.forward())
        assertFalse(vm.state.value.history.canGoForward)
        // A long history: the menu lists the nearest screens only.
        repeat(30) { vm.navigate(Route.Playlist("p$it")) }
        assertEquals(FrameViewModel.HISTORY_MENU_MAX, vm.historyMenu(forward = false).size)
        env.scope.cancel()
    }

    @Test
    fun aRoomRouteOpensTheRoomAndThePanelFollowsIt() = runTest {
        val env = Env(this)
        val vm = env.vm()
        vm.start()
        vm.navigate(Route.Room("lounge"))
        val room = env.opened.single()
        assertEquals("lounge", room.ref)
        var panel = assertNotNull(vm.state.value.panel)
        assertEquals("lounge", panel.title)
        assertEquals(FrameViewModel.CONNECTING, panel.status)
        assertEquals(FrameViewModel.NOTHING_PLAYING, vm.state.value.player.title)
        assertEquals("lounge", vm.state.value.player.artist)

        room.state.value = state()
        panel = assertNotNull(vm.state.value.panel)
        assertEquals("Lounge", panel.title)
        assertNull(panel.status)
        assertTrue(panel.canLeave)
        assertEquals(listOf("Queue", "Recents", "Room"), panel.tabs.map { it.label })
        assertEquals("Up Next", PanelTab.QUEUE.narrowLabel)
        assertEquals("Song i1", panel.nowPlaying?.title)
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", panel.nowPlaying?.coverUrl)
        assertEquals(listOf("Song i2"), panel.requests.map { it.title })
        assertEquals(listOf("Song i3"), panel.fromPlaylist.map { it.title })
        assertEquals(listOf(true), panel.earlier.map { it.skipped })
        assertEquals(listOf(PanelPerson("user:u2", "Bob", "Requests-only", letter = "B", colour = avatarColourIndex("u2"))), panel.people)
        assertEquals("1 listening · 1 requests-only", panel.presence)
        assertFalse(panel.video, "an audio item: the video pane collapses")
        assertTrue(vm.state.value.sidebar.rooms.first { it.id == "r1" }.current)

        // the same room by its id or slug again: not opened twice; Now Playing View of it neither
        vm.navigate(Route.Room("r1"))
        vm.navigate(Route.NowPlaying("lounge"))
        vm.navigate(Route.RoomManage("other"))
        assertEquals(1, env.opened.size)
        // another room: the old one is left
        vm.navigate(Route.Room("quiet"))
        assertEquals(2, env.opened.size)
        assertTrue(room.closed)
        vm.selectPanelTab(PanelTab.RECENTS)
        assertEquals(PanelTab.RECENTS, vm.state.value.panel?.tab)
        vm.leave()
        assertTrue(env.opened[1].closed)
        assertNull(vm.state.value.panel)
        assertEquals(FrameViewModel.NOT_IN_A_ROOM, vm.state.value.player.title)
        vm.join("quiet")
        assertEquals(3, env.opened.size)
        vm.close()
        assertTrue(env.opened[2].closed)
        env.scope.cancel()
    }

    @Test
    fun aStartRouteWithARoomOpensIt() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.NowPlaying("lounge"))
        vm.start()
        assertEquals("lounge", env.opened.single().ref)
        env.opened[0].state.value = state()
        val menu = vm.state.value.player.menu
        assertEquals(FrameViewModel.EXIT_NOW_PLAYING_VIEW, menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.label)
        // opened directly: exiting shows the room view
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(Route.Room("lounge"), vm.nav.state.value.route)
        assertEquals(FrameViewModel.NOW_PLAYING_VIEW, vm.state.value.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.label)
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(Route.NowPlaying("lounge"), vm.nav.state.value.route)
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(Route.Room("lounge"), vm.nav.state.value.route, "back to where it was opened from")
        vm.menu(PlayerMenuKind.FULLSCREEN)
        assertEquals(1, env.fullscreens)
        env.scope.cancel()
    }

    @Test
    fun onYourOwnWhileAlone() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("alone"))
        vm.start()
        env.opened[0].state.value = state(current = null, timeline = Timeline(TimelineState.IDLE), alone = true)
        val panel = assertNotNull(vm.state.value.panel)
        assertEquals(FrameViewModel.ON_YOUR_OWN, panel.title)
        assertFalse(panel.canLeave, "nothing to leave alone")
        assertEquals(FrameViewModel.NOTHING_PLAYING, vm.state.value.player.title)
        assertEquals(FrameViewModel.ON_YOUR_OWN, vm.state.value.player.artist)
        env.scope.cancel()
    }

    @Test
    fun smallCoversUseTheThumbnailAndBigOnesTheCover() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        fun thumbed(id: String) = item(id).copy(coverThumbUrl = "/media/$id/v/1/cover-thumb.jpg")
        env.opened[0].state.value = state(current = CurrentEntry("e1", item = thumbed("i1"))).let { st ->
            st.copy(
                queue = st.queue.map { it.copy(item = thumbed(it.item.id)) },
                history = st.history.map { it.copy(item = thumbed(it.item.id)) },
            )
        }
        val player = vm.state.value.player
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", player.coverUrl, "Now Playing and the system controls: the cover")
        assertEquals("https://tunes.example/media/i1/v/1/cover-thumb.jpg", player.coverThumbUrl, "the player bar and the mini player")
        val panel = assertNotNull(vm.state.value.panel)
        assertEquals("https://tunes.example/media/i1/v/1/cover-thumb.jpg", panel.nowPlaying?.coverUrl)
        assertEquals(listOf("https://tunes.example/media/i2/v/1/cover-thumb.jpg"), panel.requests.map { it.coverUrl })
        assertEquals(listOf("https://tunes.example/media/i3/v/1/cover-thumb.jpg"), panel.fromPlaylist.map { it.coverUrl })
        assertEquals(listOf("https://tunes.example/media/i0/v/1/cover-thumb.jpg"), panel.earlier.map { it.coverUrl })
        env.scope.cancel()
    }

    @Test
    fun thePlayerBarByRights() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        var p = vm.state.value.player
        assertEquals("Song i1", p.title)
        assertEquals("Band", p.artist)
        assertEquals(Route.Item("i1"), p.titleRoute)
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", p.coverUrl)
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", p.coverThumbUrl, "no thumbnail (older server): the cover")
        assertEquals(PlayerControls.CONTROLS, p.controls)
        assertTrue(p.playing)
        assertEquals(FrameViewModel.PAUSE, p.playLabel)
        assertTrue(p.canSeek)
        assertTrue(p.heart)
        vm.playPause()
        vm.next()
        vm.previous()
        vm.seek(65_432.6)
        assertEquals(listOf("pause", "next", "previous", "seek"), room.types())
        assertEquals("65433", room.sent.last()["positionMs"]!!.jsonPrimitive.content)

        // paused: play
        room.state.value = state(timeline = Timeline(TimelineState.PAUSED, "e1", anchorPositionMs = 5_000))
        assertFalse(vm.state.value.player.playing)
        vm.playPause()
        assertEquals("play", room.types().last())

        // without control (or banned): only mute and the heart
        room.state.value = state(you = RoomStateYou(identified = true, canSkip = true, restriction = RoomRestriction("timeout")))
        p = vm.state.value.player
        assertEquals(PlayerControls.LISTENER, p.controls)
        assertFalse(p.canSeek)
        assertTrue(p.heart)
        // nothing current: no heart, no seeking
        room.state.value = state(current = null, timeline = Timeline(TimelineState.IDLE))
        p = vm.state.value.player
        assertFalse(p.heart)
        assertFalse(p.canSeek)
        assertEquals(Route.Room("lounge"), p.titleRoute)

        // a refused send says so
        room.connected = false
        vm.next()
        assertEquals(FrameViewModel.NOT_CONNECTED, vm.state.value.error)
        vm.navigate(Route.Songs)
        assertNull(vm.state.value.error)
        env.scope.cancel()
    }

    @Test
    fun theHeartLikesAndUnlikesTheCurrentSong() = runTest {
        val env = Env(this)
        env.api.liked["i1"] = true
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        env.opened[0].state.value = state()
        assertTrue(vm.state.value.player.liked)
        assertEquals(FrameViewModel.UNLIKE, vm.state.value.player.heartLabel)
        vm.toggleLike()
        assertFalse(vm.state.value.player.liked)
        assertEquals(FrameViewModel.LIKE, vm.state.value.player.heartLabel)
        vm.toggleLike()
        assertTrue(vm.state.value.player.liked)
        assertTrue("setLiked i1 false" in env.api.calls && "setLiked i1 true" in env.api.calls)
        assertEquals(1, env.api.calls.count { it == "liked i1" }, "asked once")
        // a refused like: the error, the heart as it was
        env.api.failLike = ApiException(400, "needs_classification", "Choose a media type first.")
        vm.toggleLike()
        assertTrue(vm.state.value.player.liked)
        assertEquals("Choose a media type first.", vm.state.value.error)
        env.scope.cancel()
    }

    @Test
    fun theSystemMediaControlsFollowTheHeardPlayerAndTheirButtonsMuteAndSkip() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value, "no room")
        val room = env.opened[0]
        room.now = 3_000.0
        room.state.value = state()
        var plan = vm.mediaSession.value
        assertEquals(SessionMetadata("Song i1", "Band", "Lounge", "https://tunes.example/media/i1/v/1/cover.jpg"), plan.metadata)
        assertEquals(SessionPlaybackState.PLAYING, plan.playbackState)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), plan.actions)
        assertEquals(12_000.0, plan.position?.positionMs)
        // Only the clock moves: the plan isn't sent again.
        room.now = 5_000.0
        vm.tick()
        assertSame(plan, vm.mediaSession.value)
        // Pause = the listener's mute (the room keeps playing; nothing is sent to it), Play unmutes.
        vm.sessionAction(SessionAction.PAUSE)
        assertTrue(vm.state.value.player.muted)
        assertEquals(0.0 to true, room.gain?.let { (_, m) -> 0.0 to m })
        assertEquals(SessionPlaybackState.PAUSED, vm.mediaSession.value.playbackState)
        assertTrue(room.sent.isEmpty())
        vm.sessionAction(SessionAction.PLAY)
        assertFalse(vm.state.value.player.muted)
        assertEquals(SessionPlaybackState.PLAYING, vm.mediaSession.value.playbackState)
        // Next skips through the room.
        vm.sessionAction(SessionAction.NEXT)
        assertEquals(listOf("next"), room.types())
        // Without the right to skip: no Next, and its command does nothing.
        room.state.value = state(you = RoomStateYou(identified = true, canSkip = false))
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), vm.mediaSession.value.actions)
        vm.sessionAction(SessionAction.NEXT)
        assertEquals(listOf("next"), room.types())
        // Another device holds the sound without the right to pause: the room's entry, no buttons (PLAN.md A9).
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        assertNotNull(vm.mediaSession.value.metadata)
        assertTrue(vm.mediaSession.value.soundElsewhere)
        assertEquals(emptyList(), vm.mediaSession.value.actions)
        vm.sessionAction(SessionAction.PAUSE)
        assertFalse(vm.state.value.player.muted, "nothing offered: nothing done")
        assertEquals(listOf("next"), room.types())
        // Requests-only mode with the sound here, or kicked: empty.
        room.moveSoundHere()
        assertNotNull(vm.mediaSession.value.metadata)
        room.mode.value = RoomMode.REMOTE
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value)
        room.mode.value = RoomMode.LISTEN
        assertNotNull(vm.mediaSession.value.metadata)
        room.stopped.value = "kicked"
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value)
        vm.close()
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value)
        env.scope.cancel()
    }

    @Test
    fun theDevicesButtonAndItsList() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        assertNull(vm.state.value.player.devices, "no button until the socket sent the devices")
        fun dev(id: String, kind: String = "web", name: String? = null, active: Boolean = false, thisDevice: Boolean = false, thisWindow: Boolean = false, room: String? = null) =
            io.siggi.togethertunes.shared.room.DeviceItem(id, kind, name, active, thisDevice, thisWindow, room)
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            false,
            listOf(dev("app00001", "ios", "Siggi's iPhone", active = true, thisDevice = true, thisWindow = true), dev("web00001", room = "Quiet")),
        )
        var d = vm.state.value.player.devices!!
        assertFalse(d.multiOutput)
        assertTrue(d.playbackTarget, "this window plays: the platform's picker shows")
        assertEquals("Play on a device", d.title)
        assertEquals("Play on several devices at once", d.multiLabel)
        assertEquals(listOf("Siggi's iPhone" to "This device", "Web Browser" to "Quiet"), d.rows.map { it.name to it.subtitle })
        assertEquals(listOf(true, false), d.rows.map { it.inert })
        // Another device: sound.activate; this one (playing, option off): nothing.
        vm.tapDevice("web00001")
        vm.tapDevice("app00001")
        assertEquals(listOf("sound.activate"), room.types())
        assertEquals("web00001", room.sent[0]["deviceId"]!!.jsonPrimitive.content)
        // The switch.
        vm.setMultiOutput(true)
        assertEquals("sound.multi", room.types().last())
        assertEquals("true", room.sent.last()["enabled"]!!.jsonPrimitive.content)
        // The server's refusal shows as the error.
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            true,
            listOf(dev("app00001", "ios", "Siggi's iPhone", active = true, thisDevice = true, thisWindow = true), dev("web00001", active = true)),
        )
        room.refuse = ApiException(409, "cannot_deactivate", "The last device playing can't be turned off.")
        vm.tapDevice("web00001")
        assertEquals("sound.deactivate", room.types().last())
        assertEquals("The last device playing can't be turned off.", vm.state.value.error)
        room.refuse = null
        // The dash (this device plays in another window) or another device playing: this device's row moves the sound here.
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(false, listOf(dev("app00001", "ios", active = false, thisDevice = true), dev("web00001", active = true)))
        d = vm.state.value.player.devices!!
        assertFalse(d.playbackTarget)
        assertEquals("iPhone or iPad", d.rows[0].name)
        val before = room.sent.size
        vm.tapDevice("app00001")
        assertEquals(1, room.moves)
        assertEquals(before, room.sent.size, "the move is the room's sound.claim")
        // Focus: sound.focus (the room's own check on coming back doesn't count as focus).
        vm.onForeground()
        assertEquals(0, room.focuses)
        vm.windowFocused()
        assertEquals(1, room.focuses)
        // The room goes: no button.
        room.devices.value = null
        assertNull(vm.state.value.player.devices)
        vm.close()
        env.scope.cancel()
    }

    private object NoAutoplay : io.siggi.togethertunes.shared.frame.LocalAutoplay {
        override val playlists = MutableStateFlow(emptySet<String>())
        override val plays = MutableStateFlow(emptyList<io.siggi.togethertunes.shared.alone.LocalPlay>())
        override fun setPlaylists(ids: Set<String>) = Unit
        override fun setSongs(playlistId: String, items: List<RoomItem>) = Unit
    }

    private fun dev(id: String, kind: String = "web", active: Boolean = false, thisDevice: Boolean = false, thisWindow: Boolean = false) =
        io.siggi.togethertunes.shared.room.DeviceItem(id, kind, null, active, thisDevice, thisWindow)

    @Test
    fun headphonesGoneInLocalAloneModePause() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.localAutoplay = NoAutoplay
        room.state.value = state(alone = true)
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(listOf("pause"), room.types(), "paused locally, at once")
        assertEquals(OutputLossRules.PAUSED, vm.state.value.notice)
        assertEquals(RoomMode.LISTEN, room.mode.value)
        vm.dismissNotice()
        assertNull(vm.state.value.notice)
        // Paused already: nothing more; headphones back (any other change): nothing starts again.
        room.state.value = state(alone = true, timeline = Timeline(TimelineState.PAUSED, "e1", anchorServerMs = 1_000, anchorPositionMs = 10_000))
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        vm.audioRouteChanged(AudioRouteChange.OTHER)
        assertEquals(listOf("pause"), room.types())
        assertNull(vm.state.value.notice)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun headphonesGoneInARoomSwitchPlaybackOffHere() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        // A route change that isn't a disconnect: nothing.
        vm.audioRouteChanged(AudioRouteChange.OTHER)
        assertEquals(RoomMode.LISTEN, room.mode.value)
        assertNull(vm.state.value.notice)
        // One device plays (the switch off): requests-only mode here; the room isn't sent anything.
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            false, listOf(dev("app00001", "ios", active = true, thisDevice = true, thisWindow = true), dev("web00001")),
        )
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(RoomMode.REMOTE, room.mode.value)
        assertEquals(emptyList(), room.types(), "never paused, seeked or changed")
        assertEquals(0, room.holds)
        assertEquals(OutputLossRules.STOPPED_HERE, vm.state.value.notice)
        // Nothing sounds here any more: another disconnect or a reconnect does nothing; the mode stays off.
        room.loadsMedia.value = false
        vm.dismissNotice()
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        vm.audioRouteChanged(AudioRouteChange.OTHER)
        assertEquals(RoomMode.REMOTE, room.mode.value)
        assertNull(vm.state.value.notice)
        assertEquals(emptyList(), room.types())
        // The sound in another window: nothing either.
        room.mode.value = RoomMode.LISTEN
        room.soundHolder.value = SoundHolder.ELSEWHERE
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(RoomMode.LISTEN, room.mode.value)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun headphonesGoneWithSeveralDevicesPlayingTakeThisOneOut() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            true, listOf(dev("app00001", "ios", active = true, thisDevice = true, thisWindow = true), dev("web00001", active = true)),
        )
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(1, room.holds, "silent here at once")
        assertEquals(listOf("sound.deactivate"), room.types(), "only this device stops; the room isn't changed")
        assertEquals("app00001", room.sent[0]["deviceId"]!!.jsonPrimitive.content)
        assertEquals(RoomMode.LISTEN, room.mode.value)
        assertEquals(OutputLossRules.STOPPED_HERE, vm.state.value.notice)
        assertNull(vm.state.value.error)

        // Multi on, but this is the only one playing: off here (requests-only), as with the switch off.
        room.loadsMedia.value = true
        room.sent.clear()
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            true, listOf(dev("app00001", "ios", active = true, thisDevice = true, thisWindow = true), dev("web00001")),
        )
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(RoomMode.REMOTE, room.mode.value)
        assertEquals(emptyList(), room.types())

        // The server refuses the deactivation (the other stopped meanwhile): off here instead, no error shown.
        room.mode.value = RoomMode.LISTEN
        room.loadsMedia.value = true
        room.devices.value = io.siggi.togethertunes.shared.room.DeviceList(
            true, listOf(dev("app00001", "ios", active = true, thisDevice = true, thisWindow = true), dev("web00001", active = true)),
        )
        room.refuse = ApiException(409, "cannot_deactivate", "The last device playing can't be turned off.")
        vm.audioRouteChanged(AudioRouteChange.OUTPUT_GONE)
        assertEquals(listOf("sound.deactivate"), room.types())
        assertEquals(RoomMode.REMOTE, room.mode.value)
        assertNull(vm.state.value.error)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun outputLossRules() {
        val multi = io.siggi.togethertunes.shared.room.DeviceList(
            true, listOf(dev("app00001", "ios", active = true, thisDevice = true, thisWindow = true), dev("web00001", active = true)),
        )
        fun input(localAlone: Boolean = false, live: Boolean = true, loads: Boolean = true, playing: Boolean = true, devices: io.siggi.togethertunes.shared.room.DeviceList? = null) =
            OutputLossInput(localAlone, live, loads, playing, devices)
        val gone = AudioRouteChange.OUTPUT_GONE
        assertEquals(OutputLossAction.None, OutputLossRules.action(AudioRouteChange.OTHER, input()))
        assertEquals(OutputLossAction.None, OutputLossRules.action(AudioRouteChange.OTHER, input(localAlone = true)))
        assertEquals(OutputLossAction.Pause, OutputLossRules.action(gone, input(localAlone = true)))
        assertEquals(OutputLossAction.None, OutputLossRules.action(gone, input(localAlone = true, playing = false)))
        assertEquals(OutputLossAction.StopHere, OutputLossRules.action(gone, input()))
        assertEquals(OutputLossAction.StopHere, OutputLossRules.action(gone, input(playing = false)), "a paused room would sound here once it plays")
        assertEquals(OutputLossAction.None, OutputLossRules.action(gone, input(loads = false)))
        assertEquals(OutputLossAction.Deactivate("app00001"), OutputLossRules.action(gone, input(devices = multi)))
        assertEquals(OutputLossAction.StopHere, OutputLossRules.action(gone, input(devices = multi, live = false)), "offline (the fork): nothing can be sent")
        assertEquals(OutputLossAction.StopHere, OutputLossRules.action(gone, input(devices = multi.copy(multiOutput = false))))
        // This device plays in another window of it (the dash): this window doesn't load media anyway.
        val dash = io.siggi.togethertunes.shared.room.DeviceList(true, listOf(dev("app00001", "ios", active = true, thisDevice = true), dev("web00001", active = true)))
        assertEquals(OutputLossAction.StopHere, OutputLossRules.action(gone, input(devices = dash)))
        assertNull(OutputLossRules.notice(OutputLossAction.None))
        assertEquals(OutputLossRules.PAUSED, OutputLossRules.notice(OutputLossAction.Pause))
        assertEquals(OutputLossRules.STOPPED_HERE, OutputLossRules.notice(OutputLossAction.StopHere))
    }

    @Test
    fun theSystemMediaControlsMirrorTheRoomWhileTheSoundIsElsewhere() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.now = 3_000.0
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        room.state.value = state()
        var plan = vm.mediaSession.value
        assertEquals(SessionMetadata("Song i1", "Band", "Lounge", "https://tunes.example/media/i1/v/1/cover.jpg"), plan.metadata)
        assertTrue(plan.soundElsewhere)
        assertEquals(SessionPlaybackState.PLAYING, plan.playbackState)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE, SessionAction.NEXT), plan.actions)
        assertEquals(12_000.0, plan.position?.positionMs)
        // Pause pauses the room (not this window's mute); Play while it plays sends nothing.
        vm.sessionAction(SessionAction.PLAY)
        assertTrue(room.sent.isEmpty(), "already playing")
        vm.sessionAction(SessionAction.PAUSE)
        assertEquals(listOf("pause"), room.types())
        assertFalse(vm.state.value.player.muted)
        // The server's answer: paused, and shown as such.
        room.state.value = state(timeline = Timeline(TimelineState.PAUSED, "e1", anchorServerMs = 3_000, anchorPositionMs = 12_000))
        plan = vm.mediaSession.value
        assertEquals(SessionPlaybackState.PAUSED, plan.playbackState)
        assertEquals(12_000.0, plan.position?.positionMs)
        vm.sessionAction(SessionAction.PAUSE)
        assertEquals(listOf("pause"), room.types(), "already paused")
        vm.sessionAction(SessionAction.PLAY)
        assertEquals(listOf("pause", "play"), room.types())
        vm.sessionAction(SessionAction.NEXT)
        assertEquals(listOf("pause", "play", "next"), room.types())
        // The sound comes here: the heard player's rules again (Pause = this window's mute).
        room.state.value = state()
        room.moveSoundHere()
        assertFalse(vm.mediaSession.value.soundElsewhere)
        vm.sessionAction(SessionAction.PAUSE)
        assertTrue(vm.state.value.player.muted)
        assertEquals(listOf("pause", "play", "next"), room.types())
        vm.sessionAction(SessionAction.PLAY)
        // Elsewhere again, then the room is left: cleared.
        room.soundHolder.value = SoundHolder.ELSEWHERE
        assertTrue(vm.mediaSession.value.soundElsewhere)
        room.soundHolder.value = SoundHolder.UNKNOWN
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value, "unknown: empty")
        room.soundHolder.value = SoundHolder.ELSEWHERE
        assertNotNull(vm.mediaSession.value.metadata)
        room.stopped.value = "kicked"
        assertEquals(SessionPlan.EMPTY, vm.mediaSession.value)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun withoutTheRightToPausePlayPauseMuteTheWindowThatHasTheSound() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.now = 3_000.0
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        val voter = RoomStateYou(identified = true, canSkip = false, canRequest = true)
        room.state.value = state(you = voter)
        var plan = vm.mediaSession.value
        assertTrue(plan.soundElsewhere)
        assertEquals(emptyList(), plan.actions, "the holder's mute isn't known yet")
        vm.sessionAction(SessionAction.PAUSE)
        assertTrue(room.sent.isEmpty())
        // The holder reported: unmuted.
        room.holderMuted.value = false
        plan = vm.mediaSession.value
        assertTrue(plan.remoteMute)
        assertEquals(listOf(SessionAction.PLAY, SessionAction.PAUSE), plan.actions)
        assertEquals(SessionPlaybackState.PLAYING, plan.playbackState)
        vm.sessionAction(SessionAction.PLAY)
        assertTrue(room.sent.isEmpty(), "already unmuted")
        vm.sessionAction(SessionAction.PAUSE)
        assertEquals(listOf("sound.mute"), room.types())
        assertEquals(true, room.sent.last()["muted"]!!.jsonPrimitive.content.toBoolean())
        assertFalse(vm.state.value.player.muted, "this window's own mute stays")
        // The holder muted: shown paused; Play unmutes it.
        room.holderMuted.value = true
        assertEquals(SessionPlaybackState.PAUSED, vm.mediaSession.value.playbackState)
        vm.sessionAction(SessionAction.PAUSE)
        assertEquals(listOf("sound.mute"), room.types(), "already muted")
        vm.sessionAction(SessionAction.PLAY)
        assertEquals(listOf("sound.mute", "sound.mute"), room.types())
        assertEquals(false, room.sent.last()["muted"]!!.jsonPrimitive.content.toBoolean())
        // Someone claimed the sound: unknown again, no Play / Pause.
        room.holderMuted.value = null
        assertEquals(emptyList(), vm.mediaSession.value.actions)
        // A person who may pause still pauses the room, whatever the holder's mute.
        room.holderMuted.value = true
        room.state.value = state()
        plan = vm.mediaSession.value
        assertFalse(plan.remoteMute)
        assertEquals(SessionPlaybackState.PLAYING, plan.playbackState)
        vm.sessionAction(SessionAction.PAUSE)
        assertEquals(listOf("sound.mute", "sound.mute", "pause"), room.types())
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun theWindowWithTheSoundAppliesARemoteMuteAndReportsItsMute() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        assertEquals(false, room.reportedMutes.last(), "the mute is reported with the volume")
        room.remoteMutes.tryEmit(true)
        assertTrue(vm.state.value.player.muted, "applied as the listener's own mute")
        assertEquals(true, room.gain?.second)
        assertEquals(true, room.reportedMutes.last())
        assertEquals(SessionPlaybackState.PAUSED, vm.mediaSession.value.playbackState)
        room.remoteMutes.tryEmit(false)
        assertFalse(vm.state.value.player.muted)
        assertEquals(false, room.gain?.second)
        assertEquals(false, room.reportedMutes.last())
        // The mute button reports too.
        vm.toggleMute()
        assertEquals(true, room.reportedMutes.last())
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun theDiscordStatusFollowsWhatThisDeviceIsHeardPlaying() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"), wallNow = { 1_000_000.0 })
        vm.start()
        assertNull(vm.presence.value, "no room")
        val room = env.opened[0]
        room.now = 3_000.0
        room.state.value = state()
        var a = vm.presence.value!!
        assertEquals(io.siggi.togethertunes.shared.presence.PresenceRules.LISTENING, a.type)
        assertEquals("Song i1", a.details)
        assertEquals("Band", a.state)
        // 12 s in at wall clock 1 000 000.
        assertEquals(988_000L, a.startMs)
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", a.largeImage)
        // Only the clock moves: not sent again.
        room.now = 5_000.0
        vm.tick()
        assertSame(a, vm.presence.value)
        // The media controls' pause (the listener's mute) clears it; Play shows it again.
        vm.sessionAction(SessionAction.PAUSE)
        assertNull(vm.presence.value)
        vm.sessionAction(SessionAction.PLAY)
        assertNotNull(vm.presence.value)
        // A video shown is watched; audio-only is listened to; a music video always listened to.
        val video = item("v1", kind = "video").copy(mediaType = "movie")
        room.state.value = state(current = CurrentEntry("e1", item = video))
        assertEquals(io.siggi.togethertunes.shared.presence.PresenceRules.WATCHING, vm.presence.value?.type)
        room.audioOnly.value = true
        assertEquals(io.siggi.togethertunes.shared.presence.PresenceRules.LISTENING, vm.presence.value?.type)
        room.audioOnly.value = false
        room.state.value = state(current = CurrentEntry("e1", item = video.copy(mediaType = "music_video")))
        assertEquals(io.siggi.togethertunes.shared.presence.PresenceRules.LISTENING, vm.presence.value?.type)
        // Paused, the sound elsewhere, or closed: cleared.
        room.state.value = state(timeline = Timeline(TimelineState.PAUSED, "e1", anchorServerMs = 3_000, anchorPositionMs = 12_000))
        assertNull(vm.presence.value)
        room.state.value = state()
        assertNotNull(vm.presence.value)
        room.soundHolder.value = SoundHolder.ELSEWHERE
        assertNull(vm.presence.value)
        room.soundHolder.value = SoundHolder.HERE
        a = vm.presence.value!!
        assertEquals("Song i1", a.details)
        vm.close()
        assertNull(vm.presence.value)
        env.scope.cancel()
    }

    @Test
    fun playbackKeysByRights() = runTest {
        val env = Env(this)
        env.prefs.set(FrameViewModel.VOLUME_KEY, "95")
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        assertTrue(vm.playbackKey(PlaybackKey.PLAY_PAUSE))
        assertTrue(vm.playbackKey(PlaybackKey.NEXT))
        assertTrue(vm.playbackKey(PlaybackKey.PREVIOUS))
        assertEquals(listOf("pause", "next", "previous"), room.types())
        assertTrue(vm.playbackKey(PlaybackKey.VOLUME_UP))
        assertEquals(100, vm.state.value.player.volume)
        assertFalse(vm.playbackKey(PlaybackKey.VOLUME_UP), "already at the top")
        assertTrue(vm.playbackKey(PlaybackKey.VOLUME_DOWN))
        assertEquals(90, vm.state.value.player.volume)
        assertTrue(vm.playbackKey(PlaybackKey.MUTE))
        assertTrue(vm.state.value.player.muted)
        assertTrue(vm.playbackKey(PlaybackKey.MUTE))
        assertFalse(vm.state.value.player.muted)
        // without the controls: the keys are left alone and nothing is sent
        room.state.value = state(you = RoomStateYou(identified = true))
        assertFalse(vm.playbackKey(PlaybackKey.PLAY_PAUSE))
        assertFalse(vm.playbackKey(PlaybackKey.NEXT))
        assertEquals(3, room.sent.size)
        assertTrue(vm.playbackKey(PlaybackKey.VOLUME_DOWN), "the volume is the listener's own")
        env.scope.cancel()
    }

    @Test
    fun volumeIsSquaredAndRememberedAndMuteUntilEndOfSongEnds() = runTest {
        val env = Env(this)
        env.prefs.set(FrameViewModel.VOLUME_KEY, "50")
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        assertEquals(50, vm.state.value.player.volume)
        assertEquals(0.25 to false, room.gain)
        vm.setVolume(80)
        assertEquals("80", env.prefs.get(FrameViewModel.VOLUME_KEY))
        assertEquals(0.64 to false, room.gain?.let { (g, m) -> (kotlin.math.round(g * 100) / 100) to m })
        vm.toggleMute()
        assertTrue(vm.state.value.player.muted)
        assertEquals(FrameViewModel.UNMUTE, vm.state.value.player.muteLabel)
        assertEquals(true, room.gain?.second)
        // moving the volume up unmutes
        vm.setVolume(90)
        assertFalse(vm.state.value.player.muted)
        assertEquals(FrameViewModel.MUTE_HINT, vm.state.value.player.muteHint)
        assertEquals(listOf("Mute player", "Mute only until end of song"), vm.state.value.player.muteMenu.map { it.label })
        vm.muteMenu(MuteMenuKind.MUTE_UNTIL_END_OF_SONG)
        assertTrue(vm.state.value.player.mutedUntilEndOfSong)
        assertEquals(FrameViewModel.MUTED_UNTIL_END_HINT, vm.state.value.player.muteHint)
        // the next song: unmuted by itself
        room.state.value = state(current = CurrentEntry("e2", item = item("i2")))
        assertFalse(vm.state.value.player.muted)
        assertEquals(false, room.gain?.second)
        vm.muteMenu(MuteMenuKind.MUTE_PLAYER)
        room.state.value = state(current = CurrentEntry("e3", item = item("i3")))
        assertTrue(vm.state.value.player.muted, "a plain mute stays")
        // a new room keeps the volume and the mute
        vm.navigate(Route.Room("quiet"))
        assertEquals(0.81 to true, env.opened[1].gain?.let { (g, m) -> (kotlin.math.round(g * 100) / 100) to m })
        env.scope.cancel()
    }

    @Test
    fun theMenuByTheRoomAndTheMode() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state(current = CurrentEntry("e1", item = item("v1", kind = "video")))
        fun menu() = vm.state.value.player.menu.associateBy { it.kind }
        assertEquals(
            listOf(PlayerMenuKind.AUDIO_ONLY, PlayerMenuKind.REQUESTS_ONLY, PlayerMenuKind.NOW_PLAYING_VIEW, PlayerMenuKind.FULLSCREEN),
            vm.state.value.player.menu.map { it.kind },
        )
        assertEquals(listOf("Audio Only", "Requests-only mode", "Now Playing View", "Fullscreen"), vm.state.value.player.menu.map { it.label })
        assertTrue(vm.state.value.panel!!.video, "a video plays here: the video pane shows")
        vm.menu(PlayerMenuKind.AUDIO_ONLY, true)
        assertEquals(true, menu()[PlayerMenuKind.AUDIO_ONLY]?.checked)
        assertFalse(vm.state.value.panel!!.video, "Audio Only: the pane collapses")
        vm.menu(PlayerMenuKind.AUDIO_ONLY)
        assertEquals(false, menu()[PlayerMenuKind.AUDIO_ONLY]?.checked)
        // requests-only: Audio Only can't be changed, nothing plays here
        vm.menu(PlayerMenuKind.REQUESTS_ONLY, true)
        assertEquals(true, menu()[PlayerMenuKind.REQUESTS_ONLY]?.checked)
        assertEquals(false, menu()[PlayerMenuKind.AUDIO_ONLY]?.enabled)
        assertFalse(vm.state.value.panel!!.video)
        vm.menu(PlayerMenuKind.REQUESTS_ONLY)
        assertEquals(false, menu()[PlayerMenuKind.REQUESTS_ONLY]?.checked)
        // forced by the room
        room.forcedRequestsOnly.value = true
        assertEquals(false, menu()[PlayerMenuKind.REQUESTS_ONLY]?.enabled)
        assertEquals(FrameViewModel.REQUESTS_ONLY_FORCED_HINT, menu()[PlayerMenuKind.REQUESTS_ONLY]?.hint)
        // an audio-only room: no Audio Only item
        room.audioOnlyToggle.value = AudioOnlyToggle(shown = false, enabled = false, checked = false)
        assertNull(menu()[PlayerMenuKind.AUDIO_ONLY])
        // another window holds the sound: no video here
        room.forcedRequestsOnly.value = false
        room.loadsMedia.value = false
        assertFalse(vm.state.value.panel!!.video)
        env.scope.cancel()
    }

    @Test
    fun movePlayerHereWhileAnotherWindowHoldsTheSound() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state(current = CurrentEntry("e1", item = item("v1", kind = "video")))
        fun s() = vm.state.value
        assertFalse(s().player.moveHere, "this window has the sound")
        assertFalse(s().roomView!!.stage.moveHere)
        assertTrue(s().roomView!!.stage.video)
        // another window of the same account takes the sound: this one loads nothing and shows the card with the button
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        assertTrue(s().player.moveHere)
        assertEquals("Move player here", s().player.moveHereLabel)
        val stage = s().roomView!!.stage
        assertFalse(stage.video, "the card")
        assertTrue(stage.moveHere)
        assertEquals("Move player here", stage.moveHereLabel)
        // also paused
        room.state.value = state(
            current = CurrentEntry("e1", item = item("v1", kind = "video")),
            timeline = Timeline(TimelineState.PAUSED, "e1", anchorServerMs = 1_000, anchorPositionMs = 10_000),
        )
        assertTrue(s().player.moveHere)
        // the Now Playing View's stage too
        vm.navigate(Route.NowPlaying("lounge"))
        assertTrue(assertNotNull(s().nowView).stage.moveHere)
        vm.navigate(Route.Room("lounge"))
        // not while the entry isn't ready, without one, or before the holder is known
        room.state.value = state(current = CurrentEntry("e1", status = EntryStatus.PROCESSING, item = item("v1", kind = "video")))
        assertFalse(s().player.moveHere, "not ready")
        room.state.value = state(current = null, timeline = Timeline(TimelineState.PAUSED, null, anchorServerMs = 0, anchorPositionMs = 0))
        assertFalse(s().player.moveHere, "nothing current")
        assertFalse(s().roomView!!.stage.moveHere)
        room.state.value = state()
        room.soundHolder.value = SoundHolder.UNKNOWN
        assertFalse(s().player.moveHere, "unknown: nothing")
        room.soundHolder.value = SoundHolder.ELSEWHERE
        // requests-only mode loads nothing anyway: no button
        vm.menu(PlayerMenuKind.REQUESTS_ONLY, true)
        assertFalse(s().player.moveHere)
        vm.menu(PlayerMenuKind.REQUESTS_ONLY, false)
        assertTrue(s().player.moveHere)
        // the click takes the sound
        vm.moveSoundHere()
        assertEquals(1, room.moves)
        assertFalse(s().player.moveHere)
        assertFalse(s().roomView!!.stage.moveHere)
        env.scope.cancel()
    }

    @Test
    fun showQrCodeOnlyInTheNowPlayingViewWhileTheRoomShowsOne() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        val qr = RoomSettings(overlay = OverlaySettings(mode = "always"))
        room.state.value = state(settings = qr)
        fun item() = vm.state.value.player.menu.firstOrNull { it.kind == PlayerMenuKind.SHOW_QR }
        assertNull(item(), "not on the room view")
        vm.navigate(Route.NowPlaying("lounge"))
        assertEquals(false, item()?.checked)
        assertEquals("Show QR code", item()?.label)
        vm.menu(PlayerMenuKind.SHOW_QR, true)
        assertEquals(true, item()?.checked)
        assertEquals("1", env.prefs.get(FrameViewModel.SHOW_QR_KEY))
        room.state.value = state(settings = RoomSettings())
        assertNull(item(), "the room's overlay is off")
        room.state.value = state(settings = qr, alone = true)
        assertNull(item(), "never alone")
        env.scope.cancel()
    }

    @Test
    fun theNowPlayingViewHasTheStageAndExitsBackOrToTheRoomView() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"))
        vm.start()
        val room = env.opened[0]
        room.state.value = state()
        assertNull(vm.state.value.nowView, "not on the room view")
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(Route.NowPlaying("lounge"), vm.nav.state.value.route)
        val now = assertNotNull(vm.state.value.nowView)
        assertFalse(now.stage.video, "an audio item: the card")
        assertEquals("Song i1", now.stage.cardTitle)
        assertNull(now.qr)
        assertEquals("Exit Now Playing View", now.closeLabel)
        assertEquals(FrameViewModel.EXIT_NOW_PLAYING_VIEW, vm.state.value.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.label)
        // a video shows in the view
        room.state.value = state(current = CurrentEntry("e1", item = item("v1", kind = "video")))
        assertTrue(vm.state.value.nowView!!.stage.video)
        // Close: back to the room view it was opened from
        vm.exitNowPlaying()
        assertEquals(Route.Room("lounge"), vm.nav.state.value.route)
        assertNull(vm.state.value.nowView)
        // opened directly (a link): Close shows the room view
        val direct = env.vm(start = Route.NowPlaying("lounge"))
        direct.start()
        env.opened.last().state.value = state()
        assertNotNull(direct.state.value.nowView)
        direct.exitNowPlaying()
        assertEquals(Route.Room("lounge"), direct.nav.state.value.route)
        // the narrow layout has no Now Playing View (the Now Playing tab instead)
        direct.navigate(Route.NowPlaying("lounge"))
        direct.setNarrow(true)
        assertNull(direct.state.value.nowView)
        env.scope.cancel()
    }

    @Test
    fun showQrCodeFollowsTheLayoutAndDrawsWhenTheStreamShowsIt() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"), overlay = true)
        vm.start()
        val room = env.opened[0]
        val always = RoomSettings(overlay = OverlaySettings(mode = "always"))
        val playingCard = CurrentEntry("e1", item = item("i1"), overlay = "cards")
        room.state.value = state(settings = always, current = playingCard)
        fun item() = vm.state.value.player.menu.firstOrNull { it.kind == PlayerMenuKind.SHOW_QR }
        assertEquals(emptyList(), env.layouts, "not loaded outside the Now Playing View")
        // the server's switch is off: not offered
        env.layout = OverlayLayout(mode = "always", enabled = false, available = false)
        vm.navigate(Route.NowPlaying("lounge"))
        assertEquals(listOf("r1"), env.layouts)
        assertNull(item())
        // the overlay settings change: loaded again, now available
        env.layout = OverlayLayout(mode = "always", enabled = true, available = true, url = "https://tunes.example/r/lounge")
        room.state.value = state(settings = RoomSettings(overlay = OverlaySettings(mode = "always", corner = "tl")), current = playingCard)
        assertEquals(listOf("r1", "r1"), env.layouts)
        assertEquals(false, item()?.checked)
        assertNull(vm.state.value.nowView!!.qr, "Show QR code is off")
        vm.menu(PlayerMenuKind.SHOW_QR, true)
        assertEquals("https://tunes.example/r/lounge", vm.state.value.nowView!!.qr?.url)
        // a song whose recorded decision is off: the stream doesn't show it now
        room.state.value = state(settings = RoomSettings(overlay = OverlaySettings(mode = "always", corner = "tl")), current = CurrentEntry("e1", item = item("i1"), overlay = "off"))
        assertNull(vm.state.value.nowView!!.qr)
        // nothing playing: the queue-empty card has it
        room.state.value = state(settings = RoomSettings(overlay = OverlaySettings(mode = "always", corner = "tl")), current = null, timeline = Timeline(TimelineState.IDLE))
        assertNotNull(vm.state.value.nowView!!.qr)
        assertEquals(2, env.layouts.size, "the same key: not loaded again")
        // leaving the view and coming back loads it again
        vm.exitNowPlaying()
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(3, env.layouts.size)
        // a failed load keeps the earlier layout
        env.layout = null
        room.state.value = state(settings = always, current = null, timeline = Timeline(TimelineState.IDLE))
        assertEquals(4, env.layouts.size)
        assertNotNull(item(), "the earlier layout stays")
        env.scope.cancel()
    }

    @Test
    fun theSeekBarAndTimesMoveWithTheTimeline() = runTest {
        val env = Env(this)
        val vm = env.vm(start = Route.Room("lounge"), tickMs = FrameViewModel.TICK_MS)
        vm.start()
        val room = env.opened[0]
        room.now = 1_000.0
        room.state.value = state()
        assertEquals(PlayerProgress(10_000.0, 200_000.0, "0:10", "3:20"), vm.progress.value)
        room.now = 63_000.0
        advanceTimeBy(FrameViewModel.TICK_MS + 1)
        runCurrent()
        assertEquals("1:12", vm.progress.value.position)
        // past the end: held at the duration
        room.now = 1_000_000.0
        vm.tick()
        assertEquals("3:20", vm.progress.value.position)
        vm.leave()
        assertEquals(PlayerProgress(), vm.progress.value)
        env.scope.cancel()
    }

    @Test
    fun theRoomsTabSaysWhyItIsEmpty() = runTest {
        val env = Env(this)
        env.api.rooms = emptyList()
        val vm = env.vm()
        vm.start()
        assertEquals(FrameViewModel.NO_ROOMS, vm.state.value.sidebar.roomsStatus)
        vm.selectSidebarTab(SidebarTab.ROOMS)
        assertEquals(SidebarTab.ROOMS, vm.state.value.sidebar.tab)
        assertEquals(2, env.api.calls.count { it == "rooms" }, "the tab loads the list again")
        assertSame(vm.state.value.sidebar.tab, SidebarTab.ROOMS)
        env.scope.cancel()
    }

    @Test
    fun theNarrowTabsTheRoomSubTabsAndTheMiniPlayer() = runTest {
        val env = Env(this)
        val vm = env.vm()
        vm.start()
        vm.setNarrow(true)
        assertTrue(vm.nav.state.value.narrow)
        // no room: the Room tab is the room list, This Room can't be chosen, the mini player opens the tab
        vm.selectTab(MobileTab.ROOM)
        assertEquals(NavEntry.Pane(MobilePane.ROOMS), vm.nav.state.value.top)
        assertEquals(2, env.api.calls.count { it == "rooms" }, "the tab loads the list again")
        vm.selectRoomSubTab(RoomSubTab.THIS_ROOM)
        assertEquals(RoomSubTab.ROOMS, vm.nav.state.value.roomSubTab)
        vm.openNowPlaying()
        assertEquals(MobileTab.NOW, vm.nav.state.value.tab)
        assertEquals(FrameViewModel.NOW_PLAYING_VIEW, vm.state.value.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.label)

        // a room: the Room tab shows This Room, the sub-tabs switch
        vm.navigate(Route.Room("lounge"))
        env.opened.single().state.value = state()
        vm.selectTab(MobileTab.LIBRARY)
        vm.selectTab(MobileTab.ROOM)
        assertEquals(NavEntry.Screen(Route.Room("lounge")), vm.nav.state.value.top)
        assertEquals(RoomSubTab.THIS_ROOM, vm.nav.state.value.roomSubTab)
        vm.selectRoomSubTab(RoomSubTab.ROOMS)
        assertEquals(NavEntry.Pane(MobilePane.ROOMS), vm.nav.state.value.top)
        vm.selectRoomSubTab(RoomSubTab.THIS_ROOM)
        assertEquals(NavEntry.Screen(Route.Room("lounge")), vm.nav.state.value.top)
        // the top bar's back button: the room list
        assertTrue(vm.up())
        assertEquals(NavEntry.Pane(MobilePane.ROOMS), vm.nav.state.value.top)

        // the mini player: the Now Playing pane, on the room's Now Playing View route
        vm.selectTab(MobileTab.LIBRARY)
        vm.openNowPlaying()
        assertEquals(MobileTab.NOW, vm.nav.state.value.tab)
        assertEquals(NavEntry.Pane(MobilePane.NOW), vm.nav.state.value.top)
        assertEquals(Route.NowPlaying("lounge"), vm.nav.state.value.route)
        // narrow: no Exit Now Playing View, and Now Playing View from another tab opens the pane
        val npv = vm.state.value.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }
        assertEquals(FrameViewModel.NOW_PLAYING_VIEW, npv.label)
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(NavEntry.Pane(MobilePane.NOW), vm.nav.state.value.top, "nothing on the pane itself")
        vm.selectTab(MobileTab.SEARCH)
        vm.menu(PlayerMenuKind.NOW_PLAYING_VIEW)
        assertEquals(MobileTab.NOW, vm.nav.state.value.tab)

        // the system Back follows the layout: narrow one screen back in the tab
        vm.selectTab(MobileTab.LIBRARY)
        vm.navigate(Route.Liked)
        assertTrue(vm.back())
        assertEquals(NavEntry.Screen(Route.Songs), vm.nav.state.value.top, "the start screen")
        assertTrue(vm.back())
        assertEquals(NavEntry.Pane(MobilePane.LIBRARY), vm.nav.state.value.top)
        assertFalse(vm.back())

        // going wide: the room and its players stay, the wide layout shows the Now Playing View
        vm.selectTab(MobileTab.NOW)
        val room = env.opened.single()
        vm.setNarrow(false)
        assertFalse(room.closed)
        assertEquals(1, env.opened.size)
        assertEquals(Route.NowPlaying("lounge"), vm.nav.state.value.route)
        assertEquals(FrameViewModel.EXIT_NOW_PLAYING_VIEW, vm.state.value.player.menu.first { it.kind == PlayerMenuKind.NOW_PLAYING_VIEW }.label)
        env.scope.cancel()
    }
}
