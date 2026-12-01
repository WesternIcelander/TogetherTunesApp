package io.siggi.togethertunes.ui.rooms

import io.siggi.togethertunes.ui.progressReader
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.GuestSwitches
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomBan
import io.siggi.togethertunes.shared.api.model.RoomMember
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.frame.FrameApi
import io.siggi.togethertunes.shared.frame.ManageRoomApi
import io.siggi.togethertunes.shared.frame.ManagedRoom
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.Frame
import io.siggi.togethertunes.ui.frame.frameActions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.Collections
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Manage Room on the Compose frames with the shared view models on a fake server: the wide screen's tabs (the
 * settings with a greyed-out group and Save, the members' role menu with the ban question, the bans with Unban, the
 * outputs with Copy, the plain-HTTP warning, Rotate URL's question and the RTMP form) and the narrow screen (the room's
 * name as the title, Delete room's question).
 */
@OptIn(ExperimentalTestApi::class)
class ManageRoomUiTest {
    private class FakeClipboard : ClipboardManager {
        var text: String? = null
        override fun getText(): AnnotatedString? = text?.let { AnnotatedString(it) }
        override fun setText(annotatedString: AnnotatedString) {
            text = annotatedString.text
        }
    }

    private class Server : FrameApi, ManageRoomApi {
        val calls: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var members = listOf(
            RoomMember(Actor("user", "u1", "Alice"), "owner", 1_700_000_000_000),
            RoomMember(Actor("user", "u2", "Bob"), "member", 1_700_000_000_000),
        )
        @Volatile var bans = listOf(RoomBan(Actor("guest", "g1", "Guest 7", isGuest = true), "ban", at = 1_700_000_000_000, identifiedBy = "cookie"))

        override suspend fun me(): Me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice")
        override suspend fun playlists(): List<Playlist> = emptyList()
        override suspend fun uncategorizedCount(): Int = 0
        override suspend fun rooms(): List<Room> = emptyList()
        override suspend fun liked(itemId: String): Boolean = false
        override suspend fun setLiked(itemId: String, liked: Boolean) = Unit
        override fun absoluteUrl(path: String): String = "https://tunes.example$path"
        override suspend fun imageHeaders(): Map<String, String> = emptyMap()

        private fun managed(): ManagedRoom {
            val obj = Json.parseToJsonElement(ROOM) as JsonObject
            return ManagedRoom(ApiJson.decodeFromJsonElement(Room.serializer(), obj), obj["settings"] as JsonObject)
        }

