package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminSetting
import io.siggi.togethertunes.shared.admin.CardImage
import io.siggi.togethertunes.shared.admin.CardOutput
import io.siggi.togethertunes.shared.admin.CardScreen
import io.siggi.togethertunes.shared.admin.CardWarning
import io.siggi.togethertunes.shared.admin.CardsInfo
import io.siggi.togethertunes.shared.admin.ConnectionTest
import io.siggi.togethertunes.shared.admin.EncodingInfo
import io.siggi.togethertunes.shared.admin.FontChoice
import io.siggi.togethertunes.shared.admin.FontChoices
import io.siggi.togethertunes.shared.admin.FontUpload
import io.siggi.togethertunes.shared.admin.FontsInfo
import io.siggi.togethertunes.shared.admin.ScriptFont
import io.siggi.togethertunes.shared.admin.ServerAdminApi
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.SettingsResponse
import io.siggi.togethertunes.shared.admin.StorageStatus
import io.siggi.togethertunes.shared.admin.UncoveredChar
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.ForbiddenException
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.asStoreBuild
import io.siggi.togethertunes.shared.jobs.AdminJobsApi
import io.siggi.togethertunes.shared.jobs.JobDetail
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobPage
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Administration's server half over a fake server: settings with storage and the service box, fonts, card images, and Jobs. */
@OptIn(ExperimentalCoroutinesApi::class)
class AdminServerViewModelTest {
    class FakeServerApi : ServerAdminApi {
        val calls = mutableListOf<String>()
        var forbidden = false
        var settings = mutableListOf(
            setting("registration.mode", "enum", "\"closed\"", group = "accounts", options = listOf("open", "invite", "closed")),
            setting("guests.canRequestLibrary", "boolean", "true", group = "guests"),
            setting("guests.canUpload", "boolean", "true", "false", group = "guests"),
            setting("youtube.serviceUrl", "string", null),
            setting("youtube.serviceToken", "secret", null, isSet = false),
            setting("ingest.workers", "integer", "6"),
            setting("output.profile", "enum", "\"720p30\"", group = "output", options = listOf("720p30", "1080p30")),
            setting("output.videoBitrateKbps", "integer", null, group = "output"),
            setting("cards.font", "string", null, group = "fonts"),
        )
        var reencode = 9
        var service = ServiceStatus(configured = true, reachable = true, updating = false, activeJobs = 0)
        var fonts = FontsInfo(
            "bundled", true, "jp",
            listOf(ScriptFont("thai", "Noto Sans Thai", listOf("THAI"), size = 37780, status = "installed"), ScriptFont("cjk", "Noto Sans CJK JP", listOf("HAN"), size = 4533028)),
            4570808, 4533028,
            FontChoices(FontChoice("bundled", "DejaVu Sans (built in)"), listOf("Liberation Sans"), listOf(FontUpload("up1", "My Font", 1000, "upload:up1"))),
            listOf(UncoveredChar("ก", "U+0E01", "THAI", 2, "thai"), UncoveredChar("x", "U+1234", "X", 1)),
        )
        var cards = CardsInfo(
            CardOutput("720p30", 1280, 720),
            listOf(
                CardScreen("paused", "Paused", CardImage(1920, 1080, "png", 10, 77, "/api/admin/cards/paused/image"), warnings = listOf(CardWarning("small", "Smaller than the output."))),
                CardScreen("idle", "Queue is empty"),
            ),
        )

        private fun check(call: String) {
            calls += call
            if (forbidden) throw ForbiddenException("forbidden", "Forbidden")
        }

        private fun response(adjusted: List<String>? = null) = SettingsResponse(settings.toList(), adjusted, purchaseDataRemoval = false)

        override suspend fun settings(): SettingsResponse {
            check("settings")
            return response()
        }

        override suspend fun patchSettings(changes: JsonObject): SettingsResponse {
            check("patch $changes")
            val adjusted = mutableListOf<String>()
            for ((k, v) in changes) {
                val i = settings.indexOfFirst { it.key == k }
                if (i < 0) continue
                val s = settings[i]
                if (s.type == "secret") {
                    settings[i] = s.copy(isSet = v !is JsonNull)
                } else {
                    settings[i] = s.copy(value = if (v is JsonNull) s.default else v)
                }
                if (k == "guests.canRequestLibrary" && v == JsonPrimitive(false)) {
                    val u = settings.indexOfFirst { it.key == "guests.canUpload" }
                    if (settings[u].value == JsonPrimitive(true) && "guests.canUpload" !in changes) {
                        settings[u] = settings[u].copy(value = JsonPrimitive(false))
                        adjusted += "guests.canUpload"
                    }
                }
            }
            return response(adjusted.ifEmpty { null })
        }

