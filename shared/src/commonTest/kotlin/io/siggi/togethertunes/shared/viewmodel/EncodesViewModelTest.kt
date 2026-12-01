package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.ItemYou
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobPage
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.jobs.JobsApi
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Encodes screen over a fake server: the three lists, polling while shown, Load more, Retry where the item offers it. */
@OptIn(ExperimentalCoroutinesApi::class)
class EncodesViewModelTest {
    private class FakeApi : JobsApi {
        val pages = mutableMapOf<String, MutableList<JobRow>>(
            JobListState.ACTIVE to mutableListOf(), JobListState.FAILED to mutableListOf(), JobListState.DONE to mutableListOf(),
        )
        var paused = false
        val calls = mutableListOf<String>()
        val canRetry = mutableMapOf<String, Boolean>()
        var fail: ApiException? = null
        var retryFail: ApiException? = null

        override suspend fun jobs(state: String, cursor: String?, limit: Int): JobPage {
            calls += "jobs $state ${cursor ?: "-"} $limit"
            fail?.let { throw it }
            val all = pages.getValue(state)
            val start = cursor?.toInt() ?: 0
            val end = minOf(all.size, start + limit)
            return JobPage(all.subList(start, end).toList(), if (end < all.size) end.toString() else null, paused && state == JobListState.ACTIVE)
        }

        override suspend fun item(id: String): ItemDetails {
            calls += "item $id"
            return ItemDetails(id, "video", "T", source = "youtube", status = "failed", mediaType = "video", you = ItemYou(canRetry = canRetry[id] == true))
        }

        override suspend fun retryItem(id: String) {
            calls += "retry $id"
            retryFail?.let { throw it }
        }
    }

    private fun job(id: String, state: String, itemId: String = "i$id", source: String = "upload", status: String = "processing", position: Int? = null) = JobRow(
        id, if (source == "youtube") "youtube" else "upload", "quick", state, 0.5, 1, 1000, if (state == "queued") null else 2000,
        if (state == "done" || state == "failed") 5000 else null, position, if (state == "running") "encode" else null, 0.3,
        JobItem(itemId, "video", "Title $id", "Artist", source, status, if (state == "failed") "Video unavailable" else null),
    )

    @Test
    fun theListsLoadAndPollOnlyWhileShown() = runTest {
        val api = FakeApi()
        api.pages.getValue(JobListState.ACTIVE) += listOf(job("a", "running"), job("b", "queued", position = 2))
        val vm = EncodesViewModel(api, backgroundScope, nowMs = { 9000 }, timeText = { "@$it" })
        assertFalse(vm.state.value.active.loaded)
        vm.show()
        runCurrent()
        val s = vm.state.value
        assertEquals(listOf("jobs active - 50", "jobs failed - 50"), api.calls, "the folded list isn't fetched")
        assertEquals(listOf("Encoding 30 %", "Queued, 2nd in line"), s.active.rows.map { it.state })
        val a = s.active.rows[0]
        assertEquals("Title a", a.title)
        assertEquals("Upload", a.kind)
        assertEquals("Quick preset", a.tier)
        assertEquals(0.5f, a.progress)
        assertEquals(listOf("Queued @1000", "Started @2000", "Running for 7 s"), a.times)
        assertEquals(Route.Item("ia"), a.itemRoute)
        assertNull(s.active.rows[1].progress)
        assertTrue(s.failed.empty)
        assertEquals("No failed jobs for items in your library.", s.failed.emptyText)
        assertNull(s.paused)

        // Polls every 3 s while shown.
        api.calls.clear()
        api.paused = true
        api.pages.getValue(JobListState.ACTIVE).removeAt(0)
        advanceTimeBy(EncodesViewModel.POLL_MS + 1)
        runCurrent()
        assertEquals(listOf("jobs active - 50", "jobs failed - 50"), api.calls)
        assertEquals(listOf("b"), vm.state.value.active.rows.map { it.id })
        assertEquals(JobRules.PAUSED_TEXT, vm.state.value.paused)

        // Hidden: no more polls; shown again: at once.
        vm.hide()
        api.calls.clear()
        advanceTimeBy(10 * EncodesViewModel.POLL_MS)
        runCurrent()
        assertTrue(api.calls.isEmpty())
        vm.show()
        runCurrent()
        assertEquals(2, api.calls.size)
        vm.hide()
    }

