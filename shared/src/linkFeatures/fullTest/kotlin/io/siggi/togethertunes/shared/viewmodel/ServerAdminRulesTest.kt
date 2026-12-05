package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminSetting
import io.siggi.togethertunes.shared.admin.CardImage
import io.siggi.togethertunes.shared.admin.CardOutput
import io.siggi.togethertunes.shared.admin.CardScreen
import io.siggi.togethertunes.shared.admin.CardSize
import io.siggi.togethertunes.shared.admin.CardsInfo
import io.siggi.togethertunes.shared.admin.ConnectionTest
import io.siggi.togethertunes.shared.admin.EncodingInfo
import io.siggi.togethertunes.shared.admin.FontChoice
import io.siggi.togethertunes.shared.admin.FontChoices
import io.siggi.togethertunes.shared.admin.FontUpload
import io.siggi.togethertunes.shared.admin.FontsInfo
import io.siggi.togethertunes.shared.admin.ScriptFont
import io.siggi.togethertunes.shared.admin.ServiceLastUpdate
import io.siggi.togethertunes.shared.admin.ServiceProviders
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.ServiceVersions
import io.siggi.togethertunes.shared.admin.StorageStatus
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.jobs.JobItem
import io.siggi.togethertunes.shared.jobs.JobRow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Administration's server half without UI: `storage.test.mjs`, `fonts.test.mjs`, `customcards.test.mjs`, the service box of `admin-tools.test.mjs` (in the app's generic words), and the settings form. */
class ServerAdminRulesTest {
    private val gib = 1024L * 1024 * 1024
    private val r = ServerAdminRules

    @Test
    fun gibInBytesOutAndBack() {
        assertEquals("5", r.formatGib(5 * gib))
        assertEquals("0", r.formatGib(0))
        assertEquals("1.5", r.formatGib(3 * gib / 2))
        assertEquals("0.115", r.formatGib(123456789))
        assertEquals(5 * gib, r.parseGib("5"))
        assertEquals(gib / 2, r.parseGib(" 0.5 "))
        assertEquals(0, r.parseGib("0"))
        assertNull(r.parseGib(""))
        assertNull(r.parseGib("lots"))
        assertEquals(107374182L, r.parseGib("0.1"), "whole bytes")
    }

    @Test
    fun theStorageBox() {
        assertEquals(
            "Free space on the data volume: 8 GiB of 100 GiB. Minimum: 5 GiB.",
            r.storageLine(StorageStatus(8 * gib, 100 * gib, 5 * gib, false)),
        )
        assertNull(r.storageWarning(StorageStatus(8 * gib, 100 * gib, 5 * gib, false)))
        val low = r.storageWarning(StorageStatus(4 * gib, 100 * gib, 5 * gib, true))!!
        assertTrue("below the minimum" in low && "uploads and links are refused" in low, low)
        assertTrue("Minimum: off" in r.storageLine(StorageStatus(gib, 2 * gib, 0, false)))
        assertTrue("unknown" in r.storageLine(StorageStatus(minFreeBytes = 5 * gib)))
    }

    private val status = ServiceStatus(
        configured = true, reachable = true,
        versions = ServiceVersions("2026.11.20", "0.3.1", "1.2.2", "1.2.2", "2.5.6", "N-12345", "nightly"),
        providers = ServiceProviders(1, 1), updating = false, staging = false,
        lastUpdate = ServiceLastUpdate("2026-11-28T04:00:00+00:00", "up_to_date"), activeJobs = 2,
    )

