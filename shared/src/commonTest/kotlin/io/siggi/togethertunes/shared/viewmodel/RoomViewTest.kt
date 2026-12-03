package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputSettings
import io.siggi.togethertunes.shared.api.model.OutputSwitches
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.RtmpOutputSettings
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.api.model.Switch
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.asStoreBuild
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.RoomOutputsApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The room view's own parts ([RoomViewModel] through the frame) on fake rooms and a fake server: the video area
 * (video with its title line, or the card), the Request Link box by rights with the lookup's stages, what it says
 * after and a refusal, the owner's and moderators' quick output buttons (loaded after drawing, again when the active
 * outputs change; Turn on, Copy link), and the RTMP viewer URL.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RoomViewTest {
    private class FakeApi : FrameApi {
        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = emptyList()
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()
    }

    private class FakeOutputs : RoomOutputsApi {
        val calls = mutableListOf<String>()
        var rows = listOf(
            OutputRow("t1", "ts", enabled = false, serverEnabled = true),
            OutputRow("h1", "hls", enabled = true, active = true, url = "https://tunes.example/live/lounge/index.m3u8"),
        )
        var switches = ServerSwitches(OutputSwitches(mp3 = Switch(false)))
        var refuse: ApiException? = null

        override suspend fun outputs(roomId: String): List<OutputRow> = rows.also { calls += "outputs $roomId" }
        override suspend fun serverSwitches(roomId: String): ServerSwitches = switches.also { calls += "switches $roomId" }
        override suspend fun createOutput(roomId: String, kind: String) {
            refuse?.let { throw it }
            calls += "create $roomId $kind"
        }
        override suspend fun setOutputEnabled(roomId: String, outputId: String, enabled: Boolean) {
            refuse?.let { throw it }
            calls += "enable $roomId $outputId $enabled"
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
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        var moves = 0
        val sent = mutableListOf<JsonObject>()
        var answer: CompletableDeferred<JsonObject>? = null
        var progress: ((String, String) -> Unit)? = null

        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true.also { sent += msg }
        override suspend fun request(msg: JsonObject): JsonObject = request(msg, null)
        override suspend fun request(msg: JsonObject, progress: ((stage: String, text: String) -> Unit)?): JsonObject {
            sent += msg
            this.progress = progress
            return answer?.await() ?: JsonObject(emptyMap())
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun moveSoundHere() {
            moves++
        }
        override fun close() = Unit
    }

    private class Env(test: TestScope) {
        val outputs = FakeOutputs()
        val opened = mutableListOf<FakeRoom>()
        var now = 0.0
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))

        fun vm() = FrameViewModel(
            api = FakeApi(),
            rooms = { ref -> FakeRoom(ref).also { opened += it } },
            scope = scope,
            nav = Navigator(Route.Songs),
            tickMs = 0,
            nowMs = { now },
            outputsApi = outputs,
        )
    }

    private val member = RoomStateYou(role = "member", identified = true, canVote = true, canRequest = true, canYoutube = true)
    private val owner = member.copy(role = "owner", canModerate = true, canSkip = true)

    private fun audio(id: String) = RoomItem(id = id, kind = "audio", title = "Song $id", artist = "Band", coverUrl = "/media/$id/v/1/cover.jpg", audioUrl = "/a.m4a")

    private fun video(id: String) = RoomItem(id = id, kind = "video", title = "Clip $id", artist = "Director", coverUrl = "/media/$id/v/1/cover.jpg", videoUrl = "/v.mp4")

    private fun state(
        you: RoomStateYou = member,
        current: CurrentEntry? = CurrentEntry("c1", item = audio("i1")),
        controlMode: String = "vote",
        outputs: List<OutputView> = emptyList(),
        settings: RoomSettings = RoomSettings(),
        visibility: String = "public",
    ) = RoomState(
        version = 1,
        room = RoomInfo(id = "r1", slug = "lounge", name = "Lounge", controlMode = controlMode, you = you, settings = settings, visibility = visibility),
        timeline = Timeline(TimelineState.PLAYING, current?.entryId),
        current = current,
        outputs = outputs,
    )

    private fun open(env: Env, vm: FrameViewModel, s: RoomState): FakeRoom {
        vm.start()
        vm.navigate(Route.Room("lounge"))
        val room = env.opened.last()
        room.state.value = s
        return room
    }

    @Test
    fun theVideoAreaShowsTheVideoWithItsTitleLineOrTheCard() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val room = open(env, vm, state())
        var rv = assertNotNull(vm.state.value.roomView)
        assertEquals("Lounge", rv.title)
        assertFalse(rv.stage.video, "an audio item: the card")
        assertEquals("https://tunes.example/media/i1/v/1/cover.jpg", rv.stage.cardCoverUrl)
        assertEquals("Song i1", rv.stage.cardTitle)
        assertEquals("Band", rv.stage.cardArtist)
        assertNull(rv.stage.titleLine, "no title line under the card")

        room.state.value = state(current = CurrentEntry("c2", item = video("v1")))
        rv = assertNotNull(vm.state.value.roomView)
        assertTrue(rv.stage.video)
        assertEquals(RoomTitleLine("v1", "Clip v1", "Director"), rv.stage.titleLine)

        // Audio Only (and requests-only mode) show the card for a video too.
        room.audioOnly.value = true
        rv = assertNotNull(vm.state.value.roomView)
        assertFalse(rv.stage.video)
        assertNull(rv.stage.titleLine)
        assertEquals("Clip v1", rv.stage.cardTitle)
        room.audioOnly.value = false
        room.mode.value = RoomMode.REMOTE
        assertFalse(assertNotNull(vm.state.value.roomView).stage.video)

        // Nothing plays: the room's name and "Nothing is playing".
        room.state.value = state(current = null)
        rv = assertNotNull(vm.state.value.roomView)
        assertEquals("Lounge", rv.stage.cardTitle)
        assertEquals("Nothing is playing", rv.stage.cardArtist)
        assertNull(rv.stage.cardCoverUrl)
    }

    @Test
    fun theCardOffersMovePlayerHereWhileAnotherWindowHoldsTheSound() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val room = open(env, vm, state(current = CurrentEntry("c2", item = video("v1"))))
        assertFalse(assertNotNull(vm.state.value.roomView).stage.moveHere)
        // the web (or another device) of the same account takes the sound
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        var rv = assertNotNull(vm.state.value.roomView)
        assertFalse(rv.stage.video, "nothing loads here: the card")
        assertNull(rv.stage.titleLine)
        assertTrue(rv.stage.moveHere)
        assertEquals("Clip v1", rv.stage.cardTitle)
        vm.moveSoundHere()
        assertEquals(1, room.moves)
        // the server's answer: here again, media load
        room.soundHolder.value = SoundHolder.HERE
        room.loadsMedia.value = true
        rv = assertNotNull(vm.state.value.roomView)
        assertTrue(rv.stage.video)
        assertFalse(rv.stage.moveHere)
        // nothing plays: no button
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.state.value = state(current = null)
        assertFalse(assertNotNull(vm.state.value.roomView).stage.moveHere)
    }

    @Test
    fun requestLinkByRightsWithTheLookupsStagesAndWhatItSaysAfter() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val room = open(env, vm, state())
        var link = assertNotNull(vm.state.value.roomView?.requestLink)
        assertEquals("Request", link.buttonLabel)
        assertEquals("Request Link", link.heading)
        assertEquals("A link to a song or video.", link.hint)

        val answer = CompletableDeferred<JsonObject>()
        room.answer = answer
        vm.roomView.requestLink("  https://music.example/watch?v=abc  ")
        assertEquals("queue.add", room.sent.last()["type"]?.jsonPrimitive?.content)
        assertEquals("https://music.example/watch?v=abc", room.sent.last()["youtubeUrl"]?.jsonPrimitive?.content)
        link = assertNotNull(vm.state.value.roomView?.requestLink)
        assertTrue(link.busy)
        assertEquals("Looking up the video… 0 s", link.status)
        // A second press while it is looked up does nothing.
        vm.roomView.requestLink("https://music.example/other")
        assertEquals(1, room.sent.size)
        env.now = 3500.0
        assertNotNull(room.progress)("page", "Reading the video page…")
        assertEquals("Reading the video page… 3 s", vm.state.value.roomView?.requestLink?.status)
        answer.complete(JsonObject(mapOf("type" to JsonPrimitive("ack"), "state" to JsonPrimitive("queued"))))
        link = assertNotNull(vm.state.value.roomView?.requestLink)
        assertFalse(link.busy)
        assertFalse(link.error)
        assertEquals("Added to the queue. New videos play once they have been downloaded.", link.status)
        assertEquals(1, link.sent, "the field empties")

        // Owner mode, not a moderator: the link is a suggestion.
        room.answer = CompletableDeferred(JsonObject(mapOf("state" to JsonPrimitive("suggested"))))
        room.state.value = state(controlMode = "owner")
        assertEquals("Suggest", vm.state.value.roomView?.requestLink?.buttonLabel)
        vm.roomView.requestLink("https://music.example/watch?v=def")
        assertEquals("Sent as a suggestion. New videos play once they have been downloaded.", vm.state.value.roomView?.requestLink?.status)
        assertEquals(2, vm.state.value.roomView?.requestLink?.sent)

        // A refusal shows as an error; the field keeps the link.
        val refused = CompletableDeferred<JsonObject>()
        refused.completeExceptionally(ApiException(403, "forbidden", "Links can't be requested here."))
        room.answer = refused
        vm.roomView.requestLink("https://music.example/watch?v=ghi")
        link = assertNotNull(vm.state.value.roomView?.requestLink)
        assertTrue(link.error)
        assertEquals("Links can't be requested here.", link.status)
        assertEquals(2, link.sent)

        // Without the right, or banned / timed out: no box.
        room.state.value = state(you = member.copy(canYoutube = false))
        assertNull(vm.state.value.roomView?.requestLink)
        room.state.value = state(you = member.copy(restriction = RoomRestriction("timeout", 99)))
        assertNull(vm.state.value.roomView?.requestLink)
        room.state.value = state(you = owner, controlMode = "owner")
        assertEquals("Request", vm.state.value.roomView?.requestLink?.buttonLabel)
    }

    @Test
    fun aStoreBuildHasNoRequestLinkAndSendsNoLink() = runTest {
        asStoreBuild {
            val env = Env(this)
            val vm = env.vm()
            val room = open(env, vm, state(you = owner))
            assertNotNull(vm.state.value.roomView, "the room view shows")
            assertNull(vm.state.value.roomView?.requestLink, "no Request Link, even for the owner")
            val sent = room.sent.size
            vm.roomView.requestLink("https://music.example/watch?v=abc")
            assertEquals(sent, room.sent.size, "nothing is sent")
        }
    }

    @Test
    fun quickOutputButtonsForTheOwnerAndModerators() = runTest {
        val env = Env(this)
        val vm = env.vm()
        val playback = RoomSettings(outputs = OutputSettings(rtmp = RtmpOutputSettings("https://viewer.example/abc")))
        val room = open(env, vm, state(you = member, settings = playback))
        assertTrue(env.outputs.calls.isEmpty(), "a member doesn't load the outputs")
        assertEquals(emptyList(), vm.state.value.roomView?.quickOutputs)
        assertNull(vm.state.value.roomView?.viewerUrl, "RTMP isn't on")

        // The owner: loaded once after drawing.
        room.state.value = state(you = owner, settings = playback, outputs = listOf(OutputView("hls", "ready")))
        assertEquals(listOf("outputs r1", "switches r1"), env.outputs.calls)
        var quick = assertNotNull(vm.state.value.roomView).quickOutputs
        assertEquals(listOf("Turn on .ts", "Copy HLS link"), quick.map { it.label }, "MP3 is off on the server; no RTMP output")
        room.state.value = state(you = owner, settings = playback, outputs = listOf(OutputView("hls", "ready")))
        assertEquals(2, env.outputs.calls.size, "the same outputs: not loaded again")

        // Turn on: the output switches on, then the outputs load again.
        env.outputs.calls.clear()
        vm.roomView.quickOutput(quick[0])
        assertEquals(listOf("enable r1 t1 true", "outputs r1", "switches r1"), env.outputs.calls)

        // Copy link is the platform's; the view says so.
        vm.roomView.copied()
        assertEquals("Copied.", vm.state.value.roomView?.outputsStatus)

        // Another output turned on (elsewhere): the URLs load again; RTMP with a viewer URL for everyone.
        env.outputs.calls.clear()
        env.outputs.rows = env.outputs.rows + OutputRow("r9", "rtmp", enabled = true, active = true)
        room.state.value = state(you = owner, settings = playback, outputs = listOf(OutputView("rtmp", "connected"), OutputView("hls", "ready")))
        assertEquals(listOf("outputs r1", "switches r1"), env.outputs.calls)
        quick = assertNotNull(vm.state.value.roomView).quickOutputs
        assertEquals("Copy stream link", quick.first().label)
        assertEquals("https://viewer.example/abc", quick.first().url)
        assertEquals("https://viewer.example/abc", vm.state.value.roomView?.viewerUrl)

        // A refused Turn on shows why.
        env.outputs.refuse = ApiException(403, "forbidden", "Only the room's owner changes the outputs.")
        vm.roomView.quickOutput(QuickOutput("mp3", QuickOutputAction.TURN_ON, "Turn on MP3"))
        assertEquals("Only the room's owner changes the outputs.", vm.state.value.roomView?.outputsStatus)
        assertTrue(vm.state.value.roomView?.outputsError == true)

        // A moderator: the links only.
        env.outputs.refuse = null
        env.outputs.calls.clear()
        room.state.value = state(you = member.copy(role = "moderator", canModerate = true), settings = playback, outputs = listOf(OutputView("rtmp", "connected"), OutputView("hls", "ready")))
        assertEquals(listOf("outputs r1", "switches r1"), env.outputs.calls, "the rights changed: loaded again")
        assertEquals(listOf("Copy stream link", "Copy HLS link"), vm.state.value.roomView?.quickOutputs?.map { it.label })
        assertNull(vm.state.value.roomView?.outputsStatus)
    }
}
