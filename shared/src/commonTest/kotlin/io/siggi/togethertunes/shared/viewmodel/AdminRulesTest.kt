package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminGuest
import io.siggi.togethertunes.shared.admin.AdminUser
import io.siggi.togethertunes.shared.admin.LoginProvider
import io.siggi.togethertunes.shared.admin.RoleRef
import io.siggi.togethertunes.shared.api.model.Me
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Administration's rules: `accountdelete.test.mjs` (the admin's half), `admin-tools.test.mjs`'s audit log, and the app's own. */
class AdminRulesTest {
    private fun me(vararg permissions: String) = Me(kind = "user", id = "u1", username = "alice", permissions = permissions.toList())

    @Test
    fun sectionsFollowThePermissions() {
        assertEquals(emptyList(), AdminRules.sections(null))
        assertEquals(emptyList(), AdminRules.sections(me("room.create")))
        assertEquals(listOf(AdminSection.USERS, AdminSection.GUESTS, AdminSection.AUDIT), AdminRules.sections(me("admin.users")))
        assertEquals(listOf(AdminSection.ROLES), AdminRules.sections(me("admin.roles")))
        assertEquals(listOf(AdminSection.PROVIDERS), AdminRules.sections(me("admin.providers")))
        assertEquals(AdminSection.entries, AdminRules.sections(me("admin.users", "admin.roles", "admin.providers", "admin.settings", "admin.jobs")))
        assertEquals(emptyList(), AdminRules.sections(Me(kind = "guest", permissions = listOf("admin.users"))))
        assertFalse(AdminRules.canViewIps(me("admin.users")))
        assertTrue(AdminRules.canViewIps(me("ip.view")))
        assertEquals("You don't have permission for this page.", AdminRules.loadError(403, "forbidden"))
        assertEquals("Log in as an administrator first.", AdminRules.loadError(401, "x"))
        assertEquals("Server said", AdminRules.loadError(500, "Server said"))
    }

    @Test
    fun theAdminDeleteTextsNameTheAccount() {
        val t = AdminRules.deleteUserText("bob")
        assertTrue(t.startsWith("Delete the account \"bob\"?"))
        assertTrue("rooms it owns are deleted" in t)
        assertTrue(t.endsWith("Type the username to confirm."))
        assertEquals(null, AdminRules.checkUser("BOB", "bob"))
        assertEquals(null, AdminRules.checkUser(" bob ", "bob"))
        assertEquals("Type the username exactly.", AdminRules.checkUser("bobby", "bob"))
    }

    @Test
    fun purgingTextsAndRefusals() {
        assertEquals("Remove every trace of this user, including their audit log entries? This can't be undone.", AdminRules.PURGE_TEXT)
        val t = AdminRules.deleteAndPurgeText("bob")
        assertTrue(t.startsWith("Delete the account \"bob\" and purge it?"))
        assertTrue("rooms it owns are deleted" in t)
        assertTrue("including its audit log entries" in t)
        assertTrue(t.endsWith("Type the username to confirm."))
        assertEquals("Deleted @5", AdminRules.deletedRowText(5) { "@$it" })
        assertEquals("Only a deleted account can be purged.", AdminRules.deleteError("not_deleted", "x"))
        assertEquals("This user no longer exists.", AdminRules.deleteError("user_not_found", "x"))
        assertEquals("The last administrator can't be deleted.", AdminRules.deleteError("last_admin", "x"))
        assertEquals("Server said", AdminRules.deleteError("other", "Server said"))
    }

    @Test
    fun userTexts() {
        val u = AdminUser("u2", "bob", "Bob", email = "bob@example.com", createdAt = 7, roles = listOf(RoleRef("r1", "admin"), RoleRef("r2", "member")))
        assertEquals("active", AdminRules.userStatus(u))
        assertEquals("disabled, no password, temporary password", AdminRules.userStatus(u.copy(disabled = true, hasPassword = false, mustChangePassword = true)))
        assertEquals("admin, member", AdminRules.rolesText(u))
        assertEquals("Created @7 · active · bob@example.com", AdminRules.userDetailLine(u) { "@$it" })
        assertEquals("At least 10 characters.", AdminRules.checkPassword("short"))
        assertNull(AdminRules.checkPassword("long enough"))
        assertEquals("Disable bob? They are logged out everywhere and can't log in.", AdminRules.disableQuestion("bob"))
    }

    @Test
    fun guestLinesShowTheAddressOnlyWithIpView() {
        val g = AdminGuest("g1", "Visitor", "guest", nameChosen = true, banned = true, createdAt = 1, lastSeenAt = 2, ip = "203.0.113.5")
        assertEquals("Last seen @2 · first seen @1 · banned", AdminRules.guestLine(g, { "@$it" }, showIp = false))
        assertEquals("Last seen @2 · first seen @1 · banned · 203.0.113.5", AdminRules.guestLine(g, { "@$it" }, showIp = true))
        assertEquals("Last seen @2 · first seen @1 · name not chosen", AdminRules.guestLine(g.copy(nameChosen = false, banned = false, ip = null), { "@$it" }, true))
    }