    @Test
    fun theServiceBoxInGenericWords() {
        assertTrue(ServiceBoxRules.serviceStatusText(ServiceStatus()).startsWith("No online video service is set"))
        assertEquals("The online video service can't be reached: connection refused", ServiceBoxRules.serviceStatusText(ServiceStatus(true, false, "connection refused")))
        assertEquals("The online video service is running. 2 downloads running.", ServiceBoxRules.serviceStatusText(status))
        assertEquals("The online video service is updating its tools… 1 download running.", ServiceBoxRules.serviceStatusText(status.copy(updating = true, activeJobs = 1)))
        assertTrue(ServiceBoxRules.updating(status.copy(updating = true)))
        assertFalse(ServiceBoxRules.updating(status))
        assertEquals(
            listOf("Downloader 2026.11.20 (nightly)", "Downloader challenge solver 0.3.1", "Token provider plugin 1.2.2", "Token provider 1.2.2", "JavaScript runtime 2.5.6", "Media tools N-12345"),
            ServiceBoxRules.versionLines(status),
        )
        assertEquals(emptyList(), ServiceBoxRules.versionLines(ServiceStatus(true, false)))
        assertEquals("Token provider ready.", ServiceBoxRules.providerText(status))
        assertEquals("Token providers ready: 1 of 2.", ServiceBoxRules.providerText(status.copy(providers = ServiceProviders(1, 2))))
        assertEquals("No token provider is running.", ServiceBoxRules.providerText(status.copy(providers = ServiceProviders(0, 0))))
        assertNull(ServiceBoxRules.providerText(ServiceStatus(true, true)))
        assertEquals("Last update 2026-11-28T04:00:00+00:00: already up to date." to false, ServiceBoxRules.lastUpdateText(status))
        val failing = ServiceBoxRules.lastUpdateText(status.copy(lastUpdate = ServiceLastUpdate(result = "failing")))!!
        assertTrue(failing.second)
        assertTrue("even the newest tools fail their self-test" in failing.first)
        assertTrue("so the current ones stay" in ServiceBoxRules.lastUpdateText(status.copy(lastUpdate = ServiceLastUpdate(result = "rejected")))!!.first)
        assertTrue("updated to newer tools" in ServiceBoxRules.lastUpdateText(status.copy(lastUpdate = ServiceLastUpdate(result = "updated")))!!.first)
        assertNull(ServiceBoxRules.lastUpdateText(ServiceStatus(true, true)))

        assertTrue(ServiceBoxRules.startedText(UpdateStarted(true)).startsWith("Update started"))
        assertEquals("No update started: update already running.", ServiceBoxRules.startedText(UpdateStarted(false, "update already running")))
        assertEquals("No update started.", ServiceBoxRules.startedText(UpdateStarted(false)))
        assertEquals("The online video service hasn't updated its tools yet.", ServiceBoxRules.logText(UpdateLog()))
        assertEquals("a\nb\n", ServiceBoxRules.logText(UpdateLog("a\nb\n")))
        assertEquals("(only the end of the log)\nend\n", ServiceBoxRules.logText(UpdateLog("end\n", true)))
        assertEquals("OK: the online video service at http://yt:8080 answers and accepts this server." to true, ServiceBoxRules.testText(ConnectionTest("http://yt:8080", true, true, 404)))
        val refused = ServiceBoxRules.testText(ConnectionTest("http://yt:8080", true, false, 401))
        assertFalse(refused.second)
        assertTrue(refused.first.startsWith("The online video service at http://yt:8080 answers but refuses the token"), refused.first)
        assertEquals("Can't reach the online video service at http://yt:8080: connection refused." to false, ServiceBoxRules.testText(ConnectionTest("http://yt:8080", false, error = "connection refused")))
        assertEquals("Can't reach the online video service: no answer.", ServiceBoxRules.testText(ConnectionTest(reachable = false)).first)
        assertEquals("Unexpected answer (HTTP 500)" to false, ServiceBoxRules.testText(ConnectionTest(reachable = true, httpStatus = 500, error = "Unexpected answer (HTTP 500)")))

        // No plugin or runtime names, and (the app's rule) no service names.
        for (line in ServiceBoxRules.versionLines(status) + listOfNotNull(ServiceBoxRules.providerText(status), ServiceBoxRules.serviceStatusText(status), ServiceBoxRules.SERVICE_INTRO, ServiceBoxRules.SERVICE_TITLE)) {
            assertFalse(Regex("bgutil|deno|PO token|youtube|yt-dlp", RegexOption.IGNORE_CASE).containsMatchIn(line), line)
        }
    }

    private fun fonts(cardFont: String = "bundled", fonts: List<ScriptFont>? = null) = FontsInfo(
        cardFont, true, "jp",
        fonts ?: listOf(ScriptFont("thai", "Noto Sans Thai", listOf("THAI"), size = 37780, status = "installed"), ScriptFont("cjk-jp", "Noto Sans CJK JP", listOf("HAN"), size = 4533028)),
        4570808, 4533028,
        FontChoices(FontChoice("bundled", "DejaVu Sans (built in)"), listOf("Liberation Sans"), listOf(FontUpload("0123456789abcdef", "My Font", 1000, "upload:0123456789abcdef"))),
    )

