package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.LocalPlay
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PlayHistoryRoom
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.LocalAutoplay
import io.siggi.togethertunes.shared.frame.RoomPanelApi
import io.siggi.togethertunes.shared.library.LibraryApi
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
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The right panel ([RoomPanel] through the frame) on fake rooms and a fake server: the queue's rows by rights
 * (votes, ↑, ×, Pinned, the status line, Failed + Retry), suggestions above or below, vote to skip, Next episode,
 * "Autoplay stopped…" with Resume autoplay, queue moves by control mode, the read-only state, the people with
 * letter avatars and the moderation menu, Recents alone (the server's history, the device's own offline), and
 * local autoplay's dots while alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomPanelTest {
    private val me = Actor("user", "u1", "Alice")
    private val bob = Actor("user", "u2", "Bob", avatarUrl = "/avatars/u2.jpg?v=1")
    private val guest = Actor("guest", "g1", "Gus", isGuest = true)

    private class FakeApi : FrameApi {
        var me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        var playlists = listOf(Playlist("likes", "Liked Songs", builtin = "likes"), Playlist("p1", "Road trip"), Playlist("p2", "Focus"))
        val liked = HashMap<String, Boolean>()
        override suspend fun me(): Me = me
        override suspend fun playlists(): List<Playlist> = playlists
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = liked[itemId] == true
        override suspend fun setLiked(itemId: String, liked: Boolean) {
            this.liked[itemId] = liked
        }
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
    }

    private class FakePanelApi : RoomPanelApi {
        val calls = mutableListOf<String>()
        var history: List<PlayHistoryEntry> = emptyList()
        var historyFails = false
        var role = "member"
        var refuse: ApiException? = null

        override suspend fun playHistory(limit: Int): List<PlayHistoryEntry> {
            calls += "history $limit"
            if (historyFails) throw IllegalStateException("offline")
            return history
        }
        override suspend fun memberRole(roomId: String, userId: String): String = role.also { calls += "role $roomId $userId" }
        override suspend fun setMemberRole(roomId: String, userId: String, role: String) {
            refuse?.let { throw it }
            calls += "setRole $roomId $userId $role"
        }
        override suspend fun restrict(roomId: String, person: Actor, durationMs: Long?) {
            calls += "restrict $roomId ${person.kind}:${person.id} $durationMs"
        }
        override suspend fun disableUser(userId: String) {
            calls += "disable $userId"
        }
    }

    private class FakeLocal : LocalAutoplay {
        override val playlists = MutableStateFlow<Set<String>>(emptySet())
        override val plays = MutableStateFlow<List<LocalPlay>>(emptyList())
        val songs = HashMap<String, List<RoomItem>>()
        override fun setPlaylists(ids: Set<String>) {
            playlists.value = ids
        }
        override fun setSongs(playlistId: String, items: List<RoomItem>) {
            songs[playlistId] = items
        }
    }

    private class FakeRoom(override val ref: String, override val localAutoplay: LocalAutoplay? = null) : FrameRoom {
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

    private class FakeLibrary : LibraryApi {
        val asked = mutableListOf<String>()
        private fun list(id: String, vararg items: String) = PlaylistWithEntries(
            id, id, entries = items.map { PlaylistEntry("pe$it", ItemSummary(it, "audio", "Song $it", source = "upload", status = "ready", mediaType = "song", mediaVersion = 1)) },
        )
        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> = CursorPage(emptyList())
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = list("likes", "l1").also { asked += "likes" }
        override suspend fun playlist(id: String): PlaylistWithEntries = list(id, id + "a", id + "b").also { asked += "playlist $id" }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw UnsupportedOperationException()
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = emptyList()
        override suspend fun doubleClickAlone(): String? = null
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) = Unit
        override suspend fun unlike(itemId: String) = Unit
        override suspend fun playlistsHolding(itemId: String): List<String> = emptyList()
        override suspend fun removeFromLibrary(itemId: String) = Unit
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries = throw UnsupportedOperationException()
    }

    private class Env(test: TestScope) {
        val api = FakeApi()
        val panelApi = FakePanelApi()
        val library = FakeLibrary()
        val local = FakeLocal()
        val opened = mutableListOf<FakeRoom>()
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))

        fun vm(withLibrary: Boolean = false) = FrameViewModel(
            api = api,
            rooms = { ref -> FakeRoom(ref, if (ref == "alone") local else null).also { opened += it } },
            scope = scope,
            nav = Navigator(Route.Songs),
            tickMs = 0,
            libraryApi = if (withLibrary) library else null,
            panelApi = panelApi,
        )
    }

    private fun item(id: String, mediaType: String = "song", source: String = "upload") = RoomItem(
        id = id, kind = "audio", title = "Song $id", artist = "Band", mediaType = mediaType, source = source,
        coverUrl = "/media/$id/v/1/cover.jpg", audioUrl = "/media/$id/v/1/audio.m4a",
    )

    private fun state(
        controlMode: String = "vote",
        you: RoomStateYou = RoomStateYou(role = "member", identified = true, canVote = true, canRequest = true, canRequestLibrary = true, canYoutube = true),
        current: CurrentEntry? = CurrentEntry("c1", item = item("i1")),
        queue: List<WaitingEntry> = emptyList(),
        suggestions: List<WaitingEntry> = emptyList(),
        alone: Boolean = false,
        skipVotes: SkipVotes? = null,
        autoplayStopped: AutoplayStopped? = null,
        people: List<PresentPerson> = emptyList(),
        history: List<RoomHistoryEntry> = emptyList(),
    ) = RoomState(
        version = 1,
        room = RoomInfo(
            id = "r1", slug = "lounge", name = "Lounge", controlMode = controlMode, alone = alone, you = you,
            autoplayStopped = autoplayStopped,
        ),
        timeline = Timeline(TimelineState.PLAYING, current?.entryId),
        current = current,
        queue = queue,
        suggestions = suggestions,
        history = history,
        skipVotes = skipVotes,
        presence = Presence(listening = people.size, people = people),
    )

    private fun open(env: Env, vm: FrameViewModel, s: RoomState, ref: String = "lounge"): FakeRoom {
        vm.start()
        vm.navigate(Route.Room(ref))
        val room = env.opened.last()
        room.actor.value = me
        room.state.value = s
        return room
    }

    @Test
    fun theQueueByRightsInVoteMode() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val s = state(
            queue = listOf(
                WaitingEntry("e1", item = item("i2"), votes = 3, yourVote = 1, pinned = true),
                WaitingEntry("e2", item = item("i3"), status = "processing"),
                WaitingEntry("e3", item = item("i4", source = "youtube"), status = "failed", addedBy = me),
                WaitingEntry("a1", item = item("i5"), section = "autoplay", addedBy = me),
            ),
            suggestions = listOf(WaitingEntry("s1", item = item("i6"), addedBy = me)),
            skipVotes = SkipVotes("c1", 1, 3),
        )
        val room = open(env, vm, s)
        room.ingest.value = mapOf("i3" to IngestStatus("running", step = "download", progress = 0.45))
        val p = assertNotNull(vm.state.value.panel)
        val now = assertNotNull(p.nowPlaying)
        assertEquals("c1", now.entryId)
        assertFalse(now.skip, "a listener without skip rights")
        assertTrue(now.heart)
        assertEquals(listOf(EntryAction.OPEN), now.menu)
        val (e1, e2, e3) = p.requests
        assertEquals(VoteButton(3, voted = true, enabled = true), e1.vote)
        assertTrue(e1.pinned)
        assertEquals("Take back your vote", e1.vote?.label)
        assertNull(e1.status)
        assertEquals("Downloading 45 %", e2.status)
        assertFalse(e2.failed)
        assertEquals(RoomPanel.FAILED, e3.status)
        assertTrue(e3.failed)
        assertTrue(e3.retry, "a failed fetch from a link, by the one who requested it")
        assertTrue(e3.remove)
        assertEquals(listOf(EntryAction.VOTE_UP, EntryAction.RETRY, EntryAction.REMOVE, EntryAction.OPEN), e3.menu)
        val a1 = p.fromPlaylist.single()
        assertNull(a1.vote)
        assertTrue(a1.request)
        assertTrue(a1.remove, "whose playlist it came from")
        // suggestions below for a listener, with Withdraw for the one who suggested it
        assertEquals(SuggestionsPlace.BELOW, p.suggestionsPlace)
        assertEquals("Suggestions (1)", p.suggestionsTitle)
        val sug = p.suggestions.single()
        assertFalse(sug.accept)
        assertTrue(sug.remove)
        assertEquals(RoomPanel.WITHDRAW, sug.removeLabel)
        assertEquals(RoomPanel.REMOVE, e3.removeLabel)
        assertEquals(VoteSkipButton(true, true, "Vote to skip (1/3)"), p.voteSkip)
        assertFalse(p.nextEpisode)
        assertFalse(p.canMoveQueue, "votes order the queue")
        assertNull(p.readOnly)
        assertEquals(ManageLink.MEMBERSHIP, p.manage)
        assertEquals(Route.RoomManage("lounge"), p.manageRoute)

        // the buttons send the room's messages
        vm.panel.vote(e1)
        vm.panel.vote(e2)
        vm.panel.entryAction(a1.entryId, a1.itemId, EntryAction.REQUEST)
        vm.panel.entryAction(e3.entryId, e3.itemId, EntryAction.RETRY)
        vm.panel.entryAction(sug.entryId, sug.itemId, EntryAction.WITHDRAW)
        vm.panel.voteSkip()
        assertEquals(listOf("vote", "vote", "queue.request", "queue.retry", "queue.remove", "voteSkip"), room.types())
        assertEquals("0", room.sent[0]["value"]!!.jsonPrimitive.content, "a vote taken back")
        assertEquals("1", room.sent[1]["value"]!!.jsonPrimitive.content)
        vm.panel.entryAction(e1.entryId, e1.itemId, EntryAction.OPEN)
        assertEquals(Route.Item("i2"), vm.nav.state.value.route)
        // a refusal shows in the error line, the next action clears it
        room.refuse = ApiException(403, "forbidden", "Not allowed.")
        vm.panel.voteSkip()
        assertEquals("Not allowed.", vm.state.value.error)
        room.refuse = null
        vm.panel.voteSkip()
        assertNull(vm.state.value.error)
        // the move is refused in vote mode, with the reason
        vm.panel.moveQueue(listOf("e2"), "e1", "manual")
        assertEquals(queueMoveRefusal(s), vm.state.value.error)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun theQueueAndRecentsMultiSelectAndWhatTheirRowsDrag() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val s = state(
            queue = listOf(
                WaitingEntry("e1", item = item("i2")),
                WaitingEntry("e2", item = item("i3")),
                WaitingEntry("a1", item = item("i4"), section = "autoplay"),
            ),
            suggestions = listOf(WaitingEntry("s1", item = item("i6"))),
            history = listOf(RoomHistoryEntry("h1", "played", item("i7")), RoomHistoryEntry("h2", "played", item("i8"))),
        )
        open(env, vm, s)
        val panel = vm.panel
        // a plain click isn't a selection (the row opens as before)
        assertFalse(panel.click("q:e1", Mods.NONE))
        // Ctrl / Cmd toggles, Shift selects the range, across Requests and From Playlist
        assertTrue(panel.click("q:e1", Mods(ctrl = true)))
        assertTrue(panel.click("q:a1", Mods(shift = true)))
        var p = assertNotNull(vm.state.value.panel)
        assertEquals(listOf(true, true), p.requests.map { it.selected })
        assertTrue(p.fromPlaylist.single().selected)
        assertTrue(panel.hasSelection)
        // a drag from a selected row carries the selection with the queue entry ids; from another row just that row
        assertEquals(DragPayload.Items(DragSource.QUEUE, listOf("i2", "i3", "i4"), entryIds = listOf("e1", "e2", "a1")), panel.dragPayload("q:e2"))
        assertEquals(listOf("https://tunes.example/items/i2", "https://tunes.example/items/i3", "https://tunes.example/items/i4"), panel.dragLinks("q:e2"))
        assertEquals(listOf("Song i2", "Song i3", "Song i4"), panel.dragTitles("q:a1"))
        // Now Playing and suggestions drag their song only, without an entry id (they only drag out)
        assertEquals(DragPayload.Items(DragSource.QUEUE, listOf("i1")), panel.dragPayload("now:c1"))
        assertEquals(DragPayload.Items(DragSource.QUEUE, listOf("i6")), panel.dragPayload("s:s1"))
        assertFalse(panel.click("s:s1", Mods(ctrl = true)), "suggestions aren't selectable")
        // a selection in Recents starts over there
        assertTrue(panel.click("h:h2", Mods(meta = true)))
        p = assertNotNull(vm.state.value.panel)
        assertTrue(p.requests.none { it.selected })
        assertEquals(listOf(false, true), p.earlier.map { it.selected })
        assertEquals(DragPayload.Items(DragSource.RECENTS, listOf("i8")), panel.dragPayload("h:h2"))
        assertTrue(panel.click("h:h1", Mods(shift = true)))
        assertEquals(DragPayload.Items(DragSource.RECENTS, listOf("i7", "i8")), panel.dragPayload("h:h1"))
        // a plain click or Escape ends it; rows that went drop out
        panel.clearSelection()
        assertTrue(assertNotNull(vm.state.value.panel).earlier.none { it.selected })
        assertFalse(panel.hasSelection)
        panel.click("q:e2", Mods(ctrl = true))
        env.opened.last().state.value = s.copy(queue = s.queue.filter { it.entryId != "e2" })
        assertFalse(panel.hasSelection)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun editorsGetSuggestionsAboveNextEpisodeAndResumeAutoplay() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val owner = RoomStateYou(role = "owner", identified = true, canVote = true, canRequest = true, canSkip = true, canModerate = true, canResumeAutoplay = true)
        val room = open(
            env, vm,
            state(
                controlMode = "owner", you = owner, current = CurrentEntry("c1", item = item("ep1", mediaType = "show")),
                queue = listOf(WaitingEntry("e1", item = item("i2")), WaitingEntry("e2", item = item("i3"))),
                suggestions = listOf(WaitingEntry("s1", item = item("i6"), addedBy = bob)),
                autoplayStopped = AutoplayStopped(1, "nobody", 90),
            ),
        )
        val p = assertNotNull(vm.state.value.panel)
        assertEquals(SuggestionsPlace.ABOVE, p.suggestionsPlace)
        assertTrue(p.suggestions.single().accept)
        assertFalse(p.suggestions.single().remove)
        assertTrue(p.nowPlaying!!.skip)
        assertEquals(listOf(EntryAction.SKIP, EntryAction.OPEN), p.nowPlaying!!.menu)
        assertTrue(p.nextEpisode)
        assertEquals("Autoplay stopped: nobody was here for 1 h 30 min", p.autoplayStopped)
        assertTrue(p.resumeAutoplay)
        assertTrue(p.canMoveQueue)
        assertTrue(p.requests.all { it.movable })
        assertEquals(ManageLink.MANAGE, p.manage)
        vm.panel.entryAction("s1", "i6", EntryAction.ACCEPT)
        vm.panel.entryAction("s1", "i6", EntryAction.REJECT)
        vm.panel.nextEpisode()
        vm.panel.resumeAutoplay()
        vm.panel.entryAction("c1", "ep1", EntryAction.SKIP)
        // a move that changes nothing isn't sent; a real one is
        vm.panel.moveQueue(listOf("e1"), "e2", "manual")
        vm.panel.moveQueue(listOf("e2"), "e1", "manual")
        assertEquals(listOf("suggest.accept", "suggest.reject", "queue.nextEpisode", "autoplay.resume", "next", "queue.move"), room.types())
        assertEquals("e1", room.sent.last()["beforeEntryId"]!!.jsonPrimitive.content)
        // a double-click on a tab heading opens the room view
        vm.navigate(Route.Songs)
        vm.openRoomView()
        assertEquals(Route.Room("lounge"), vm.nav.state.value.route)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun openModeMovesForRequestersAndTheReadOnlyState() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val you = RoomStateYou(role = "member", identified = true, canVote = true, canRequest = true, canRequestLibrary = true)
        val queue = listOf(WaitingEntry("e1", item = item("i2")), WaitingEntry("a1", item = item("i3"), section = "autoplay"))
        val room = open(env, vm, state(controlMode = "open", you = you, queue = queue))
        assertTrue(vm.state.value.panel!!.canMoveQueue)
        vm.panel.moveQueue(listOf("a1"), null, "manual")
        assertEquals(listOf("queue.move"), room.types())
        assertEquals("manual", room.sent.last()["section"]!!.jsonPrimitive.content)

        // timed out: they listen, nothing else
        room.state.value = state(controlMode = "vote", you = you.copy(restriction = RoomRestriction("timeout", 5)), queue = queue)
        val p = vm.state.value.panel!!
        assertTrue(p.readOnly!!.startsWith("You are timed out until "))
        assertTrue(p.readOnly!!.endsWith(": you can listen, nothing else"))
        assertFalse(p.canMoveQueue)
        assertEquals(VoteButton(0, voted = false, enabled = false), p.requests.single().vote)
        assertFalse(p.fromPlaylist.single().request)
        assertFalse(p.requests.single().remove)
        assertEquals(listOf(EntryAction.OPEN), p.requests.single().menu)
        room.state.value = state(you = you.copy(restriction = RoomRestriction("ban")), queue = queue)
        assertEquals("You are banned here: you can listen, nothing else", vm.state.value.panel!!.readOnly)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun thePeopleAndTheModerationMenu() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val owner = RoomStateYou(role = "owner", identified = true, canModerate = true, canSkip = true)
        val people = listOf(PresentPerson(me), PresentPerson(bob, "remote"), PresentPerson(guest))
        open(env, vm, state(controlMode = "owner", you = owner, people = people))
        var p = vm.state.value.panel!!
        assertEquals(listOf("user:u1", "user:u2", "guest:g1"), p.people.map { it.key })
        val (alice, b, g) = p.people
        assertFalse(alice.moderate, "never oneself")
        assertTrue(b.moderate)
        assertEquals("https://tunes.example/avatars/u2.jpg?v=1", b.avatarUrl)
        assertEquals("Requests-only", b.modeText)
        assertNull(g.avatarUrl)
        assertEquals("G", g.letter)
        assertEquals(avatarColourIndex("g1"), g.colour)
        assertTrue(g.guest)
        assertEquals("Moderate Gus", g.moderateLabel)

        // Bob's menu: his role is looked up first
        env.panelApi.role = "moderator"
        vm.panel.openPersonMenu("user:u2")
        assertEquals("role r1 u2", env.panelApi.calls.last())
        p = vm.state.value.panel!!
        assertEquals(PersonMenuState("user:u2", "Bob", listOf(PersonAction.REMOVE_MODERATOR, PersonAction.BAN)), p.personMenu)
        vm.panel.personAction(PersonAction.REMOVE_MODERATOR)
        assertNull(vm.state.value.panel!!.personMenu)
        assertEquals("setRole r1 u2 member", env.panelApi.calls.last())

        // a guest: timeout asks how long, checks what is typed
        vm.panel.openPersonMenu("guest:g1")
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), vm.state.value.panel!!.personMenu!!.actions)
        vm.panel.personAction(PersonAction.TIMEOUT)
        var d = assertNotNull(vm.state.value.panel!!.personDialog)
        assertTrue(d.input)
        assertEquals("10m", d.value)
        assertEquals(RoomPanel.timeoutQuestion("Gus"), d.text)
        vm.panel.submitPersonDialog("soon")
        d = assertNotNull(vm.state.value.panel!!.personDialog)
        assertEquals(RoomPanel.badDuration("soon"), d.error)
        vm.panel.submitPersonDialog("1h 30m")
        assertNull(vm.state.value.panel!!.personDialog)
        assertEquals("restrict r1 guest:g1 5400000", env.panelApi.calls.last())

        // Ban asks first; Cancel does nothing
        env.panelApi.role = "member"
        vm.panel.openPersonMenu("user:u2")
        vm.panel.personAction(PersonAction.BAN)
        d = assertNotNull(vm.state.value.panel!!.personDialog)
        assertTrue(d.danger)
        vm.panel.cancelPersonDialog()
        assertNull(vm.state.value.panel!!.personDialog)
        vm.panel.openPersonMenu("user:u2")
        vm.panel.personAction(PersonAction.BAN)
        vm.panel.submitPersonDialog()
        assertEquals("restrict r1 user:u2 null", env.panelApi.calls.last())
        // an action the menu doesn't have does nothing
        vm.panel.openPersonMenu("user:u2")
        vm.panel.personAction(PersonAction.BAN_FROM_SERVER)
        assertTrue(env.panelApi.calls.none { it.startsWith("disable") })
        assertNull(vm.state.value.panel!!.personDialog)
        // a refusal shows
        env.panelApi.refuse = ApiException(403, "forbidden", "You can't do that.")
        vm.panel.openPersonMenu("user:u2")
        vm.panel.personAction(PersonAction.ADD_MODERATOR)
        assertEquals("You can't do that.", vm.state.value.error)
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun banFromServerForAdmins() = runTest {
        val env = Env(this)
        env.api.me = env.api.me.copy(permissions = listOf("admin.users"))
        val vm = env.vm()
        val listener = RoomStateYou(identified = true)
        open(env, vm, state(you = listener, people = listOf(PresentPerson(me), PresentPerson(bob), PresentPerson(guest))))
        val p = vm.state.value.panel!!
        assertEquals(listOf(false, true, false), p.people.map { it.moderate })
        assertNull(p.manage)
        vm.panel.openPersonMenu("user:u2")
        assertTrue(env.panelApi.calls.none { it.startsWith("role") }, "no role lookup without room rights")
        assertEquals(listOf(PersonAction.BAN_FROM_SERVER), vm.state.value.panel!!.personMenu!!.actions)
        vm.panel.personAction(PersonAction.BAN_FROM_SERVER)
        assertEquals(RoomPanel.banFromServerQuestion("Bob"), vm.state.value.panel!!.personDialog!!.text)
        vm.panel.submitPersonDialog()
        assertEquals("disable u2", env.panelApi.calls.last())
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun recentsInARoomAndAlone() = runTest {
        val env = Env(this)
        val vm = env.vm()
        // in a room: the room's history, each with a heart
        env.api.liked["i0"] = true
        open(env, vm, state(history = listOf(RoomHistoryEntry("h1", "played", item("i0")))))
        var p = vm.state.value.panel!!
        assertEquals(listOf("h:h1"), p.earlier.map { it.key })
        assertTrue(p.earlier.single().heart)
        assertTrue(p.earlier.single().liked)
        assertNull(p.earlierStatus)
        vm.toggleLike("i0")
        assertFalse(vm.state.value.panel!!.earlier.single().liked)
        assertTrue(env.panelApi.calls.none { it.startsWith("history") }, "a room's Recents are its own")

        // alone: the user's own play history; the song playing now (the newest) isn't repeated
        fun summary(id: String) = ItemSummary(id, "audio", "Song $id", source = "upload", status = "ready", mediaType = "song", mediaVersion = 2)
        env.panelApi.history = listOf(
            PlayHistoryEntry("p3", 3, summary("i1")),
            PlayHistoryEntry("p2", 2, summary("i7"), PlayHistoryRoom("r9", "Party")),
            PlayHistoryEntry("p1", 1, summary("i8"), PlayHistoryRoom(null, "Old")),
        )
        val aloneYou = RoomStateYou(role = "owner", identified = true, canRequest = true, canSkip = true, canModerate = true)
        val aloneRoom = open(env, vm, state(controlMode = "owner", you = aloneYou, alone = true), ref = "alone")
        p = vm.state.value.panel!!
        assertEquals(FrameViewModel.ON_YOUR_OWN, p.title)
        assertNull(p.manage)
        assertFalse(p.nextEpisode)
        assertEquals("history 50", env.panelApi.calls.last())
        assertEquals(listOf("h:p2", "h:p1"), p.earlier.map { it.key })
        assertEquals("in Party", p.earlier[0].place)
        assertEquals(Route.Room("r9"), p.earlier[0].placeRoute)
        assertEquals("in Old (deleted)", p.earlier[1].place)
        assertNull(p.earlier[1].placeRoute)
        assertEquals("https://tunes.example/media/i7/v/2/cover.jpg", p.earlier[0].coverUrl)
        // another song: loaded again; the server can't be reached: the device's own plays
        env.panelApi.historyFails = true
        env.local.plays.value = listOf(LocalPlay("lp1", 5, 1000, item("i9"), "offline"))
        aloneRoom.state.value = state(controlMode = "owner", you = aloneYou, alone = true, current = CurrentEntry("c2", item = item("i2")))
        p = vm.state.value.panel!!
        assertEquals(listOf("l:lp1"), p.earlier.map { it.key })
        assertEquals(2, env.panelApi.calls.count { it.startsWith("history") })
        vm.close()
        env.scope.cancel()
    }

    @Test
    fun localAutoplayDotsWhileAlone() = runTest {
        val env = Env(this)
        val vm = env.vm(withLibrary = true)
        val aloneYou = RoomStateYou(role = "owner", identified = true, canRequest = true, canSkip = true, canModerate = true)
        open(env, vm, state(controlMode = "owner", you = aloneYou, alone = true), ref = "alone")
        var rows = vm.state.value.sidebar.playlists
        assertEquals(listOf(false, false), rows.map { it.autoplay }, "the dots show alone")
        assertEquals(false, vm.state.value.sidebar.library.first { it.route == Route.Liked }.playlist?.autoplay)
        assertEquals(PlaylistManager.dotHint(false), rows[0].dotHint)
        // the dot toggles it on the device, and its songs are loaded into local autoplay
        vm.playlistManager.toggle("p1")
        assertEquals(setOf("p1"), env.local.playlists.value)
        assertEquals(listOf("p1a", "p1b"), env.local.songs["p1"]?.map { it.id })
        assertEquals("/media/p1a/v/1/audio.m4a", env.local.songs["p1"]?.first()?.audioUrl)
        rows = vm.state.value.sidebar.playlists
        assertEquals(listOf(true, false), rows.map { it.autoplay })
        // Liked Songs through its own call; double-click: only this one
        vm.playlistManager.toggle("likes")
        assertEquals(listOf("l1"), env.local.songs["likes"]?.map { it.id })
        assertTrue("likes" in env.library.asked)
        vm.playlistManager.doubleClick("p2")
        assertEquals(setOf("p2"), env.local.playlists.value)
        assertTrue(PlaylistAction.ONLY in vm.playlistManager.menuFor("p1")!!.actions)
        vm.playlistManager.chooseFor("p1", PlaylistAction.USE)
        assertEquals(setOf("p1", "p2"), env.local.playlists.value)
        vm.playlistManager.toggle("p2")
        assertEquals(setOf("p1"), env.local.playlists.value)
        // a library refresh (a like changed Liked Songs) loads the picked playlists' songs again
        val before = env.library.asked.count { it == "playlist p1" }
        vm.refreshLibrary()
        assertEquals(before + 1, env.library.asked.count { it == "playlist p1" })
        // in a room the dots are the room's (none loaded here without a playlist api)
        vm.navigate(Route.Room("lounge"))
        env.opened.last().state.value = state()
        assertEquals(setOf("p1"), env.local.playlists.value)
        vm.close()
        env.scope.cancel()
    }
}
