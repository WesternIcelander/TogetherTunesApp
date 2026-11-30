package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.frame.SessionManageRoomApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Manage Room against the live test server, as alice (the fixture room's owner): the room with its settings and the
 * server switches parse, the view model loads every tab and saves a setting (put back), members by username and role,
 * a timeout in the bans list and Unban, and an MP3 output turned on and removed. Everything is put back at the end.
 */
class ManageRoomLiveTest {
    private val base = TestServer.baseUrl
    private val manifest = TestServer.manifest
    private val room = manifest.getValue("room").jsonObject
    private val roomId = room.getValue("id").jsonPrimitive.content
    private val slug = room.getValue("slug").jsonPrimitive.content
    private fun userId(key: String) = manifest.getValue("users").jsonObject.getValue(key).jsonObject.getValue("id").jsonPrimitive.content

    private class Host(override val myUserId: String) : ManageRoomHost {
        val routes = mutableListOf<Route>()
        override fun navigate(route: Route) {
            routes += route
        }
        override fun roomsChanged() = Unit
        override fun liveOutputs(roomId: String): List<OutputView>? = null
    }

    private suspend fun until(what: String, check: () -> Boolean) {
        withTimeout(10_000) {
            while (!check()) delay(20)
        }
        assertTrue(check(), what)
    }

    @Test
    fun theTabsAgainstTheRealServer() = runBlocking {
        val tokenA = TestServer.token("A")
        ApiClient(base, { tokenA }, OkHttp.create()).use { client ->
            val api = SessionManageRoomApi(client)
            val m = api.room(slug)
            assertEquals(roomId, m.room.id)
            assertEquals("owner", m.room.you.role)
            assertTrue(m.settings.containsKey("libraryRequests"))
            api.serverSwitches(roomId)
            val gapBefore = (m.settings["gapMs"] as JsonPrimitive).content
            val bob = userId("B")
            val bobBefore = api.members(roomId, null).items.firstOrNull { it.user.id == bob }?.role
            val mp3Before = api.outputs(roomId).firstOrNull { it.kind == "mp3" }

            val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + Job())
            val vm = ManageRoomViewModel(slug, api, scope, Host(userId("A")), tickMs = 0)
            try {
                vm.start()
                until("loaded") { vm.state.value.load == ManageLoad.READY }
                val s = vm.state.value
                assertEquals("You own this room", s.roleLine)
                assertNotNull(s.settings)

                // A setting saved through the view model, then put back.
                scope.launchAndWait { vm.setValue("gapMs", "1234") }
                scope.launchAndWait { vm.saveSettings() }
                until("saved") { vm.state.value.settings?.saved == "Saved." }
                assertEquals("1234", (api.room(roomId).settings["gapMs"] as JsonPrimitive).content)

                // Members: bob added by username as a moderator, then a member.
                scope.launchAndWait { vm.selectTab(ManageTab.MEMBERS) }
                until("members") { vm.state.value.members.rows.isNotEmpty() }
                scope.launchAndWait {
                    vm.setAddUsername("BOB")
                    vm.setAddRole("moderator")
                    vm.addMember()
                }
                until("bob a moderator") { vm.state.value.members.rows.any { it.id == bob && it.role == "moderator" } }
                scope.launchAndWait { vm.setMemberRole(bob, "member") }
                until("bob a member") { vm.state.value.members.rows.any { it.id == bob && it.role == "member" } }
                scope.launchAndWait {
                    vm.timeOut(bob)
                    vm.setQuestionInput("2")
                    vm.answer(true)
                }
                // The answer sends the timeout in its own coroutine; the Bans tab loads once (as on the web), so
                // wait until the server has it before opening the tab.
                withTimeout(10_000) {
                    while (api.bans(roomId, null).items.none { it.person.id == bob }) delay(50)
                }

                // Bans: the timeout, then Unban.
                scope.launchAndWait { vm.selectTab(ManageTab.BANS) }
                until("bob's timeout") { vm.state.value.bans.rows.any { it.person.id == bob } }
                val row = vm.state.value.bans.rows.first { it.person.id == bob }
                assertTrue(row.restriction.startsWith("Timeout until "))
                assertEquals("Account", row.identifiedBy)
                scope.launchAndWait { vm.unban(row.key) }
                until("unbanned") { vm.state.value.bans.rows.none { it.person.id == bob } }

                // Outputs: MP3 on, its URL, then removed (when the server allows it and the room had none).
                scope.launchAndWait { vm.selectTab(ManageTab.OUTPUTS) }
                until("outputs") { vm.state.value.outputs.blocks != null }
                val mp3 = vm.state.value.outputs.blocks!!.first { it.kind == "mp3" }
                if (mp3Before == null && mp3.canCreate) {
                    scope.launchAndWait { vm.turnOnOutput("mp3") }
                    until("mp3 on") { vm.state.value.outputs.blocks!!.first { it.kind == "mp3" }.url != null }
                    val on = vm.state.value.outputs.blocks!!.first { it.kind == "mp3" }
                    assertTrue(on.url!!.startsWith("http"))
                    assertEquals(m.room.visibility == "private", on.canRotate)
                    scope.launchAndWait {
                        vm.removeOutput("mp3")
                        vm.answer(true)
                    }
                    until("mp3 removed") { vm.state.value.outputs.blocks!!.first { it.kind == "mp3" }.url == null }
                }
            } finally {
                vm.close()
                scope.cancel()
                runCatching { client.delete("/api/rooms/$roomId/bans/users/$bob") }
                runCatching {
                    if (bobBefore == null) client.delete("/api/rooms/$roomId/members/$bob") else api.setRole(roomId, bob, bobBefore)
                }
                runCatching { api.update(roomId, buildJsonObject { putJsonObject("settings") { put("gapMs", gapBefore.toLong()) } }) }
                if (mp3Before == null) {
                    api.outputs(roomId).firstOrNull { it.kind == "mp3" }?.let { runCatching { api.deleteOutput(roomId, it.id) } }
                }
            }
            assertEquals(gapBefore, (api.room(roomId).settings["gapMs"] as JsonPrimitive).content)
        }
    }

    /** Runs [block] on the view model's thread and waits for it. */
    private suspend fun CoroutineScope.launchAndWait(block: () -> Unit) {
        launch { block() }.join()
    }
}
