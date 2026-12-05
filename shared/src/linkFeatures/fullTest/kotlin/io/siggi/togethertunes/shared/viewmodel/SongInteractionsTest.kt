package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.AutoplayPlaylist
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.ItemLink
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.LibraryEntry
import io.siggi.togethertunes.shared.api.model.LinkedItem
import io.siggi.togethertunes.shared.api.model.PlaylistEntry
import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ShowsResponse
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.library.LibraryApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.LocalItemSet
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.frame.OFFLINE_ACTION
import io.siggi.togethertunes.shared.room.RoomMode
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun item(id: String, title: String) =
    ItemSummary(id = id, kind = "audio", title = title, status = "ready", mediaType = "audio", mediaVersion = 1)

/** A song menu's labels as this platform shows them: "Share…" follows Copy link where the platform has a share sheet. */
private fun menuLabels(vararg labels: String): List<String> =
    labels.flatMap { if (it == "Copy link" && io.siggi.togethertunes.shared.getPlatform().canShare) listOf(it, "Share…") else listOf(it) }

/**
 * The song interactions of a list on a fake server and a fake room: the click wait and double-click, requests,
 * Play now and Queue it alone, multi-select and the Select mode with the bar's Add to Queue, the song menu with
 * linked media, Copy link, the removals (with the question before Remove from library…), Add All and the errors.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SongInteractionsTest {
    private class FakeApi : LibraryApi {
        val calls = mutableListOf<String>()
        var entries = listOf(
            LibraryEntry(item("i1", "One"), 1),
            LibraryEntry(item("i2", "Two"), 2),
            LibraryEntry(item("i3", "Three"), 3),
        )
        var playlist = PlaylistWithEntries("p1", "Road trip", entries = listOf(
            PlaylistEntry("e1", item("i1", "One"), addedAt = 1),
            PlaylistEntry("e2", item("i2", "Two"), addedAt = 2),
        ))
        var likes = PlaylistWithEntries("likes", "Liked Songs", builtin = "likes", entries = listOf(PlaylistEntry("l1", item("i1", "One"), addedAt = 1)))
        var links: Map<String, List<ItemLink>> = emptyMap()
        var setting: String? = null
        var holding: List<String> = emptyList()
        var fail: ApiException? = null

        override suspend fun libraryPage(path: String, params: List<Pair<String, String>>, cursor: String?, limit: Int): CursorPage<LibraryEntry> {
            calls += "page"
            return CursorPage(entries)
        }
        override suspend fun shows(name: String?): ShowsResponse = ShowsResponse()
        override suspend fun likes(): PlaylistWithEntries = likes.also { calls += "likes" }
        override suspend fun playlist(id: String): PlaylistWithEntries = playlist.also { calls += "playlist $id" }
        override suspend fun autoplayPlaylist(room: String, id: String): AutoplayPlaylist = throw ApiException(404, "not_found", "Not found")
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun itemLinks(itemId: String): List<ItemLink> = (links[itemId] ?: emptyList()).also { calls += "links $itemId" }
        override suspend fun doubleClickAlone(): String? = setting.also { calls += "settings" }
        override suspend fun removePlaylistEntry(playlistId: String, entryId: String) {
            fail?.let { throw it }
            calls += "removeEntry $playlistId $entryId"
        }
        override suspend fun unlike(itemId: String) {
            calls += "unlike $itemId"
        }
        override suspend fun playlistsHolding(itemId: String): List<String> = holding.also { calls += "holding $itemId" }
        override suspend fun removeFromLibrary(itemId: String) {
            calls += "removeFromLibrary $itemId"
        }
        override suspend fun moveEntries(playlistId: String, entryIds: List<String>, before: String?): PlaylistWithEntries =
            throw ApiException(409, "conflict", "Not here")
    }

    private class FakeRoom(name: String, alone: Boolean = false) : FrameRoom {
        override val ref: String = "lounge"
        override val state = MutableStateFlow<RoomState?>(
            RoomState(1, RoomInfo(id = "r1", name = name, controlMode = "open", alone = alone), Timeline("idle")),
        )
        override val stopped = MutableStateFlow<String?>(null)
        override val mode = MutableStateFlow(RoomMode.LISTEN)
        override val forcedRequestsOnly = MutableStateFlow(false)
        override val audioOnly = MutableStateFlow(false)
        override val audioOnlyToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = true, checked = false))
        override val loadsMedia = MutableStateFlow(true)
        val requests = mutableListOf<JsonObject>()
        var ack: (JsonObject) -> JsonObject = { buildJsonObject { put("type", "ack"); put("entryId", "new") } }
        var refuse: Map<String, ApiException> = emptyMap()

        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true
        override suspend fun request(msg: JsonObject): JsonObject {
            msg["itemId"]?.jsonPrimitive?.content?.let { id -> refuse[id]?.let { throw it } }
            requests += msg
            return ack(msg)
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun close() = Unit

        fun summary() = requests.map { m ->
            val type = m["type"]!!.jsonPrimitive.content
            when (type) {
                "queue.add" -> "add " + m["itemId"]!!.jsonPrimitive.content
                "queue.move" -> "move " + (m["entryIds"] as JsonArray).joinToString(",") { it.jsonPrimitive.content } +
                    " before " + m["beforeEntryId"]!!.jsonPrimitive.content
                "queue.addPlaylist" -> "addPlaylist " + m["playlistId"]!!.jsonPrimitive.content + " shuffle=" + m["shuffle"]!!.jsonPrimitive.content
                else -> type
            }
        }
    }

    private class Env(val test: TestScope) {
        val api = FakeApi()
        val room = FakeRoom("Lounge")
        val host = HostImpl(room)
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        val opened = mutableListOf<Route>()

        fun vm(route: Route = Route.Songs) =
            LibraryListViewModel(route, api, scope, host = host, nowMs = { test.testScheduler.currentTime.toDouble() }).also { it.start() }

        fun row(vm: LibraryListViewModel, key: String) = vm.state.value.rows.first { it.key == key }
    }

    private class HostImpl(override var room: FrameRoom?) : SongHost {
        override val signedIn: Boolean = true
        var canImportLinks: Boolean = false
        override fun hasPermission(permission: String): Boolean = canImportLinks && permission == IMPORT_LINKS_PERMISSION
        override var availability: Availability = Availability.ONLINE
        val events = mutableListOf<String>()
        override fun libraryChanged() {
            events += "libraryChanged"
        }
        override fun unliked(itemId: String) {
            events += "unliked $itemId"
        }
    }

    private fun env(block: suspend TestScope.(Env) -> Unit) = runTest {
        val e = Env(this)
        try {
            block(e)
        } finally {
            e.scope.cancel()
        }
    }

    @Test
    fun aClickOnATitleOpensTheItemAfterTheWaitAndASecondClickRequestsItInstead() = env { e ->
        val vm = e.vm()
        val songs = vm.songs
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = true, wide = true) { e.opened += it }
        advanceTimeBy(OPEN_CLICK_DELAY_MS - 1)
        runCurrent()
        assertEquals(emptyList(), e.opened)
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened)
        // a double-click: the open is cancelled and the song is requested in the room
        advanceTimeBy(1000)
        songs.click(e.row(vm, "2"), Mods.NONE, onTitle = true, wide = true) { e.opened += it }
        advanceTimeBy(200)
        songs.click(e.row(vm, "2"), Mods.NONE, onTitle = true, wide = true) { e.opened += it }
        advanceTimeBy(1000)
        runCurrent()
        assertEquals(listOf<Route>(Route.Item("i1")), e.opened)
        assertEquals(listOf("add i2"), e.room.summary())
        assertEquals("1 song added to Lounge.", songs.state.value.notice)
        assertEquals(emptyList(), e.api.calls.filter { it == "settings" }, "the setting is only read alone")
    }

    @Test
    fun aPlainClickOnAWideRowSelectsItAndTwoSlowClicksAreNoDoubleClick() = env { e ->
        val vm = e.vm()
        val songs = vm.songs
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = false, wide = true) { e.opened += it }
        assertEquals(setOf("1"), songs.state.value.selected)
        assertEquals("1 song selected", songs.state.value.barText)
        advanceTimeBy(OPEN_CLICK_DELAY_MS + 1)
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = false, wide = true) { e.opened += it }
        runCurrent()
        assertEquals(emptyList(), e.room.requests)
        assertEquals(emptyList(), e.opened, "a click beside the title never opens the item on the wide layout")
        // narrow: a tap anywhere on the row opens it after the wait
        songs.clearSelection()
        songs.click(e.row(vm, "3"), Mods.NONE, onTitle = false, wide = false) { e.opened += it }
        advanceTimeBy(OPEN_CLICK_DELAY_MS + 1)
        runCurrent()
        assertEquals(listOf<Route>(Route.Item("i3")), e.opened)
        assertNull(songs.state.value.barText)
    }

    @Test
    fun multiSelectAndTheBarsAddToQueueAddInListOrder() = env { e ->
        val vm = e.vm()
        val songs = vm.songs
        songs.click(e.row(vm, "3"), Mods(ctrl = true), onTitle = true, wide = true) { e.opened += it }
        songs.click(e.row(vm, "1"), Mods(meta = true), onTitle = false, wide = true) { e.opened += it }
        assertEquals(setOf("1", "3"), songs.state.value.selected)
        assertEquals("2 songs selected", songs.state.value.barText)
        songs.click(e.row(vm, "2"), Mods(shift = true), onTitle = false, wide = true) { e.opened += it }
        assertEquals(setOf("1", "2"), songs.state.value.selected, "the range from the anchor (1) replaces the selection")
        advanceTimeBy(1000)
        assertEquals(emptyList(), e.opened, "a modified click never opens")
        songs.click(e.row(vm, "3"), Mods(ctrl = true), onTitle = false, wide = true) { e.opened += it }
        songs.addSelected()
        runCurrent()
        assertEquals(listOf("add i1", "add i2", "add i3"), e.room.summary())
        assertEquals("3 songs added to Lounge.", songs.state.value.notice)
        assertEquals(emptySet(), songs.state.value.selected, "the selection goes once everything was added")
        assertNull(songs.state.value.barText)
    }

    @Test
    fun theSelectModeTogglesRowsOnTapAndKeepsTheSelectionWhenAnAddFails() = env { e ->
        val vm = e.vm()
        val songs = vm.songs
        songs.setSelecting(true)
        assertEquals("Tap songs to select them", songs.state.value.barText)
        assertEquals(false, songs.state.value.canAddSelected)
        songs.click(e.row(vm, "2"), Mods.NONE, onTitle = true, wide = false) { e.opened += it }
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = true, wide = false) { e.opened += it }
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = true, wide = false) { e.opened += it }
        songs.click(e.row(vm, "1"), Mods.NONE, onTitle = true, wide = false) { e.opened += it }
        advanceTimeBy(1000)
        assertEquals(emptyList(), e.opened)
        assertEquals("2 selected", songs.state.value.barText)
        songs.doubleClick(e.row(vm, "3"))
        runCurrent()
        assertEquals(emptyList(), e.room.requests, "double-tap does nothing in the Select mode")
        e.room.refuse = mapOf("i2" to ApiException(403, "banned", "You can't request songs here."))
        songs.addSelected()
        runCurrent()
        assertEquals(listOf("add i1"), e.room.summary())
        assertEquals("1 song added to Lounge.", songs.state.value.notice)
        assertEquals("Two: You can't request songs here.", songs.state.value.error)
        assertEquals(true, songs.state.value.selecting)
        assertEquals(setOf("1", "2"), songs.state.value.selected)
        songs.setSelecting(false)
        assertEquals(emptySet(), songs.state.value.selected)
        assertNull(songs.state.value.barText)
    }

    @Test
    fun suggestionsInOwnerModeAreCountedApart() = env { e ->
        e.room.ack = { buildJsonObject { put("type", "ack"); put("state", "suggested") } }
        val vm = e.vm()
        vm.songs.doubleClick(e.row(vm, "1"))
        runCurrent()
        assertEquals("1 song suggested to Lounge.", vm.songs.state.value.notice)
    }

    @Test
    fun withoutARoomTheAddsAskToOpenOneFirst() = env { e ->
        e.host.room = null
        val vm = e.vm(Route.Playlist("p1"))
        vm.songs.doubleClick(e.row(vm, "e1"))
        runCurrent()
        assertEquals(SongInteractions.OPEN_ROOM_FIRST_DOUBLE, vm.songs.state.value.error)
        vm.songs.toggleSelected("e1")
        vm.songs.addSelected()
        runCurrent()
        assertEquals(SongInteractions.OPEN_ROOM_FIRST_ADD, vm.songs.state.value.error)
        vm.songs.addAll(shuffle = false)
        assertEquals(SongInteractions.OPEN_ROOM_FIRST_ADD_ALL, vm.songs.state.value.error)
    }

    @Test
    fun aloneDoubleClickPlaysNowBeforeTheWaitingRequestsOrQueuesItBySetting() = env { e ->
        val room = FakeRoom("Alone", alone = true)
        room.state.value = room.state.value!!.copy(
            current = CurrentEntry("c", item = RoomItem("ic")),
            queue = listOf(
                WaitingEntry("m1", item = RoomItem("im1"), section = "manual"),
                WaitingEntry("a1", item = RoomItem("ia1"), section = "autoplay"),
            ),
        )
        e.host.room = room
        val vm = e.vm()
        vm.songs.doubleClick(e.row(vm, "1"))
        runCurrent()
        assertEquals(listOf("add i1", "move new before m1", "next", "play"), room.summary())
        assertEquals("Playing One.", vm.songs.state.value.notice)
        // Queue it: a plain add; the setting is read once
        e.api.setting = "queue"
        val vm2 = e.vm()
        vm2.songs.doubleClick(e.row(vm2, "2"))
        vm2.songs.doubleClick(e.row(vm2, "3"))
        runCurrent()
        assertEquals(listOf("add i2", "add i3"), room.summary().drop(4))
        assertEquals(1, e.api.calls.count { it == "settings" } - 1, "each list reads it once")
        assertEquals("1 song added to Alone.", vm2.songs.state.value.notice)
    }

    @Test
    fun aloneAnIdleRoomJustAddsForPlayNow() = env { e ->
        val room = FakeRoom("Alone", alone = true)
        e.host.room = room
        val vm = e.vm()
        vm.songs.doubleClick(e.row(vm, "1"))
        runCurrent()
        assertEquals(listOf("add i1"), room.summary(), "an idle room starts the song by itself")
        assertEquals("Playing One.", vm.songs.state.value.notice)
    }

    @Test
    fun theMenuByPlaceWithLinkedMediaAndItsActions() = env { e ->
        e.api.links = mapOf("i1" to listOf(
            ItemLink("l1", "music_video", LinkedItem("mv1", "One (Video)", status = "ready", mediaType = "music_video")),
            ItemLink("l2", "external", url = "https://www.lyrics.example/one"),
        ))
        e.host.canImportLinks = true
        val vm = e.vm(Route.Playlist("p1"))
        val songs = vm.songs
        assertEquals(SongPlace.PLAYLIST, songs.place)
        songs.openMenu(e.row(vm, "e1"))
        runCurrent()
        val menu = assertNotNull(songs.state.value.menu)
        assertEquals("One", menu.title)
        assertEquals(menuLabels("Add to Queue", "Add Music Video to Queue", "Open lyrics.example", "Open", "Copy link", "Remove from playlist", "Select"),
            menu.entries.map { it.label })
        assertEquals(SongEffect.OpenUrl("https://www.lyrics.example/one"), songs.choose(menu.entries[2], wide = true) { e.opened += it })
        assertNull(songs.state.value.menu)
        // the linked video is requested instead of the song
        songs.openMenu(e.row(vm, "e1"))
        runCurrent()
        songs.choose(songs.state.value.menu!!.entries[1], wide = true) { e.opened += it }
        runCurrent()
        assertEquals(listOf("add mv1"), e.room.summary())
        assertEquals(1, e.api.calls.count { it == "links i1" }, "the links are fetched once while the list shows")
        // Copy link: the platform copies, then says so
        songs.openMenu(e.row(vm, "e2"))
        runCurrent()
        val entries = songs.state.value.menu!!.entries
        assertTrue(entries.any { it == FindVideo }, "no linked video: Find a music video…")
        assertEquals(SongEffect.Copy("https://tunes.example/items/i2"), songs.choose(SongMenuEntry.Song(SongAction.COPY_LINK), wide = true) { })
        songs.copied(true)
        assertEquals("Copied.", songs.state.value.notice)
        // Share: the platform's share sheet with the same link
        assertEquals(SongEffect.Share("https://tunes.example/items/i2"), songs.chooseFor(e.row(vm, "e2"), SongMenuEntry.Song(SongAction.SHARE), wide = true) { })
        // Open
        songs.openMenu(e.row(vm, "e2"))
        runCurrent()
        songs.choose(SongMenuEntry.Song(SongAction.OPEN), wide = true) { e.opened += it }
        assertEquals(listOf<Route>(Route.Item("i2")), e.opened)
        // Select (narrow): the Select mode with the row selected
        songs.openMenu(e.row(vm, "e2"))
        runCurrent()
        songs.choose(SongMenuEntry.Song(SongAction.SELECT), wide = false) { }
        assertEquals(true, songs.state.value.selecting)
        assertEquals(setOf("e2"), songs.state.value.selected)
        // Remove from playlist: the entry goes, the list and the sidebar load again
        songs.openMenu(e.row(vm, "e2"))
        runCurrent()
        e.api.calls.clear()
        songs.choose(SongMenuEntry.Song(SongAction.REMOVE_FROM_PLAYLIST), wide = false) { }
        runCurrent()
        assertEquals(listOf("removeEntry p1 e2", "playlist p1"), e.api.calls)
        assertEquals(listOf("libraryChanged"), e.host.events)
        assertEquals(listOf("e1", "e2"), vm.state.value.rows.map { it.key }, "then the server's list (this fake keeps it)")
        assertEquals(emptySet(), songs.state.value.selected, "the rows changed in place: the selection goes")
    }

    @Test
    fun theMenuAloneAndWithoutARoom() = env { e ->
        e.host.room = FakeRoom("Alone", alone = true)
        val vm = e.vm()
        vm.songs.openMenu(e.row(vm, "1"))
        runCurrent()
        assertEquals(menuLabels("Play now", "Add to Queue", "Open", "Copy link", "Remove from library…", "Select"),
            vm.songs.state.value.menu!!.entries.map { it.label })
        vm.songs.closeMenu()
        assertNull(vm.songs.state.value.menu)
        e.host.room = null
        vm.songs.openMenu(e.row(vm, "1"))
        runCurrent()
        assertEquals(menuLabels("Open", "Copy link", "Remove from library…", "Select"), vm.songs.state.value.menu!!.entries.map { it.label })
    }

    @Test
    fun offlineSongsWithoutALocalCopyAreGreyedAndNeitherPlayedNorQueuedAndEditsAreRefused() = env { e ->
        e.host.availability = Availability(offline = true, local = LocalItemSet(audio = setOf("i1")))
        val vm = e.vm()
        val songs = vm.songs
        assertEquals(listOf(false, true, true), vm.state.value.rows.map { songs.greyed(it) })
        songs.doubleClick(e.row(vm, "2"))
        runCurrent()
        assertEquals(emptyList(), e.room.requests)
        assertEquals("Two: $NOT_ON_DEVICE", songs.state.value.error)
        songs.doubleClick(e.row(vm, "1"))
        runCurrent()
        assertEquals(listOf("add i1"), e.room.summary(), "a local song can be added")
        songs.toggleSelected("1")
        songs.toggleSelected("3")
        songs.addSelected()
        runCurrent()
        assertEquals(listOf("add i1", "add i1"), e.room.summary())
        assertEquals("1 song added to Lounge.", songs.state.value.notice)
        assertEquals("Three: $NOT_ON_DEVICE", songs.state.value.error)
        // no edits offline
        songs.openMenu(e.row(vm, "2"))
        runCurrent()
        songs.choose(SongMenuEntry.Song(SongAction.REMOVE_FROM_LIBRARY), wide = true) { }
        runCurrent()
        assertEquals(OFFLINE_ACTION, songs.state.value.error)
        assertNull(songs.state.value.confirm)
        assertTrue(e.api.calls.none { it.startsWith("holding") || it.startsWith("remove") })
        val p = e.vm(Route.Playlist("p1"))
        p.songs.chooseFor(e.row(p, "e1"), SongMenuEntry.Song(SongAction.REMOVE_FROM_PLAYLIST), wide = true) { }
        runCurrent()
        assertEquals(OFFLINE_ACTION, p.songs.state.value.error)
        assertEquals(listOf("e1", "e2"), p.state.value.rows.map { it.key }, "nothing removed")
        // Add All alone adds only what is on the device; none there says so
        e.host.availability = Availability(offline = true, local = LocalItemSet())
        p.songs.addAll(shuffle = false)
        assertEquals(SongInteractions.NOT_ON_DEVICE_ALL, p.songs.state.value.error)
        // online again: everything plays
        e.host.availability = Availability.ONLINE
        assertEquals(listOf(false, false, false), vm.state.value.rows.map { songs.greyed(it) })
    }

    @Test
    fun removeFromLibraryAsksFirstNamingThePlaylists() = env { e ->
        e.api.holding = listOf("Road trip", "Focus")
        val vm = e.vm()
        vm.songs.openMenu(e.row(vm, "2"))
        runCurrent()
        vm.songs.choose(SongMenuEntry.Song(SongAction.REMOVE_FROM_LIBRARY), wide = true) { }
        runCurrent()
        assertEquals(SongConfirm("Remove \"Two\" from your library? It is also removed from Road trip, Focus.", "Remove"), vm.songs.state.value.confirm)
        vm.songs.cancelConfirm()
        assertNull(vm.songs.state.value.confirm)
        assertTrue("removeFromLibrary i2" !in e.api.calls)
        vm.songs.openMenu(e.row(vm, "2"))
        runCurrent()
        e.api.holding = emptyList()
        vm.songs.choose(SongMenuEntry.Song(SongAction.REMOVE_FROM_LIBRARY), wide = true) { }
        runCurrent()
        assertEquals("Remove \"Two\" from your library?", vm.songs.state.value.confirm!!.text)
        vm.songs.confirm()
        runCurrent()
        assertTrue("removeFromLibrary i2" in e.api.calls)
        assertEquals(listOf("libraryChanged"), e.host.events)
    }

    @Test
    fun likedSongsUnlikeAndTheFailedRemoval() = env { e ->
        val vm = e.vm(Route.Liked)
        assertEquals(SongPlace.LIKED, vm.songs.place)
        vm.songs.openMenu(e.row(vm, "l1"))
        runCurrent()
        assertTrue(vm.songs.state.value.menu!!.entries.any { it.label == "Remove from Liked Songs" })
        vm.songs.choose(SongMenuEntry.Song(SongAction.UNLIKE), wide = true) { }
        runCurrent()
        assertTrue("unlike i1" in e.api.calls)
        assertEquals(listOf("unliked i1", "libraryChanged"), e.host.events)
        // a failed removal shows the server's message
        e.api.fail = ApiException(404, "not_found", "That entry is gone.")
        val p = e.vm(Route.Playlist("p1"))
        p.songs.openMenu(e.row(p, "e1"))
        runCurrent()
        p.songs.choose(SongMenuEntry.Song(SongAction.REMOVE_FROM_PLAYLIST), wide = true) { }
        runCurrent()
        assertEquals("That entry is gone.", p.songs.state.value.error)
    }

    @Test
    fun addAllInOrderOrShuffledForOwnPlaylistsWithTheLeftOutCount() = env { e ->
        val vm = e.vm(Route.Playlist("p1"))
        assertEquals(true, vm.songs.state.value.addAll)
        e.room.ack = { buildJsonObject {
            put("type", "ack")
            put("entryIds", JsonArray(listOf(JsonPrimitive("n1"), JsonPrimitive("n2"))))
            put("overLimit", 1)
            put("recentlyPlayed", 2)
        } }
        vm.songs.addAll(shuffle = true)
        runCurrent()
        assertEquals(listOf("addPlaylist p1 shuffle=true"), e.room.summary())
        assertEquals("2 songs added to Lounge (3 left out by the room's rules).", vm.songs.state.value.notice)
        assertEquals(false, vm.songs.state.value.addingAll)
        e.room.ack = { buildJsonObject { put("type", "ack"); put("state", "suggested"); put("entryIds", JsonArray(listOf(JsonPrimitive("n3")))) } }
        vm.songs.addAll(shuffle = false)
        runCurrent()
        assertEquals("1 song suggested to Lounge.", vm.songs.state.value.notice)
        // not for another person's playlist, nor an empty one
        e.api.playlist = PlaylistWithEntries("p2", "Empty")
        assertEquals(false, e.vm(Route.Playlist("p2")).songs.state.value.addAll)
    }

    @Test
    fun aNativeMenuIsTheOwnEntriesUntilTheLinksHaveLoadedThenTheWholeMenu() = env { e ->
        e.api.links = mapOf("i1" to listOf(
            ItemLink("l1", "music_video", LinkedItem("mv1", "One (Video)", status = "ready", mediaType = "music_video")),
        ))
        e.host.canImportLinks = true
        val vm = e.vm(Route.Playlist("p1"))
        val songs = vm.songs
        val one = e.row(vm, "e1")
        val two = e.row(vm, "e2")
        assertEquals(false, songs.linksKnown(one))
        assertEquals(menuLabels("Add to Queue", "Open", "Copy link", "Remove from playlist", "Select"), songs.menuFor(two).map { it.label },
            "no Find a music video… before it is known there is no linked video")
        songs.loadLinks(one)
        songs.loadLinks(one)
        songs.loadLinks(two)
        runCurrent()
        assertEquals(1, e.api.calls.count { it == "links i1" }, "loaded once")
        assertEquals(2, songs.state.value.linksLoaded)
        assertEquals(true, songs.linksKnown(one))
        assertEquals(menuLabels("Add to Queue", "Add Music Video to Queue", "Open", "Copy link", "Remove from playlist", "Select"),
            songs.menuFor(one).map { it.label })
        assertTrue(songs.menuFor(two).contains(FindVideo))
        // chosen from the native menu: the linked video is requested, Copy link is the platform's
        songs.chooseFor(one, songs.menuFor(one)[1], wide = true) { e.opened += it }
        runCurrent()
        assertEquals(listOf("add mv1"), e.room.summary())
        assertEquals(SongEffect.Copy("https://tunes.example/items/i2"), songs.chooseFor(two, SongMenuEntry.Song(SongAction.COPY_LINK), wide = true) { })
        songs.chooseFor(two, SongMenuEntry.Song(SongAction.OPEN), wide = true) { e.opened += it }
        assertEquals(listOf<Route>(Route.Item("i2")), e.opened)
        assertNull(songs.state.value.menu)
        // a failed load is an empty list (no linked entries), as for the shared menu
        e.api.links = emptyMap()
        e.host.canImportLinks = false
    }

    @Test
    fun aNativeSelectionReplacesTheSelectionAndKeepsTheListOrderForTheAdds() = env { e ->
        val vm = e.vm()
        val songs = vm.songs
        songs.setSelected(setOf("3", "1"))
        assertEquals(setOf("1", "3"), songs.state.value.selected)
        assertEquals("2 songs selected", songs.state.value.barText)
        songs.setSelected(setOf("3", "2", "nope"))
        assertEquals(setOf("2", "3"), songs.state.value.selected, "rows the list doesn't have are ignored")
        // Shift-click from the anchor (the row the native change added, 2) still works after it
        songs.click(e.row(vm, "1"), Mods(shift = true), onTitle = true, wide = true) { }
        assertEquals(setOf("1", "2"), songs.state.value.selected)
        songs.click(e.row(vm, "3"), Mods(ctrl = true), onTitle = true, wide = true) { }
        songs.addSelected()
        runCurrent()
        assertEquals(listOf("add i1", "add i2", "add i3"), e.room.summary())
        songs.setSelected(emptySet())
        assertNull(songs.state.value.barText)
        // in the Select mode an empty selection keeps the bar
        songs.setSelecting(true)
        songs.setSelected(setOf("2"))
        assertEquals("1 selected", songs.state.value.barText)
        songs.setSelected(emptySet())
        assertEquals("Tap songs to select them", songs.state.value.barText)
        assertEquals(true, songs.state.value.selecting)
    }
}
