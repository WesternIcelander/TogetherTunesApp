package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.colour.AppearancePrefs
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.settings.Invite
import io.siggi.togethertunes.shared.settings.InviteBody
import io.siggi.togethertunes.shared.settings.SessionInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The settings' rules: ports of `prefs.test.mjs`, `invites.test.mjs`, `accountdelete.test.mjs` and the sessions' labels. */
class SettingsRulesTest {
    private fun obj(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    // ---- prefs.test.mjs ----

    @Test
    fun parsingDefaultsForAnythingMissingOrNotUnderstood() {
        assertEquals(UserPrefs.DEFAULT, UserPrefs.parse(null))
        assertEquals(
            """{"doubleClickAlone":"play","webAudio":"auto","debug":false,"theme":"system","accent":"default","heartLiked":"pink","heartUnliked":"text","logo":"default"}""",
            UserPrefs.parse(null).toJson().toString(),
        )
        val p = UserPrefs.parse(
            obj(
                """{"doubleClickAlone":"queue","webAudio":"off","debug":true,"theme":"dark","accent":{"mode":"simple","h":1,"s":2},""" +
                    """"heartLiked":"accent","heartUnliked":"pink","logo":"flat"}""",
            ),
        )
        assertEquals(
            UserPrefs("queue", "off", true, AppearancePrefs(ColourPref.Simple(1, 2), HeartPref.Accent, HeartPref.Pink, LogoPref.FLAT, ThemePref.DARK)),
            p,
        )
        assertEquals(
            UserPrefs.DEFAULT,
            UserPrefs.parse(
                obj(
                    """{"doubleClickAlone":"x","webAudio":1,"debug":"yes","theme":"Dark","other":1,"accent":"pink",""" +
                        """"heartLiked":{"mode":"simple","h":400,"s":1},"heartUnliked":"blue","logo":"round"}""",
                ),
            ),
        )
        assertEquals(ThemePref.LIGHT, UserPrefs.parse(obj("""{"theme":"light"}""")).theme)
        assertEquals(listOf("Match System", "Light Mode", "Dark Mode"), SettingsRules.THEME_OPTIONS.map { it.label })
        assertEquals(listOf("system", "light", "dark"), SettingsRules.THEME_OPTIONS.map { it.value })
        assertEquals(listOf("Play it now", "Add it to the queue"), SettingsRules.DOUBLE_CLICK_OPTIONS.map { it.label })
    }

    @Test
    fun patchesCarryOnlyWhatChanges() {
        val cur = UserPrefs.parse(JsonObject(emptyMap()))
        assertNull(SettingsRules.prefsPatch(cur, cur))
        assertNull(SettingsRules.prefsPatch(cur, cur.copy(webAudio = "auto")))
        assertEquals(obj("""{"webAudio":"on"}"""), SettingsRules.prefsPatch(cur, cur.copy(webAudio = "on", debug = false)))
        assertEquals(UserPrefs.KEYS, SettingsRules.changedKeys(null, cur))
        assertEquals(listOf("debug"), SettingsRules.changedKeys(cur, cur.copy(debug = true)))
        // Colours compare by value.
        val blue = cur.copy(appearance = cur.appearance.copy(accent = ColourPref.Simple(215, 85)))
        assertEquals(emptyList(), SettingsRules.changedKeys(blue, blue.copy(appearance = blue.appearance.copy(accent = ColourPref.Simple(215, 85)))))
        assertEquals(listOf("accent"), SettingsRules.changedKeys(blue, blue.copy(appearance = blue.appearance.copy(accent = ColourPref.Simple(216, 85)))))
        assertEquals(
            obj("""{"accent":"default","logo":"flat"}"""),
            SettingsRules.prefsPatch(blue, blue.copy(appearance = blue.appearance.copy(accent = null, logo = LogoPref.FLAT))),
        )
        assertEquals(obj("""{"theme":"dark"}"""), SettingsRules.prefsPatch(cur, cur.copy(appearance = cur.appearance.copy(theme = ThemePref.DARK))))
    }

    @Test
    fun theDoubleClickWordingFollowsThePointer() {
        assertEquals("Double-click a song while on your own", SettingsRules.doubleClickLabel(touch = false))
        assertEquals("Double-tap a song while on your own", SettingsRules.doubleClickLabel(touch = true))
        assertEquals("In a room, double-tap requests the song.", SettingsRules.doubleClickHint(touch = true))
    }

    // ---- invites.test.mjs ----

    @Test
    fun theCreateBody() {
        assertEquals(InviteBody(168), SettingsRules.inviteBody("168", "").getOrThrow())
        assertEquals(InviteBody(24, "for Bob"), SettingsRules.inviteBody(24, "  for Bob ").getOrThrow())
        for (bad in listOf("0", "721", "1.5", "x")) assertTrue(SettingsRules.inviteBody(bad, "").isFailure, bad)
        assertTrue(SettingsRules.inviteBody(24, "a\nb").isFailure)
        assertEquals("The note must be one line.", SettingsRules.inviteBody(24, "a\nb").exceptionOrNull()?.message)
        assertTrue(SettingsRules.inviteBody(24, "x".repeat(201)).isFailure)
        assertEquals(200, SettingsRules.inviteBody(24, "x".repeat(200)).getOrThrow().note?.length)
        for ((hours, _) in SettingsRules.EXPIRY_OPTIONS) assertTrue(SettingsRules.inviteBody(hours, "").isSuccess)
        assertTrue(SettingsRules.EXPIRY_OPTIONS.any { it.first == SettingsRules.DEFAULT_EXPIRY_HOURS })
    }

    @Test
    fun inviteStatusTextAndRevoking() {
        val base = Invite(id = "i", createdAt = 1, expiresAt = 2)
        assertEquals("Not used yet", SettingsRules.inviteStatusText(base.copy(status = "pending")))
        assertEquals("Used by Bob", SettingsRules.inviteStatusText(base.copy(status = "used", usedBy = Actor("user", "u", "Bob"))))
        assertEquals("Used", SettingsRules.inviteStatusText(base.copy(status = "used")))
        assertEquals("Revoked", SettingsRules.inviteStatusText(base.copy(status = "revoked")))
        assertEquals("Expired", SettingsRules.inviteStatusText(base.copy(status = "expired")))
        assertEquals("odd", SettingsRules.inviteStatusText(base.copy(status = "odd")))
        assertTrue(SettingsRules.canRevoke(base.copy(status = "pending")))
        for (s in listOf("used", "revoked", "expired")) assertFalse(SettingsRules.canRevoke(base.copy(status = s)))
    }

    // ---- accountdelete.test.mjs (the parts for one's own account) ----

    @Test
    fun theSelfDeleteTextAsksForThePasswordOrTheUsername() {
        val pw = SettingsRules.deleteOwnText(true)
        assertTrue(pw.startsWith("Delete your account?"))
        assertTrue("rooms you own are deleted" in pw)
        assertTrue("Media you added stays" in pw)
        assertTrue("\"Deleted user\"" in pw)
        assertTrue(pw.endsWith("Enter your password to confirm."))
        assertTrue(SettingsRules.deleteOwnText(false).endsWith("Type your username to confirm."))
        assertTrue("rooms it owns are deleted" in SettingsRules.consequences(false))
    }

    @Test
    fun theSelfDeleteCheckAndBody() {
        assertTrue(SettingsRules.usernameMatches(" Bob ", "bob"))
        assertFalse(SettingsRules.usernameMatches("bo", "bob"))
        assertEquals("Enter your password.", SettingsRules.checkOwn(true, "", "c"))
        assertNull(SettingsRules.checkOwn(true, "x", "c"))
        assertNull(SettingsRules.checkOwn(false, "carl", "Carl"))
        assertEquals("Type your username exactly.", SettingsRules.checkOwn(false, "car", "Carl"))
        assertEquals(obj("""{"password":" secret "}"""), SettingsRules.ownBody(true, " secret "))
        assertEquals(obj("""{"username":"carl"}"""), SettingsRules.ownBody(false, " carl "))
    }

    @Test
    fun refusalsGetAShortText() {
        assertEquals("The password is wrong.", SettingsRules.deleteError("wrong_password", "x"))
        assertEquals("The last administrator can't be deleted.", SettingsRules.deleteError("last_admin", "x"))
        assertEquals("Server said", SettingsRules.deleteError("other", "Server said"))
        assertEquals("Network", SettingsRules.deleteError(null, "Network"))
        assertEquals("Too many wrong passwords; try again later.", SettingsRules.deleteError("rate_limited", "x"))
    }

    // ---- Sessions (account.ts deviceName, applogin.test.mjs) ----

    @Test
    fun sessionLabels() {
        assertEquals("App: Phone", SettingsRules.sessionDevice(SessionInfo(kind = "bearer", app = true, label = "Phone", userAgent = "Safari/1 iPhone")))
        assertEquals("App: TogetherTunes app", SettingsRules.sessionDevice(SessionInfo(kind = "bearer", app = true)))
        assertEquals("App", SettingsRules.sessionKind(SessionInfo(kind = "bearer", app = true)))
        assertEquals("Token", SettingsRules.sessionKind(SessionInfo(kind = "bearer")))
        assertEquals("Browser", SettingsRules.sessionKind(SessionInfo(kind = "cookie")))
        assertEquals("Unknown device", SettingsRules.deviceName(null))
        assertEquals("Firefox on Linux", SettingsRules.deviceName("Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"))
        assertEquals("Chrome on Android", SettingsRules.deviceName("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/140.0 Mobile Safari/537.36"))
        assertEquals("Edge on Windows", SettingsRules.deviceName("Mozilla/5.0 (Windows NT 10.0) AppleWebKit/537.36 Chrome/140.0 Safari/537.36 Edg/140.0"))
        assertEquals("Safari on iOS", SettingsRules.deviceName("Mozilla/5.0 (iPhone; CPU iPhone OS 15_1 like Mac OS X) Version/15.1 Mobile/15E148 Safari/604.1"))
        assertEquals("curl/8.0", SettingsRules.deviceName("curl/8.0"))
    }

    @Test
    fun linkingAProviderAsksForTheLinkIntent() {
        assertEquals("/auth/oidc/gh/start?intent=link", SettingsRules.providerLinkUrl("/auth/oidc/gh/start"))
        assertEquals("/auth/oidc/gh/start?x=1&intent=link", SettingsRules.providerLinkUrl("/auth/oidc/gh/start?x=1"))
        assertEquals("Work (disabled)", SettingsRules.providerLabel("Work", enabled = false))
    }
}
