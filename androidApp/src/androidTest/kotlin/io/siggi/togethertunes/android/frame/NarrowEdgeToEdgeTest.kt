package io.siggi.togethertunes.android.frame

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AccountAction
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.MuteMenuKind
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PanelTab
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerControls
import io.siggi.togethertunes.shared.viewmodel.PlayerMenuKind
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.RoomSubTab
import io.siggi.togethertunes.shared.viewmodel.SidebarEntry
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.SidebarTab
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.shared.viewmodel.screenTitle
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Edge to edge on the emulator (Siggi's white bars, PLAN.md A12): in an edge-to-edge activity the narrow frame draws
 * its own background behind the status bar and the navigation bar (no window colour shows there), while its content
 * stays inside them: the screen's top bar below the status bar, the bottom tabs' background down to the window's
 * bottom edge with the tabs above the navigation bar.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class NarrowEdgeToEdgeTest {
    private val state = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null) }),
        panel = null,
        player = PlayerBarState(title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", controls = PlayerControls.CONTROLS),
    )

    private val progress = PlayerProgress(0.0, 200_000.0, "0:00", "3:20")

    private class Actions : FrameActions {
        override fun navigate(route: Route) {}
        override fun search(q: String) {}
        override fun account(action: AccountAction) {}
        override fun selectSidebarTab(tab: SidebarTab) {}
        override fun selectPanelTab(tab: PanelTab) {}
        override fun leave() {}
        override fun join(ref: String) {}
        override fun previous() {}
        override fun playPause() {}
        override fun next() {}
        override fun seek(positionMs: Double) {}
        override fun toggleLike() {}
        override fun setVolume(slider: Int) {}
        override fun toggleMute() {}
        override fun muteMenu(kind: MuteMenuKind) {}
        override fun menu(kind: PlayerMenuKind, on: Boolean?) {}
        override fun selectTab(tab: MobileTab) {}
        override fun up() {}
        override fun selectRoomSubTab(sub: RoomSubTab) {}
        override fun openNowPlaying() {}
        override fun narrowBack() {}
        override fun title(route: Route): String = screenTitle(route)
        override fun isThisRoom(ref: String): Boolean = false
    }

    @Test
    fun darkFrameDrawsBehindTheSystemBars() = check(dark = true)

    @Test
    fun lightFrameDrawsBehindTheSystemBars() = check(dark = false)

    private fun check(dark: Boolean) = runAndroidComposeUiTest<ComponentActivity> {
        runOnUiThread { activity!!.enableEdgeToEdge() }
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        var background = Color.Unspecified
        var density = Density(1f)
        setContent {
            TogetherTunesTheme(darkTheme = dark) {
                background = MaterialTheme.colorScheme.surface
                density = LocalDensity.current
                Box(Modifier.fillMaxSize().testTag("root")) {
                    NarrowFrame(state, { progress }, nav.state.value, Actions(), video = { m -> Box(m) })
                }
            }
        }
        waitForIdle()
        val view = activity!!.window.decorView
        val insets = ViewCompat.getRootWindowInsets(view)!!.getInsets(WindowInsetsCompat.Type.systemBars())
        assertTrue(insets.top > 0 && insets.bottom > 0, "the emulator has a status bar and a navigation bar: $insets")
        val top = with(density) { insets.top.toDp() }
        val bottom = with(density) { insets.bottom.toDp() }

        // The frame fills the window, bars included.
        val root = onNodeWithTag("root").getBoundsInRoot()
        assertEquals(0.dp, root.top)
        assertTrue(abs(root.bottom.value - with(density) { view.height.toDp() }.value) < 1f, "root $root, window ${view.height} px")
        // The top bar starts below the status bar; the tabs' background reaches the bottom edge, the tabs above the bar.
        val topBar = onNodeWithTag("narrow.topbar").getBoundsInRoot()
        assertTrue(abs(topBar.top.value - top.value) < 1f, "top bar at ${topBar.top}, status bar $top")
        val tabs = onNodeWithTag("narrow.tabs").getBoundsInRoot()
        assertTrue(abs(tabs.bottom.value - root.bottom.value) < 1f, "tabs end at ${tabs.bottom}, window at ${root.bottom}")
        assertTrue(tabs.bottom - tabs.top >= 80.dp + bottom - 1.dp, "the tabs (80 dp) sit above the navigation bar ($bottom): $tabs")

        // What is drawn behind the status bar is the screen's own background, not the window's.
        val pixels = onRoot().captureToImage().toPixelMap()
        val y = with(density) { (top / 2).roundToPx() }
        val drawn = pixels[pixels.width / 2, y]
        assertTrue(close(drawn, background), "behind the status bar: $drawn, the screen's background $background")
        if (dark) assertTrue(drawn.red < 0.5f && drawn.green < 0.5f && drawn.blue < 0.5f, "dark behind the status bar: $drawn")
    }

    private fun close(a: Color, b: Color): Boolean =
        abs(a.red - b.red) < 0.02f && abs(a.green - b.green) < 0.02f && abs(a.blue - b.blue) < 0.02f
}
