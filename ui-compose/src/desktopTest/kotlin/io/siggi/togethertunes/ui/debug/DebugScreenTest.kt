package io.siggi.togethertunes.ui.debug

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.graphics.toAwtImage
import java.io.File
import javax.imageio.ImageIO
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.Modifier
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.siggi.togethertunes.shared.viewmodel.DebugRoom
import io.siggi.togethertunes.shared.viewmodel.DebugScreen
import io.siggi.togethertunes.shared.viewmodel.DebugServer
import io.siggi.togethertunes.shared.viewmodel.DebugViewModel
import io.siggi.togethertunes.shared.viewmodel.SignInChoices
import io.siggi.togethertunes.shared.viewmodel.SignInMethod
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class DebugScreenTest {
    private class Recorder : DebugActions {
        val calls = mutableListOf<String>()
        override fun addServer(input: String) { calls += "add $input" }
        override fun openServer(serverId: String) { calls += "open $serverId" }
        override fun removeServer(serverId: String) { calls += "remove $serverId" }
        override fun back() { calls += "back" }
        override fun signIn(method: SignInMethod) { calls += "signIn $method" }
        override fun cancelCode() { calls += "cancelCode" }
        override fun refreshRooms() { calls += "refresh" }
        override fun signOut() { calls += "signOut" }
        override fun join(room: DebugRoom) { calls += "join ${room.slug}" }
        override fun play() { calls += "play" }
        override fun pause() { calls += "pause" }
        override fun next() { calls += "next" }
        override fun moveSoundHere() { calls += "moveHere" }
        override fun setAudioOnly(on: Boolean) { calls += "audioOnly $on" }
        override fun leave() { calls += "leave" }
    }

    private val server = DebugServer("s1", "tunes.example", "https://tunes.example", "Alice", signedIn = true)

    private fun listening(canControl: Boolean, playing: Boolean, soundElsewhere: Boolean = false) = DebugScreen.Listening(
        server = server, roomName = "Test Room", connected = true, title = "Song – Band",
        timelineState = if (playing) "playing" else "paused", canControl = canControl, soundElsewhere = soundElsewhere,
        audioOnly = false, audioOnlyToggle = true, debugLines = listOf("Connected · listen · sound here", "Drift +1.2 ms"),
    )

    @Test
    fun serversSignInAndRooms() = runComposeUiTest {
        val r = Recorder()
        var state by mutableStateOf<DebugScreen>(DebugScreen.Servers(listOf(server.copy(signedIn = false, account = null))))
        setContent { TogetherTunesTheme { DebugScreenContent(state, r, video = {}) } }

        onNodeWithText(DebugViewModel.NOT_SIGNED_IN).assertIsDisplayed()
        screenshot("debug-servers.png")
        onNodeWithTag("debug.address").performTextInput("localhost:8080")
        onNodeWithTag("debug.add").performClick()
        onNodeWithTag("debug.server").performClick()
        onNodeWithText(DebugViewModel.REMOVE).performClick()

        state = DebugScreen.SignIn(server, SignInChoices(leadWithCode = false), error = "Signing in was cancelled.")
        waitForIdle()
        onNodeWithTag("debug.error").assertIsDisplayed()
        onNodeWithTag("signIn.primary").performClick()
        onNodeWithTag("signIn.secondary").performClick()
        onNodeWithTag("debug.back").performClick()

        state = DebugScreen.Rooms(server, listOf(DebugRoom("r1", "testroom", "Test Room", "public · 2 listening"), DebugRoom("r2", "quiet", "Quiet", "unlisted")))
        waitForIdle()
        onNodeWithText("testroom · public · 2 listening").assertIsDisplayed()
        screenshot("debug-rooms.png")
        onAllNodesWithTag("debug.room")[1].performClick()
        onNodeWithText(DebugViewModel.REFRESH).performClick()
        onNodeWithText(DebugViewModel.SIGN_OUT).performClick()

        assertEquals(
            listOf("add localhost:8080", "open s1", "remove s1", "signIn BROWSER", "signIn CODE", "back", "join quiet", "refresh", "signOut"),
            r.calls,
        )
    }

    @Test
    fun listeningShowsTheOverlayAndTheControlsWhereAllowed() = runComposeUiTest {
        val r = Recorder()
        var state by mutableStateOf<DebugScreen>(listening(canControl = true, playing = true))
        setContent { TogetherTunesTheme { DebugScreenContent(state, r, video = { m -> Box(m.testTag("video")) }) } }

        onNodeWithTag("video").assertIsDisplayed()
        onNodeWithText("Drift +1.2 ms").assertIsDisplayed()
        onNodeWithText("Song – Band").assertIsDisplayed()
        screenshot("debug-listening.png")
        onNodeWithTag("debug.pause").performClick()
        onNodeWithTag("debug.next").performClick()
        onNodeWithTag("debug.audioOnly").performClick()
        assertEquals(0, onAllNodesWithTag("debug.play").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("debug.moveHere").fetchSemanticsNodes().size)

        state = listening(canControl = true, playing = false, soundElsewhere = true)
        waitForIdle()
        onNodeWithTag("debug.play").performClick()
        onNodeWithTag("debug.moveHere").performClick()

        state = listening(canControl = false, playing = true)
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("debug.pause").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("debug.next").fetchSemanticsNodes().size)
        onNodeWithTag("debug.back").performClick()

        assertEquals(listOf("pause", "next", "audioOnly true", "play", "moveHere", "leave"), r.calls)
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun androidx.compose.ui.test.ComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(dir, name))
    }
}
