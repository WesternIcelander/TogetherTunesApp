package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputSettings
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Presence
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.RtmpOutputSettings
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.RoomOutputsApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The room view on the shared frame with a fake room and fake outputs: the right panel hidden and the video area
 * (card or video, the title line, vote to skip under it), the Request Link box, the quick output buttons and the
 * viewer URL, the people and Earlier; one, two or three columns by width, the video in place on tall windows and
 * scrolling away on short ones; narrow This Room with the video at the top and everything scrolling under it.
 */
@OptIn(ExperimentalTestApi::class)
class RoomViewUiTest {
    private val me = Actor("user", "u1", "Alice")
    private val bob = Actor("user", "u2", "Bob")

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

    private class FakeOutputs : RoomOutputsApi {
        val calls = mutableListOf<String>()
        override suspend fun outputs(roomId: String): List<OutputRow> = listOf(
            OutputRow("r1", "rtmp", enabled = true, active = true),
            OutputRow("t1", "ts", enabled = false),
            OutputRow("h1", "hls", enabled = true, active = true, url = "https://tunes.example/live/lounge/index.m3u8"),
        ).also { calls += "outputs" }
        override suspend fun serverSwitches(roomId: String): ServerSwitches = ServerSwitches().also { calls += "switches" }
        override suspend fun createOutput(roomId: String, kind: String) {
            calls += "create $kind"
        }
        override suspend fun setOutputEnabled(roomId: String, outputId: String, enabled: Boolean) {
            calls += "enable $outputId $enabled"
        }
    }

    private class FakeClipboard : ClipboardManager {
        var text: String? = null
        override fun getText(): AnnotatedString? = text?.let { AnnotatedString(it) }
        override fun setText(annotatedString: AnnotatedString) {
            text = annotatedString.text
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
        override val soundHolder = MutableStateFlow(SoundHolder.HERE)
        var moves = 0
        val sent = mutableListOf<JsonObject>()
        override fun serverNow(): Double = 0.0
        override suspend fun send(msg: JsonObject): Boolean = true.also { sent += msg }
        override suspend fun request(msg: JsonObject): JsonObject {
            sent += msg
            return JsonObject(mapOf("state" to JsonPrimitive("queued")))
        }
        override fun setAudioOnly(on: Boolean) = Unit
        override fun setRequestsOnly(on: Boolean) = Unit
        override fun setVolume(gain: Double, muted: Boolean) = Unit
        override fun onForeground() = Unit
        override fun moveSoundHere() {
            moves++
            soundHolder.value = SoundHolder.HERE
            loadsMedia.value = true
        }
        override fun close() = Unit
        fun types() = sent.map { it["type"]!!.jsonPrimitive.content }
    }

    private val owner = RoomStateYou(role = "owner", identified = true, canVote = true, canRequest = true, canRequestLibrary = true,
        canYoutube = true, canSkip = true, canModerate = true)

    private fun audio(id: String) = RoomItem(id = id, kind = "audio", title = "Song $id", artist = "Band", mediaType = "song", audioUrl = "/a.m4a")

    private fun video(id: String) = RoomItem(id = id, kind = "video", title = "Clip $id", artist = "Director", mediaType = "music_video", videoUrl = "/v.mp4")

    private fun state(current: RoomItem = audio("now"), controlMode: String = "owner") = RoomState(
        version = 1,
        room = RoomInfo(
            id = "r1", slug = "lounge", name = "Lounge", controlMode = controlMode, visibility = "public", you = owner,
            settings = RoomSettings(outputs = OutputSettings(rtmp = RtmpOutputSettings("https://viewer.example/abc"))),
        ),
        timeline = Timeline("playing", "c1"),
        current = CurrentEntry("c1", item = current),
        queue = (1..6).map { WaitingEntry("e$it", item = audio("i$it")) } + WaitingEntry("a1", item = audio("p1"), section = "autoplay"),
        history = (1..6).map { RoomHistoryEntry("h$it", "played", audio("old$it")) },
        skipVotes = if (controlMode == "vote") SkipVotes("c1", 1, 3) else null,
        presence = Presence(listening = 2, people = listOf(PresentPerson(me), PresentPerson(bob))),
        outputs = listOf(OutputView("rtmp", "connected"), OutputView("hls", "ready")),
    )