        override suspend fun storage(): StorageStatus {
            check("storage")
            return StorageStatus(8L shl 30, 100L shl 30, 5L shl 30, false)
        }

        override suspend fun encoding(profile: String?, videoBitrateKbps: Long?): EncodingInfo {
            check("encoding $profile $videoBitrateKbps")
            return EncodingInfo("720p30-3000k-v3", (profile ?: "720p30") + "-" + (videoBitrateKbps ?: 3000) + "k-v3", reencode)
        }

        override suspend fun serviceStatus(): ServiceStatus {
            check("service")
            return service
        }

        override suspend fun updateService(): UpdateStarted {
            check("update")
            service = service.copy(updating = true)
            return UpdateStarted(true)
        }

        override suspend fun serviceLog(): UpdateLog {
            check("log")
            return UpdateLog("line\n", true)
        }

        override suspend fun testService(url: String?, token: String?): ConnectionTest {
            check("test $url $token")
            return ConnectionTest(url, true, token != null)
        }

        override suspend fun fonts(): FontsInfo {
            check("fonts")
            return fonts
        }

        override suspend fun downloadFont(id: String) {
            check("download $id")
            fonts = fonts.copy(fonts = fonts.fonts.map { if (it.id == id) it.copy(status = "downloading") else it })
        }

        override suspend fun removeFont(id: String) {
            check("remove $id")
        }

        override suspend fun downloadAllFonts() {
            check("downloadAll")
        }

        override suspend fun uploadFont(bytes: ByteArray, contentType: String): FontUpload {
            check("uploadFont ${bytes.size} $contentType")
            return FontUpload("up2", "Other Font", bytes.size.toLong(), "upload:up2")
        }

        override suspend fun deleteFontUpload(id: String) {
            check("deleteUpload $id")
            throw ApiException(409, "font_in_use", "The font is the card font.")
        }

        override suspend fun cards(): CardsInfo {
            check("cards")
            return cards
        }

        override suspend fun putCard(screen: String, bytes: ByteArray, contentType: String): CardScreen {
            check("putCard $screen ${bytes.size} $contentType")
            val s = CardScreen(screen, "Queue is empty", CardImage(1280, 720, "jpeg", bytes.size.toLong(), 99, "/api/admin/cards/$screen/image"))
            cards = cards.copy(screens = cards.screens.map { if (it.screen == screen) s else it })
            return s
        }

        override suspend fun deleteCard(screen: String) {
            check("deleteCard $screen")
            cards = cards.copy(screens = cards.screens.map { if (it.screen == screen) it.copy(image = null) else it })
        }

        override fun absoluteUrl(path: String): String = "https://tt$path"
    }

    companion object {
        fun setting(key: String, type: String, value: String?, default: String? = value, group: String = "library", options: List<String>? = null, isSet: Boolean? = null) =
            AdminSetting(key, group, type, value?.let { ApiJson.parseToJsonElement(it) }, isSet, default?.let { ApiJson.parseToJsonElement(it) }, options)
    }

    private fun field(vm: AdminSettingsViewModel, key: String): SettingFieldView = vm.state.value.groups.flatMap { it.fields }.first { it.key == key }

    @Test
    fun settingsLoadWithTheStorageAndServiceBoxes() = runTest {
        val api = FakeServerApi()
        val vm = AdminSettingsViewModel(api, backgroundScope)
        vm.load()
        runCurrent()
        val s = vm.state.value
        assertEquals(listOf("settings", "storage", "service"), api.calls)
        assertEquals(listOf("Accounts", "Guests", "Library", "Output encoding"), s.groups.map { it.label })
        assertFalse(s.groups.flatMap { it.fields }.any { it.key == "cards.font" }, "the Fonts section has the card font")
        assertEquals("Free space on the data volume: 8 GiB of 100 GiB. Minimum: 5 GiB.", s.storageLine)
        assertEquals(ServerAdminRules.CLEANING_NOTE, s.cleaningNote)
        assertEquals("The online video service is running. 0 downloads running.", s.service.status)
        assertTrue(s.service.canUpdate && s.service.canShowLog)
        val secret = field(vm, "youtube.serviceToken")
        assertEquals("(not set)", secret.placeholder)
        assertEquals("Clear", secret.resetLabel)
        assertEquals("not set", secret.defaultLine)
        assertEquals("the profile's default", field(vm, "output.videoBitrateKbps").placeholder)
    }