    @Test
    fun fontsSizesStatusesAndChoices() {
        assertEquals("38 kB", r.formatSize(37780))
        assertEquals("4.5 MB", r.formatSize(4533028))
        assertEquals("1 kB", r.formatSize(10))
        val t = { ms: Long -> "T$ms" }
        assertEquals("Installed", r.fontStatusText(ScriptFont("a", status = "installed"), t))
        assertEquals("Not downloaded", r.fontStatusText(ScriptFont("a"), t))
        assertEquals("Downloading…", r.fontStatusText(ScriptFont("a", status = "downloading"), t))
        assertEquals("Failed: HTTP 404 (retrying at T5)", r.fontStatusText(ScriptFont("a", status = "failed", error = "HTTP 404", retryAt = 5), t))
        assertEquals("Failed: bad", r.fontStatusText(ScriptFont("a", status = "failed", error = "bad"), t))

        assertEquals(listOf("bundled", "upload:0123456789abcdef", "system:Liberation Sans"), r.cardFontChoices(fonts()).map { it.value })
        assertEquals(listOf("DejaVu Sans (built in)", "My Font (uploaded)", "Liberation Sans (installed)"), r.cardFontChoices(fonts()).map { it.label })
        assertNull(r.cardFontSetting("bundled"))
        assertEquals("system:Liberation Sans", r.cardFontSetting("system:Liberation Sans"))
        assertTrue("not available" in r.cardFontChoices(fonts("upload:ffffffffffffffff")).last().label)

        assertEquals("Download 1 font (4.5 MB)?", r.downloadAllText(fonts()))
        assertFalse(r.fontsBusy(fonts()))
        assertTrue(r.fontsBusy(fonts(fonts = listOf(ScriptFont("x", status = "queued")))))
        assertEquals(listOf("jp", "kr", "sc", "tc"), r.CJK_VARIANTS.map { it.first })

        assertNull(r.checkFont("A.TTF", 10))
        assertNull(r.checkFont("b.otf", 10))
        assertEquals("Pick a TrueType or OpenType font file (.ttf or .otf).", r.checkFont("c.woff", 10))
        assertEquals("The font is larger than 32 MiB.", r.checkFont("c.ttf", r.MAX_FONT_BYTES + 1))
        assertEquals("font/otf", r.fontType("x.otf", ""))
        assertEquals("font/ttf", r.fontType("x.ttf", "application/octet-stream"))
    }

    @Test
    fun customCards() {
        assertTrue("16:9, at least 1920×1080 (the 1080p30 output)" in r.specText(CardOutput("1080p30", 1920, 1080)))
        assertTrue("no text drawn" in r.specText(CardOutput("720p30", 1280, 720)))
        val image = CardImage(1920, 1080, "png", 1, 1, "/x")
        assertEquals("Custom image, 1920×1080 PNG", r.screenStatus(CardScreen("idle", "Queue is empty", image)))
        assertEquals("Room's image, 1920×1080 PNG", r.screenStatus(CardScreen("idle", "Queue is empty", image), room = true))
        assertEquals("Server's image, 1280×720", r.screenStatus(CardScreen("idle", "x", server = CardSize(1280, 720)), room = true))
        assertEquals("Built-in card", r.screenStatus(CardScreen("idle", "x", server = CardSize(1280, 720))))
        assertEquals("Built-in card", r.screenStatus(CardScreen("gap", "x"), room = true))

        val output = CardOutput("720p30", 1280, 720)
        val withImage = listOf(CardScreen("idle", "x", CardImage(1, 1, "png", 1, 1, "")))
        assertNull(r.roomNote(CardsInfo(output, withImage, applies = true)))
        assertNull(r.roomNote(CardsInfo(output, listOf(CardScreen("idle", "x")), applies = false)))
        assertTrue("doesn't allow" in r.roomNote(CardsInfo(output, withImage, applies = false))!!)

        assertNull(r.checkCardFile("a.png", 10, "image/png"))
        assertNull(r.checkCardFile("a.jpg", 10, "image/jpeg"))
        assertNull(r.checkCardFile("A.JPEG", 10, ""))
        assertEquals("Pick a PNG or JPEG image.", r.checkCardFile("a.gif", 10, "image/gif"))
        assertEquals("The image is larger than 20 MB.", r.checkCardFile("a.png", r.MAX_CARD_BYTES + 1, "image/png"))
        assertEquals("The file is empty.", r.checkCardFile("a.png", 0, "image/png"))
        assertEquals("image/png", r.cardType("a.PNG", ""))
        assertEquals("Delete the queue is empty image? The built-in card is shown again.", r.deleteCardText("Queue is empty"))
    }