    @Test
    fun auditQueryDetailsAndTime() {
        assertEquals("/api/admin/audit?limit=50", AdminRules.auditPath("", ""))
        assertEquals("/api/admin/audit?action=auth.login&actor=u%201&cursor=c%261&limit=20", AdminRules.auditPath(" auth.login ", "u 1", "c&1", 20))
        assertEquals("", AdminRules.detailsText(null))
        assertEquals("", AdminRules.detailsText(JsonNull))
        val details = Json.parseToJsonElement("""{"itemId":"x","kind":"youtube","n":2,"gone":null,"list":["a"]}""")
        assertEquals("itemId: x, kind: youtube, n: 2, list: [\"a\"]", AdminRules.detailsText(details))
        assertEquals("\"plain\"", AdminRules.detailsText(JsonPrimitive("plain")))
        assertEquals("[1,2]", AdminRules.detailsText(Json.parseToJsonElement("[1, 2]")))
        assertEquals("2026-11-11 12:00:05", AdminRules.formatTime(1_794_398_405_000, TimeZone.UTC))
        assertTrue(AdminRules.AUDIT_ACTIONS.containsAll(EXTRA_AUDIT_ACTIONS), "the build's own actions are suggested too")
        assertTrue("auth.login" in AdminRules.AUDIT_ACTIONS)
        assertEquals(listOf("auth.login", "auth.login_failed", "auth.login_throttled", "auth.logout"), AdminRules.actionSuggestions("auth.log"))
        assertEquals(emptyList(), AdminRules.actionSuggestions(" "))
        assertTrue("room.guest_banned" in AdminRules.actionSuggestions("banned"))
    }

    @Test
    fun providerFormsAndBodies() {
        val p = LoginProvider(
            "p1", "corp", "Corp", "oauth2", issuer = null, clientId = "abc", hasClientSecret = true, scopes = "openid",
            claimMapping = buildJsonObject { put("sub", "id") }, redirectUri = "https://tt/auth/oidc/corp/callback", identities = 1,
        )
        assertEquals("Redirect URI to register at the provider: https://tt/auth/oidc/corp/callback · 1 linked account", AdminRules.providerInfo(p))
        assertEquals("unchanged", AdminRules.secretPlaceholder(p))
        assertEquals("none", AdminRules.secretPlaceholder(p.copy(hasClientSecret = false)))
        assertEquals("none (public client)", AdminRules.secretPlaceholder(null))
        val form = AdminRules.providerForm(p)
        assertEquals("{\n    \"sub\": \"id\"\n}", form.claimMapping)
        assertEquals("", form.issuer)

        // A save keeps the secret, trims, empty issuer and scopes as null, the mapping parsed; no kind on a PATCH.
        val patch = AdminRules.providerBody(form.copy(slug = " corp ", scopes = " "), adding = false)
        assertEquals(JsonPrimitive("corp"), patch["slug"])
        assertEquals(JsonNull, patch["issuer"])
        assertEquals(JsonNull, patch["scopes"])
        assertEquals(buildJsonObject { put("sub", "id") }, patch["claimMapping"])
        assertFalse("clientSecret" in patch)
        assertFalse("kind" in patch)
        assertEquals(JsonNull, AdminRules.providerBody(form.copy(removeSecret = true), false)["clientSecret"])
        assertEquals(JsonPrimitive("s3cret"), AdminRules.providerBody(form.copy(clientSecret = "s3cret", removeSecret = true), false)["clientSecret"])

        // Adding sends the kind; an empty mapping is null; a bad one is refused before sending.
        val add = AdminRules.providerBody(AdminRules.providerForm(null).copy(slug = "x", displayName = "X", clientId = "c"), adding = true)
        assertEquals(JsonPrimitive("oidc"), add["kind"])
        assertEquals(JsonNull, add["claimMapping"])
        assertEquals(JsonPrimitive(true), add["enabled"])
        val e = assertFailsWith<IllegalArgumentException> { AdminRules.providerBody(form.copy(claimMapping = "{nope"), false) }
        assertEquals("The claim mapping isn't valid JSON.", e.message)
        assertTrue(AdminRules.providerBody(form, false) is JsonObject)
    }

    @Test
    fun roleTexts() {
        assertEquals("admin (built-in)", AdminRules.roleTitle("admin", true))
        assertEquals("dj", AdminRules.roleTitle("dj", false))
        assertEquals(" (off: guests is disabled)", AdminRules.featureOffText("guests"))
        assertEquals("Delete the role dj? Its users lose it.", AdminRules.deleteRoleQuestion("dj"))
    }
}
