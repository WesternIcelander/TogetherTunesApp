package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.FrameViewModel
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelPerson
import io.siggi.togethertunes.shared.viewmodel.PanelRow
import io.siggi.togethertunes.shared.viewmodel.PanelState
import io.siggi.togethertunes.shared.viewmodel.PlaybackKey
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuItem
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarPlaylist
import io.siggi.togethertunes.shared.viewmodel.SidebarRoom
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Accessibility (PLAN.md A9): every control of the frame has a label for TalkBack (and the desktop's screen readers),
 * bars holding text grow with the font scale, and the playback keys work wherever nobody inside used the key.
 */
@OptIn(ExperimentalTestApi::class)
class AccessibilityUiTest {
    private fun row(id: String, title: String) = PanelRow("k$id", id, title, "Band", null)

    private val state = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(
            library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null, it.route == Route.Songs) },
            playlists = listOf(SidebarPlaylist("p1", "Road trip", Route.Playlist("p1"))),
            rooms = listOf(SidebarRoom("r1", "Lounge", Route.Room("lounge"), 2, current = true)),
        ),
        panel = PanelState(
            title = "Lounge",
            roomRoute = Route.Room("lounge"),
            canLeave = true,
            nowPlaying = row("i1", "Paper Planes"),
            requests = listOf(row("i2", "Second Song")),
            fromPlaylist = listOf(row("i3", "From the list")),
            earlier = listOf(row("i0", "Before")),
            people = listOf(PanelPerson("user:u2", "Bob", "Requests-only")),
            presence = "1 listening",
            video = true,
        ),
        player = PlayerBarState(
            title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = true, controls = PlayerControls.CONTROLS,
            playing = true, canSeek = true, heart = true, liked = true, volume = 70,
            menu = listOf(PlayerMenuItem(PlayerMenuKind.AUDIO_ONLY, FrameViewModel.AUDIO_ONLY, checked = false)),
        ),
    )

    private val progress = PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20")

    /** The clickable nodes (merged, as a screen reader sees them) that have neither a description nor a text. */
    private fun DesktopComposeUiTest.unlabelled(): List<String> =
        onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
            .also { assertTrue(it.size >= 5, "the controls are found (${it.size})") }
            .filter { !it.labelled() }.map { node ->
            node.config.getOrNull(SemanticsProperties.TestTag) ?: node.unmergedTags().ifEmpty { "node ${node.id} at ${node.boundsInRoot}" }
        }

    private fun SemanticsNode.labelled(): Boolean {
        val c = config
        val desc = c.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.isNotBlank() }
        val text = c.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text.isNotBlank() }
        val edit = c.contains(SemanticsProperties.EditableText)
        return desc || text || edit
    }

    private fun SemanticsNode.unmergedTags(): String =
        children.mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }.joinToString(",")

    @Test
    fun everyControlOfTheWideFrameHasALabel() = runDesktopComposeUiTest(width = 1280, height = 800) {
        setContent {
            TogetherTunesTheme { WideFrame(state, { progress }, Route.Songs, WideFrameTest.Recorder(), video = { m -> Box(m.background(Color.Black)) }) }
        }
        waitForIdle()
        assertEquals(emptyList(), unlabelled(), "controls without a label")
        onNodeWithTag("pb.menu").performClick()
        waitForIdle()
        assertEquals(emptyList(), unlabelled(), "controls without a label, the ⋯ menu open")
    }

    @Test
    fun everyControlOfTheNarrowTabsHasALabel() = runDesktopComposeUiTest(width = 400, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        var navState by mutableStateOf(nav.state.value)
        setContent {
            TogetherTunesTheme { NarrowFrame(state, { progress }, navState, WideFrameTest.Recorder(), video = { m -> Box(m.background(Color.Black)) }) }
        }
        for (tab in MobileTab.entries) {
            nav.selectTab(tab)
            navState = nav.state.value
            waitForIdle()
            assertEquals(emptyList(), unlabelled(), "controls without a label on $tab")
        }
    }

    @Test
    fun barsHoldingTextGrowWithTheFontScale() = runDesktopComposeUiTest(width = 1280, height = 900) {
        var narrow by mutableStateOf(false)
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.selectTab(MobileTab.ROOM)
        setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale = 2f)) {
                TogetherTunesTheme {
                    if (narrow) {
                        NarrowFrame(state, { progress }, nav.state.value, WideFrameTest.Recorder(), video = { m -> Box(m.background(Color.Black)) })
                    } else {
                        WideFrame(state, { progress }, Route.Songs, WideFrameTest.Recorder(), video = { m -> Box(m.background(Color.Black)) })
                    }
                }
            }
        }
        waitForIdle()
        screenshot("a9-font-scale-2-wide.png")
        val header = onNodeWithTag("frame.header").getBoundsInRoot()
        assertEquals(128f, (header.bottom - header.top).value, 0.5f, "the header at twice its height")
        val name = onNodeWithTag("sidebar./songs").getBoundsInRoot()
        assertEquals(80f, (name.bottom - name.top).value, 0.5f, "a sidebar link at twice its height")
        narrow = true
        waitForIdle()
        screenshot("a9-font-scale-2-narrow.png")
        val bar = onNodeWithTag("narrow.topbar").getBoundsInRoot()
        assertEquals(112f, (bar.bottom - bar.top).value, 0.5f, "the top bar at twice its height")
        val title = onNodeWithTag("narrow.title", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(title.top >= bar.top && title.bottom <= bar.bottom, "the title inside the bar: $title in $bar")
    }

    @Test
    fun playbackKeysWorkWhereNobodyInsideUsedTheKey() = runDesktopComposeUiTest(width = 400, height = 300) {
        val keys = mutableListOf<PlaybackKey>()
        var showField by mutableStateOf(true)
        var clicks = 0
        var text by mutableStateOf("")
        setContent {
            TogetherTunesTheme {
                KeyboardRoot({ keys += it; true }, Modifier.testTag("root")) {
                    Column {
                        if (showField) TextField(text, { text = it }, Modifier.testTag("field"))
                        Button(onClick = { clicks++ }, Modifier.testTag("button")) { Text("A button") }
                    }
                }
            }
        }
        waitForIdle()
        // nothing focused yet: the root has the keyboard
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionRight) } }
        onRoot().performKeyInput { withKeyDown(Key.MetaLeft) { pressKey(Key.DirectionLeft) } }
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.DirectionUp) } }
        onRoot().performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.AltLeft) { pressKey(Key.DirectionDown) } } }
        onRoot().performKeyInput { pressKey(Key.DirectionDown) }
        assertEquals(listOf(PlaybackKey.PLAY_PAUSE, PlaybackKey.NEXT, PlaybackKey.PREVIOUS, PlaybackKey.VOLUME_UP, PlaybackKey.MUTE), keys)
        // a space typed into the field stays in the field (the test's key presses type nothing: the window's input method does)
        keys.clear()
        onNodeWithTag("field").performClick()
        onNodeWithTag("field").performTextInput("a")
        onNodeWithTag("field").performKeyPress(typed(Key.Spacebar, ' '))
        waitForIdle()
        assertTrue(keys.isEmpty(), "no playback key while typing: $keys")
        // the focused field goes away: the root takes the keyboard again
        showField = false
        waitForIdle()
        onRoot().performKeyPress(typed(Key.Spacebar, ' '))
        assertEquals(listOf(PlaybackKey.PLAY_PAUSE), keys)
        // a focused button keeps its Space (it presses the button, as everywhere on the desktop)
        onNodeWithTag("button").performClick()
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertEquals(listOf(PlaybackKey.PLAY_PAUSE), keys)
        assertEquals(2, clicks)
    }

    /** A key press as the desktop window sends it: the key and the character it types. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private fun typed(key: Key, c: Char) = androidx.compose.ui.input.key.KeyEvent(key, KeyEventType.KeyDown, c.code)

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
