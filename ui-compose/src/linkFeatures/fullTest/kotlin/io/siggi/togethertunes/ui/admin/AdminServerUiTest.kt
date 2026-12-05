package io.siggi.togethertunes.ui.admin

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.AdminSetting
import io.siggi.togethertunes.shared.admin.CardImage
import io.siggi.togethertunes.shared.admin.CardOutput
import io.siggi.togethertunes.shared.admin.CardScreen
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
import io.siggi.togethertunes.shared.admin.ServiceVersions
import io.siggi.togethertunes.shared.admin.SettingsResponse
import io.siggi.togethertunes.shared.admin.StorageStatus
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.ItemDetails
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.jobs.AdminJobsApi
import io.siggi.togethertunes.shared.jobs.JobDetail
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobListState
import io.siggi.togethertunes.shared.jobs.JobPage
import io.siggi.togethertunes.shared.jobs.JobRow
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import io.siggi.togethertunes.shared.viewmodel.AdminHost
import io.siggi.togethertunes.shared.viewmodel.AdminViewModel
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** Administration's server half in Compose on a fake server: Settings with its boxes and questions, Fonts, Card images and Jobs. */
@OptIn(ExperimentalTestApi::class)
class AdminServerUiTest {
    private class FakeServer : ServerAdminApi, io.siggi.togethertunes.shared.admin.ServiceAdminApi {
        val calls = CopyOnWriteArrayList<String>()

        @Volatile var settings = listOf(
            setting("guests.canRequestLibrary", "boolean", "true", group = "guests"),
            setting("guests.canUpload", "boolean", "true", group = "guests"),
            setting("youtube.serviceUrl", "string", "\"http://svc\""),
            setting("youtube.serviceToken", "secret", null, isSet = true),
            setting("ingest.workers", "integer", "6"),
            setting("auth.loginMessage", "text", "\"\"", group = "accounts"),
            setting("output.profile", "enum", "\"720p30\"", group = "output", options = listOf("720p30", "1080p30")),
            setting("storage.minFreeBytes", "bytes", "5368709120", group = "storage"),
        )

        @Volatile var cards = CardsInfo(CardOutput("720p30", 1280, 720), listOf(CardScreen("paused", "Paused"), CardScreen("idle", "Queue is empty", CardImage(1280, 720, "png", 5, 1, "/api/admin/cards/idle/image"))))

        override suspend fun settings() = SettingsResponse(settings, purchaseDataRemoval = true)
        override suspend fun patchSettings(changes: JsonObject): SettingsResponse {
            calls += "patch $changes"
            settings = settings.map { s -> changes[s.key]?.let { v -> if (s.type == "secret") s else s.copy(value = if (v is JsonNull) s.default else v) } ?: s }
            return SettingsResponse(settings)
        }

        override suspend fun storage() = StorageStatus(4L shl 30, 100L shl 30, 5L shl 30, true)
        override suspend fun encoding(profile: String?, videoBitrateKbps: Long?) = EncodingInfo("720p30-3000k-v3", "$profile-6000k-v3", 3)
        override suspend fun serviceStatus() = ServiceStatus(true, true, versions = ServiceVersions(ytdlp = "2026.11.20", deno = "2.5"), activeJobs = 1)
        override suspend fun updateService() = UpdateStarted(false, "update already running")
        override suspend fun serviceLog() = UpdateLog("log line")
        override suspend fun testService(url: String?, token: String?): ConnectionTest {
            calls += "test $url $token"
            return ConnectionTest(url ?: "http://svc", true, true)
        }

        override suspend fun fonts() = FontsInfo(
            "bundled", true, "jp", listOf(ScriptFont("thai", "Noto Sans Thai", listOf("THAI"), size = 37780, status = "failed", error = "HTTP 404")), 37780, 37780,
            FontChoices(FontChoice("bundled", "DejaVu Sans (built in)"), listOf("Liberation Sans"), listOf(FontUpload("up1", "My Font", 1000, "upload:up1"))),
        )

        override suspend fun downloadFont(id: String) {
            calls += "download $id"
        }

        override suspend fun removeFont(id: String) = Unit
        override suspend fun downloadAllFonts() {
            calls += "downloadAll"
        }