        override suspend fun room(ref: String): ManagedRoom = managed()
        override suspend fun serverSwitches(roomId: String): ServerSwitches = ServerSwitches(guests = GuestSwitches(enabled = false))
        override suspend fun update(roomId: String, body: JsonObject): ManagedRoom = managed().also { calls += "update $body" }
        override suspend fun delete(roomId: String) {
            calls += "delete"
        }
        override suspend fun members(roomId: String, cursor: String?, limit: Int): CursorPage<RoomMember> = CursorPage(members)
        override suspend fun setRole(roomId: String, userId: String, role: String): RoomMember {
            calls += "role $userId $role"
            members = members.map { if (it.user.id == userId) it.copy(role = role) else it }
            return members.first { it.user.id == userId }
        }
        override suspend fun addMember(roomId: String, username: String, role: String) = Unit
        override suspend fun removeMember(roomId: String, userId: String) = Unit
        override suspend fun timeOut(roomId: String, userId: String, durationMs: Long) = Unit
        override suspend fun bans(roomId: String, cursor: String?, limit: Int): CursorPage<RoomBan> = CursorPage(bans)
        override suspend fun unban(roomId: String, person: Actor) {
            calls += "unban ${person.id}"
            bans = emptyList()
        }
        override suspend fun outputs(roomId: String): List<OutputRow> = listOf(
            OutputRow("t1", "ts", enabled = true, active = true, url = "https://tunes.example/live/tok.ts", urlKind = "token",
                insecureUrl = "http://tunes.example/live/tok.ts", tokenCleartextAt = 1_800_000_000_000),
        )
        override suspend fun createOutput(roomId: String, body: JsonObject) {
            calls += "create $body"
        }
        override suspend fun updateOutput(roomId: String, outputId: String, body: JsonObject) = Unit
        override suspend fun deleteOutput(roomId: String, outputId: String) = Unit
        override suspend fun rotateOutput(roomId: String, outputId: String) {
            calls += "rotate $outputId"
        }
    }

    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())

    private fun vm(server: Server) = FrameViewModel(
        api = server,
        rooms = { error("no rooms in this test") },
        scope = scope,
        nav = Navigator(Route.RoomManage("lounge")),
        initialUser = FrameUser("u1", "Alice", "alice"),
        tickMs = 0,
        manageApi = server,
    ).also { it.start() }

    private fun DesktopComposeUiTest.show(vm: FrameViewModel, clipboard: FakeClipboard) {
        setContent {
            TogetherTunesTheme {
                CompositionLocalProvider(LocalClipboardManager provides clipboard) {
                    val state by vm.state.collectAsState()
                    val nav by vm.nav.state.collectAsState()
                    Frame(state, vm.progressReader(), nav, frameActions(vm), video = {}, onNarrow = vm::setNarrow, manage = vm.manage)
                }
            }
        }
    }

    @Test
    fun wideTabsSettingsMembersBansAndOutputs() = runDesktopComposeUiTest(width = 1400, height = 1000) {
        val server = Server()
        val vm = vm(server)
        val clipboard = FakeClipboard()
        show(vm, clipboard)
        waitUntil(timeoutMillis = 3000) { count("manage.tabs") > 0 }
        onNodeWithTag("manage.title").assertTextEquals("Lounge")
        onNodeWithTag("manage.role").assertTextEquals("You own this room")
        onNodeWithTag("manage.back").assertTextEquals("Back to the room")
        onNodeWithTag("manage.field.name").assertTextContains("Lounge")
        onNodeWithTag("manage.field.visibility").assertTextContains("Private (invited users only, no guests)")
        onNodeWithTag("manage.setting.libraryRequests").assertIsOn()
        onNodeWithTag("manage.setting.guests.canVote").performScrollTo().assertIsNotEnabled()
        onNodeWithTag("manage.setting.guests.canVote.disabled").assertTextEquals("Guests are disabled by the server admin")
        screenshot("a6-manage-settings.png")

        // Change a switch and a number, then save.
        onNodeWithTag("manage.setting.allowDownvotes").performScrollTo().performClick()
        onNodeWithTag("manage.setting.allowDownvotes").assertIsOn()
        onNodeWithTag("manage.setting.requestsPerActor").performScrollTo().performTextReplacement("5")
        onNodeWithTag("manage.settings.save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("update") } }
        assertEquals("update {\"settings\":{\"requestsPerActor\":5,\"allowDownvotes\":true}}", server.calls.first { it.startsWith("update") })
        onNodeWithTag("manage.settings.saved").assertTextEquals("Saved.")
        onNodeWithTag("manage.delete.button").performScrollTo().assertTextEquals("Delete room")

        // Members: the role menu; banning asks first.
        tab("members")
        waitUntil(timeoutMillis = 3000) { count("manage.member.u2") > 0 }
        onNodeWithTag("manage.member.u1.role").assertTextEquals("Owner")
        assertEquals(0, count("manage.member.u1.roleMenu"), "the owner's own row has no menu")
        onNodeWithTag("manage.member.u2.roleMenu").assertTextEquals("Role: Member")
        onNodeWithTag("manage.member.u2.makeOwner").assertTextEquals("Make owner")
        onNodeWithTag("manage.member.u2.timeOut").assertTextEquals("Time out")
        onNodeWithTag("manage.member.u2.roleMenu").performClick()
        onNodeWithTag("manage.member.u2.roleMenu.banned").performClick()
        onNodeWithTag("manage.question.text").assertTextEquals("Ban Bob from this room?")
        screenshot("a6-manage-members-ban.png")
        onNodeWithTag("manage.question.ok").performClick()
        waitUntil(timeoutMillis = 3000) { "role u2 banned" in server.calls }
        waitUntil(timeoutMillis = 3000) { text("manage.member.u2.role") == "Banned" }
        onNodeWithTag("manage.member.u2.remove").assertTextEquals("Lift ban")
        onNodeWithTag("manage.add.username").assertExists()

        // Bans: Unban.
        tab("bans")
        waitUntil(timeoutMillis = 3000) { count("manage.ban.guest:g1") > 0 }
        onNodeWithTag("manage.ban.guest:g1.identifiedBy").assertTextEquals("Browser cookie")
        onNodeWithTag("manage.ban.guest:g1.unban").performClick()
        waitUntil(timeoutMillis = 3000) { count("manage.bans.empty") > 0 }
        onNodeWithTag("manage.bans.empty").assertTextEquals("Nobody is banned or timed out in this room.")

        // Outputs: the URL with Copy, the plain-HTTP URL and warning, Rotate URL's question, the RTMP form.
        tab("outputs")
        waitUntil(timeoutMillis = 3000) { count("manage.output.ts") > 0 }
        onNodeWithTag("manage.output.ts.state").assertTextEquals("On")
        onNodeWithTag("manage.copy.ts.url").assertTextContains("https://tunes.example/live/tok.ts")
        onNodeWithTag("manage.copy.ts.url.copy").performScrollTo().performClick()
        assertEquals("https://tunes.example/live/tok.ts", clipboard.text)
        onNodeWithTag("manage.copy.ts.url.copied").assertTextEquals("Copied.")
        assertEquals(0, count("manage.copy.ts.url.share"), "no share sheet on the desktop")
        onNodeWithTag("manage.copy.ts.insecure").assertTextContains("http://tunes.example/live/tok.ts")
        assertTrue(text("manage.output.ts.cleartext").startsWith("This URL has been used over unencrypted HTTP"))
        screenshot("a6-manage-outputs-urls.png")
        onNodeWithTag("manage.output.ts.rotate").performScrollTo().performClick()
        onNodeWithTag("manage.question.ok").assertTextEquals("Make new URL").performClick()
        waitUntil(timeoutMillis = 3000) { "rotate t1" in server.calls }
        onNodeWithTag("manage.output.rtmp.setUp").performScrollTo().performClick()
        onNodeWithTag("manage.rtmpForm.url").performTextReplacement("https://nope")
        onNodeWithTag("manage.rtmpForm.save").performClick()
        onNodeWithTag("manage.rtmpForm.error").assertTextEquals("Enter an rtmp:// or rtmps:// URL.")
        onNodeWithTag("manage.rtmpForm.url").performTextReplacement("rtmp://ingest.example/live")
        onNodeWithTag("manage.rtmpForm.save").performClick()
        waitUntil(timeoutMillis = 3000) { server.calls.any { it.startsWith("create") } }
        assertEquals("create {\"kind\":\"rtmp\",\"rtmpUrl\":\"rtmp://ingest.example/live\"}", server.calls.first { it.startsWith("create") })
        onNodeWithTag("manage.outputs").performScrollToNode(hasTestTag("manage.group.overlay"))
        screenshot("a6-manage-outputs.png")
        assertEquals(0, count("frame.panel"), "no room open: no right panel")
    }

    @Test
    fun narrowTheRoomsNameAsTitleAndDeleteAsks() = runDesktopComposeUiTest(width = 420, height = 900) {
        val server = Server()
        val vm = vm(server)
        show(vm, FakeClipboard())
        waitUntil(timeoutMillis = 3000) { count("manage.tabs") > 0 }
        onNodeWithTag("narrow.largeTitle").assertTextEquals("Lounge")
        assertEquals(0, count("manage.title"))
        screenshot("a6-manage-narrow.png")
        onNodeWithTag("narrow.list").performScrollToNode(hasTestTag("manage.delete.button"))
        onNodeWithTag("manage.delete.button").performClick()
        onNodeWithTag("manage.question.text").assertTextEquals("Delete the room \"Lounge\"? Its queue, members and history are deleted too.")
        onNodeWithTag("manage.question.ok").performClick()
        waitUntil(timeoutMillis = 3000) { "delete" in server.calls }
        waitUntil(timeoutMillis = 3000) { vm.nav.state.value.route == Route.Songs }
    }

    /** A tab: the tab row scrolled into view first (it is at the top of the page). */
    private fun DesktopComposeUiTest.tab(name: String) {
        onNodeWithTag("manage.tabs").performScrollTo()
        onNodeWithTag("manage.tab.$name").performClick()
    }

    private fun DesktopComposeUiTest.count(tag: String): Int = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().size

    private fun DesktopComposeUiTest.text(tag: String): String =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()
            ?.config?.let { c -> if (androidx.compose.ui.semantics.SemanticsProperties.Text in c) c[androidx.compose.ui.semantics.SemanticsProperties.Text] else null }
            ?.joinToString("") { it.text }.orEmpty()

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }

    companion object {
        const val ROOM = """{"id":"r1","slug":"lounge","name":"Lounge","owner":{"kind":"user","id":"u1","name":"Alice"},"visibility":"private",""" +
            """"controlMode":"vote","createdAt":1,"you":{"role":"owner","canEdit":true,"canDelete":true,"canModerate":true},""" +
            """"settings":{"libraryRequests":true,"uploadRequests":true,"requestsPerActor":3,"allowDownvotes":false,"voteSkipThreshold":0.5,""" +
            """"noRepeatWindow":10,"transitionCard":false,"gapMs":0,"audioOnly":false,"requestsOnly":false,""" +
            """"guests":{"canVote":true,"canRequestLibrary":true,"canUpload":false,"canYoutube":false},""" +
            """"overlay":{"mode":"off","corner":"br","heightPct":22,"margin":3},""" +
            """"outputs":{"rtmp":{"playbackUrl":""},"autoOff":true,"autoOffMinutes":10,"ts":{"join":"next"}},""" +
            """"autoplay":{"stopAfterMinutes":120,"pullListenersCount":false},"estimatedDelayMs":{"rtmp":5000,"ts":2000,"hls":8000,"mp3":3000}}}"""
    }
}