    @Test
    fun aForbiddenLoadShowsTheWebsText() = runTest {
        val api = FakeServerApi().also { it.forbidden = true }
        val vm = AdminSettingsViewModel(api, backgroundScope)
        vm.load()
        runCurrent()
        assertEquals("You don't have permission for this page.", vm.state.value.error)
        assertTrue(vm.state.value.loaded)
    }

    @Test
    fun saveSendsWhatChangedWithTheCoupledSwitchesAndTheServersAdjustments() = runTest {
        val api = FakeServerApi()
        val vm = AdminSettingsViewModel(api, backgroundScope)
        vm.load()
        runCurrent()
        api.calls.clear()

        vm.save()
        assertEquals("Nothing changed.", vm.state.value.notice)
        assertTrue(api.calls.isEmpty())

        // Turning library requests off turns uploads off too, with a notice.
        vm.setChecked("guests.canRequestLibrary", false)
        assertFalse(field(vm, "guests.canUpload").draft.checked)
        assertEquals("Uploads need library requests: turned \"guests.canUpload\" off too.", vm.state.value.notice)
        // And uploads on turns library requests on again.
        vm.setChecked("guests.canUpload", true)
        assertTrue(field(vm, "guests.canRequestLibrary").draft.checked)

        vm.setText("ingest.workers", "4")
        vm.setText("youtube.serviceToken", " secret ")
        vm.save()
        runCurrent()
        assertEquals(listOf("patch {\"youtube.serviceToken\":\"secret\",\"ingest.workers\":4}", "storage"), api.calls, "in the settings' order")
        assertEquals("Saved youtube.serviceToken, ingest.workers.", vm.state.value.notice)
        assertEquals("4", field(vm, "ingest.workers").draft.text)
        assertEquals("", field(vm, "youtube.serviceToken").draft.text, "the secret field empties")
        assertEquals("set", field(vm, "youtube.serviceToken").defaultLine)

        // Both switches in one save; the companion the server adjusts on top is said (savedText, ServerAdminRulesTest).
        api.calls.clear()
        vm.setChecked("guests.canRequestLibrary", false)
        vm.save()
        runCurrent()
        assertEquals("patch {\"guests.canRequestLibrary\":false,\"guests.canUpload\":false}", api.calls[0])

        // A number that isn't one.
        vm.setText("ingest.workers", "many")
        vm.save()
        assertEquals("ingest.workers: enter a number.", vm.state.value.formError)
    }

    @Test
    fun anEncodingChangeIsAskedFirstAndResetGoesBackToTheDefault() = runTest {
        val api = FakeServerApi()
        val vm = AdminSettingsViewModel(api, backgroundScope)
        vm.load()
        runCurrent()
        api.calls.clear()

        vm.setText("output.profile", "1080p30")
        vm.save()
        runCurrent()
        assertEquals(listOf("encoding 1080p30 null"), api.calls)
        val q = assertNotNull(vm.state.value.question)
        assertTrue(q.startsWith("Change the output encoding from 720p30-3000k-v3 to 1080p30-3000k-v3?"), q)
        assertTrue(vm.state.value.saving)
        vm.answer(false)
        runCurrent()
        assertNull(vm.state.value.question)
        assertFalse(vm.state.value.saving)
        assertEquals(1, api.calls.size, "not saved")

        vm.save()
        runCurrent()
        vm.answer(true)
        runCurrent()
        assertTrue(api.calls.any { it == "patch {\"output.profile\":\"1080p30\"}" }, "${api.calls}")
        assertEquals("Saved output.profile.", vm.state.value.notice)

        // Nothing would re-encode: no question.
        api.calls.clear()
        api.reencode = 0
        vm.setText("output.videoBitrateKbps", "4000")
        vm.save()
        runCurrent()
        assertNotNull(vm.state.value.question, "a different encoding is asked even when no item would re-encode")
        vm.answer(true)
        runCurrent()

        // Default: back to the setting's default (asked again, as it changes the encoding).
        api.calls.clear()
        vm.reset("output.profile")
        runCurrent()
        assertEquals(listOf("encoding 720p30 4000"), api.calls)
        vm.answer(true)
        runCurrent()
        assertEquals("patch {\"output.profile\":null}", api.calls[1])
        assertEquals("Reset output.profile.", vm.state.value.notice)
        assertEquals("720p30", field(vm, "output.profile").draft.text)

        // A reset that doesn't touch the encoding goes at once.
        api.calls.clear()
        vm.reset("ingest.workers")
        runCurrent()
        assertEquals(listOf("patch {\"ingest.workers\":null}", "storage"), api.calls)
    }