        override suspend fun uploadFont(bytes: ByteArray, contentType: String): FontUpload {
            calls += "uploadFont $contentType"
            return FontUpload("up2", "Picked", 10, "upload:up2")
        }

        override suspend fun deleteFontUpload(id: String) = Unit
        override suspend fun cards() = cards
        override suspend fun putCard(screen: String, bytes: ByteArray, contentType: String): CardScreen {
            calls += "putCard $screen $contentType"
            val s = CardScreen(screen, "Paused", CardImage(1920, 1080, "png", 5, 2, "/api/admin/cards/$screen/image"))
            cards = cards.copy(screens = cards.screens.map { if (it.screen == screen) s else it })
            return s
        }

        override suspend fun deleteCard(screen: String) {
            calls += "deleteCard $screen"
            cards = cards.copy(screens = cards.screens.map { if (it.screen == screen) it.copy(image = null) else it })
        }

        override fun absoluteUrl(path: String) = "http://127.0.0.1:9$path"
    }

    private class FakeJobs : AdminJobsApi {
        val calls = CopyOnWriteArrayList<String>()

        @Volatile var queued = listOf(JobRow("q1", "upload", state = "queued", position = 1, createdAt = 1, item = JobItem("i1", title = "Queued song")))

        override suspend fun jobs(state: String, cursor: String?, limit: Int) = when (state) {
            JobListState.ACTIVE -> JobPage(queued)
            JobListState.FAILED -> JobPage(listOf(JobRow("f1", "youtube", state = "failed", attempts = 2, createdAt = 1, item = JobItem("i2", title = "Failed song", error = "Video unavailable"))))
            else -> JobPage()
        }

        override suspend fun item(id: String): ItemDetails = error("not used")
        override suspend fun retryItem(id: String) = error("not used")
        override suspend fun job(id: String) = JobDetail(id, "encode failed at 00:01")
        override suspend fun retryJob(id: String) {
            calls += "retry $id"
        }

        override suspend fun cancelJob(id: String) {
            calls += "cancel $id"
            queued = emptyList()
        }
    }

