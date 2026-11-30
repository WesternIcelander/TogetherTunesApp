package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.AutoplayCaps
import io.siggi.togethertunes.shared.api.model.GuestSwitches
import io.siggi.togethertunes.shared.api.model.OutputSwitches
import io.siggi.togethertunes.shared.api.model.OverlaySwitches
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.api.model.Switch
import io.siggi.togethertunes.shared.viewmodel.RoomSettingsRules as S
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Manage Room's settings rules, ported from the web's `roomsettings.test.mjs` (all cases but the overlay preview's URL). */
class RoomSettingsRulesTest {
    private val allOn = ServerSwitches()

    private fun def(key: String): SettingDef = assertNotNull(S.def(key), key)

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private fun obj(text: String): JsonObject = json(text) as JsonObject

    @Test
    fun everyRoomSettingIsDefinedOnceWithItsGroup() {
        val keys = S.SETTINGS.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals(
            listOf(
                "allowDownvotes", "audioOnly", "autoplay.pullListenersCount", "autoplay.stopAfterMinutes", "estimatedDelayMs.hls",
                "estimatedDelayMs.mp3", "estimatedDelayMs.rtmp", "estimatedDelayMs.ts", "gapMs", "guests.canRequestLibrary",
                "guests.canUpload", "guests.canVote", S.GUESTS_LINKS, "libraryRequests", "noRepeatWindow", "outputs.autoOff",
                "outputs.autoOffMinutes", "outputs.rtmp.playbackUrl", "outputs.ts.join", "overlay.corner", "overlay.heightPct",
                "overlay.margin", "overlay.mode", "requestsOnly", "requestsPerActor", "transitionCard", "uploadRequests", "voteSkipThreshold",
            ),
            keys.sorted(),
        )
        for (d in S.SETTINGS) assertTrue(S.GROUPS.any { it.first == d.group }, d.key)
    }

    @Test
    fun outputSettingsAndTheOverlayAreInTheOutputsTab() {
        assertEquals(listOf("outputs", "overlay"), S.groupsOfTab(outputs = true).map { it.first })
        val settings = S.groupsOfTab(outputs = false).map { it.first }
        assertEquals(listOf("requests", "guests", "playback", "autoplay"), settings)
        assertEquals(S.GROUPS.size, settings.size + 2)
    }

    @Test
    fun serverSwitchesGreyOutExactlyWhatTheyTurnOff() {
        for (d in S.SETTINGS) assertNull(S.serverDisabledReason(d.key, allOn), d.key)
        for (d in S.SETTINGS) assertNull(S.serverDisabledReason(d.key, null), d.key)

        val noUpload = allOn.copy(guests = GuestSwitches(canUpload = false))
        assertEquals("Disabled by the server admin", S.serverDisabledReason("guests.canUpload", noUpload))
        assertNull(S.serverDisabledReason("guests.canVote", noUpload))

        val noGuests = allOn.copy(guests = GuestSwitches(enabled = false))
        for (k in listOf("guests.canVote", "guests.canRequestLibrary", "guests.canUpload", S.GUESTS_LINKS)) {
            assertTrue(S.serverDisabledReason(k, noGuests)!!.startsWith("Guests are disabled by the server admin"), k)
        }
        assertNull(S.serverDisabledReason("libraryRequests", noGuests))

        val noOverlay = allOn.copy(overlay = OverlaySwitches(enabled = false))
        for (k in listOf("overlay.mode", "overlay.corner", "overlay.heightPct", "overlay.margin")) {
            assertTrue(S.serverDisabledReason(k, noOverlay)!!.contains("server admin"), k)
        }

        val noTs = allOn.copy(outputs = OutputSwitches(ts = Switch(false)))
        assertTrue(S.serverDisabledReason("outputs.ts.join", noTs)!!.contains(".ts output"))
        assertTrue(S.serverDisabledReason("estimatedDelayMs.ts", noTs)!!.contains(".ts output"))
        assertNull(S.serverDisabledReason("estimatedDelayMs.rtmp", noTs))
        assertNull(S.serverDisabledReason("estimatedDelayMs.hls", noTs))
        assertNull(S.serverDisabledReason("estimatedDelayMs.mp3", noTs))
        val noMp3 = allOn.copy(outputs = OutputSwitches(mp3 = Switch(false)))
        assertTrue(S.serverDisabledReason("estimatedDelayMs.mp3", noMp3)!!.contains("MP3 output"))
        // An older server without the mp3 switch: not greyed out.
        val old = io.siggi.togethertunes.shared.api.model.ApiJson.decodeFromString(
            ServerSwitches.serializer(),
            """{"guests":{"enabled":true},"overlay":{"enabled":true},"outputs":{"rtmp":{"enabled":true},"ts":{"enabled":true},"hls":{"enabled":true}}}""",
        )
        assertNull(S.serverDisabledReason("estimatedDelayMs.mp3", old))
        val noRtmp = allOn.copy(outputs = OutputSwitches(rtmp = Switch(false)))
        assertTrue(S.serverDisabledReason("outputs.rtmp.playbackUrl", noRtmp)!!.contains("RTMP"))
        assertTrue(S.serverDisabledReason("estimatedDelayMs.rtmp", noRtmp)!!.contains("RTMP"))
    }

    @Test
    fun autoTurnOffShowsTheServersMaximumAndTheForceGreysTheSwitch() {
        val d = def("outputs.autoOffMinutes")
        assertEquals(JsonPrimitive(10L), d.default)
        assertEquals(1L, d.min)
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(d, "0") }.message!!.contains("1 to 1440"))
        assertEquals(JsonPrimitive(15L), S.parseInput(d, "15"))
        val sw = allOn.copy(outputs = OutputSwitches(maxAutoOffMinutes = 60))
        assertEquals("This server turns unused outputs off after at most 60 minutes.", S.serverCapNote(d.key, JsonPrimitive(10), sw))
        assertEquals("This server turns unused outputs off after at most 60 minutes, so 60 applies.", S.serverCapNote(d.key, JsonPrimitive(90), sw))
        assertNull(S.serverCapNote(d.key, JsonPrimitive(90), allOn))
        assertNull(S.serverCapNote(d.key, JsonPrimitive(90), null))
        assertNull(S.serverCapNote("gapMs", JsonPrimitive(90), sw))
        val onOff = def("outputs.autoOff")
        assertEquals(JsonPrimitive(true), onOff.default)
        assertEquals(SettingKind.BOOL, onOff.kind)
        assertNull(S.serverDisabledReason("outputs.autoOff", sw))
        val forced = sw.copy(outputs = sw.outputs.copy(forceAutoOff = true))
        assertTrue(S.serverDisabledReason("outputs.autoOff", forced)!!.startsWith("Required by the server admin"))
        assertNull(S.serverDisabledReason("outputs.autoOffMinutes", forced), "the minutes stay the room's")
        val noRtmp = sw.copy(outputs = sw.outputs.copy(rtmp = Switch(false)))
        assertNull(S.serverDisabledReason("outputs.autoOff", noRtmp))
    }

    @Test
    fun autoplayStopShowsTheServersCapTheLowerOneWhenStreamListenersCount() {
        val d = def("autoplay.stopAfterMinutes")
        assertEquals(JsonPrimitive(120L), d.default)
        assertEquals("autoplay", d.group)
        assertFailsWith<SettingInputException> { S.parseInput(d, "0") }
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(d, "1441") }.message!!.contains("1 to 1440"))
        assertEquals(JsonPrimitive(90L), S.parseInput(d, "90"))
        val pull = def("autoplay.pullListenersCount")
        assertEquals(JsonPrimitive(false), pull.default)
        assertEquals(SettingKind.BOOL, pull.kind)
        val sw = allOn.copy(autoplay = AutoplayCaps(180, 15))
        assertEquals("This server stops autoplay after at most 180 minutes.", S.serverCapNote(d.key, JsonPrimitive(120), sw, obj("{}")))
        assertEquals("This server stops autoplay after at most 180 minutes, so 180 applies.",
            S.serverCapNote(d.key, JsonPrimitive(200), sw, obj("""{"autoplay":{"pullListenersCount":false}}""")))
        assertEquals("This server stops autoplay after at most 15 minutes when stream listeners count, so 15 applies.",
            S.serverCapNote(d.key, JsonPrimitive(120), sw, obj("""{"autoplay":{"pullListenersCount":true}}""")))
        assertEquals("This server stops autoplay after at most 15 minutes when stream listeners count.",
            S.serverCapNote(d.key, JsonPrimitive(10), sw, obj("""{"autoplay":{"pullListenersCount":true}}""")))
        assertNull(S.serverCapNote(d.key, JsonPrimitive(120), allOn, obj("{}")), "an older server without the caps")
        assertNull(S.serverDisabledReason(d.key, sw))
        assertNull(S.serverDisabledReason(pull.key, sw))
        assertTrue("listen" !in def("outputs.autoOff").help!!)
    }

    @Test
    fun dottedNamesReadAndWriteNestedObjects() {
        var o = obj("""{"guests":{"canVote":true},"libraryRequests":true}""")
        assertEquals(JsonPrimitive(true), S.getPath(o, "guests.canVote"))
        assertEquals(JsonPrimitive(true), S.getPath(o, "libraryRequests"))
        assertNull(S.getPath(o, "outputs.rtmp.playbackUrl"))
        assertNull(S.getPath(o, "libraryRequests.x"))
        o = S.setPath(o, "outputs.rtmp.playbackUrl", JsonPrimitive("rtmp://x/y"))
        o = S.setPath(o, "guests.canUpload", JsonPrimitive(false))
        assertEquals(obj("""{"guests":{"canVote":true,"canUpload":false},"libraryRequests":true,"outputs":{"rtmp":{"playbackUrl":"rtmp://x/y"}}}"""), o)
    }

    @Test
    fun formInputIsParsedPerKindWithTheServersRanges() {
        assertEquals(JsonPrimitive(true), S.parseInput(def("allowDownvotes"), "true"))
        assertEquals(JsonPrimitive(false), S.parseInput(def("allowDownvotes"), "false"))
        assertEquals(JsonPrimitive(true), def("libraryRequests").default)
        assertEquals(JsonPrimitive("tl"), S.parseInput(def("overlay.corner"), "tl"))
        assertFailsWith<SettingInputException> { S.parseInput(def("overlay.corner"), "middle") }
        assertEquals(JsonPrimitive(7L), S.parseInput(def("requestsPerActor"), " 7 "))
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(def("requestsPerActor"), "0") }.message!!.contains("1 to 1000"))
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(def("requestsPerActor"), "2.5") }.message!!.contains("whole number"))
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(def("requestsPerActor"), "") }.message!!.contains("whole number"))
        assertEquals(JsonPrimitive(0L), S.parseInput(def("noRepeatWindow"), "0"))
        assertEquals(JsonPrimitive(120000L), S.parseInput(def("estimatedDelayMs.hls"), "120000"))
        assertFailsWith<SettingInputException> { S.parseInput(def("estimatedDelayMs.hls"), "120001") }
        assertEquals(JsonPrimitive(""), S.parseInput(def("outputs.rtmp.playbackUrl"), "  "))
        assertTrue(assertFailsWith<SettingInputException> { S.parseInput(def("outputs.rtmp.playbackUrl"), "x".repeat(2049)) }.message!!.contains("2048"))
        // The threshold: a percentage in the form, a fraction in (0, 1] or "off" on the wire.
        val t = def("voteSkipThreshold")
        assertEquals(JsonPrimitive(0.5), S.parseInput(t, "50"))
        assertEquals(JsonPrimitive(0.3333), S.parseInput(t, "33,33"))
        assertEquals(JsonPrimitive(1.0), S.parseInput(t, "100"))
        assertEquals(JsonPrimitive("off"), S.parseInput(t, ""))
        assertEquals(JsonPrimitive("off"), S.parseInput(t, "Off"))
        assertFailsWith<SettingInputException> { S.parseInput(t, "0") }
        assertFailsWith<SettingInputException> { S.parseInput(t, "101") }
        assertFailsWith<SettingInputException> { S.parseInput(t, "-5") }
        assertEquals("50", S.thresholdToPercent(JsonPrimitive(0.5)))
        assertEquals("33.33", S.thresholdToPercent(JsonPrimitive(0.3333)))
        assertEquals("", S.thresholdToPercent(JsonPrimitive("off")))
    }

    @Test
    fun thePatchHoldsOnlyWhatChangedNested() {
        val current = obj(
            """{"libraryRequests":true,"requestsPerActor":3,"voteSkipThreshold":0.5,"guests":{"canVote":true,"canUpload":false},""" +
                """"outputs":{"rtmp":{"playbackUrl":""},"ts":{"join":"next"}}}""",
        )
        assertNull(S.buildPatch(current, mapOf("libraryRequests" to JsonPrimitive(true), "requestsPerActor" to JsonPrimitive(3), "voteSkipThreshold" to JsonPrimitive(0.5))))
        assertNull(S.buildPatch(current, emptyMap()))
        assertEquals(
            obj("""{"requestsPerActor":5,"guests":{"canUpload":true},"outputs":{"ts":{"join":"latest"}},"voteSkipThreshold":"off"}"""),
            S.buildPatch(
                current,
                mapOf(
                    "requestsPerActor" to JsonPrimitive(5), "guests.canVote" to JsonPrimitive(true), "guests.canUpload" to JsonPrimitive(true),
                    "outputs.ts.join" to JsonPrimitive("latest"), "voteSkipThreshold" to JsonPrimitive("off"),
                ),
            ),
        )
        // Percent rounding doesn't count as a change.
        assertNull(S.buildPatch(obj("""{"voteSkipThreshold":${0.1 + 0.2}}"""), mapOf("voteSkipThreshold" to JsonPrimitive(0.3))))
        // Names that aren't settings are never sent.
        assertNull(S.buildPatch(current, mapOf("bogus" to JsonPrimitive(1))))
    }

    @Test
    fun defaultsAreDescribedAsTheFormShowsThem() {
        assertEquals("50%", S.describeDefault(def("voteSkipThreshold")))
        assertEquals("off", S.describeDefault(def("guests.canUpload")))
        assertEquals("none", S.describeDefault(def("outputs.rtmp.playbackUrl")))
        assertEquals("3", S.describeDefault(def("requestsPerActor")))
        assertEquals("bottom right", S.describeDefault(def("overlay.corner")))
    }

    @Test
    fun theFormsTextForAValue() {
        assertEquals("true", S.inputText(def("libraryRequests"), JsonPrimitive(true)))
        assertEquals("false", S.inputText(def("libraryRequests"), null))
        assertEquals("7", S.inputText(def("requestsPerActor"), JsonPrimitive(7)))
        assertEquals("3", S.inputText(def("requestsPerActor"), null))
        assertEquals("33.33", S.inputText(def("voteSkipThreshold"), JsonPrimitive(0.3333)))
        assertEquals("", S.inputText(def("voteSkipThreshold"), JsonPrimitive("off")))
        assertEquals("tl", S.inputText(def("overlay.corner"), JsonPrimitive("tl")))
        assertEquals("br", S.inputText(def("overlay.corner"), null))
        assertEquals("", S.inputText(def("outputs.rtmp.playbackUrl"), null))
    }

    @Test
    fun memberManagementFollowsTheRoomRoles() {
        assertEquals(listOf("moderator", "member", "banned"), S.assignableRoles("owner"))
        assertEquals(listOf("member", "banned"), S.assignableRoles("moderator"))
        assertEquals(emptyList(), S.assignableRoles("member"))
        assertEquals(emptyList(), S.assignableRoles(null))
        val me = "u1"
        assertTrue(S.canManageMember("owner", me, "u2", "moderator"))
        assertTrue(S.canManageMember("owner", me, "u2", "banned"))
        assertTrue(!S.canManageMember("owner", me, me, "owner"))
        assertTrue(S.canManageMember("moderator", me, "u2", "member"))
        assertTrue(S.canManageMember("moderator", me, "u2", "banned"))
        assertTrue(!S.canManageMember("moderator", me, "u2", "moderator"))
        assertTrue(!S.canManageMember("moderator", me, "u2", "owner"))
        assertTrue(!S.canManageMember("moderator", me, me, "moderator"))
        assertTrue(!S.canManageMember("member", me, "u2", "member"))
    }

    @Test
    fun uploadsNeedLibraryRequestsTheCompanionChangeWithANotice() {
        val form = mapOf("libraryRequests" to false, "uploadRequests" to false, "guests.canRequestLibrary" to true, "guests.canUpload" to true)
        val get = { k: String -> form[k] }
        var c = S.coupledChange("uploadRequests", true, get)!!
        assertEquals("libraryRequests" to true, c.key to c.value)
        assertEquals("Uploads need library requests: turned \"Allow library requests\" on too.", c.notice)
        c = S.coupledChange("guests.canRequestLibrary", false, get)!!
        assertEquals("guests.canUpload" to false, c.key to c.value)
        assertTrue(c.notice.contains("turned \"Guests can upload files\" off too"))
        assertNull(S.coupledChange("uploadRequests", true, { k -> if (k == "libraryRequests") true else null }))
        assertNull(S.coupledChange("libraryRequests", true, get))
        assertNull(S.coupledChange("guests.canUpload", false, get))
        assertNull(S.coupledChange("libraryRequests", false, get), "upload already off")
        assertNull(S.coupledChange("allowDownvotes", true, get))
        assertTrue(S.coupledChange("guests.canUpload", true, { false }, { it })!!.notice.contains("\"guests.canRequestLibrary\" on"))
    }

    @Test
    fun theNoticeForSettingsTheServerAdjusted() {
        val after = mapOf("libraryRequests" to true, "uploadRequests" to false)
        assertNull(S.adjustedNotice(null, after = { after[it] }))
        assertNull(S.adjustedNotice(emptyList(), after = { after[it] }))
        assertEquals("Uploads need library requests: turned \"Allow library requests\" on too.", S.adjustedNotice(listOf("libraryRequests"), after = { after[it] }))
        assertEquals("Uploads need library requests: turned \"Allow uploads as requests\" off too.", S.adjustedNotice(listOf("uploadRequests"), after = { after[it] }))
        assertTrue(S.SETTINGS.any { it.key == "uploadRequests" && it.default == JsonPrimitive(true) && it.group == "requests" })
    }

    @Test
    fun overlayNotesNoneWhileOffVideosPerTheOwnersPermissionNeverMoviesAndShows() {
        assertEquals(emptyList(), S.overlayNotes(null))
        assertEquals(emptyList(), S.overlayNotes(allOn.copy(overlay = OverlaySwitches(enabled = false))))
        val v = S.overlayNotes(allOn.copy(overlay = OverlaySwitches(videoOverlay = true)))
        assertEquals(3, v.size)
        assertTrue(v[0].contains("only in the stream outputs"))
        assertTrue(v[1].contains("music videos, videos and uncategorized items show it too"))
        assertTrue(v[2].contains("Movies and shows never show it"))
        val c = S.overlayNotes(allOn.copy(overlay = OverlaySwitches(videoOverlay = false)))
        assertTrue(c[1].contains("Videos play without the overlay"))
        assertTrue(Regex("Cards .* still show it").containsMatchIn(c[1]))
        assertEquals(2, S.overlayNotes(allOn).size) // an older server without videoOverlay
    }

    @Test
    fun overlayModesOffAlwaysOnlyWhenTheQueueIsEmpty() {
        val d = def("overlay.mode")
        assertEquals(SettingKind.SELECT, d.kind)
        assertEquals(JsonPrimitive("off"), d.default)
        assertEquals(listOf("off", "always", "idleOnly"), d.options.map { it.first })
        assertEquals(JsonPrimitive("idleOnly"), S.parseInput(d, "idleOnly"))
        assertFailsWith<SettingInputException> { S.parseInput(d, "sometimes") }
        assertEquals("off", S.describeDefault(d))
        assertTrue(d.help!!.contains("Movies and shows never"))
        assertEquals(obj("""{"overlay":{"mode":"idleOnly"}}"""), S.buildPatch(obj("""{"overlay":{"mode":"off"}}"""), mapOf("overlay.mode" to JsonPrimitive("idleOnly"))))
    }
}
