package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ApiError
import io.siggi.togethertunes.shared.api.model.ClassificationSuggestion
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import io.siggi.togethertunes.shared.upload.Upload
import io.siggi.togethertunes.shared.upload.UploadProgress
import io.siggi.togethertunes.shared.upload.UploadSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Picked files uploaded to playlists, library views and rooms (the web's `filedrop.ts` behaviour) on a fake server:
 * the type questions asked while the files upload, the Show episodes dialog, the box's lines and summaries, Cancel,
 * and the room's requests.
 */
class UploadsViewModelTest {
    private fun audio(name: String = "song.mp3") = ByteArrayUploadSource(name, ByteArray(10) { it.toByte() }, 1, "audio/mpeg")
    private fun video(name: String) = ByteArrayUploadSource(name, ByteArray(10) { it.toByte() }, 1, "video/mp4")

    /** A fake upload server (any number of uploads, 4-byte chunks) and the adds' calls. */
    private class Fake : UploadsApi {
        val completes = mutableMapOf<String, JsonObject>()
        val starts = mutableMapOf<String, JsonObject>()
        val playlistAdds = mutableListOf<Triple<String, String, MediaTypeChoice?>>()
        val libraryAdds = mutableListOf<Pair<String, MediaTypeChoice>>()
        /** Items whose playlist add asks for a type first (needs_classification). */
        val needsType = mutableSetOf<String>()
        /** Files the server refuses at the start. */
        val refuse = mutableSetOf<String>()
        /** Files whose pre-check finds an uncategorized item (no bytes sent; classify). */
        val precheckClassify = mutableSetOf<String>()
        private val names = mutableMapOf<String, String>()
        private var next = 0
        val store = MemoryKeyValueStore()

        val client = ApiClient("http://tt.example", { "tok" }, MockEngine { r ->
            val body = r.body.toByteArray().decodeToString()
            val path = r.url.encodedPath
            when {
                r.method == HttpMethod.Post && path == "/api/uploads" -> {
                    val o = Json.parseToJsonElement(body).jsonObject
                    val name = o["filename"]!!.jsonPrimitive.content
                    starts[name] = o
                    when (name) {
                        in refuse -> error(400, "unreadable_media", "Can't read $name")
                        in precheckClassify -> error(409, "needs_classification", "type?", ""","itemId":"item-$name","uploadId":"u-$name"""")
                        else -> {
                            val id = "u" + (next++)
                            names[id] = name
                            json("""{"uploadId":"$id","chunkSize":4,"size":10}""", HttpStatusCode.Created)
                        }
                    }
                }
                r.method == HttpMethod.Put && path.startsWith("/api/uploads/") -> {
                    val end = Regex("bytes (\\d+)-(\\d+)/10").matchEntire(r.headers[HttpHeaders.ContentRange]!!)!!.groupValues[2].toLong() + 1
                    json("""{"receivedBytes":$end,"size":10}""")
                }
                r.method == HttpMethod.Post && path.endsWith("/complete") -> {
                    val id = path.removePrefix("/api/uploads/").removeSuffix("/complete")
                    val name = names[id]!!
                    completes[name] = Json.parseToJsonElement(body).jsonObject
                    json("""{"itemId":"item-$name","deduplicated":false}""")
                }
                else -> error(500, "unexpected", "${r.method.value} $path")
            }
        })

        override fun newUpload(source: UploadSource, onProgress: (UploadProgress) -> Unit): Upload =
            Upload(client, source, store, onProgress = onProgress)

        override suspend fun addToPlaylist(playlistId: String, itemId: String, beforeEntryId: String?, choice: MediaTypeChoice?) {
            if (itemId in needsType && choice == null) {
                throw ApiException.of(
                    409,
                    ApiError("needs_classification", "type?", itemId = itemId, suggested = ClassificationSuggestion("movie")),
                    null,
                )
            }
            playlistAdds += Triple(playlistId, itemId, choice)
        }

        override suspend fun addToLibrary(itemId: String, choice: MediaTypeChoice) {
            libraryAdds += itemId to choice
        }

        private fun MockRequestHandleScope.json(text: String, status: HttpStatusCode = HttpStatusCode.OK) =
            respond(text, status, headersOf(HttpHeaders.ContentType, "application/json"))

        private fun MockRequestHandleScope.error(status: Int, code: String, message: String, more: String = "") =
            json("""{"error":{"code":"$code","message":"$message"$more}}""", HttpStatusCode.fromValue(status))
    }

    private class Reports {
        val lines = mutableListOf<Pair<String, Boolean>>()
        val changed = mutableListOf<UploadTarget>()
    }

    /** [boxMs] 0: boxes stay (virtual time jumps while the test waits for the uploads' threads). */
    private fun TestScope.vm(fake: Fake, reports: Reports, boxMs: Long = 0) = UploadsViewModel(
        fake, this, onChanged = { reports.changed += it }, onReport = { _, t, e -> reports.lines += t to e }, boxMs = boxMs,
    )

    /** Lets the uploads run (the mock engine answers on its own threads) until [done] holds. */
    private suspend fun TestScope.until(done: () -> Boolean) {
        repeat(2000) {
            runCurrent()
            if (done()) return
            withContext(Dispatchers.Default) { delay(2) }
        }
        fail("timed out")
    }

    /** Lets the uploads run for a while (for what should not happen). */
    private suspend fun TestScope.idle() {
        repeat(25) {
            runCurrent()
            withContext(Dispatchers.Default) { delay(2) }
        }
    }

    private val lounge = UploadTarget.Playlist("p1", "Lounge")

    @Test
    fun audioIntoAPlaylistNeedsNoQuestion() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports, boxMs = 4000)
        // When the batch finished and when its box went (virtual time; the uploads themselves run on real threads).
        var finishedAt = -1L
        var goneAt = -1L
        var finished: UploadBatchState? = null
        backgroundScope.launch {
            vm.state.collect { st ->
                if (finishedAt < 0 && st.batches.singleOrNull()?.running == false) {
                    finishedAt = testScheduler.currentTime
                    finished = st.batches.single()
                }
                if (finishedAt >= 0 && goneAt < 0 && st.batches.isEmpty()) goneAt = testScheduler.currentTime
            }
        }
        vm.upload(lounge, listOf(audio("a.mp3"), audio("b.mp3")))
        val box = vm.state.value.batches.single()
        assertEquals("Uploading to Lounge", box.title)
        assertTrue(box.running)
        assertEquals(listOf("Waiting…", "Waiting…"), box.lines.map { it.text })
        assertNull(vm.state.value.question)
        until { finishedAt >= 0 }
        assertEquals(listOf("2 files added to Lounge." to false), reports.lines)
        assertEquals(listOf<Triple<String, String, MediaTypeChoice?>>(Triple("p1", "item-a.mp3", null), Triple("p1", "item-b.mp3", null)), fake.playlistAdds)
        assertEquals(listOf<UploadTarget>(lounge, lounge), reports.changed)
        assertEquals(JsonObject(mapOf("addToLibrary" to JsonPrimitive(true))), fake.completes["a.mp3"])
        // the box showed every file added and the summary, and went 4 s later (no failures)
        assertEquals(listOf("Added", "Added"), finished!!.lines.map { it.text })
        assertEquals("2 files added to Lounge.", finished!!.summary)
        advanceTimeBy(5000)
        runCurrent()
        assertTrue(vm.state.value.batches.isEmpty())
        assertEquals(4000L, goneAt - finishedAt)
    }

    @Test
    fun oneVideoIsAskedForItsTypeWhileItUploads() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports)
        vm.upload(lounge, listOf(audio("a.mp3"), video("clip.mp4")))
        val q = assertNotNull(vm.state.value.question)
        assertEquals("clip.mp4: what kind of video is this? It is uploading meanwhile.", q.question)
        assertEquals("Add", q.submitLabel)
        assertTrue(q.allowLeave)
        assertEquals(CLASSIFY_TYPES, q.types.map { it.type })
        assertTrue(q.types.any { it.type == "show" })
        // the files upload meanwhile; each waits for the answer before its complete (one file at a time)
        until { vm.state.value.batches.single().lines[0].text == "Finishing…" }
        idle()
        assertTrue(fake.playlistAdds.isEmpty())
        assertTrue(fake.completes.isEmpty())
        assertEquals("Waiting…", vm.state.value.batches.single().lines[1].text)
        assertTrue(vm.state.value.running)
        // a show needs its name
        vm.setType("show")
        assertTrue(vm.state.value.question!!.showFieldsShown)
        vm.submitType()
        assertEquals(SHOW_NEEDS_NAME, vm.state.value.question!!.error)
        vm.setType("movie")
        vm.submitType()
        assertNull(vm.state.value.question)
        until { !vm.state.value.running }
        assertEquals("movie", fake.completes["clip.mp4"]!!["mediaType"]!!.jsonPrimitive.content)
        assertEquals(Triple("p1", "item-clip.mp4", MediaTypeChoice("movie")), fake.playlistAdds[1])
        assertNull(fake.completes["a.mp3"]!!["mediaType"], "only videos get the type")
        assertEquals("2 files added to Lounge.", vm.state.value.batches.single().summary)
    }

    @Test
    fun severalVideosGetOneTypeWithoutShowAndMayBeLeftUncategorized() = runTest {
        val fake = Fake()
        val vm = vm(fake, Reports())
        vm.upload(lounge, listOf(video("a.mp4"), video("b.mkv")))
        val q = vm.state.value.question!!
        assertEquals(
            "2 videos: what kind are they? They all get this type (show episodes: add them one at a time, or set them on each item's page" +
                " later). They are uploading meanwhile.",
            q.question,
        )
        assertFalse(q.types.any { it.type == "show" })
        vm.leaveUncategorized()
        until { !vm.state.value.running }
        assertEquals("uncategorized", fake.completes["a.mp4"]!!["mediaType"]!!.jsonPrimitive.content)
        assertEquals(listOf("uncategorized", "uncategorized"), fake.playlistAdds.map { it.third!!.mediaType })
    }

    @Test
    fun cancelInTheTypeQuestionStopsTheBatch() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports)
        vm.upload(lounge, listOf(video("a.mp4"), audio("b.mp3")))
        idle()
        vm.cancelType()
        until { !vm.state.value.running }
        idle()
        assertTrue(vm.state.value.batches.isEmpty())
        assertTrue(fake.playlistAdds.isEmpty())
        assertTrue(fake.completes.isEmpty())
        assertEquals(listOf("Upload cancelled." to false), reports.lines)
        assertFalse(vm.state.value.running)
    }

    @Test
    fun cancelInTheBoxStopsTheBatchAndItsQuestion() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports)
        vm.upload(lounge, listOf(video("a.mp4")))
        idle()
        assertNotNull(vm.state.value.question)
        vm.cancel(vm.state.value.batches.single().id)
        until { !vm.state.value.running }
        assertNull(vm.state.value.question)
        assertTrue(vm.state.value.batches.isEmpty())
        assertEquals(listOf("Upload cancelled." to false), reports.lines)
    }

    @Test
    fun theServerAskingForATypeOpensTheClassifyQuestion() = runTest {
        val fake = Fake()
        fake.needsType += "item-a.mp3"
        val vm = vm(fake, Reports())
        vm.upload(lounge, listOf(audio("a.mp3"), audio("b.mp3")))
        until { vm.state.value.question != null }
        val q = vm.state.value.question!!
        assertEquals("a.mp3: what kind of video is this? It needs a type before it goes into a library.", q.question)
        assertEquals("Add to library", q.submitLabel)
        assertEquals("movie", q.fields.mediaType, "the server's suggestion")
        vm.submitType()
        until { !vm.state.value.running }
        assertEquals(Triple("p1", "item-a.mp3", MediaTypeChoice("movie")), fake.playlistAdds[0])
        // cancelled: uploaded, not added
        fake.playlistAdds.clear()
        fake.needsType += "item-c.mp3"
        vm.upload(lounge, listOf(audio("c.mp3")))
        until { vm.state.value.question != null }
        vm.cancelType()
        until { !vm.state.value.running }
        val box = vm.state.value.batches.last()
        assertEquals("Uploaded, not added (no type chosen)", box.lines.single().text)
        assertEquals("0 files added to Lounge.", box.summary)
    }

    @Test
    fun failuresAreNamedAndTheBoxStays() = runTest {
        val fake = Fake()
        fake.refuse += "bad.mp3"
        val reports = Reports()
        val vm = vm(fake, reports)
        vm.upload(lounge, listOf(audio("bad.mp3"), audio("ok.mp3")))
        until { !vm.state.value.running }
        val box = vm.state.value.batches.single()
        assertEquals("Failed: Can't read bad.mp3", box.lines[0].text)
        assertTrue(box.lines[0].error)
        assertEquals("1 file added to Lounge. Not added: bad.mp3: Can't read bad.mp3", box.summary)
        assertTrue(box.error)
        assertEquals(true, reports.lines.single().second)
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, vm.state.value.batches.size, "kept until closed")
        vm.close(box.id)
        assertTrue(vm.state.value.batches.isEmpty())
    }

    @Test
    fun libraryViewsGiveTheirTypeAndSkipWhatDoesntFit() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports)
        val movies = UploadTarget.Library(LibraryTarget.MOVIES)
        vm.upload(movies, listOf(video("film.mp4"), audio("song.mp3")))
        assertNull(vm.state.value.question, "no question: the view gives the type")
        assertEquals("Uploading to Movies", vm.state.value.batches.single().title)
        assertEquals(listOf("film.mp4"), vm.state.value.batches.single().lines.map { it.name })
        until { !vm.state.value.running }
        assertEquals("movie", fake.completes["film.mp4"]!!["mediaType"]!!.jsonPrimitive.content)
        assertEquals("1 file added to Movies. Not added: song.mp3: Only video files can go in Movies", vm.state.value.batches.single().summary)
        assertEquals(listOf<UploadTarget>(movies), reports.changed)
        // nothing that fits: only the report
        vm.upload(movies, listOf(audio("x.mp3")))
        assertEquals("Not added: x.mp3: Only video files can go in Movies" to true, reports.lines.last())
        assertEquals(1, vm.state.value.batches.size)
        // All My Songs: audio and music videos
        vm.upload(UploadTarget.Library(LibraryTarget.SONGS), listOf(audio("s.mp3"), video("mv.mp4")))
        until { !vm.state.value.running }
        assertEquals("audio", fake.completes["s.mp3"]!!["mediaType"]!!.jsonPrimitive.content)
        assertEquals("music_video", fake.completes["mv.mp4"]!!["mediaType"]!!.jsonPrimitive.content)
    }

    @Test
    fun aPrecheckHitThatNeedsATypeIsAddedWithTheViewsType() = runTest {
        val fake = Fake()
        fake.precheckClassify += "old.mp4"
        val vm = vm(fake, Reports())
        // (plain http: no content id is sent, but the fake answers the start as a pre-check hit anyway)
        vm.upload(UploadTarget.Library(LibraryTarget.VIDEOS), listOf(video("old.mp4")))
        until { !vm.state.value.running }
        assertEquals(listOf("item-old.mp4" to MediaTypeChoice("video")), fake.libraryAdds)
        assertEquals("1 file added to Videos.", vm.state.value.batches.single().summary)
    }

    @Test
    fun showsAskForEveryEpisodeWhileTheFilesUpload() = runTest {
        val fake = Fake()
        val vm = vm(fake, Reports())
        vm.upload(UploadTarget.Library(LibraryTarget.SHOWS, "Open Show"), listOf(video("Name S01E01.mp4"), video("extra.mp4"), audio("a.mp3")))
        val e = assertNotNull(vm.state.value.episodes)
        assertEquals("Show episodes", e.title)
        assertEquals("Which show and episode is each file? They are uploading meanwhile.", e.intro)
        assertTrue(e.showAll)
        assertEquals(
            listOf(EpisodeRow("Name S01E01.mp4", "Name", "1", "1"), EpisodeRow("extra.mp4", "Open Show", "", "")),
            e.rows,
        )
        assertEquals("", e.allName)
        until { vm.state.value.batches.single().lines[0].text == "Finishing…" }
        assertNull(fake.completes["Name S01E01.mp4"], "waits for the answer")
        vm.submitEpisodes()
        assertEquals("extra.mp4 needs an episode number.", vm.state.value.episodes!!.error)
        vm.setAllShowName("The Show")
        assertEquals(listOf("The Show", "The Show"), vm.state.value.episodes!!.rows.map { it.showName })
        vm.setEpisodeSeason(1, "2")
        vm.setEpisodeNumber(1, "7")
        vm.submitEpisodes()
        assertNull(vm.state.value.episodes)
        until { !vm.state.value.running }
        val show = fake.completes["extra.mp4"]!!
        assertEquals("show", show["mediaType"]!!.jsonPrimitive.content)
        assertEquals(
            Json.parseToJsonElement("""{"name":"The Show","season":2,"episode":7}"""),
            show["show"],
        )
        assertEquals("2 files added to Shows. Not added: a.mp3: Only video files can go in Shows", vm.state.value.batches.single().summary)
        // one file: no "Show name for all"; Cancel stops it
        vm.upload(UploadTarget.Library(LibraryTarget.SHOWS), listOf(video("x.mp4")))
        assertEquals("Which show and episode is this? It is uploading meanwhile.", vm.state.value.episodes!!.intro)
        assertFalse(vm.state.value.episodes!!.showAll)
        vm.cancelEpisodes()
        until { !vm.state.value.running }
        assertNull(fake.completes["x.mp4"])
        assertEquals(1, vm.state.value.batches.size)
    }

    @Test
    fun roomRequestsAreUploadedThenRequested() = runTest {
        val fake = Fake()
        val reports = Reports()
        val vm = vm(fake, reports)
        val sent = mutableListOf<JsonObject>()
        val answers = ArrayDeque(listOf("queued", "suggested"))
        vm.upload(UploadTarget.Room("r1"), listOf(audio("a.mp3"), ByteArrayUploadSource("notes.txt", ByteArray(3), 0, "text/plain"), video("v.mp4"))) { msg ->
            sent += msg
            buildJsonObject { put("state", answers.removeFirst()) }
        }
        until { !vm.state.value.running }
        assertNull(vm.state.value.question, "no type question for requests")
        val box = vm.state.value.batches.single()
        assertEquals("Uploading requests", box.title)
        assertEquals(listOf("Requested", "Suggested"), box.lines.map { it.text })
        assertEquals("r1", fake.starts["a.mp3"]!!["roomId"]!!.jsonPrimitive.content)
        assertEquals("false", fake.starts["a.mp3"]!!["addToLibrary"]!!.jsonPrimitive.content)
        assertEquals(listOf("queue.add", "queue.add"), sent.map { it["type"]!!.jsonPrimitive.content })
        assertEquals("2 files requested. Not requested: notes.txt: not an audio or video file", box.summary)
        // only non-media: just the report
        vm.upload(UploadTarget.Room("r1"), listOf(ByteArrayUploadSource("x.pdf", ByteArray(3), 0, "application/pdf"))) { error("not sent") }
        assertEquals("Not requested: x.pdf: not an audio or video file" to true, reports.lines.last())
    }

    @Test
    fun theProgressForTheSystemNotification() = runTest {
        val fake = Fake()
        val vm = vm(fake, Reports())
        vm.upload(lounge, listOf(video("a.mp4"), audio("b.mp3")))
        until { vm.state.value.batches.single().lines[0].text == "Finishing…" }
        // the video waits for its type: sent, not finished
        val s = vm.state.value
        assertTrue(s.running)
        assertEquals(20, s.totalBytes)
        assertEquals(2, s.filesLeft)
        assertEquals("Uploading 2 files · 50%", s.notificationText)
        vm.setType("video")
        vm.submitType()
        until { !vm.state.value.running }
        assertFalse(vm.state.value.running)
        assertEquals(0, vm.state.value.totalBytes)
    }

    @Test
    fun stopCancelsEverything() = runTest {
        val fake = Fake()
        val vm = vm(fake, Reports())
        vm.upload(lounge, listOf(video("a.mp4")))
        idle()
        vm.stop()
        idle()
        assertEquals(UploadsState(), vm.state.value)
        vm.upload(lounge, listOf(audio()))
        assertTrue(vm.state.value.batches.isEmpty(), "nothing after stop")
    }
}