    private fun setting(key: String, type: String, value: String?, default: String? = value, group: String = "library", options: List<String>? = null, isSet: Boolean? = null) =
        AdminSetting(key, group, type, value?.let { ApiJson.parseToJsonElement(it) }, isSet, default?.let { ApiJson.parseToJsonElement(it) }, options)

    private val settings = listOf(
        setting("guests.canUpload", "boolean", "true", "false", group = "guests"),
        setting("mvfinder.maxPerHour", "integer", "15"),
        setting("output.videoBitrateKbps", "integer", null, group = "output"),
        setting("storage.minFreeBytes", "bytes", "5368709120", group = "storage"),
        setting("guests.uploadQuota", "uploadQuota", """{"perHour":3,"maxItemBytes":524288000}""", group = "guests"),
        setting("guests.nameBlocklist", "stringList", "[]", group = "guests"),
        setting("auth.loginMessage", "text", "\"\"", group = "accounts"),
        setting("mvfinder.url", "string", null),
        setting("mvfinder.headerValue", "secret", null, isSet = true),
        setting("output.profile", "enum", "\"720p30\"", group = "output", options = listOf("720p30", "1080p30")),
        setting("cards.font", "string", null, group = "fonts"),
    )

    @Test
    fun theSettingsFormDraftsDefaultsAndChanges() {
        val drafts = settings.associate { it.key to r.draftOf(it) }.toMutableMap()
        assertEquals(SettingDraft(checked = true), drafts["guests.canUpload"])
        assertEquals("15", drafts["mvfinder.maxPerHour"]!!.text)
        assertEquals("", drafts["output.videoBitrateKbps"]!!.text)
        assertEquals("5", drafts["storage.minFreeBytes"]!!.text)
        assertEquals(SettingDraft(perHour = "3", maxItemBytes = "524288000"), drafts["guests.uploadQuota"])
        assertEquals("720p30", drafts["output.profile"]!!.text)
        assertEquals("", drafts["mvfinder.headerValue"]!!.text, "a secret is never shown")

        // Nothing typed: nothing changes (also the GiB value that doesn't round-trip, and the blank secret).
        assertEquals(SettingsChanges(), r.changes(settings, drafts))

        drafts["guests.canUpload"] = SettingDraft(checked = false)
        drafts["mvfinder.maxPerHour"] = SettingDraft(text = "")
        drafts["storage.minFreeBytes"] = SettingDraft(text = "0.5")
        drafts["guests.uploadQuota"] = SettingDraft(perHour = "", maxItemBytes = "100")
        drafts["guests.nameBlocklist"] = SettingDraft(text = " bad \n\n worse ")
        drafts["auth.loginMessage"] = SettingDraft(text = "  Hello\r\nthere  ")
        drafts["mvfinder.url"] = SettingDraft(text = "http://mv")
        drafts["mvfinder.headerValue"] = SettingDraft(text = " key ")
        drafts["output.profile"] = SettingDraft(text = "1080p30")
        val c = r.changes(settings, drafts)
        assertNull(c.error)
        assertEquals(
            ApiJson.parseToJsonElement(
                """{"guests.canUpload":false,"mvfinder.maxPerHour":null,"storage.minFreeBytes":536870912,""" +
                    """"guests.uploadQuota":{"perHour":0,"maxItemBytes":100},"guests.nameBlocklist":["bad","worse"],""" +
                    """"auth.loginMessage":"Hello\nthere","mvfinder.url":"http://mv","mvfinder.headerValue":"key","output.profile":"1080p30"}""",
            ).jsonObject,
            c.changes,
        )
        assertTrue(r.touchesEncoding(c.changes))
        assertEquals("1080p30" to null, r.encodingQuery(settings, c.changes))
        assertEquals("720p30" to 4000L, r.encodingQuery(settings, JsonObject(mapOf("output.videoBitrateKbps" to JsonPrimitive(4000)))))
        assertEquals(JsonPrimitive(15), r.valueAfter(settings, JsonObject(mapOf("mvfinder.maxPerHour" to JsonNull)), "mvfinder.maxPerHour"))

        // A number that isn't one is refused here (the web would reset it).
        drafts["mvfinder.maxPerHour"] = SettingDraft(text = "lots")
        assertEquals("mvfinder.maxPerHour: enter a number.", r.changes(settings, drafts).error)

        assertEquals(listOf("guests.canUpload", "mvfinder.maxPerHour"), r.withoutFonts(settings).take(2).map { it.key })
        assertFalse(r.withoutFonts(settings).any { it.key == "cards.font" })
        assertEquals("default: false", r.defaultLine(settings[0]))
        assertEquals("default: the profile's default", r.defaultLine(settings[2]))
        assertEquals("default: 5 GiB", r.defaultLine(settings[3]))
        assertEquals("default: 3 per hour, 524288000 bytes per item", r.defaultLine(settings[4]))
        assertEquals("default: (empty)", r.defaultLine(settings[5]))
        assertEquals("default: (empty)", r.defaultLine(settings[6]))
        assertEquals("default: (none)", r.defaultLine(settings[7]))
        assertEquals("set", r.defaultLine(settings[8]))
        assertEquals("Clear", r.resetLabel(settings[8]))
        assertEquals("Default", r.resetLabel(settings[1]))
        assertEquals("Reset to 15", r.resetHint(settings[1]))
        assertEquals("(set; leave blank to keep)", r.secretPlaceholder(settings[8]))
        assertEquals("3 entries", r.describe(JsonArray(List(3) { JsonPrimitive("x") }), "stringList", null))
        assertEquals("0 (off)", r.describe(JsonPrimitive(0), "bytes", null))
        assertEquals("Output encoding", r.groupLabel("output"))
        assertEquals("weird", r.groupLabel("weird"))
    }