    @Test
    fun aStoreBuildHasNoServiceBoxNorTheLinkSettings() = runTest {
        asStoreBuild {
            val api = FakeServerApi()
            val vm = AdminSettingsViewModel(api, backgroundScope)
            vm.load()
            vm.show()
            runCurrent()
            val s = vm.state.value
            assertEquals(listOf("settings", "storage"), api.calls, "the service isn't asked")
            assertFalse(s.serviceShown)
            assertFalse(s.groups.flatMap { it.fields }.any { it.key.startsWith("youtube.") }, "no online video service settings")
            vm.updateService()
            vm.showServiceLog()
            vm.testService()
            runCurrent()
            assertEquals(listOf("settings", "storage"), api.calls, "its actions do nothing")
        }
    }

    @Test
    fun theServiceBoxUpdatesPollsShowsItsLogAndTestsTheFormsValues() = runTest {
        val api = FakeServerApi()
        val vm = AdminSettingsViewModel(api, backgroundScope)
        vm.load()
        vm.show()
        runCurrent()
        api.calls.clear()

        vm.updateService()
        runCurrent()
        assertEquals(listOf("update", "service"), api.calls)
        assertEquals("Update started; the new tools are tested before they are used.", vm.state.value.service.result)
        assertEquals("The online video service is updating its tools… 0 downloads running.", vm.state.value.service.status)
        assertFalse(vm.state.value.service.canUpdate)

        // Polls while it updates and the section shows.
        advanceTimeBy(AdminSettingsViewModel.POLL_MS + 1)
        runCurrent()
        assertEquals("service", api.calls.last())
        api.service = api.service.copy(updating = false)
        advanceTimeBy(AdminSettingsViewModel.POLL_MS + 1)
        runCurrent()
        assertTrue(vm.state.value.service.canUpdate)
        val n = api.calls.size
        advanceTimeBy(5 * AdminSettingsViewModel.POLL_MS)
        runCurrent()
        assertEquals(n, api.calls.size, "no polling once the update is through")

        vm.showServiceLog()
        runCurrent()
        assertEquals("(only the end of the log)\nline\n", vm.state.value.service.log)

        vm.setText("youtube.serviceUrl", " http://svc:8080 ")
        vm.testService()
        runCurrent()
        assertEquals("test http://svc:8080 null", api.calls.last())
        assertEquals("The online video service at http://svc:8080 answers but refuses the token: set its token in the Library settings to one of its tokens, or put this server's address on its allow list.", vm.state.value.service.result)
        assertFalse(vm.state.value.service.resultOk)
        vm.setText("youtube.serviceToken", "tok")
        vm.testService()
        runCurrent()
        assertTrue(vm.state.value.service.resultOk)
        vm.hide()
    }

