package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ItemPin
import io.siggi.togethertunes.shared.api.model.JobView
import io.siggi.togethertunes.shared.api.model.ShowInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of the ingest texts of `jobs.test.mjs`, `pinText` of `views.test.mjs` and the item parts of `mediatypes.test.mjs`. */
class ItemRulesTest {
    @Test
    fun ingestProgressInWords() {
        assertEquals("Waiting to download", ingestText(null))
        assertEquals("Waiting to download", ingestText(IngestStatus("queued", "youtube")))
        assertEquals("Waiting to download (3rd in line)", ingestText(IngestStatus("queued", "youtube", position = 3)))
        assertEquals("Waiting to encode (1st in line)", ingestText(IngestStatus("queued", "upload", position = 1)))
        assertEquals("Downloading 45 %", ingestText(IngestStatus("running", "youtube", step = "download", progress = 0.456)))
        assertEquals("Encoding 30 %", ingestText(IngestStatus("running", "youtube", step = "encode", progress = 0.3)))
        assertEquals("Encoding 0 %", ingestText(IngestStatus("running", "upload", step = "encode")))
        assertEquals("Encoding 100 %", ingestText(IngestStatus("running", "youtube", step = "encode", progress = 7.0)))
        assertEquals("Finishing…", ingestText(IngestStatus("running", "youtube", step = "finish", progress = 0.5)))
        assertEquals("Starting…", ingestText(IngestStatus("running", "youtube")))
        assertEquals("Failed: Video unavailable", ingestText(IngestStatus("failed", error = "Video unavailable")))
        assertEquals("Failed", ingestText(IngestStatus("failed")))
    }

    @Test
    fun anItemsJobInTheSameWords() {
        assertEquals(IngestStatus("queued", "youtube"), jobIngestStatus(job("youtube", "queued")))
        assertEquals("Downloading 45 %", ingestText(jobIngestStatus(job("youtube", "running", step = "download", stepProgress = 0.45))))
        assertEquals("Failed: Bad file", ingestText(jobIngestStatus(job("upload", "failed"), "Bad file")))
        assertNull(jobIngestStatus(job("upload", "done")))
    }

    @Test
    fun ordinals() {
        assertEquals(listOf("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "112th"), listOf(1, 2, 3, 4, 11, 12, 13, 21, 112).map(::ordinal))
    }

    @Test
    fun jobSummariesNeverNameAService() {
        assertEquals("Download: queued", jobSummary(job("youtube", "queued")))
        assertEquals("Upload: running, 42%", jobSummary(job("upload", "running", progress = 0.429)))
        assertEquals("Trim: done", jobSummary(job("trim", "done")))
        assertEquals("Refetch: failed after 2 attempts", jobSummary(job("refetch", "failed", attempts = 2)))
        assertEquals("Re-encode: failed", jobSummary(job("reencode", "failed", attempts = 1)))
    }

    @Test
    fun theBadgeSaysWhatIngestDoesOnceTheJobIsKnown() {
        assertNull(ingestBadge("ready", null))
        assertEquals("Waiting", ingestBadge("pending", null))
        assertEquals("Downloading 45 %", ingestBadge("pending", job("youtube", "running", step = "download", stepProgress = 0.45)))
        assertEquals("Processing", ingestBadge("processing", job("upload", "done")))
        assertEquals("Failed", ingestBadge("failed", job("youtube", "failed")))
        assertEquals("Media expired", ingestBadge("purged", null))
    }

    @Test
    fun kindLabels() {
        assertEquals("Audio", kindLabel("audio", "audio", null))
        assertEquals("Audio (from video)", kindLabel("video", "audio", null))
        assertEquals("Movie", kindLabel("video", "movie", null))
        assertEquals("Show episode: The Show S2 E5", kindLabel("video", "show", ShowInfo("The Show", 2, 5)))
        assertEquals("Show episode: The Show E0", kindLabel("video", "show", ShowInfo("The Show", null, 0)))
    }

    @Test
    fun pinTextAndAllowedTypesAndTheStillImageWarning() {
        assertNull(pinText(null) { it.toString() })
        assertEquals("T5 (its media is never deleted automatically)", pinText(ItemPin(5)) { "T$it" })
        assertEquals(listOf("audio"), allowedTypes("audio"))
        assertEquals(listOf("uncategorized", "music_video", "movie", "show", "video", "audio"), allowedTypes("video"))
        assertEquals(6, allowedTypes("audio", true).size)
        val upload = stillImageWarning("upload", "Nov 13 14:32")
        assertTrue("still image" in upload && "Nov 13 14:32" in upload && "can't be brought back" in upload)
        val fetched = stillImageWarning("youtube", "Nov 13 14:32")
        assertTrue("Nov 13 14:32" in fetched)
        assertFalse("can't be brought back" in fetched)
    }

    private fun job(kind: String, state: String, progress: Double = 0.0, attempts: Int = 1, step: String? = null, stepProgress: Double? = null) =
        JobView("j", kind, state, progress, attempts, createdAt = 1, step = step, stepProgress = stepProgress)
}