    @Test
    fun theEncodingQuestionAndTheNotices() {
        assertNull(r.encodingQuestion(EncodingInfo("720p30-3000k-v3", "720p30-3000k-v3", 9)))
        val q = r.encodingQuestion(EncodingInfo("720p30-3000k-v3", "1080p30-6000k-v3", 1))!!
        assertTrue(q.startsWith("Change the output encoding from 720p30-3000k-v3 to 1080p30-6000k-v3?\n\n1 item will re-encode"), q)
        assertTrue("9 items will re-encode" in r.encodingQuestion(EncodingInfo("a", "b", 9))!!)
        assertEquals(
            "Saved guests.canUpload. Uploads need library requests: turned \"guests.canRequestLibrary\" on too.",
            r.savedText(listOf("guests.canUpload"), listOf("guests.canRequestLibrary")) { true },
        )
        assertEquals("Reset mvfinder.url.", r.resetText("mvfinder.url", null) { null })
    }

    @Test
    fun theServerSectionsFollowTheirPermissions() {
        fun me(vararg p: String) = Me(kind = "user", id = "u", permissions = p.toList())
        assertEquals(listOf(AdminSection.SETTINGS, AdminSection.FONTS, AdminSection.CARDS), AdminRules.sections(me("admin.settings")))
        assertEquals(listOf(AdminSection.JOBS), AdminRules.sections(me("admin.jobs")))
        assertEquals(emptyList(), AdminRules.sections(me("admin.settings", "admin.jobs"), server = false))
        assertEquals(
            listOf("Users", "Guests", "Roles", "Login providers", "Settings", "Fonts", "Card images", "Jobs", "Audit log"),
            AdminRules.sections(me("admin.users", "admin.roles", "admin.providers", "admin.settings", "admin.jobs")).map { it.label },
        )
    }

    @Test
    fun jobsCancelQuestion() {
        fun row(kind: String) = JobRow("j", kind, state = "queued", item = JobItem("i", title = "Song"))
        assertEquals("Cancel the upload of \"Song\"? The item becomes failed; you can retry it from the Failed list.", r.cancelJobText(row("upload")))
        assertEquals(
            "Cancel the quality re-encode of \"Song\"? Only this job is dropped; the item keeps playing its current files.",
            r.cancelJobText(row("quality")),
        )
        assertEquals("Cancelled the job of \"Song\".", r.cancelledText("Song"))
    }
}
