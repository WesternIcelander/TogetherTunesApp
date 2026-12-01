package io.siggi.togethertunes.shared.viewmodel

import io.ktor.client.engine.okhttp.OkHttp
import io.siggi.togethertunes.shared.admin.SessionAdminApi
import io.siggi.togethertunes.shared.api.ApiClient
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.testserver.TestServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Administration's people calls against the live test server: every list parses, a role and a user round-trip, bob is refused. */
class AdminLiveTest {
    @Test
    fun theListsParseAndChangesRoundTrip() = runBlocking {
        val token = TestServer.token("A")
        ApiClient(TestServer.baseUrl, { token }, OkHttp.create()).use { client ->
            val api = SessionAdminApi(client)
            val users = api.users("", false, null, 50)
            val bob = users.items.first { it.username == "bob" }
            assertTrue(AdminRules.userStatus(bob).isNotEmpty())
            api.users("", true, null, 10)
            api.user(bob.id)
            val roles = api.roles()
            assertTrue(roles.items.any { it.builtin } && roles.permissions.isNotEmpty())
            api.providers()
            api.guests("", null, 10)
            val audit = api.audit("", "", null, 5)
            assertTrue(audit.items.isNotEmpty())
            for (e in audit.items) AdminRules.detailsText(e.details)
            api.audit("auth.login", "", null, 5).items.forEach { assertEquals("auth.login", it.action) }
            val status = api.libraryImport(bob.id)
            LibraryImportRules.importView(status)

            // A role made, renamed and deleted; a user made and deleted.
            val role = api.createRole("livetest")
            api.patchRole(role.id, JsonObject(mapOf("name" to JsonPrimitive("livetest2"))))
            api.setRolePermissions(role.id, listOf(roles.permissions.first().name))
            assertTrue(api.roles().items.any { it.id == role.id && it.name == "livetest2" })
            api.deleteRole(role.id)
            val u = api.createUser("livetest", "Live", "temporary-pass-1")
            assertTrue(u.mustChangePassword)
            assertEquals(true, api.patchUser(u.id, JsonObject(mapOf("disabled" to JsonPrimitive(true)))).disabled)
            api.deleteUser(u.id)
            api.purgeUser(u.id)
        }
        val bobToken = TestServer.token("B")
        ApiClient(TestServer.baseUrl, { bobToken }, OkHttp.create()).use { client ->
            val e = assertFailsWith<ApiException> { SessionAdminApi(client).users("", false, null, 5) }
            assertEquals(403, e.status)
        }
    }
}