    private class Env {
        val server = FakeServer()
        val jobs = FakeJobs()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = object : AdminHost {
            override val me = Me(kind = "user", id = "u1", username = "alice", permissions = listOf("admin.settings", "admin.jobs"))
            override fun meChanged() = Unit
            override fun signedOut() = Unit
        }
        val people: AdminApi = java.lang.reflect.Proxy.newProxyInstance(AdminApi::class.java.classLoader, arrayOf(AdminApi::class.java)) { _, m, _ ->
            error("not used: ${m.name}")
        } as AdminApi
        val vm = AdminViewModel(people, scope, host, timeText = { "t$it" }, server = server, jobs = jobs, extraApis = io.siggi.togethertunes.shared.ExtraApis(serviceAdmin = server)).also { it.open() }
    }

    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun DesktopComposeUiTest.waitFor(tag: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun settingsWithTheBoxesTheCoupledSwitchesAndTheEncodingQuestion() = runDesktopComposeUiTest(width = 1280, height = 3000) {
        val env = Env()
        setContent { TogetherTunesTheme { Scrolling { AdminContent(env.vm, cover, wide = true) } } }
        waitFor("admin.setting.ingest.workers")
        onNodeWithTag("admin.tab.SETTINGS").assertExists()
        onNodeWithTag("admin.tab.USERS").assertDoesNotExist()
        onNodeWithTag("admin.storage.warning").assertTextContains("below the minimum", substring = true)
        onNodeWithTag("admin.service.status").assertTextEquals("The online video service is running. 1 download running.")
        onNodeWithTag("admin.service.version.0", useUnmergedTree = true).assertTextEquals("• Downloader 2026.11.20")
        onNodeWithTag("admin.setting.youtube.serviceToken.default", useUnmergedTree = true).assertTextEquals("set")
        onNodeWithTag("admin.setting.storage.minFreeBytes.default", useUnmergedTree = true).assertTextEquals("default: 5 GiB")

        // Test connection with the form's URL; Update now says why nothing started.
        onNodeWithTag("admin.setting.youtube.serviceUrl.input").performTextReplacement("http://other")
        onNodeWithTag("admin.service.test").performClick()
        waitFor("admin.service.result")
        onNodeWithTag("admin.service.result").assertTextEquals("OK: the online video service at http://other answers and accepts this server.")
        assertTrue("test http://other null" in env.server.calls, "${env.server.calls}")
        onNodeWithTag("admin.service.update").performClick()
        waitUntil(timeoutMillis = 5_000) { runCatching { onNodeWithTag("admin.service.result").assertTextEquals("No update started: update already running.") }.isSuccess }
        onNodeWithTag("admin.service.log").performClick()
        waitFor("admin.service.logText")

        // Library requests off turns guest uploads off too.
        onNodeWithTag("admin.setting.guests.canRequestLibrary.input").performScrollTo().performClick()
        waitFor("admin.settings.notice")
        onNodeWithTag("admin.settings.notice").assertTextEquals("Uploads need library requests: turned \"guests.canUpload\" off too.")
        onNodeWithTag("admin.setting.ingest.workers.input").performTextReplacement("4")
        onNodeWithTag("admin.settings.save").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { env.server.calls.any { it.startsWith("patch") } }
        assertTrue(env.server.calls.any { it == "patch {\"guests.canRequestLibrary\":false,\"guests.canUpload\":false,\"youtube.serviceUrl\":\"http://other\",\"ingest.workers\":4}" }, "${env.server.calls}")
        waitForIdle()
        onNodeWithTag("admin.settings.notice").assertTextContains("Saved guests.canRequestLibrary", substring = true)
        screenshot("admin-settings.png")

        // The output encoding is asked about first.
        onNodeWithTag("admin.setting.output.profile.input").performScrollTo().performClick()
        onNodeWithTag("admin.setting.output.profile.input.1080p30").performClick()
        onNodeWithTag("admin.settings.save").performScrollTo().performClick()
        waitFor("admin.settings.question.text")
        onNodeWithTag("admin.settings.question.text").assertTextContains("3 items will re-encode", substring = true)
        onNodeWithTag("admin.settings.question.ok").assertTextEquals("Change").performClick()
        waitUntil(timeoutMillis = 5_000) { "patch {\"output.profile\":\"1080p30\"}" in env.server.calls }

        // Default on a field.
        onNodeWithTag("admin.setting.ingest.workers.reset").performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) { "patch {\"ingest.workers\":null}" in env.server.calls }
        env.scope.cancel()
    }

    @Test
    fun fontsAndCardImages() = runDesktopComposeUiTest(width = 1280, height = 2400) {
        val env = Env()
        val picked = CopyOnWriteArrayList<AdminFileKind>()
        val picker = AdminFilePicker { kind, done ->
            picked += kind
            done(if (kind == AdminFileKind.FONT) ByteArrayUploadSource("font.ttf", ByteArray(8)) else ByteArrayUploadSource("card.png", ByteArray(8), type = "image/png"))
        }
        setContent { TogetherTunesTheme { CompositionLocalProvider(LocalAdminFilePicker provides picker) { Scrolling { AdminContent(env.vm, cover, wide = true) } } } }
        waitFor("admin.setting.ingest.workers")

        onNodeWithTag("admin.tab.FONTS").performClick()
        waitFor("admin.font.thai")
        onNodeWithTag("admin.font.thai.status").assertTextEquals("Failed: HTTP 404")
        onNodeWithTag("admin.fonts.covered").assertExists()
        onNodeWithTag("admin.fonts.all").performClick()
        onNodeWithTag("admin.fonts.question.text").assertTextEquals("Download 1 font (38 kB)?")
        onNodeWithTag("admin.fonts.question.ok").performClick()
        waitUntil(timeoutMillis = 5_000) { "downloadAll" in env.server.calls }
        onNodeWithTag("admin.fonts.upload").performClick()
        waitFor("admin.fonts.notice")
        onNodeWithTag("admin.fonts.notice").assertTextEquals("Uploaded Picked. Pick it as the card font to use it.")
        assertTrue("uploadFont font/ttf" in env.server.calls)
        onNodeWithTag("admin.fonts.card").performClick()
        onNodeWithTag("admin.fonts.card.system:Liberation Sans").performClick()
        onNodeWithTag("admin.fonts.use").performClick()
        waitUntil(timeoutMillis = 5_000) { "patch {\"cards.font\":\"system:Liberation Sans\"}" in env.server.calls }
        screenshot("admin-fonts.png")

        onNodeWithTag("admin.tab.CARDS").performClick()
        waitFor("admin.card.paused")
        onNodeWithTag("admin.card.idle.status", useUnmergedTree = true).assertTextEquals("Custom image, 1280×720 PNG")
        onNodeWithTag("admin.card.paused.delete").assertDoesNotExist()
        onNodeWithTag("admin.card.paused.upload").performClick()
        waitFor("admin.card.paused.delete")
        assertTrue("putCard paused image/png" in env.server.calls)
        onNodeWithTag("admin.card.idle.delete").performScrollTo().performClick()
        onNodeWithTag("admin.cards.question.text").assertTextEquals("Delete the queue is empty image? The built-in card is shown again.")
        onNodeWithTag("admin.cards.question.ok").performClick()
        waitUntil(timeoutMillis = 5_000) { "deleteCard idle" in env.server.calls }
        assertTrue(picked == listOf(AdminFileKind.FONT, AdminFileKind.CARD_IMAGE))
        env.scope.cancel()
    }

