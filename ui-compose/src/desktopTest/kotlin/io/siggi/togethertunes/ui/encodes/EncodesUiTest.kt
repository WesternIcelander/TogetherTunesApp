package io.siggi.togethertunes.ui.encodes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobPage
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.jobs.JobsApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.viewmodel.EncodesViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.JobRules
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import io.siggi.togethertunes.ui.frame.WideFrame
import io.siggi.togethertunes.ui.frame.WideFrameTest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertTrue

/** The Encodes screen's Compose UI on a fake server: the lists, the item link, Retry, the folded finished list, both frames. */
@OptIn(ExperimentalTestApi::class)
class EncodesUiTest {
    private class FakeApi : JobsApi {
        @Volatile var failed = listOf(
            row("f1", "failed", JobItem("yt1", "video", "Broken clip", "Band", "youtube", "failed", "Video unavailable")),
        )
        val calls = CopyOnWriteArrayList<String>()

        override suspend fun jobs(state: String, cursor: String?, limit: Int): JobPage {
            calls += "jobs $state"
            return when (state) {
                JobListState.ACTIVE -> JobPage(
                    listOf(
                        row("a1", "running", JobItem("i1", "audio", "Song One", "Singer", "upload", "processing"), step = "encode"),
                        row("a2", "queued", JobItem("i2", "audio", "Song Two", null, "upload", "pending"), position = 3),
                    ),
                    paused = true,
                )
                JobListState.FAILED -> JobPage(failed)
                else -> JobPage(listOf(row("d1", "done", JobItem("i4", "video", "Old clip", null, "youtube", "ready"))))
            }
        }

        override suspend fun item(id: String) =
            ItemDetails(id, "video", "Broken clip", source = "youtube", status = "failed", mediaType = "video", you = ItemYou(canRetry = true))

        override suspend fun retryItem(id: String) {
            calls += "retry $id"
            failed = emptyList()
        }

        companion object {
            fun row(id: String, state: String, item: JobItem, step: String? = null, position: Int? = null) = JobRow(
                id, if (item.source == "youtube") "youtube" else "upload", "quality", state, 0.4, 1, 1_000, if (state == "queued") null else 2_000,
                if (state == "done" || state == "failed") 65_000 else null, position, step, 0.3, item,
            )
        }
    }

    private class Env {
        val api = FakeApi()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = EncodesViewModel(api, scope, timeText = { "t$it" })
    }

    @Test
    fun theListsTheItemLinkAndRetry() = runDesktopComposeUiTest(width = 1100, height = 1200) {
        val env = Env()
        val opened = CopyOnWriteArrayList<Route>()
        setContent { TogetherTunesTheme { EncodesContent(env.vm, { opened += it }, wide = true) } }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.a1").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("encodes.job.a1.state").assertTextEquals("Encoding 30 %")
        onNodeWithTag("encodes.job.a1.progress").assertIsDisplayed()
        onNodeWithTag("encodes.job.a2.state").assertTextEquals("Queued, 3rd in line")
        onNodeWithTag("encodes.paused").assertIsDisplayed()
        assertTrue(onAllNodesWithText("Quality preset").fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("Download").assertIsDisplayed()
        onNodeWithTag("encodes.job.f1.error").assertTextEquals("Video unavailable")

        onNodeWithTag("encodes.job.a1.item").performClick()
        assertTrue(opened.single() == Route.Item("i1"))

        // The folded finished list loads when opened.
        onNodeWithTag("encodes.done.toggle").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.d1").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(onAllNodesWithText("Took 1 min 03 s").fetchSemanticsNodes().size == 2, "the failed and the finished job")

        // Retry where the item offers it, then the list reloads.
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.f1.retry").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("encodes.job.f1.retry").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.notice").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("encodes.notice").assertTextEquals("Queued \"Broken clip\" again.")
        assertTrue("retry yt1" in env.api.calls)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.failed.empty").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("encodes.failed.empty").assertTextEquals(JobRules.emptyText(JobListState.FAILED, false))
        env.scope.cancel()
    }

    @Test
    fun theFramesShowEncodesAndPollingStopsWhenItGoes() = runDesktopComposeUiTest(width = 1280, height = 900) {
        val env = Env()
        val actions = object : FrameActions by WideFrameTest.Recorder() {
            override val encodes: EncodesViewModel = env.vm
        }
        var narrow by mutableStateOf(false)
        var shown by mutableStateOf(true)
        val state = FrameState(
            user = FrameUser("u1", "Alice", "alice"),
            accountMenu = accountMenu(null),
            sidebar = SidebarState(),
            panel = null,
            player = PlayerBarState(title = "Nothing", titleRoute = Route.Rooms, artist = ""),
        )
        setContent {
            TogetherTunesTheme {
                val route = if (shown) Route.Encodes else Route.Songs
                if (narrow) {
                    val nav = Navigator().also { it.setNarrow(true, null); it.navigate(route) }
                    NarrowFrame(state, { PlayerProgress() }, nav.state.value, actions, {})
                } else {
                    WideFrame(state, { PlayerProgress() }, route, actions, {})
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.a1").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("middle.title").assertTextEquals("Encodes")
        narrow = true
        waitForIdle()
        onNodeWithTag("encodes").assertExists()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.a1").fetchSemanticsNodes().isNotEmpty() }
        // Gone from the screen: no more polls.
        shown = false
        waitForIdle()
        onNodeWithTag("encodes").assertDoesNotExist()
        val before = env.api.calls.size
        Thread.sleep(EncodesViewModel.POLL_MS + 500)
        waitForIdle()
        assertTrue(env.api.calls.size == before, "polled after the screen went: ${env.api.calls}")
        env.scope.cancel()
    }
}
