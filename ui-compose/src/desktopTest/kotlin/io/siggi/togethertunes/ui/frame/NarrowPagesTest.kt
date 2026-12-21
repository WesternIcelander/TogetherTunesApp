package io.siggi.togethertunes.ui.frame

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.NavEntry
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The narrow layout's screen changes (NarrowPages): a push slides the new screen in from the right while the old one
 * goes left, going back the reverse, a tab switch and a new search query just show; the mini player and the bottom
 * tabs stay put; the back gesture's progress shows the screen below, letting go goes back, cancelling returns.
 */
@OptIn(ExperimentalTestApi::class)
class NarrowPagesTest {
    private val sidebar = SidebarState(library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null) })

    private val player = PlayerBarState(
        title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", hasRoom = false, controls = PlayerControls.CONTROLS,
        playing = true, canSeek = true, heart = true, liked = false, volume = 70,
    )

    private val state = FrameState(user = FrameUser("u1", "Alice", "alice"), accountMenu = accountMenu(null), sidebar = sidebar, panel = null, player = player)

    private val progress = PlayerProgress(72_000.0, 200_000.0, "1:12", "3:20")

    /** The frame's navigation through the real Navigator (the recorder for the rest). */
    private class NavActions(val nav: Navigator, val r: WideFrameTest.Recorder, val changed: () -> Unit) : FrameActions by r {
        override fun navigate(route: Route) { nav.navigate(route); changed() }
        override fun up() { nav.up(); changed() }
        override fun selectTab(tab: MobileTab) { nav.selectTab(tab); changed() }
        override fun narrowBack() { r.calls += "narrowBack"; nav.back(narrow = true); changed() }
    }

    /** A back gesture driven by the test: [start] runs the frame's handler with a progress the test sends. */
    private class FakeGesture : BackGesture {
        var enabled = false
        private var onBack: (suspend (Flow<Float>) -> Unit)? = null
        private var scope: CoroutineScope? = null

        @Composable
        override fun Handler(enabled: Boolean, onBack: suspend (progress: Flow<Float>) -> Unit) {
            this.enabled = enabled
            this.onBack = onBack
            scope = rememberCoroutineScope()
        }

        fun start(): Channel<Float> {
            val progress = Channel<Float>(Channel.UNLIMITED)
            val handler = onBack!!
            scope!!.launch {
                try {
                    handler(progress.consumeAsFlow())
                } catch (_: CancellationException) {
                }
            }
            return progress
        }
    }

    private fun DesktopComposeUiTest.bounds(tag: String): List<DpRect> =
        onAllNodesWithTag(tag).fetchSemanticsNodes().indices.map { onAllNodesWithTag(tag)[it].getBoundsInRoot() }

    private fun SemanticsNodeInteraction.left() = getBoundsInRoot().left

    private fun DesktopComposeUiTest.setUp(nav: Navigator, gesture: BackGesture? = null): NavActions {
        var navState by mutableStateOf(nav.state.value)
        val actions = NavActions(nav, WideFrameTest.Recorder()) { navState = nav.state.value }
        setContent {
            CompositionLocalProvider(LocalBackGesture provides gesture) {
                TogetherTunesTheme {
                    NarrowFrame(state, { progress }, navState, actions, video = { m -> Box(m.background(Color.Black).testTag("video")) })
                }
            }
        }
        waitForIdle()
        return actions
    }

    @Test
    fun aPushSlidesInFromTheRightAndBackTheReverseWhileTheBottomStaysPut() = runDesktopComposeUiTest(width = 400, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.up()
        val actions = setUp(nav)
        assertEquals(1, bounds("narrow.topbar").size)
        val mini = onNodeWithTag("mini.player").getBoundsInRoot()
        val tabs = onNodeWithTag("narrow.tabs").getBoundsInRoot()

        // A row pushes: halfway, both screens; the new one right of its place, the old one left of it.
        mainClock.autoAdvance = false
        onNodeWithTag("narrow.lib./liked").performClick()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(PAGE_MS / 2L)
        val bars = bounds("narrow.topbar")
        assertEquals(2, bars.size, "both screens show during the change")
        // (Bounds are clipped to the window: the old screen's right edge shows it moved left.)
        assertTrue(bars.any { it.left > 0.dp } && bars.any { it.right < 400.dp }, "the new screen comes from the right, the old goes left: $bars")
        // The deeper screen (All My Songs' Liked, with the back button) is the one right of its place.
        assertTrue(onNodeWithTag("narrow.back").getBoundsInRoot().left > 8.dp, "the new screen is right of its place")
        assertEquals(mini, onNodeWithTag("mini.player").getBoundsInRoot(), "the mini player stays put")
        screenshot("narrow-push-halfway.png")
        assertEquals(tabs, onNodeWithTag("narrow.tabs").getBoundsInRoot(), "the tabs stay put")
        mainClock.advanceTimeBy(PAGE_MS.toLong())
        waitForIdle()
        assertEquals(1, bounds("narrow.topbar").size)
        assertEquals(0.dp, onNodeWithTag("narrow.topbar").left())
        assertEquals(NavEntry.Screen(Route.Liked), nav.state.value.top)

        // The back button: the reverse (the Library pane comes from the left).
        onNodeWithTag("narrow.back").performClick()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(PAGE_MS / 2L)
        val back = bounds("narrow.topbar")
        assertEquals(2, back.size)
        assertTrue(back.any { it.right < 400.dp } && back.any { it.left > 0.dp }, "$back")
        assertTrue(onNodeWithTag("narrow.back").getBoundsInRoot().left > 8.dp, "the screen going away goes right")
        mainClock.advanceTimeBy(PAGE_MS.toLong())
        waitForIdle()
        assertEquals(1, bounds("narrow.topbar").size)
        assertEquals(0, onAllNodesWithTag("narrow.back").fetchSemanticsNodes().size)
        assertEquals(listOf<String>(), actions.r.calls)
    }

    @Test
    fun aTabSwitchAndANewSearchJustShow() = runDesktopComposeUiTest(width = 400, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        val actions = setUp(nav)
        mainClock.autoAdvance = false
        onNodeWithTag("narrow.tab.SEARCH").performClick()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        assertEquals(1, bounds("narrow.topbar").size, "a tab switch doesn't slide")
        assertEquals(0.dp, onNodeWithTag("narrow.topbar").left())
        // A new query replaces the search screen in place (its field stays).
        actions.navigate(Route.Search("planes"))
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        assertEquals(1, bounds("narrow.topbar").size, "a new query doesn't slide")
        mainClock.autoAdvance = true
        waitForIdle()
    }

    @Test
    fun theBackGestureShowsTheScreenBelowAndGoesBackOrReturns() = runDesktopComposeUiTest(width = 400, height = 800) {
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        val gesture = FakeGesture()
        val actions = setUp(nav, gesture)
        assertTrue(gesture.enabled, "All My Songs is above the Library pane")
        mainClock.autoAdvance = false

        // Halfway: the Library pane shows behind; cancelled: back to All My Songs, nothing went back.
        var progress = gesture.start()
        progress.trySend(0.1f)
        progress.trySend(0.5f)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        assertEquals(2, bounds("narrow.topbar").size, "the screen below shows during the gesture")
        screenshot("narrow-back-gesture-halfway.png")
        progress.close(CancellationException("cancelled"))
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(PAGE_MS * 2L)
        waitForIdle()
        assertEquals(1, bounds("narrow.topbar").size)
        assertEquals(0.dp, onNodeWithTag("narrow.topbar").left())
        onNodeWithTag("narrow.back").fetchSemanticsNode()
        assertEquals(listOf<String>(), actions.r.calls)
        assertEquals(NavEntry.Screen(Route.Songs), nav.state.value.top)

        // Let go: one screen back, the Library pane stays.
        progress = gesture.start()
        progress.trySend(0.3f)
        progress.trySend(0.8f)
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeByFrame()
        assertEquals(2, bounds("narrow.topbar").size)
        progress.close()
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(PAGE_MS * 2L)
        waitForIdle()
        assertEquals(listOf("narrowBack"), actions.r.calls)
        assertEquals(1, bounds("narrow.topbar").size)
        assertEquals(0, onAllNodesWithTag("narrow.back").fetchSemanticsNodes().size)
        assertTrue(!gesture.enabled, "nothing below the Library pane")
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        javax.imageio.ImageIO.write(captureToImage().toAwtImage(), "png", java.io.File(dir, name))
    }
}