    @Test
    fun jobsWithLogsRetryAndCancel() = runDesktopComposeUiTest(width = 1280, height = 1600) {
        val env = Env()
        val opened = CopyOnWriteArrayList<Route>()
        setContent { TogetherTunesTheme { Scrolling { AdminContent(env.vm, cover, wide = true, onOpen = { opened += it }) } } }
        waitFor("admin.setting.ingest.workers")
        onNodeWithTag("admin.tab.JOBS").performClick()
        waitFor("encodes.job.q1")
        onNodeWithTag("encodes.job.f1.retry").assertExists()
        onNodeWithTag("encodes.job.q1.retry").assertDoesNotExist()
        onNodeWithTag("encodes.job.f1.log").performClick()
        waitFor("encodes.job.f1.logText")
        onNodeWithTag("encodes.job.f1.logText", useUnmergedTree = true).assertTextEquals("encode failed at 00:01")
        onNodeWithTag("encodes.job.q1.cancel").performClick()
        onNodeWithTag("encodes.cancel.text").assertTextEquals("Cancel the upload of \"Queued song\"? The item becomes failed; you can retry it from the Failed list.")
        screenshot("admin-jobs.png")
        onNodeWithTag("encodes.cancel.ok").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("encodes.job.q1").fetchSemanticsNodes().isEmpty() }
        assertTrue("cancel q1" in env.jobs.calls)
        onNodeWithTag("encodes.job.f1.retry").performClick()
        waitUntil(timeoutMillis = 5_000) { "retry f1" in env.jobs.calls }
        onNodeWithTag("encodes.job.f1.item").performClick()
        assertTrue(opened == listOf<Route>(Route.Item("i2")), "$opened")
        env.scope.cancel()
    }

    @Test
    fun theNarrowSettingsAndANoPickerUpload() = runDesktopComposeUiTest(width = 420, height = 2400) {
        val env = Env()
        setContent { TogetherTunesTheme { Scrolling { AdminContent(env.vm, cover, wide = false) } } }
        waitFor("admin.setting.ingest.workers")
        screenshot("admin-settings-narrow.png")
        env.vm.select(io.siggi.togethertunes.shared.viewmodel.AdminSection.FONTS)
        waitFor("admin.font.thai")
        onNodeWithTag("admin.fonts.upload").assertIsNotEnabled()
        env.scope.cancel()
    }

    @Composable
    private fun Scrolling(content: @Composable () -> Unit) {
        Column(Modifier.verticalScroll(rememberScrollState())) { content() }
    }

    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }

    private companion object {
        fun setting(key: String, type: String, value: String?, default: String? = value, group: String = "library", options: List<String>? = null, isSet: Boolean? = null) =
            AdminSetting(key, group, type, value?.let { ApiJson.parseToJsonElement(it) }, isSet, default?.let { ApiJson.parseToJsonElement(it) }, options)
    }
}
