package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The encode jobs lists' words: the cases of the web's `jobs.test.mjs` (`jobtext.ts`), with the app's wording for downloads. */
class JobRulesTest {
    private fun row(
        state: String = "queued", kind: String = "upload", progress: Double = 0.0, attempts: Int = 0, position: Int? = null,
        startedAt: Long? = null, finishedAt: Long? = null, step: String? = null, stepProgress: Double? = null,
        item: JobItem = JobItem("i", "audio", "Song", source = "upload", status = "pending"),
    ) = JobRow("j", kind, null, state, progress, attempts, 1000, startedAt, finishedAt, position, step, stepProgress, item)

    @Test
    fun stateLines() {
        assertEquals("Queued, 3rd in line", JobRules.stateText(row(position = 3)))
        assertEquals("Queued", JobRules.stateText(row()))
        assertEquals("Running 42%", JobRules.stateText(row(state = "running", progress = 0.426, attempts = 1)))
        assertEquals("Running 100% (attempt 2)", JobRules.stateText(row(state = "running", progress = 1.5, attempts = 2)))
        assertEquals("Failed", JobRules.stateText(row(state = "failed", attempts = 1)))
        assertEquals("Failed after 3 attempts", JobRules.stateText(row(state = "failed", attempts = 3)))
        assertEquals("Done", JobRules.stateText(row(state = "done", attempts = 1)))
        // the step once it is known
        assertEquals("Encoding 25 %", JobRules.stateText(row(state = "running", progress = 0.5, attempts = 1, step = "encode", stepProgress = 0.25)))
        assertEquals("Finishing… (attempt 2)", JobRules.stateText(row(state = "running", progress = 0.5, attempts = 2, step = "finish", stepProgress = 0.0)))
    }

    @Test
    fun kindsAndTiersNameNoService() {
        assertEquals("Upload", JobRules.kindText("upload"))
        assertEquals("Download", JobRules.kindText("youtube"))
        assertEquals("Refetch", JobRules.kindText("refetch"))
        assertEquals("Re-encode (new output profile)", JobRules.kindText("reencode"))
        assertEquals("Quality re-encode", JobRules.kindText("quality"))
        assertEquals("Trim", JobRules.kindText("trim"))
        assertEquals("future", JobRules.kindText("future"))
        assertEquals("Quick preset", JobRules.tierText("quick"))
        assertEquals("Quality preset", JobRules.tierText("quality"))
        assertEquals("", JobRules.tierText(null))
    }

    @Test
    fun elapsedTime() {
        assertEquals("", JobRules.elapsedText(row(), 5000))
        assertEquals("12 s", JobRules.elapsedText(row(state = "running", startedAt = 1000), 13_400))
        assertEquals("3 min 05 s", JobRules.elapsedText(row(state = "done", startedAt = 0, finishedAt = 185_000), 1_000_000_000))
        assertEquals("1 h 02 min", JobRules.elapsedText(row(state = "failed", startedAt = 0, finishedAt = 3_720_000), 1_000_000_000))
        // a queued job that ran before (released at a shutdown) shows no time
        assertEquals("", JobRules.elapsedText(row(startedAt = 0), 1_000_000_000))
    }

    @Test
    fun emptyListsSayWhoseJobs() {
        assertEquals("Nothing is encoding or queued.", JobRules.emptyText(JobListState.ACTIVE, true))
        assertEquals("Nothing is encoding or queued for items in your library.", JobRules.emptyText(JobListState.ACTIVE, false))
        assertEquals("No failed jobs for items in your library.", JobRules.emptyText(JobListState.FAILED, false))
        assertEquals("No jobs finished in the last 24 hours for items in your library.", JobRules.emptyText(JobListState.DONE, false))
    }

    @Test
    fun theTimesColumn() {
        val t: (Long) -> String = { "@$it" }
        assertEquals(listOf("Queued @1000"), JobRules.timeLines(row(startedAt = 0), 9000, t))
        assertEquals(listOf("Queued @1000", "Started @2000", "Running for 7 s"), JobRules.timeLines(row(state = "running", startedAt = 2000), 9000, t))
        assertEquals(
            listOf("Queued @1000", "Started @2000", "Finished @5000", "Took 3 s"),
            JobRules.timeLines(row(state = "done", startedAt = 2000, finishedAt = 5000), 9000, t),
        )
    }

    @Test
    fun progressErrorAndRetry() {
        assertEquals(1f, JobRules.progressOf(row(state = "running", progress = 3.0)))
        assertNull(JobRules.progressOf(row(state = "queued", progress = 0.5)))
        val failedItem = JobItem("i", "video", "Clip", source = "youtube", status = "failed", error = "Video unavailable")
        assertEquals("Video unavailable", JobRules.errorOf(row(state = "failed", item = failedItem)))
        assertNull(JobRules.errorOf(row(state = "done", item = failedItem)))
        assertTrue(JobRules.mayOfferRetry(row(state = "failed", kind = "youtube", item = failedItem)))
        // a failed upload's file isn't kept; a failed re-encode leaves the item ready
        assertFalse(JobRules.mayOfferRetry(row(state = "failed", item = failedItem.copy(source = "upload"))))
        assertFalse(JobRules.mayOfferRetry(row(state = "failed", kind = "reencode", item = failedItem.copy(status = "ready"))))
        assertEquals("Queued \"Clip\" again.", JobRules.retriedText("Clip"))
    }
}
