package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.ServerInfo
import io.siggi.togethertunes.shared.AppVersion
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.HeartPref
import io.siggi.togethertunes.shared.colour.LogoPref
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.settings.CreatedInvite
import io.siggi.togethertunes.shared.settings.Identities
import io.siggi.togethertunes.shared.settings.IdentityProvider
import io.siggi.togethertunes.shared.settings.Invite
import io.siggi.togethertunes.shared.settings.InviteBody
import io.siggi.togethertunes.shared.settings.LinkedIdentity
import io.siggi.togethertunes.shared.settings.ProviderButton
import io.siggi.togethertunes.shared.settings.SessionInfo
import io.siggi.togethertunes.shared.settings.SettingsApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The user settings over a fake server: preferences applied at once and saved, the account, sessions and invites. */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {
    private class FakeApi : SettingsApi {
        var stored: JsonObject = UserPrefs.DEFAULT.toJson()
        val patches = mutableListOf<JsonObject>()
        var patchFail: ApiException? = null
        var patchGate: CompletableDeferred<Unit>? = null
        var me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice", roles = listOf("admin"), hasPassword = true,
            permissions = listOf("users.invite"))
        val calls = mutableListOf<String>()
        var sessionPages = mutableMapOf<String?, CursorPage<SessionInfo>>()
        var invitePages = mutableMapOf<String?, CursorPage<Invite>>()
        var createFail: ApiException? = null
        var deleteFail: ApiException? = null
        var passwordFail: ApiException? = null
        val reports = mutableListOf<JsonObject>()
        val deviceNames = mutableListOf<Pair<String, String?>>()
        var deviceFail: ApiException? = null

        override suspend fun settings(): JsonObject = stored

        override suspend fun setDeviceName(deviceId: String, name: String?): String? {
            deviceNames += deviceId to name
            deviceFail?.let { throw it }
            return name
        }

        override suspend fun patchSettings(patch: JsonObject): JsonObject {
            patches += patch
            patchGate?.await()
            patchFail?.let { throw it }
            stored = JsonObject(stored + patch)
            return stored
        }

        override suspend fun me(): Me = me

        override suspend fun setDisplayName(name: String): Me {
            calls += "name:$name"
            me = me.copy(displayName = name, name = name)
            return me
        }

        override suspend fun changePassword(current: String, new: String) {
            calls += "password:$current>$new"
            passwordFail?.let { throw it }
        }

        override suspend fun putAvatar(png: ByteArray): String? {
            calls += "avatar:${png.size}"
            return "/avatars/u1.jpg?v=2"
        }

        override suspend fun deleteAvatar() {
            calls += "deleteAvatar"
        }

        override suspend fun identities() = Identities(
            listOf(LinkedIdentity("i1", IdentityProvider("gh", "Code host", true), "a@example.org", 1_000, null)),
            hasPassword = true,
        )

        override suspend fun providers() = listOf(ProviderButton("gh", "Code host", false, "/auth/oidc/gh/start"), ProviderButton("work", "Work", false, "/auth/oidc/work/start"))

        override suspend fun removeIdentity(id: String) {
            calls += "removeIdentity:$id"
        }

        override suspend fun sessions(cursor: String?): CursorPage<SessionInfo> = sessionPages[cursor] ?: CursorPage()

        override suspend fun revokeSession(id: String) {
            calls += "revoke:$id"
        }

        override suspend fun revokeOtherSessions() {
            calls += "revokeOthers"
            sessionPages[null] = CursorPage(sessionPages[null]!!.items.filter { it.current })
        }

        override suspend fun invites(cursor: String?): CursorPage<Invite> = invitePages[cursor] ?: CursorPage()

        override suspend fun createInvite(body: InviteBody): CreatedInvite {
            createFail?.let { throw it }
            calls += "invite:${body.expiresInHours}:${body.note}"
            val inv = Invite("n1", "pending", 5, 99, body.note)
            invitePages[null] = CursorPage(listOf(inv) + (invitePages[null]?.items ?: emptyList()))
            return CreatedInvite(inv, "CODE", "https://tunes.example/register?invite=CODE")
        }

        override suspend fun revokeInvite(id: String): Invite {
            calls += "revokeInvite:$id"
            return Invite(id, "revoked", 1, 2)
        }

        override suspend fun deleteAccount(body: JsonObject) {
            calls += "deleteAccount:$body"
            deleteFail?.let { throw it }
        }

        override suspend fun sendDiagnostics(report: JsonObject) {
            reports += report
        }

        var serverInfo = ServerInfo(name = ServerInfo.SERVER_NAME, version = "1.4.2", apiVersion = 1)
        var serverInfoFail: Exception? = null

        override suspend fun serverInfo(): ServerInfo {
            calls += "serverInfo"
            serverInfoFail?.let { throw it }
            return serverInfo
        }

        override fun absoluteUrl(path: String) = "https://tunes.example$path"
    }

    private class Host(private val api: FakeApi) : SettingsHost {
        override var me: Me? = api.me
        val prefs = mutableListOf<UserPrefs>()
        var signedOut = 0

        override fun meChanged(me: Me) {
            this.me = me
        }

        override fun prefsChanged(prefs: UserPrefs) {
            this.prefs += prefs
        }

        override fun signedOut() {
            signedOut++
        }

        override fun diagnostics(): JsonObject = buildJsonObject { put("client", "app") }

        override var tokenStorage = io.siggi.togethertunes.shared.auth.TokenStorageKind.SYSTEM

        override var deviceId: String? = null
        var listed: String? = null

        override fun deviceName(): String? = listed
    }

    private class Env(test: TestScope) {
        val api = FakeApi()
        val host = Host(api)
        val scope = CoroutineScope(UnconfinedTestDispatcher(test.testScheduler))
        val vm = SettingsViewModel(api, scope, host)
        val s get() = vm.state.value
    }

    @Test
    fun thePreferencesLoadAndEachChangeAppliesAtOnceAndIsSaved() = runTest {
        val env = Env(this)
        env.api.stored = JsonObject(env.api.stored + ("debug" to JsonPrimitive(true)))
        env.vm.load()
        assertTrue(env.s.prefs.loaded)
        assertTrue(env.host.prefs.last().debug, "the host hears the loaded preferences (debug mode)")
        assertEquals(3, env.s.prefs.colours.size)

        val gate = CompletableDeferred<Unit>()
        env.api.patchGate = gate
        env.vm.setTheme("dark")
        // Applied before the server answers.
        assertEquals(ThemePref.DARK, env.host.prefs.last().theme)
        assertEquals("dark", env.s.prefs.theme)
        assertEquals(SettingsRules.SAVING, env.s.prefs.status)
        gate.complete(Unit)
        assertEquals(SettingsRules.SAVED, env.s.prefs.status)
        assertEquals(listOf(JsonObject(mapOf("theme" to JsonPrimitive("dark")))), env.api.patches)
        // Nothing changes: no request.
        env.vm.setTheme("dark")
        assertEquals(1, env.api.patches.size)
        env.api.patchGate = null

        env.vm.setDoubleClick("queue")
        env.vm.setLogo("flat")
        env.vm.setDebug(false)
        assertEquals("queue", env.s.prefs.prefs.doubleClickAlone)
        assertEquals(LogoPref.FLAT, env.host.prefs.last().appearance.logo)
        assertFalse(env.host.prefs.last().debug)
        assertEquals(listOf("doubleClickAlone", "logo", "debug"), env.api.patches.drop(1).map { it.keys.single() })
    }

    @Test
    fun thisDeviceIsNamedWithTheDevicesEndpoint() = runTest {
        val env = Env(this)
        env.vm.load()
        assertNull(env.s.prefs.device, "no device id: no This device")
        env.host.deviceId = "device-0001"
        env.vm.hostChanged()
        assertEquals("", env.s.prefs.device?.name)
        // The room's devices list tells the name (the OS's, or one given on another device).
        env.host.listed = "Siggi's iPhone"
        env.vm.hostChanged()
        assertEquals("Siggi's iPhone", env.s.prefs.device?.name)
        env.vm.saveDeviceName("  Living   room ")
        assertEquals<List<Pair<String, String?>>>(listOf("device-0001" to "Living room"), env.api.deviceNames)
        assertEquals("Living room", env.s.prefs.device?.name)
        assertEquals(SettingsRules.SAVED, env.s.prefs.device?.status)
        // Empty resets it (null).
        env.vm.saveDeviceName("   ")
        assertEquals<Pair<String, String?>>("device-0001" to null, env.api.deviceNames.last())
        assertEquals("", env.s.prefs.device?.name)
        // The server's refusal shows.
        env.api.deviceFail = ApiException(400, "invalid_name", "That name can't be used.")
        env.vm.saveDeviceName("x")
        assertEquals("That name can't be used.", env.s.prefs.device?.error)
        assertNull(env.s.prefs.device?.status)
        assertEquals("This device", env.s.prefs.device?.heading)
    }

    @Test
    fun aFailedSavePutsTheOldValuesBack() = runTest {
        val env = Env(this)
        env.vm.load()
        env.api.patchFail = ApiException(400, "invalid_setting", "Not a setting.")
        env.vm.setTheme("light")
        assertEquals(ThemePref.SYSTEM, env.host.prefs.last().theme)
        assertEquals("system", env.s.prefs.theme)
        assertEquals("Not a setting.", env.s.prefs.error)
        assertNull(env.s.prefs.status)
    }

    @Test
    fun theColourFieldsPreviewWhileDraggingAndSaveWhenLetGo() = runTest {
        val env = Env(this)
        env.vm.load()
        env.vm.colourOption(ColourFieldKind.ACCENT, ColourFields.CUSTOM)
        val custom = env.s.prefs.colours.first { it.kind == ColourFieldKind.ACCENT }
        assertTrue(custom.custom)
        assertEquals(1, env.api.patches.size, "Custom saves the colour it starts from")
        env.vm.colourSlide(ColourFieldKind.ACCENT, ColourSlider.H, 100)
        env.vm.colourSlide(ColourFieldKind.ACCENT, ColourSlider.H, 120)
        assertEquals(120, env.s.prefs.colours.first { it.kind == ColourFieldKind.ACCENT }.sliders.first().value)
        assertEquals(1, env.api.patches.size, "nothing is saved while dragging")
        env.vm.colourSlideDone(ColourFieldKind.ACCENT)
        assertEquals(2, env.api.patches.size)
        val accent = env.host.prefs.last().appearance.accent
        assertIs<ColourPref.Simple>(accent)
        assertEquals(120, accent.h)
        // Advanced from the derived values, then a swatch keeps Advanced.
        env.vm.colourMode(ColourFieldKind.ACCENT, ColourFields.ADVANCED)
        assertTrue(env.s.prefs.colours.first().advanced)
        env.vm.colourSwatch(ColourFieldKind.ACCENT, 0)
        assertIs<ColourPref.Advanced>(env.host.prefs.last().appearance.accent)
        // Default.
        env.vm.colourDefault(ColourFieldKind.ACCENT)
        assertNull(env.host.prefs.last().appearance.accent)
        env.vm.colourOption(ColourFieldKind.HEART_UNLIKED, "accent")
        assertEquals(HeartPref.Accent, env.host.prefs.last().appearance.heartUnliked)
    }

    @Test
    fun theAccountTab() = runTest {
        val env = Env(this)
        env.vm.hostChanged()
        env.vm.selectTab(SettingsTab.ACCOUNT)
        val a = env.s.account
        assertEquals("alice", a.username)
        assertEquals("admin", a.roles)
        assertEquals("A", a.letter)
        assertNull(a.avatarUrl)
        assertEquals(listOf("Code host"), a.identities.map { it.provider })
        assertEquals(listOf(ProviderLinkRow("Work", "https://tunes.example/auth/oidc/work/start?intent=link")), a.linkable)

        env.vm.saveDisplayName("  Ally ")
        assertEquals("name:Ally", env.api.calls.last())
        assertEquals("Ally", env.host.me?.displayName)
        assertEquals(SettingsRules.NAME_SAVED, env.s.account.nameStatus)

        var closed = false
        env.vm.savePicture(ByteArray(10)) { closed = true }
        assertTrue(closed)
        assertEquals("https://tunes.example/avatars/u1.jpg?v=2", env.s.account.avatarUrl)
        assertEquals("/avatars/u1.jpg?v=2", env.host.me?.avatarUrl, "the frame hears the new picture")
        env.vm.askRemovePicture()
        assertEquals(SettingsDialog.RemovePicture, env.s.dialog)
        env.vm.removePicture()
        assertNull(env.s.account.avatarUrl)
        assertEquals(SettingsRules.PICTURE_REMOVED, env.s.account.pictureStatus)

        env.vm.removeIdentity("i1")
        assertTrue("removeIdentity:i1" in env.api.calls)
    }

    @Test
    fun changingThePassword() = runTest {
        val env = Env(this)
        env.vm.openChangePassword()
        env.vm.changePassword("old", "new1", "new2")
        assertEquals(SettingsRules.PASSWORDS_DIFFER, (env.s.dialog as SettingsDialog.ChangePassword).error)
        env.api.passwordFail = ApiException(400, "wrong_password", "The current password is wrong.")
        env.vm.changePassword("old", "new1", "new1")
        assertEquals("The current password is wrong.", (env.s.dialog as SettingsDialog.ChangePassword).error)
        env.api.passwordFail = null
        env.vm.changePassword("old", "new1", "new1")
        assertNull(env.s.dialog)
        assertEquals(SettingsRules.PASSWORD_CHANGED, env.s.account.passwordStatus)
    }

    @Test
    fun deletingTheAccountSignsOut() = runTest {
        val env = Env(this)
        env.vm.openDeleteAccount()
        val d = env.s.dialog
        assertIs<SettingsDialog.DeleteAccount>(d)
        assertTrue(d.hasPassword)
        env.vm.deleteAccount("")
        assertEquals("Enter your password.", (env.s.dialog as SettingsDialog.DeleteAccount).error)
        env.api.deleteFail = ApiException(403, "wrong_password", "x")
        env.vm.deleteAccount("bad")
        assertEquals("The password is wrong.", (env.s.dialog as SettingsDialog.DeleteAccount).error)
        assertEquals(0, env.host.signedOut)
        env.api.deleteFail = null
        env.vm.deleteAccount("good")
        assertEquals("""deleteAccount:{"password":"good"}""", env.api.calls.last())
        assertNull(env.s.dialog)
        assertEquals(1, env.host.signedOut)
    }

    @Test
    fun sessionsThisDeviceMarkedRevokeAndLogOutEverywhereElse() = runTest {
        val env = Env(this)
        env.api.sessionPages[null] = CursorPage(
            listOf(
                SessionInfo("s1", "bearer", 1, 2, 3, app = true, label = "Laptop", current = true),
                SessionInfo("s2", "cookie", 1, 2, 3, userAgent = "Mozilla/5.0 (X11; Linux x86_64) Firefox/140.0"),
            ),
            "c2",
        )
        env.api.sessionPages["c2"] = CursorPage(listOf(SessionInfo("s3", "bearer", 1, 2, 3)))
        env.vm.selectTab(SettingsTab.SESSIONS)
        val rows = env.s.sessions.rows
        assertEquals(listOf("App: Laptop", "Firefox on Linux"), rows.map { it.device })
        assertEquals(listOf(SettingsRules.LOG_OUT, SettingsRules.REVOKE), rows.map { it.button })
        assertTrue(env.s.sessions.hasMore)
        env.vm.loadMoreSessions()
        assertEquals(listOf("s1", "s2", "s3"), env.s.sessions.rows.map { it.id })
        assertFalse(env.s.sessions.hasMore)
        env.vm.revokeSession("s2")
        assertEquals("revoke:s2", env.api.calls.last())
        assertEquals(listOf("s1", "s3"), env.s.sessions.rows.map { it.id })
        env.vm.revokeOtherSessions()
        assertEquals(listOf("s1"), env.s.sessions.rows.map { it.id })
        // This device's Log out signs the app out (the token is revoked by signing out).
        env.vm.revokeSession("s1")
        assertEquals(1, env.host.signedOut)
    }

    @Test
    fun theStorageTabShowsWhereTheFrameHasOfflineStorage() = runTest {
        val api = FakeApi()
        val host = Host(api)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val storage = StorageViewModel(kotlinx.coroutines.flow.MutableStateFlow(null), scope)
        val vm = SettingsViewModel(api, scope, host, storage = storage)
        vm.hostChanged()
        assertEquals(SettingsTab.entries, vm.state.value.tabs)
        vm.open("storage")
        assertEquals(SettingsTab.STORAGE, vm.state.value.tab)
        assertFalse(storage.state.value.available, "no downloads yet: Loading…")
        storage.close()
    }

    @Test
    fun invitesCreateShowsTheLinkOnceRevokeAndTheTab() = runTest {
        val env = Env(this)
        env.vm.hostChanged()
        assertEquals(SettingsTab.entries - SettingsTab.STORAGE, env.s.tabs, "no Storage tab without offline storage")
        env.api.invitePages[null] = CursorPage(listOf(Invite("old", "used", 1, 2, "for Bob", usedBy = Actor("user", "u2", "Bob"))))
        env.vm.open(Route.INVITES)
        assertEquals(SettingsTab.INVITES, env.s.tab)
        assertTrue(env.s.invites.canCreate)
        assertEquals(listOf("Used by Bob"), env.s.invites.rows.map { it.status })
        assertFalse(env.s.invites.rows.single().canRevoke)
        var cleared = false
        env.vm.createInvite("a\nb") { cleared = true }
        assertEquals("The note must be one line.", env.s.invites.error)
        env.vm.setInviteExpiry(24)
        env.vm.createInvite(" for Carl ") { cleared = true }
        assertTrue(cleared)
        assertEquals("invite:24:for Carl", env.api.calls.last())
        assertEquals("https://tunes.example/register?invite=CODE", env.s.invites.created?.url)
        assertEquals(listOf("n1", "old"), env.s.invites.rows.map { it.id })
        assertTrue(env.s.invites.rows.first().canRevoke)
        env.vm.revokeInvite("n1")
        assertEquals("Revoked", env.s.invites.rows.first().status)
        env.api.createFail = ApiException(409, "too_many_invites", "x")
        env.vm.createInvite("")
        assertEquals(SettingsRules.TOO_MANY_INVITES, env.s.invites.error)
        // Without the permission there is no Invites tab, and it opens Preferences.
        env.host.me = env.host.me!!.copy(permissions = emptyList())
        env.vm.hostChanged()
        assertFalse(SettingsTab.INVITES in env.s.tabs)
        assertEquals(SettingsTab.PREFERENCES, env.s.tab)
    }

    @Test
    fun sendDiagnosticsPostsTheReport() = runTest {
        val env = Env(this)
        env.vm.sendDiagnostics()
        assertEquals(1, env.api.reports.size)
        assertEquals(SettingsRules.DIAGNOSTICS_SENT, env.s.prefs.diagnosticsStatus)
        assertNotNull(env.api.reports.single()["client"])
    }

    @Test
    fun aboutShowsTheAppsVersionAndReadsTheServersEachTimeItShows() = runTest {
        val env = Env(this)
        assertEquals(SettingsTab.ABOUT, env.s.tabs.last(), "About is always the last tab")
        // Before it shows: the app's version is known, the server's not read yet.
        assertEquals("TogetherTunes", env.s.about.appName)
        assertEquals(AppVersion.VERSION + " (" + AppVersion.BUILD + ")", env.s.about.appVersion)
        assertEquals(FrameViewModel.LOADING, env.s.about.serverVersion)
        assertFalse("serverInfo" in env.api.calls)

        env.vm.open("about")
        assertEquals(SettingsTab.ABOUT, env.s.tab)
        assertEquals("https://tunes.example", env.s.about.server)
        assertEquals("1.4.2", env.s.about.serverVersion)
        assertEquals(null, env.s.about.serverError)

        // The server was updated meanwhile: shown again, read again.
        env.api.serverInfo = env.api.serverInfo.copy(version = "1.5.0")
        env.vm.selectTab(SettingsTab.PREFERENCES)
        env.vm.selectTab(SettingsTab.ABOUT)
        assertEquals("1.5.0", env.s.about.serverVersion)
        assertEquals(2, env.api.calls.count { it == "serverInfo" })
    }

    @Test
    fun aboutKeepsAVersionReadEarlierWhenTheServerCantBeReached() = runTest {
        val env = Env(this)
        env.api.serverInfoFail = ApiException(0, "network", "Can't reach the server.")
        env.vm.selectTab(SettingsTab.ABOUT)
        assertEquals(AboutRules.UNKNOWN, env.s.about.serverVersion)
        assertEquals("Can't reach the server.", env.s.about.serverError)

        env.api.serverInfoFail = null
        env.vm.selectTab(SettingsTab.ABOUT)
        assertEquals("1.4.2", env.s.about.serverVersion)
        assertEquals(null, env.s.about.serverError)

        env.api.serverInfoFail = ApiException(0, "network", "Can't reach the server.")
        env.vm.selectTab(SettingsTab.ABOUT)
        assertEquals("1.4.2", env.s.about.serverVersion, "the version read earlier stays")
        assertEquals("Can't reach the server.", env.s.about.serverError)

        // A server that sends no version.
        env.api.serverInfoFail = null
        env.api.serverInfo = env.api.serverInfo.copy(version = " ")
        env.vm.selectTab(SettingsTab.ABOUT)
        assertEquals(AboutRules.UNKNOWN, env.s.about.serverVersion)
    }

    @Test
    fun theAppVersionIsGeneratedFromGradleProperties() {
        assertTrue(Regex("""[1-9][0-9]*\.[0-9]+\.[0-9]+""").matches(AppVersion.VERSION), AppVersion.VERSION)
        assertTrue(AppVersion.BUILD >= 1)
        assertEquals("2.3.4 (56)", AboutRules.appVersion("2.3.4", 56))
    }

    @Test
    fun theNoticesAreSplitIntoBlocksAtBlankLines() {
        val text = "Title\r\n=====\r\n\r\nA library (Apache-2.0)  \n  https://example.org\n\n\n   \n--- MIT ---\nPermission is hereby granted\n"
        assertEquals(
            listOf("Title\n=====", "A library (Apache-2.0)\n  https://example.org", "--- MIT ---\nPermission is hereby granted"),
            AboutRules.noticeBlocks(text),
        )
        assertEquals(emptyList(), AboutRules.noticeBlocks(""))
        assertEquals(emptyList(), AboutRules.noticeBlocks("\n \n"))
    }

    @Test
    fun accountSaysWhenTheSignInIsKeptInTheEncryptedFile() = runTest {
        val env = Env(this)
        env.vm.selectTab(SettingsTab.ACCOUNT)
        assertEquals(null, env.s.account.tokenNotice, "the system's credential store: no line")
        env.host.tokenStorage = io.siggi.togethertunes.shared.auth.TokenStorageKind.ENCRYPTED_FILE
        env.vm.hostChanged()
        assertEquals(SettingsRules.TOKEN_FILE_NOTICE, env.s.account.tokenNotice)
        // Also before the user is known.
        env.host.me = null
        env.vm.hostChanged()
        assertEquals(SettingsRules.TOKEN_FILE_NOTICE, env.s.account.tokenNotice)
        env.host.tokenStorage = io.siggi.togethertunes.shared.auth.TokenStorageKind.SYSTEM
        env.vm.hostChanged()
        assertEquals(null, env.s.account.tokenNotice)
    }

}
