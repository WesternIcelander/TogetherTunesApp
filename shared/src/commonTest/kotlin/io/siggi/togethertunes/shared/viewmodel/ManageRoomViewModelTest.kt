package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.GuestSwitches
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputSwitches
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.PushStatus
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomBan
import io.siggi.togethertunes.shared.api.model.RoomMember
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.frame.ManageRoomApi
import io.siggi.togethertunes.shared.frame.ManagedRoom
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Manage Room ([ManageRoomViewModel]) on a fake server: loading by role (owner, moderator read-only, a member's Leave,
 * neither, a missing room), the settings forms (the patch, the server's adjusted switches, greyed-out and capped
 * settings, coupling, bad input), the members (roles, banning, handing over, timeouts, removing, adding, leaving), the
 * bans (Unban), the outputs (URLs, the plain-HTTP warning, rotating, on / off / remove, the RTMP push's form, the live
 * status) and deleting the room.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ManageRoomViewModelTest {
    private val alice = Actor("user", "u1", "Alice")
    private val bob = Actor("user", "u2", "Bob")
    private val carol = Actor("user", "u3", "Carol")

    private fun roomJson(role: String = "owner", canModerate: Boolean = true, canDelete: Boolean = role == "owner", visibility: String = "private", settings: String = SETTINGS, adjusted: String = "[]") =
        """{"id":"r1","slug":"lounge","name":"Lounge","owner":{"kind":"user","id":"u1","name":"Alice"},"visibility":"$visibility",""" +
            """"controlMode":"vote","settings":$settings,"createdAt":1,"adjusted":$adjusted,""" +
            """"you":{"role":"$role","canEdit":${role == "owner"},"canDelete":$canDelete,"canModerate":$canModerate}}"""

    private class FakeApi(var roomText: String) : ManageRoomApi {
        val calls = mutableListOf<String>()
        var switches = ServerSwitches()
        var members = mutableListOf<RoomMember>()
        var bans = mutableListOf<RoomBan>()
        var outputs = listOf<OutputRow>()
        var updateAnswer: ((JsonObject) -> String)? = null
        var refuse: ApiException? = null
        var notFound = false

        private fun managed(text: String): ManagedRoom {
            val obj = Json.parseToJsonElement(text) as JsonObject
            return ManagedRoom(ApiJson.decodeFromJsonElement(Room.serializer(), obj), obj["settings"] as JsonObject)
        }

        override suspend fun room(ref: String): ManagedRoom {
            calls += "room $ref"
            if (notFound) throw NotFoundException("room_not_found", "Room not found")
            return managed(roomText)
        }

        override suspend fun serverSwitches(roomId: String): ServerSwitches = switches.also { calls += "switches" }

        override suspend fun update(roomId: String, body: JsonObject): ManagedRoom {
            refuse?.let { throw it }
            calls += "update $body"
            updateAnswer?.let { roomText = it(body) }
            return managed(roomText)
        }

        override suspend fun delete(roomId: String) {
            refuse?.let { throw it }
            calls += "delete $roomId"
        }

        override suspend fun members(roomId: String, cursor: String?, limit: Int): CursorPage<RoomMember> =
            CursorPage(members.toList()).also { calls += "members" }

        override suspend fun setRole(roomId: String, userId: String, role: String): RoomMember {
            refuse?.let { throw it }
            calls += "role $userId $role"
            val m = members.first { it.user.id == userId }.copy(role = role)
            members = members.map { if (it.user.id == userId) m else it }.toMutableList()
            return m
        }

        override suspend fun addMember(roomId: String, username: String, role: String) {
            refuse?.let { throw it }
            calls += "add $username $role"
            members += RoomMember(Actor("user", "u9", username), role, 5)
        }

        override suspend fun removeMember(roomId: String, userId: String) {
            refuse?.let { throw it }
            calls += "remove $userId"
            members.removeAll { it.user.id == userId }
        }

        override suspend fun timeOut(roomId: String, userId: String, durationMs: Long) {
            calls += "timeout $userId $durationMs"
        }

        override suspend fun bans(roomId: String, cursor: String?, limit: Int): CursorPage<RoomBan> = CursorPage(bans.toList()).also { calls += "bans" }

        override suspend fun unban(roomId: String, person: Actor) {
            calls += "unban ${person.kind} ${person.id}"
            bans.removeAll { it.person == person }
        }

        override suspend fun outputs(roomId: String): List<OutputRow> = outputs.also { calls += "outputs" }

        override suspend fun createOutput(roomId: String, body: JsonObject) {
            refuse?.let { throw it }
            calls += "create $body"
        }

        override suspend fun updateOutput(roomId: String, outputId: String, body: JsonObject) {
            refuse?.let { throw it }
            calls += "patch $outputId $body"
        }

        override suspend fun deleteOutput(roomId: String, outputId: String) {
            calls += "delete output $outputId"
        }

        override suspend fun rotateOutput(roomId: String, outputId: String) {
            calls += "rotate $outputId"
        }
    }

    private class Host : ManageRoomHost {
        override val myUserId = "u1"
        val routes = mutableListOf<Route>()
        var roomsChanged = 0
        var live: List<OutputView>? = null

        override fun navigate(route: Route) {
            routes += route
        }

        override fun roomsChanged() {
            roomsChanged++
        }

        override fun liveOutputs(roomId: String): List<OutputView>? = live
    }

    private fun kotlinx.coroutines.test.TestScope.vm(api: FakeApi, host: Host = Host(), nowMs: Long = 0): ManageRoomViewModel =
        ManageRoomViewModel("lounge", api, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), host, tickMs = 0, wallNowMs = { nowMs }).also { it.start() }

    private fun ManageRoomViewModel.field(key: String): SettingField =
        (state.value.settings!!.groups + state.value.outputSettings!!.groups).flatMap { it.fields }.first { it.key == key }

    @Test
    fun theOwnerSeesTheSettingsAndSavesWhatChanged() = runTest {
        val api = FakeApi(roomJson())
        api.switches = ServerSwitches(
            outputs = OutputSwitches(maxAutoOffMinutes = 5),
            guests = GuestSwitches(enabled = false),
        )
        val host = Host()
        val vm = vm(api, host)
        val s = vm.state.value
        assertEquals(ManageLoad.READY, s.load)
        assertEquals("Lounge", s.title)
        assertEquals("You own this room", s.roleLine)
        assertEquals(Route.Room("lounge"), s.roomRoute)
        assertEquals(ManageTab.SETTINGS, s.tab)
        assertEquals(RoomFields("Lounge", "lounge", "lounge", "private", "vote", enabled = true), s.room)
        assertEquals(listOf("Requests and voting", "Guests", "Playback", "Autoplay"), s.settings!!.groups.map { it.title })
        assertEquals(listOf("Output settings", "QR overlay"), s.outputSettings!!.groups.map { it.title })
        assertFalse(s.settings!!.readOnly)
        assertTrue(s.canDelete)
        // Values, defaults, greyed-out guests, the server's cap.
        assertEquals("true", vm.field("libraryRequests").text)
        assertEquals("50", vm.field("voteSkipThreshold").text)
        assertEquals("default: 50%", vm.field("voteSkipThreshold").defaultText)
        assertEquals("Off", vm.field("voteSkipThreshold").placeholder)
        val guests = vm.field("guests.canVote")
        assertFalse(guests.enabled)
        assertEquals("Guests are disabled by the server admin", guests.disabledReason)
        assertEquals("This server turns unused outputs off after at most 5 minutes, so 5 applies.", vm.field("outputs.autoOffMinutes").capNote)
        assertEquals("Guests can add links", vm.field(RoomSettingsRules.GUESTS_LINKS).label)
        // A greyed-out setting can't be changed.
        vm.setChecked("guests.canVote", false)
        assertEquals("true", vm.field("guests.canVote").text)

        // Nothing changed.
        vm.saveSettings()
        assertEquals("Nothing changed.", vm.state.value.settings!!.saved)
        assertTrue(api.calls.none { it.startsWith("update") })

        // Bad input names the setting; nothing is sent.
        vm.setValue("requestsPerActor", "0")
        vm.saveSettings()
        assertEquals("Waiting requests per person: 1 to 1000", vm.state.value.settings!!.error)
        assertTrue(api.calls.none { it.startsWith("update") })

        // The room fields and the changed settings, nested; the server's adjusted switch is told.
        vm.setValue("requestsPerActor", "5")
        vm.setValue("voteSkipThreshold", "")
        vm.setName(" Big Lounge ")
        vm.setSlug("Big-Lounge ")
        vm.setControlMode("open")
        assertEquals("big-lounge", vm.state.value.room!!.slugPreview)
        assertEquals("/rooms/big-lounge", vm.state.value.room!!.addressText)
        api.updateAnswer = { roomJson(settings = SETTINGS.replace("\"requestsPerActor\":3", "\"requestsPerActor\":5"), adjusted = "[\"libraryRequests\"]").replace("\"Lounge\"", "\"Big Lounge\"") }
        vm.saveSettings()
        val sent = api.calls.last { it.startsWith("update") }
        assertEquals(
            Json.parseToJsonElement("""{"name":"Big Lounge","slug":"big-lounge","controlMode":"open","settings":{"requestsPerActor":5,"voteSkipThreshold":"off"}}"""),
            Json.parseToJsonElement(sent.removePrefix("update ")),
        )
        val after = vm.state.value
        assertEquals("Saved. Uploads need library requests: turned \"Allow library requests\" on too.", after.settings!!.saved)
        assertEquals("Big Lounge", after.title)
        assertEquals("5", vm.field("requestsPerActor").text)
        assertEquals(1, host.roomsChanged)
    }

    @Test
    fun uploadsTurnLibraryRequestsOnInTheFormWithTheNotice() = runTest {
        val api = FakeApi(roomJson(settings = SETTINGS.replace("\"libraryRequests\":true", "\"libraryRequests\":false").replace("\"uploadRequests\":true", "\"uploadRequests\":false")))
        val vm = vm(api)
        vm.setChecked("uploadRequests", true)
        assertEquals("true", vm.field("libraryRequests").text)
        assertEquals("Uploads need library requests: turned \"Allow library requests\" on too.", vm.state.value.settings!!.saved)
        vm.setChecked("libraryRequests", false)
        assertEquals("false", vm.field("uploadRequests").text)
        // The output settings save only their own groups.
        vm.setValue("outputs.rtmp.playbackUrl", " https://viewer.example/abc ")
        vm.setValue("overlay.mode", "always")
        vm.saveOutputSettings()
        assertEquals(
            Json.parseToJsonElement("""{"settings":{"outputs":{"rtmp":{"playbackUrl":"https://viewer.example/abc"}},"overlay":{"mode":"always"}}}"""),
            Json.parseToJsonElement(api.calls.last { it.startsWith("update") }.removePrefix("update ")),
        )
        assertEquals("Saved.", vm.state.value.outputSettings!!.saved)
        // A refusal is shown as the server words it.
        api.refuse = ApiException(400, "invalid_setting", "Bad setting.")
        vm.setValue("gapMs", "100")
        vm.saveSettings()
        assertEquals("Bad setting.", vm.state.value.settings!!.error)
        assertFalse(vm.state.value.settings!!.saving)
    }

    @Test
    fun aModeratorSeesTheSettingsReadOnlyAndManagesMembers() = runTest {
        val api = FakeApi(roomJson(role = "moderator"))
        api.members = mutableListOf(
            RoomMember(carol.copy(id = "u0"), "owner", 1),
            RoomMember(alice, "moderator", 2),
            RoomMember(bob, "member", 3),
            RoomMember(carol, "banned", 4),
            RoomMember(Actor("user", "u4", "Dave"), "moderator", 5),
        )
        val vm = vm(api)
        val s = vm.state.value
        assertEquals("You moderate this room (settings are the owner's)", s.roleLine)
        assertTrue(s.settings!!.readOnly)
        assertEquals("Only the room's owner changes its settings.", s.settings!!.readOnlyText)
        assertFalse(s.room!!.enabled)
        assertFalse(vm.field("libraryRequests").enabled)
        assertFalse(s.canDelete)
        vm.setValue("requestsPerActor", "9")
        vm.setName("Mine")
        assertEquals("3", vm.field("requestsPerActor").text)
        assertEquals("Lounge", vm.state.value.room!!.name)

        vm.selectTab(ManageTab.MEMBERS)
        val rows = vm.state.value.members.rows
        assertEquals(listOf("Owner", "Moderator", "Member", "Banned", "Moderator"), rows.map { it.roleText })
        assertEquals(listOf(false, false, true, true, false), rows.map { it.roleChoices.isNotEmpty() })
        assertEquals(listOf("member" to "Member", "banned" to "Banned"), rows[2].roleChoices)
        assertEquals(listOf(false, true, false, false, false), rows.map { it.canLeave })
        assertEquals(listOf(null, null, "Remove", "Lift ban", null), rows.map { it.removeLabel })
        assertTrue(rows[2].canTimeOut)
        assertTrue(rows.none { it.canMakeOwner })
        assertEquals(listOf("member" to "Member", "banned" to "Banned"), vm.state.value.members.addRoles)

        // Banning asks first; Cancel keeps the role.
        vm.setMemberRole("u2", "banned")
        assertEquals("Ban Bob from this room?", vm.state.value.question!!.text)
        vm.answer(false)
        assertTrue(api.calls.none { it.startsWith("role") })
        vm.setMemberRole("u2", "banned")
        vm.answer(true)
        assertEquals("role u2 banned", api.calls.last())
        assertEquals("Banned", vm.state.value.members.rows[2].roleText)
        assertEquals("Lift ban", vm.state.value.members.rows[2].removeLabel)
        // Lift ban: at once.
        vm.removeMember("u2")
        assertEquals("remove u2", api.calls.last())
        assertTrue(vm.state.value.members.rows.none { it.id == "u2" })
        // Leaving one's own role asks, then shows the room.
        val host = Host()
        val vm2 = vm(FakeApi(roomJson(role = "moderator")).also { it.members = api.members }, host)
        vm2.selectTab(ManageTab.MEMBERS)
        vm2.leaveRole()
        assertEquals("Leave this room? You lose your role in it.", vm2.state.value.question!!.text)
        vm2.answer(true)
        assertEquals(listOf<Route>(Route.Room("lounge")), host.routes)
        assertEquals(1, host.roomsChanged)
    }

    @Test
    fun theOwnerHandsOverTimesOutAndAddsMembers() = runTest {
        val api = FakeApi(roomJson())
        api.members = mutableListOf(RoomMember(alice, "owner", 1), RoomMember(bob, "member", 3))
        val vm = vm(api)
        vm.selectTab(ManageTab.MEMBERS)
        val bobRow = vm.state.value.members.rows[1]
        assertEquals(listOf("moderator", "member", "banned"), bobRow.roleChoices.map { it.first })
        assertTrue(bobRow.canMakeOwner)
        assertFalse(vm.state.value.members.rows[0].canLeave, "the owner can't leave")

        // A plain role change needs no question.
        vm.setMemberRole("u2", "moderator")
        assertNull(vm.state.value.question)
        assertEquals("role u2 moderator", api.calls.last())
        assertFalse(vm.state.value.members.rows[1].canTimeOut, "no timeouts for moderators")
        vm.setMemberRole("u2", "member")

        // Time out: the minutes are checked before anything is sent.
        vm.timeOut("u2")
        val q = vm.state.value.question!!
        assertEquals(ManageQuestionKind.TIME_OUT, q.kind)
        assertEquals("10", q.input)
        vm.setQuestionInput("0")
        vm.answer(true)
        assertEquals("Enter a number of minutes greater than 0.", vm.state.value.question!!.inputError)
        // The same text handed back (a text field losing the focus to OK) keeps the problem; a change clears it.
        vm.setQuestionInput("0")
        assertEquals("Enter a number of minutes greater than 0.", vm.state.value.question!!.inputError)
        vm.setQuestionInput("0x")
        assertNull(vm.state.value.question!!.inputError)
        vm.setQuestionInput("1.5")
        vm.answer(true)
        assertNull(vm.state.value.question)
        assertEquals("timeout u2 90000", api.calls.last())

        // Add: an unknown user, then a moderator.
        vm.setAddUsername("nobody")
        api.refuse = NotFoundException("user_not_found", "User not found")
        vm.addMember()
        assertEquals("No user called nobody.", vm.state.value.members.addError)
        api.refuse = null
        vm.setAddUsername(" dave ")
        vm.setAddRole("moderator")
        vm.addMember()
        assertTrue("add dave moderator" in api.calls)
        assertEquals("", vm.state.value.members.addUsername)
        assertEquals("member", vm.state.value.members.addRole)
        assertEquals(listOf("Alice", "Bob", "dave"), vm.state.value.members.rows.map { it.user.name })

        // Hand over: asks, then loads the room again (now as a moderator).
        vm.makeOwner("u2")
        assertEquals("Hand this room over to Bob? You become a moderator and can't undo this yourself.", vm.state.value.question!!.text)
        api.roomText = roomJson(role = "moderator")
        vm.answer(true)
        assertTrue("role u2 owner" in api.calls)
        assertEquals(ManageLoad.READY, vm.state.value.load)
        assertEquals(ManageTab.MEMBERS, vm.state.value.tab)
        assertTrue(vm.state.value.settings!!.readOnly)
        assertEquals(2, api.calls.count { it == "room lounge" })
    }

    @Test
    fun bansListedWithWhatIdentifiesThemAndUnban() = runTest {
        val api = FakeApi(roomJson())
        val guest = Actor("guest", "g1", "Guest 12", isGuest = true)
        api.bans = mutableListOf(
            RoomBan(bob, "ban", at = 1_700_000_000_000, addressCovered = true),
            RoomBan(guest, "timeout", until = 1_700_000_600_000, at = 1_700_000_000_000, identifiedBy = "ip", ip = "203.0.113.4"),
            RoomBan(guest.copy(id = "g2"), "ban", at = 1_700_000_000_000, identifiedBy = "cookie"),
        )
        val vm = vm(api)
        assertTrue(api.calls.none { it == "bans" }, "loaded when the tab shows")
        vm.selectTab(ManageTab.BANS)
        val rows = vm.state.value.bans.rows
        assertEquals(listOf("Ban", "Timeout until " + dateTimeText(1_700_000_600_000), "Ban"), rows.map { it.restriction })
        assertEquals(listOf("Account", "IP address", "Browser cookie"), rows.map { it.identifiedBy })
        assertEquals(listOf(null, "203.0.113.4", null), rows.map { it.ip })
        assertEquals("Their IP address is covered too.", rows[0].coveredNote)
        assertNull(vm.state.value.bans.emptyText)
        vm.unban(rows[1].key)
        assertEquals("unban guest g1", api.calls.last())
        vm.unban("user:u2")
        vm.unban("guest:g2")
        assertEquals("Nobody is banned or timed out in this room.", vm.state.value.bans.emptyText)
    }

    @Test
    fun outputsWithTheirUrlsTheWarningRotationAndTheRtmpPush() = runTest {
        val api = FakeApi(roomJson(settings = SETTINGS.replace("\"playbackUrl\":\"\"", "\"playbackUrl\":\" https://viewer.example/abc \"")))
        api.outputs = listOf(
            OutputRow("r1", "rtmp", enabled = true, active = true, rtmpUrl = "rtmp://ingest.example/live", hasRtmpKey = true, rtmpKey = "key1234",
                rtmpAvailable = true, status = PushStatus("retrying", "refused", failures = 2, retryAt = 12_000)),
            OutputRow("t1", "ts", enabled = true, active = true, url = "https://tunes.example/live/tok.ts", urlKind = "token",
                insecureUrl = "http://tunes.example/live/tok.ts", tokenCleartextAt = 1_800_000_000_000),
            OutputRow("h1", "hls", enabled = false, active = false, url = "https://tunes.example/live/tok/index.m3u8", urlKind = "token"),
        )
        api.switches = ServerSwitches(outputs = OutputSwitches(mp3 = io.siggi.togethertunes.shared.api.model.Switch(false)))
        val host = Host()
        val vm = vm(api, host, nowMs = 10_000)
        vm.selectTab(ManageTab.OUTPUTS)
        val o = vm.state.value.outputs
        val blocks = o.blocks!!
        assertEquals(listOf("RTMP push", "MPEG-TS (.ts)", "HLS", "MP3 audio"), blocks.map { it.title })
        val rtmp = blocks[0].rtmp!!
        assertEquals("Retrying (2 failures in a row), next try in 2 s", rtmp.status)
        assertEquals("refused", rtmp.detail)
        assertEquals("rtmp://ingest.example/live", rtmp.target)
        assertEquals("key1234", rtmp.key)
        assertEquals("https://viewer.example/abc", rtmp.viewerUrl)
        assertTrue(rtmp.canChange)
        assertTrue(blocks[0].canTurnOff && blocks[0].canRemove)
        val ts = blocks[1]
        assertEquals("On", ts.stateLine)
        assertEquals("https://tunes.example/live/tok.ts", ts.url)
        assertEquals("http://tunes.example/live/tok.ts", ts.insecureUrl)
        assertTrue(ts.cleartextWarning!!.startsWith("This URL has been used over unencrypted HTTP"))
        assertTrue(ts.canRotate)
        assertEquals("Off", blocks[2].stateLine)
        assertTrue(blocks[2].canTurnOn)
        assertEquals("Disabled by the server admin", blocks[3].stateLine)
        assertFalse(blocks[3].canCreate)
        assertEquals(listOf(ALLOWLIST_NOTE), o.notes)
        assertFalse(o.ownerOnly)

        vm.copied("ts.url")
        assertEquals("ts.url", vm.state.value.outputs.copiedField)

        // Rotate and remove ask first.
        vm.rotateOutput("ts")
        assertEquals(ManageQuestionKind.ROTATE, vm.state.value.question!!.kind)
        vm.answer(true)
        assertTrue("rotate t1" in api.calls)
        vm.removeOutput("rtmp")
        assertEquals("Remove the RTMP push output? Its target and stream key are deleted.", vm.state.value.question!!.text)
        vm.answer(false)
        vm.turnOnOutput("hls")
        assertTrue("patch h1 {\"enabled\":true}" in api.calls)
        vm.turnOffOutput("ts")
        assertTrue("patch t1 {\"enabled\":false}" in api.calls)

        // Change target or key: the URL is checked; an empty key keeps it, or Remove the stream key.
        vm.openRtmpForm()
        val form = vm.state.value.outputs.blocks!![0].rtmp!!.form!!
        assertTrue(form.editing)
        assertEquals("rtmp://ingest.example/live", form.url)
        assertEquals("Leave empty to keep the key", form.keyPlaceholder)
        assertFalse(vm.state.value.outputs.blocks!![0].rtmp!!.canChange)
        vm.setRtmpUrl("https://nope")
        vm.saveRtmp()
        assertEquals("Enter an rtmp:// or rtmps:// URL.", vm.state.value.outputs.blocks!![0].rtmp!!.form!!.error)
        vm.setRtmpUrl(" rtmps://ingest.example/app ")
        vm.setRtmpRemoveKey(true)
        vm.saveRtmp()
        assertEquals("patch r1 {\"rtmpUrl\":\"rtmps://ingest.example/app\",\"rtmpKey\":null}", api.calls.last { it.startsWith("patch") })
        assertNull(vm.state.value.outputs.blocks!![0].rtmp!!.form)

        // The live status (the room playing here) is the freshest; a change of the active outputs loads them again.
        host.live = listOf(OutputView("rtmp", "connected"), OutputView("ts", "ready"))
        vm.tick() // the room started playing here: loaded again once
        val loads = api.calls.count { it == "outputs" }
        assertEquals("Connected", vm.state.value.outputs.blocks!![0].rtmp!!.status)
        vm.tick()
        assertEquals(loads, api.calls.count { it == "outputs" }, "the same outputs: no reload")
        host.live = listOf(OutputView("ts", "ready"))
        vm.tick()
        assertEquals(loads + 1, api.calls.count { it == "outputs" })
    }

    @Test
    fun settingUpAnRtmpPushAndAModeratorsOutputs() = runTest {
        val api = FakeApi(roomJson())
        val vm = vm(api)
        vm.selectTab(ManageTab.OUTPUTS)
        val rtmp = vm.state.value.outputs.blocks!![0]
        assertEquals("Off. Pushes the program to an RTMP service, whose viewer URL viewers play.", rtmp.stateLine)
        assertTrue(rtmp.rtmp!!.canSetUp)
        assertTrue(vm.state.value.outputs.blocks!![1].canCreate)
        vm.openRtmpForm()
        val form = vm.state.value.outputs.blocks!![0].rtmp!!.form!!
        assertFalse(form.editing)
        assertEquals("Start pushing", form.saveLabel)
        assertEquals("Stream key (if needed)", form.keyPlaceholder)
        vm.setRtmpUrl("rtmp://ingest.example/live")
        vm.setRtmpKey("abc")
        vm.saveRtmp()
        assertEquals("create {\"kind\":\"rtmp\",\"rtmpUrl\":\"rtmp://ingest.example/live\",\"rtmpKey\":\"abc\"}", api.calls.last { it.startsWith("create") })
        vm.turnOnOutput("mp3")
        assertEquals("create {\"kind\":\"mp3\"}", api.calls.last { it.startsWith("create") })
        api.refuse = ApiException(403, "feature_disabled", "That output is off on this server.")
        vm.turnOnOutput("hls")
        assertEquals("That output is off on this server.", vm.state.value.outputs.error)

        // A moderator: the URLs, nothing to change, no target or key.
        val mod = FakeApi(roomJson(role = "moderator"))
        mod.outputs = listOf(OutputRow("r1", "rtmp", enabled = true, active = true, rtmpAvailable = true), OutputRow("t1", "ts", enabled = true, active = true, url = "https://x/live/lounge.ts", urlKind = "slug"))
        val vm2 = vm(mod)
        vm2.selectTab(ManageTab.OUTPUTS)
        val s = vm2.state.value.outputs
        assertTrue(s.ownerOnly)
        assertTrue(s.blocks!!.none { it.canTurnOn || it.canTurnOff || it.canRemove || it.canRotate || it.canCreate })
        assertNull(s.blocks[0].rtmp!!.target)
        assertFalse(s.blocks[0].rtmp!!.canChange)
        assertTrue(s.blocks[0].rtmp!!.noViewerUrl)
        assertEquals("https://x/live/lounge.ts", s.blocks[1].url)
        assertTrue(vm2.state.value.outputSettings!!.readOnly)
    }

    @Test
    fun deletingTheRoomAsksThenLeavesForTheLibrary() = runTest {
        val api = FakeApi(roomJson())
        val host = Host()
        val vm = vm(api, host)
        vm.deleteRoom()
        assertEquals("Delete the room \"Lounge\"? Its queue, members and history are deleted too.", vm.state.value.question!!.text)
        assertEquals("Delete", vm.state.value.question!!.okLabel)
        vm.answer(true)
        assertEquals("delete r1", api.calls.last())
        assertEquals(listOf<Route>(Route.Songs), host.routes)
        assertEquals(1, host.roomsChanged)
    }

    @Test
    fun aMemberGetsOnlyLeaveOthersAreToldAMissingRoomSaysSo() = runTest {
        val api = FakeApi(roomJson(role = "member", canModerate = false))
        val host = Host()
        val vm = vm(api, host)
        val s = vm.state.value
        assertEquals(ManageLoad.MEMBERSHIP, s.load)
        assertEquals("You are a member", s.roleLine)
        assertEquals("Leave the room", s.membership!!.leaveLabel)
        assertTrue(api.calls.none { it == "switches" })
        vm.leaveMembership()
        assertEquals("Leave Lounge? You lose your membership and can't open it again unless you are invited back.", vm.state.value.question!!.text)
        vm.answer(true)
        assertEquals("remove u1", api.calls.last())
        assertEquals(listOf<Route>(Route.Rooms), host.routes)

        val public = vm(FakeApi(roomJson(role = "member", canModerate = false, visibility = "public")), host)
        public.leaveMembership()
        assertEquals("Leave Lounge? You lose your membership.", public.state.value.question!!.text)
        public.answer(true)
        assertEquals(Route.Room("lounge"), host.routes.last())

        val visitor = vm(FakeApi(roomJson(role = "x", canModerate = false).replace("\"role\":\"x\",", "")))
        assertEquals(ManageLoad.NOT_MANAGER, visitor.state.value.load)

        val missing = FakeApi(roomJson()).also { it.notFound = true }
        val gone = vm(missing)
        assertEquals(ManageLoad.FAILED, gone.state.value.load)
        assertEquals("There is no room at this link.", gone.state.value.failure)
        missing.notFound = false
        gone.reload()
        assertEquals(ManageLoad.READY, gone.state.value.load)
    }

    @Test
    fun manageRoomsKeepsTheViewModelOfTheSameRoom() = runTest {
        val api = FakeApi(roomJson())
        val pages = ManageRooms(api, CoroutineScope(UnconfinedTestDispatcher(testScheduler)), Host(), tickMs = 0)
        assertNull(pages.page(Route.Room("lounge")))
        val vm = assertNotNull(pages.page(Route.RoomManage("lounge")))
        assertTrue(vm === pages.page(Route.RoomManage("r1")), "by id")
        assertTrue(vm === pages.page(Route.RoomManage("lounge")))
        val other = pages.page(Route.RoomManage("disco"))
        assertTrue(other !== vm)
        pages.close()
    }

    companion object {
        const val SETTINGS = """{"libraryRequests":true,"uploadRequests":true,"requestsPerActor":3,"allowDownvotes":false,""" +
            """"voteSkipThreshold":0.5,"noRepeatWindow":10,"transitionCard":false,"gapMs":0,"audioOnly":false,"requestsOnly":false,""" +
            """"guests":{"canVote":true,"canRequestLibrary":true,"canUpload":false,"canYoutube":false},""" +
            """"overlay":{"mode":"off","corner":"br","heightPct":22,"margin":3},""" +
            """"outputs":{"rtmp":{"playbackUrl":""},"autoOff":true,"autoOffMinutes":10,"ts":{"join":"next"}},""" +
            """"autoplay":{"selectors":"owner","upcoming":5,"mix":"random","recentPct":50,"requestsFirst":"first","stopAfterMinutes":120,"pullListenersCount":false},""" +
            """"estimatedDelayMs":{"rtmp":5000,"ts":2000,"hls":8000,"mp3":3000}}"""
    }
}