    @Test
    fun theFinishedListFoldsOpenAndLoadsMore() = runTest {
        val api = FakeApi()
        api.pages.getValue(JobListState.DONE) += (1..60).map { job("d$it", "done") }
        val vm = EncodesViewModel(api, backgroundScope, pollMs = 0)
        vm.show()
        runCurrent()
        api.calls.clear()
        vm.setDoneOpen(true)
        runCurrent()
        assertEquals(listOf("jobs done - 50"), api.calls)
        val done = vm.state.value.done
        assertTrue(vm.state.value.doneOpen)
        assertEquals(50, done.rows.size)
        assertTrue(done.hasMore)
        assertEquals("Took 3 s", done.rows[0].times.last())
        vm.loadMore(JobListState.DONE)
        runCurrent()
        assertEquals("jobs done 50 50", api.calls.last())
        assertEquals(60, vm.state.value.done.rows.size)
        assertFalse(vm.state.value.done.hasMore)
        // A refresh fetches as many rows as are shown.
        api.calls.clear()
        vm.refresh()
        runCurrent()
        assertTrue("jobs done - 60" in api.calls, api.calls.toString())
        vm.hide()
    }

    @Test
    fun retryShowsWhereTheItemOffersIt() = runTest {
        val api = FakeApi()
        api.pages.getValue(JobListState.FAILED) += listOf(
            job("f1", "failed", "yt1", "youtube", "failed"),
            job("f2", "failed", "yt2", "youtube", "failed"),
            job("f3", "failed", "up3", "upload", "failed"),
        )
        api.canRetry["yt1"] = true
        val vm = EncodesViewModel(api, backgroundScope, pollMs = 0)
        vm.show()
        runCurrent()
        val rows = vm.state.value.failed.rows
        assertEquals(listOf(true, false, false), rows.map { it.canRetry })
        assertEquals("Video unavailable", rows[0].error)
        assertEquals("Download", rows[0].kind)
        assertEquals(listOf("item yt1", "item yt2"), api.calls.filter { it.startsWith("item") }, "an upload is never looked up")

        // Looked up once per item.
        vm.refresh()
        runCurrent()
        assertEquals(2, api.calls.count { it.startsWith("item") })

        vm.retry("f2")
        runCurrent()
        assertFalse("retry yt2" in api.calls, "not offered: nothing sent")

        api.pages.getValue(JobListState.FAILED).removeAt(0)
        vm.retry("f1")
        runCurrent()
        assertTrue("retry yt1" in api.calls)
        assertEquals("Queued \"Title f1\" again.", vm.state.value.notice)
        assertEquals(listOf("f2", "f3"), vm.state.value.failed.rows.map { it.id }, "the lists reload")
        vm.hide()
    }

    @Test
    fun errorsShowAndClearOnTheNextSuccess() = runTest {
        val api = FakeApi()
        api.pages.getValue(JobListState.FAILED) += job("f1", "failed", "yt1", "youtube", "failed")
        api.canRetry["yt1"] = true
        api.fail = ApiException(401, "unauthorized", "Sign in first.")
        val vm = EncodesViewModel(api, backgroundScope)
        vm.show()
        runCurrent()
        assertEquals("Sign in first.", vm.state.value.error)
        api.fail = null
        advanceTimeBy(EncodesViewModel.POLL_MS + 1)
        runCurrent()
        assertNull(vm.state.value.error)

        api.retryFail = ApiException(429, "retry_too_soon", "Try again in a moment.")
        vm.retry("f1")
        runCurrent()
        assertEquals("Try again in a moment.", vm.state.value.error)
        assertFalse(vm.state.value.failed.rows[0].retrying)
        vm.close()
    }
}
