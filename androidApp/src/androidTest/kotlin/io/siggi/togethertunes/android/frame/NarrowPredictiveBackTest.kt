package io.siggi.togethertunes.android.frame

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runAndroidComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.siggi.togethertunes.android.PredictiveBackGesture
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.AccountAction
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.LIBRARY_LINKS
import io.siggi.togethertunes.shared.viewmodel.MobileTab
import io.siggi.togethertunes.shared.viewmodel.MuteMenuKind
import io.siggi.togethertunes.shared.viewmodel.NavEntry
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
import io.siggi.togethertunes.ui.frame.LocalBackGesture
import io.siggi.togethertunes.ui.frame.NarrowFrame
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The narrow layout's predictive back on the emulator, through the activity's back dispatcher as the system drives it
 * (started, progressed, then let go or cancelled): while the gesture moves, the screen below shows behind the one
 * shown; cancelled, nothing went back; let go, the tab's stack goes one screen back. A push slides as well.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class NarrowPredictiveBackTest {
    private val state = FrameState(
        user = FrameUser("u1", "Alice", "alice"),
        accountMenu = accountMenu(null),
        sidebar = SidebarState(library = LIBRARY_LINKS.map { SidebarEntry(it.route, it.label, null) }),
        panel = null,
        player = PlayerBarState(title = "Paper Planes", titleRoute = Route.Item("i1"), artist = "Band", controls = PlayerControls.CONTROLS),
    )

    private val progress = PlayerProgress(0.0, 200_000.0, "0:00", "3:20")

    /** The frame's navigation through the real Navigator; the rest does nothing. */
    private class Actions(val nav: Navigator, val changed: () -> Unit) : FrameActions {
        val backs = mutableListOf<String>()
        override fun navigate(route: Route) { nav.navigate(route); changed() }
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
        override fun selectTab(tab: MobileTab) { nav.selectTab(tab); changed() }
        override fun up() { nav.up(); changed() }
        override fun selectRoomSubTab(sub: RoomSubTab) {}
        override fun openNowPlaying() {}
        override fun narrowBack() { backs += "back"; nav.back(narrow = true); changed() }
        override fun title(route: Route): String = screenTitle(route)
        override fun isThisRoom(ref: String): Boolean = false
    }

    private fun event(progress: Float) = BackEventCompat(10f, 800f, progress, BackEventCompat.EDGE_LEFT)

    @Test
    fun predictiveBackShowsTheScreenBelowThenGoesBackOrReturns() = runAndroidComposeUiTest<ComponentActivity> {
        val nav = Navigator(Route.Songs)
        nav.setNarrow(true)
        nav.up()
        var navState by mutableStateOf(nav.state.value)
        val actions = Actions(nav) { navState = nav.state.value }
        setContent {
            CompositionLocalProvider(LocalBackGesture provides PredictiveBackGesture) {
                TogetherTunesTheme {
                    NarrowFrame(state, { progress }, navState, actions, video = { m -> Box(m) })
                }
            }
        }
        waitForIdle()
        // A row pushes (and slides): Liked above the Library pane.
        onNodeWithTag("narrow.lib./liked").performClick()
        waitForIdle()
        assertEquals(NavEntry.Screen(Route.Liked), nav.state.value.top)
        assertEquals(1, onAllNodesWithTag("narrow.topbar").fetchSemanticsNodes().size)
        val dispatcher = activity!!.onBackPressedDispatcher

        // The gesture halfway: both screens; cancelled: Liked again, nothing went back.
        runOnUiThread {
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(0.2f))
            dispatcher.dispatchOnBackProgressed(event(0.5f))
        }
        waitForIdle()
        assertEquals(2, onAllNodesWithTag("narrow.topbar").fetchSemanticsNodes().size, "the screen below shows during the gesture")
        assertTrue(onNodeWithTag("narrow.back").getBoundsInRoot().left > 8.dp, "the screen shown moves right")
        runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        waitForIdle()
        assertEquals(1, onAllNodesWithTag("narrow.topbar").fetchSemanticsNodes().size)
        assertEquals(NavEntry.Screen(Route.Liked), nav.state.value.top)
        assertEquals(listOf<String>(), actions.backs)

        // Again, let go: one screen back, the Library pane.
        runOnUiThread {
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(0.6f))
        }
        waitForIdle()
        assertEquals(2, onAllNodesWithTag("narrow.topbar").fetchSemanticsNodes().size)
        runOnUiThread { dispatcher.onBackPressed() }
        waitForIdle()
        assertEquals(listOf("back"), actions.backs)
        assertEquals(1, onAllNodesWithTag("narrow.topbar").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("narrow.back").fetchSemanticsNodes().size)
        onNodeWithTag("narrow.lib./liked").assertExists()
    }
}