    @Test
    fun fontsChoicesDownloadsUploadsAndPolling() = runTest {
        val api = FakeServerApi()
        val vm = AdminFontsViewModel(api, backgroundScope, timeText = { "T$it" })
        vm.load()
        vm.show()
        runCurrent()
        var s = vm.state.value
        assertEquals(listOf("bundled", "upload:up1", "system:Liberation Sans"), s.choices.map { it.value })
        assertEquals("bundled", s.selectedFont)
        assertEquals("Download all (4.5 MB)", s.downloadAllLabel)
        assertEquals(listOf("Installed", "Not downloaded"), s.fonts.map { it.status })
        assertEquals(listOf("Remove", "Download"), s.fonts.map { it.action })
        assertEquals(listOf("My Font (1 kB)"), s.uploads.map { it.line })
        assertEquals(listOf("Noto Sans Thai", "none known"), s.uncovered.map { it.font })

        api.calls.clear()
        vm.selectCardFont("system:Liberation Sans")
        vm.useCardFont()
        runCurrent()
        assertEquals("patch {\"cards.font\":\"system:Liberation Sans\"}", api.calls[0])
        assertEquals("Saved cards.font.", vm.state.value.notice)
        vm.selectCardFont("bundled")
        vm.useCardFont()
        runCurrent()
        assertTrue("patch {\"cards.font\":null}" in api.calls)
        vm.setAutoDownload(false)
        vm.setCjkVariant("kr")
        runCurrent()
        assertTrue("patch {\"fonts.autoDownload\":false}" in api.calls && "patch {\"fonts.cjkVariant\":\"kr\"}" in api.calls, "${api.calls}")

        vm.askDownloadAll()
        assertEquals("Download 1 font (4.5 MB)?", vm.state.value.question)
        vm.answerDownloadAll(false)
        assertNull(vm.state.value.question)
        assertFalse("downloadAll" in api.calls)

        // A download polls until it is through.
        api.calls.clear()
        vm.fontAction("cjk")
        runCurrent()
        assertEquals(listOf("download cjk", "fonts"), api.calls)
        s = vm.state.value
        assertEquals("Downloading…", s.fonts[1].status)
        assertFalse(s.fonts[1].actionEnabled)
        api.fonts = api.fonts.copy(fonts = api.fonts.fonts.map { it.copy(status = "installed") })
        advanceTimeBy(AdminFontsViewModel.POLL_MS + 1)
        runCurrent()
        assertEquals("Installed", vm.state.value.fonts[1].status)
        val n = api.calls.size
        advanceTimeBy(5 * AdminFontsViewModel.POLL_MS)
        runCurrent()
        assertEquals(n, api.calls.size)

        // Uploads: checked first, then sent; a refused delete shows the server's message.
        vm.uploadFont(ByteArrayUploadSource("font.woff", ByteArray(4)))
        assertEquals("Pick a TrueType or OpenType font file (.ttf or .otf).", vm.state.value.actionError)
        vm.uploadFont(ByteArrayUploadSource("font.otf", ByteArray(4)))
        runCurrent()
        assertTrue("uploadFont 4 font/otf" in api.calls)
        assertEquals("Uploaded Other Font. Pick it as the card font to use it.", vm.state.value.notice)
        vm.deleteUpload("up1")
        runCurrent()
        assertEquals("The font is the card font.", vm.state.value.actionError)
        vm.hide()
    }

    @Test
    fun cardImagesUploadReplaceAndDeleteAsked() = runTest {
        val api = FakeServerApi()
        val vm = AdminCardsViewModel(api, backgroundScope)
        vm.load()
        runCurrent()
        var s = vm.state.value
        assertTrue(s.spec.contains("at least 1280×720 (the 720p30 output)"))
        val paused = s.screens[0]
        assertEquals("Custom image, 1920×1080 PNG", paused.status)
        assertEquals("https://tt/api/admin/cards/paused/image?v=77", paused.imageUrl)
        assertEquals(listOf("Smaller than the output."), paused.warnings)
        assertEquals("Replace…", paused.uploadLabel)
        assertTrue(paused.canDelete)
        assertEquals("Upload…", s.screens[1].uploadLabel)
        assertNull(s.screens[1].imageUrl)

        vm.upload("idle", ByteArrayUploadSource("card.gif", ByteArray(3), type = "image/gif"))
        assertEquals("Pick a PNG or JPEG image.", vm.state.value.screens[1].error)
        vm.upload("idle", ByteArrayUploadSource("card.jpg", ByteArray(3)))
        runCurrent()
        assertTrue("putCard idle 3 image/jpeg" in api.calls, "${api.calls}")
        s = vm.state.value
        assertEquals("Custom image, 1280×720 JPEG", s.screens[1].status)
        assertNull(s.screens[1].error)

        vm.askDelete("paused")
        assertEquals("Delete the paused image? The built-in card is shown again.", vm.state.value.question?.second)
        vm.answerDelete(true)
        runCurrent()
        assertTrue("deleteCard paused" in api.calls)
        assertEquals("Built-in card", vm.state.value.screens[0].status)
    }

    private class FakeJobsApi : AdminJobsApi {
        val calls = mutableListOf<String>()
        val pages = mutableMapOf(
            JobListState.ACTIVE to mutableListOf(job("q1", "queued", "reencode")),
            JobListState.FAILED to mutableListOf(job("f1", "failed", "upload")),
            JobListState.DONE to mutableListOf(),
        )
        var retryFail: ApiException? = null