    private class Env(uploads: io.siggi.togethertunes.shared.viewmodel.UploadsApi? = null) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val outputs = FakeOutputs()
        val clipboard = FakeClipboard()
        val rooms = mutableListOf<FakeRoom>()
        val vm = FrameViewModel(
            api = FakeApi(),
            rooms = { ref -> FakeRoom(ref).also { rooms += it } },
            scope = scope,
            nav = Navigator(Route.Songs),
            tickMs = 0,
            outputsApi = outputs,
            uploadsApi = uploads,
        )
    }

    private fun open(env: Env, s: RoomState): FakeRoom {
        env.vm.start()
        env.vm.navigate(Route.Room("lounge"))
        val r = env.rooms.last()
        r.actor.value = me
        r.state.value = s
        return r
    }

    private fun DesktopComposeUiTest.wide(env: Env, picker: io.siggi.togethertunes.ui.library.FilePicker? = null) {
        val actions = frameActions(env.vm)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            CompositionLocalProvider(LocalClipboardManager provides env.clipboard, io.siggi.togethertunes.ui.library.LocalFilePicker provides picker) {
                TogetherTunesTheme {
                    WideFrame(st, { PlayerProgress() }, nav.route, actions, video = { m -> Box(m.fillMaxSize().testTag("player.picture")) })
                }
            }
        }
    }

    @Test
    fun uploadFilesRequestsThemInTheRoom() = runDesktopComposeUiTest(width = 1600, height = 1000) {
        val uploads = io.siggi.togethertunes.ui.library.FakeUploads()
        val env = Env(uploads)
        val s = state()
        val room = open(env, s.copy(room = s.room.copy(you = owner.copy(canUpload = true))))
        val picker = io.siggi.togethertunes.ui.library.FakePicker(
            listOf(io.siggi.togethertunes.ui.library.audioFile("song.mp3"), io.siggi.togethertunes.ui.library.videoFile("clip.mp4")),
        )
        wide(env, picker)
        onNodeWithTag("rv.upload").assertTextEquals("Upload files")
        onNodeWithTag("rv.upload").performClick()
        waitUntil(timeoutMillis = 5000) { room.types().count { it == "queue.add" } == 2 }
        assertEquals(listOf("u0", "u1"), room.sent.filter { it["type"]!!.jsonPrimitive.content == "queue.add" }.map { it["uploadId"]!!.jsonPrimitive.content })
        assertEquals("r1", uploads.starts["song.mp3"]!!["roomId"]!!.jsonPrimitive.content)
        // no type question for requests
        assertEquals(0, count("uploadType.dialog"))
        waitUntil(timeoutMillis = 3000) { count("uploads.summary") > 0 }
        onNodeWithTag("uploads.title", useUnmergedTree = true).assertTextEquals("Uploading requests")
        onNodeWithTag("uploads.summary", useUnmergedTree = true).assertTextEquals("2 files requested.")
        screenshot("a7-upload-room-requests.png")
        // Without the room's right: no button.
        room.state.value = s
        waitForIdle()
        assertEquals(0, count("rv.upload"))
    }

    @Test
    fun threeColumnsOnAWideTallWindow() = runDesktopComposeUiTest(width = 1600, height = 1000) {
        val env = Env()
        val room = open(env, state())
        wide(env)
        onNodeWithTag("rv.columns.3.fixed").assertIsDisplayed()
        // The right panel is hidden in the room view; the video area shows the card for an audio item.
        assertEquals(0, count("frame.panel"))
        onNodeWithTag("middle.title").assertTextEquals("Lounge")
        onNodeWithTag("rv.card").assertIsDisplayed()
        onNodeWithTag("rv.card.title", useUnmergedTree = true).assertTextEquals("Song now")
        assertEquals(0, count("rv.titleLine"))
        // Video | request parts above the queue | the people and Earlier.
        val stage = bounds("rv.stage")
        val request = bounds("rv.request")
        val queue = bounds("rv.queue")
        val people = bounds("rv.people")
        assertTrue(stage.right <= request.left && request.right <= people.left, "three columns side by side")
        assertTrue(request.bottom <= queue.top + 1, "the request parts above the queue")
        assertTrue(bounds("rv.earlier").top >= people.bottom - 1, "Earlier under the people")
        onNodeWithTag("panel.manage").assertIsDisplayed()

        // Request Link.
        onNodeWithTag("rv.requestLink.hint", useUnmergedTree = true).assertTextEquals("A link to a song or video.")
        onNodeWithTag("rv.requestLink.field").performTextInput("https://music.example/watch?v=abc")
        onNodeWithTag("rv.requestLink.send").performClick()
        waitUntil(timeoutMillis = 3000) { room.types().contains("queue.add") }
        assertEquals("https://music.example/watch?v=abc", room.sent.last()["youtubeUrl"]!!.jsonPrimitive.content)
        onNodeWithText("Added to the queue. New videos play once they have been downloaded.").assertIsDisplayed()
        assertEquals("", onNodeWithTag("rv.requestLink.field").fetchSemanticsNode().config[SemanticsProperties.EditableText].text, "the field empties")

        // The quick output buttons (the owner): Copy stream link (the viewer URL), Turn on .ts, Copy HLS link.
        waitUntil(timeoutMillis = 3000) { env.outputs.calls.contains("switches") }
        onNodeWithTag("rv.output.rtmp").assertTextEquals("Copy stream link")
        onNodeWithTag("rv.output.hls").performClick()
        assertEquals("https://tunes.example/live/lounge/index.m3u8", env.clipboard.text)
        onNodeWithTag("rv.outputs.status").assertTextEquals("Copied.")
        onNodeWithTag("rv.output.ts").performClick()
        waitUntil(timeoutMillis = 3000) { env.outputs.calls.contains("enable t1 true") }
        // The viewer URL for everyone while RTMP is on.
        onNodeWithTag("rv.viewer").assertIsDisplayed()
        onNodeWithTag("rv.viewer.copy").performClick()
        assertEquals("https://viewer.example/abc", env.clipboard.text)
        screenshot("room-view-three-columns.png")

        // The video stays in place while the columns beside it scroll.
        val top = bounds("rv.stage").top
        onNodeWithTag("rv.scroll").performScrollToNode(hasTestTag("entry.h:h6"))
        waitForIdle()
        assertEquals(top, bounds("rv.stage").top)

        // A playlist in the sidebar leaves the room view: the right panel is back.
        env.vm.navigate(Route.Songs)
        waitForIdle()
        onNodeWithTag("frame.panel").assertIsDisplayed()
        assertEquals(0, count("rv"))
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun twoColumnsWithAVideoOnAShortWindowScrollAsOnePage() = runDesktopComposeUiTest(width = 1200, height = 800) {
        val env = Env()
        val room = open(env, state(current = video("v1"), controlMode = "vote"))
        wide(env)
        onNodeWithTag("rv.columns.2").assertIsDisplayed()
        // A video: the player's picture, the title line and vote to skip under it.
        onNodeWithTag("player.picture").assertIsDisplayed()
        onNodeWithTag("rv.titleLine").assertIsDisplayed()
        assertEquals(0, count("rv.card"))
        val stage = bounds("rv.stage")
        assertTrue(bounds("panel.voteSkip").top >= stage.top && bounds("panel.voteSkip").bottom <= stage.bottom + 1, "vote to skip under the video")
        onNodeWithTag("panel.voteSkip").performClick()
        assertEquals(listOf("voteSkip"), room.types())
        // The queue under the video with the request parts beside it; the people beside both.
        val queue = bounds("rv.queue")
        val request = bounds("rv.request")
        assertTrue(queue.top >= stage.bottom - 1 && request.left >= queue.right, "queue under the video, Request Link beside it")
        assertTrue(bounds("rv.people").left >= stage.right, "the people column beside")
        screenshot("room-view-two-columns.png")
        // Short window: the whole view scrolls, the video with it.
        val top = stage.top
        onNodeWithTag("rv.scroll").performScrollToNode(hasTestTag("entry.q:a1"))
        waitForIdle()
        assertTrue(bounds("rv.stage").top < top, "the video scrolled away")
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun oneColumnKeepsTheVideoOnATallWindow() = runDesktopComposeUiTest(width = 900, height = 1000) {
        val env = Env()
        open(env, state())
        wide(env)
        onNodeWithTag("rv.columns.1.fixed").assertIsDisplayed()
        val stage = bounds("rv.stage")
        assertTrue(bounds("rv.queue").top >= stage.bottom - 1)
        val top = stage.top
        onNodeWithTag("rv.scroll").performScrollToNode(hasTestTag("entry.h:h6"))
        waitForIdle()
        assertEquals(top, bounds("rv.stage").top, "everything scrolls under the video")
        assertTrue(bounds("rv.earlier").top < bounds("rv.queue").bottom + 2000)
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun narrowThisRoomScrollsUnderTheVideo() = runDesktopComposeUiTest(width = 420, height = 900) {
        val env = Env()
        val room = open(env, state(current = video("v1"), controlMode = "vote"))
        env.vm.navigate(Route.Songs)
        env.vm.setNarrow(true)
        env.vm.selectTab(MobileTab.ROOM)
        val actions = frameActions(env.vm)
        setContent {
            val st by env.vm.state.collectAsState()
            val nav by env.vm.nav.state.collectAsState()
            CompositionLocalProvider(LocalClipboardManager provides env.clipboard) {
                TogetherTunesTheme { NarrowFrame(st, { PlayerProgress() }, nav, actions, video = { m -> Box(m.fillMaxSize().testTag("player.picture")) }) }
            }
        }
        onNodeWithTag("player.picture").assertIsDisplayed()
        onNodeWithTag("rv.titleLine").assertIsDisplayed()
        val stage = bounds("rv.stage")
        assertTrue(bounds("narrow.list").top >= stage.bottom - 1, "the list under the video")
        // The request parts first, then the queue (vote to skip is under the video, not in the list), people, Earlier.
        onNodeWithTag("narrow.list").performScrollToNode(hasTestTag("rv.requestLink"))
        onNodeWithTag("rv.requestLink.field").performTextInput("https://music.example/watch?v=xyz")
        onNodeWithTag("rv.requestLink.send").performClick()
        waitUntil(timeoutMillis = 3000) { room.types().contains("queue.add") }
        assertEquals(1, count("panel.voteSkip"))
        onNodeWithTag("narrow.list").performScrollToNode(hasTestTag("entry.h:h6"))
        waitForIdle()
        assertEquals(stage.top, bounds("rv.stage").top, "the video stays at the top")
        screenshot("narrow-room-view.png")
        env.vm.close()
        env.scope.cancel()
    }

    @Test
    fun movePlayerHereOverTheCardWhileAnotherWindowHasTheSound() = runDesktopComposeUiTest(width = 1600, height = 1000) {
        val env = Env()
        val room = open(env, state(current = video("v1")))
        wide(env)
        onNodeWithTag("rv.video").assertIsDisplayed()
        assertEquals(0, count("rv.moveHere"))
        // The web (or another device) of the same account takes the sound: the card with Move player here.
        room.soundHolder.value = SoundHolder.ELSEWHERE
        room.loadsMedia.value = false
        waitForIdle()
        assertEquals(0, count("rv.video"))
        onNodeWithTag("rv.card").assertIsDisplayed()
        onNodeWithTag("rv.moveHere").assertIsDisplayed().assertTextEquals("Move player here")
        val button = bounds("rv.moveHere")
        val stage = bounds("rv.card")
        assertTrue(button.center.x in stage.left..stage.right && button.center.y in stage.top..stage.bottom, "over the card")
        screenshot("a6-move-player-here.png")
        // The Now Playing View shows it over its card too.
        env.vm.navigate(Route.NowPlaying("lounge"))
        waitForIdle()
        onNodeWithTag("now.card").assertIsDisplayed()
        onNodeWithTag("now.moveHere").assertIsDisplayed()
        screenshot("a6-move-player-here-now.png")
        onNodeWithTag("now.moveHere").performClick()
        assertEquals(1, room.moves)
        waitForIdle()
        assertEquals(0, count("now.moveHere"))
        onNodeWithTag("now.video").assertIsDisplayed()
        // Back on the room view: the video again, no button.
        env.vm.navigate(Route.Room("lounge"))
        waitForIdle()
        onNodeWithTag("rv.video").assertIsDisplayed()
        assertEquals(0, count("rv.moveHere"))
    }

    private fun DesktopComposeUiTest.bounds(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun DesktopComposeUiTest.count(tag: String) =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