        override suspend fun jobs(state: String, cursor: String?, limit: Int): JobPage {
            calls += "jobs $state"
            return JobPage(pages.getValue(state).toList())
        }

        override suspend fun item(id: String): ItemDetails = error("Administration doesn't look items up")
        override suspend fun retryItem(id: String) = error("Administration retries the job")

        override suspend fun job(id: String): JobDetail {
            calls += "job $id"
            return JobDetail(id, if (id == "q1") "" else "ffmpeg failed\n")
        }

        override suspend fun retryJob(id: String) {
            calls += "retry $id"
            retryFail?.let { throw it }
            pages.getValue(JobListState.FAILED).clear()
        }

        override suspend fun cancelJob(id: String) {
            calls += "cancel $id"
            pages.getValue(JobListState.ACTIVE).clear()
        }

        companion object {
            fun job(id: String, state: String, kind: String) = JobRow(id, kind, state = state, position = 1, item = JobItem("i$id", title = "Song $id", source = "upload", status = "failed"))
        }
    }

    @Test
    fun jobsHaveLogsRetryAndCancelAsked() = runTest {
        val api = FakeJobsApi()
        val vm = EncodesViewModel(api, backgroundScope, admin = true, pollMs = 0)
        vm.show()
        runCurrent()
        var s = vm.state.value
        assertEquals(ServerAdminRules.JOBS_INTRO, s.intro)
        assertEquals("Nothing is encoding or queued.", JobRules.emptyText(JobListState.ACTIVE, true))
        val q = s.active.rows.single()
        assertTrue(q.canCancel && q.hasLog && !q.canRetry)
        val f = s.failed.rows.single()
        assertTrue(f.canRetry && !f.canCancel, "every failed job offers Retry here (an upload too)")
        assertFalse(api.calls.any { it.startsWith("item") })

        vm.toggleLog("f1")
        runCurrent()
        assertEquals("ffmpeg failed\n", vm.state.value.failed.rows.single().log)
        vm.toggleLog("q1")
        runCurrent()
        assertEquals("(no log)", vm.state.value.active.rows.single().log)
        vm.toggleLog("f1")
        assertNull(vm.state.value.failed.rows.single().log)

        vm.askCancel("q1")
        assertEquals(
            "Cancel the re-encode (new output profile) of \"Song q1\"? Only this job is dropped; the item keeps playing its current files.",
            vm.state.value.cancelQuestion?.text,
        )
        vm.answerCancel(false)
        assertFalse("cancel q1" in api.calls)
        vm.askCancel("q1")
        vm.answerCancel(true)
        runCurrent()
        assertTrue("cancel q1" in api.calls)
        s = vm.state.value
        assertEquals("Cancelled the job of \"Song q1\".", s.notice)
        assertTrue(s.active.empty)

        api.retryFail = ApiException(409, "job_superseded", "The item has a newer job.")
        vm.retry("f1")
        runCurrent()
        assertEquals("The item has a newer job.", vm.state.value.error)
        api.retryFail = null
        vm.retry("f1")
        runCurrent()
        assertEquals("Queued \"Song f1\" again.", vm.state.value.notice)
        assertTrue(vm.state.value.failed.empty)
        vm.hide()
    }

    @Test
    fun administrationShowsTheServerSectionsWithTheirCalls() = runTest {
        val people = AdminViewModelTest.FakeAdminApi()
        val host = object : AdminHost {
            override val me = io.siggi.togethertunes.shared.api.model.Me(kind = "user", id = "u1", permissions = listOf("admin.settings", "admin.jobs"))
            override fun meChanged() = Unit
            override fun signedOut() = Unit
        }
        val server = FakeServerApi()
        val vm = AdminViewModel(people, backgroundScope, host, server = server, jobs = FakeJobsApi())
        vm.open()
        runCurrent()
        assertEquals(listOf(AdminSection.SETTINGS, AdminSection.FONTS, AdminSection.CARDS, AdminSection.JOBS), vm.state.value.sections)
        assertEquals(listOf("settings", "storage", "service"), server.calls)
        vm.select(AdminSection.CARDS)
        runCurrent()
        assertEquals("cards", server.calls.last())
        assertNotNull(vm.jobs)

        // Without the server half's calls, only the people half shows.
        val bare = AdminViewModel(people, backgroundScope, host)
        bare.open()
        assertEquals(emptyList(), bare.state.value.sections)
        vm.close()
    }
}
