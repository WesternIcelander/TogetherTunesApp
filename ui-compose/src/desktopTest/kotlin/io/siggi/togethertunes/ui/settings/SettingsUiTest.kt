package io.siggi.togethertunes.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.colour.ColourPref
import io.siggi.togethertunes.shared.colour.ThemePref
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.settings.CreatedInvite
import io.siggi.togethertunes.shared.settings.Identities
import io.siggi.togethertunes.shared.settings.Invite
import io.siggi.togethertunes.shared.settings.InviteBody
import io.siggi.togethertunes.shared.settings.ProviderButton
import io.siggi.togethertunes.shared.settings.SessionInfo
import io.siggi.togethertunes.shared.settings.SettingsApi
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SettingsHost
import io.siggi.togethertunes.shared.viewmodel.SettingsTab
import io.siggi.togethertunes.shared.viewmodel.SettingsViewModel
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.UserPrefs
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import io.siggi.togethertunes.ui.frame.WideFrame
import io.siggi.togethertunes.ui.frame.WideFrameTest
import io.siggi.togethertunes.ui.library.ItemToolsEnv
import io.siggi.togethertunes.ui.library.PickedImage
import io.siggi.togethertunes.ui.library.ProvideItemToolsEnv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The settings' Compose screens on a fake server: the preferences and colours, the profile picture's crop, sessions and invites. */
@OptIn(ExperimentalTestApi::class)
class SettingsUiTest {
    private class FakeApi : SettingsApi {
        @Volatile var stored: JsonObject = UserPrefs.DEFAULT.toJson()
        val patches = java.util.concurrent.CopyOnWriteArrayList<JsonObject>()
        val avatars = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        var me = Me(kind = "user", id = "u1", username = "alice", displayName = "Alice", name = "Alice", roles = listOf("admin"),
            hasPassword = true, permissions = listOf("users.invite"))

        override suspend fun settings() = stored
        override suspend fun patchSettings(patch: JsonObject): JsonObject {
            patches += patch
            stored = JsonObject(stored + patch)
            return stored
        }
        override suspend fun me() = me
        override suspend fun setDisplayName(name: String): Me = me.copy(displayName = name, name = name).also { me = it }
        override suspend fun changePassword(current: String, new: String) {
            calls += "password"
        }
        override suspend fun putAvatar(png: ByteArray): String? {
            avatars += png
            return null
        }
        override suspend fun deleteAvatar() {
            calls += "deleteAvatar"
        }
        override suspend fun identities() = Identities()
        override suspend fun providers() = listOf(ProviderButton("work", "Work", false, "/auth/oidc/work/start"))
        override suspend fun removeIdentity(id: String) {}
        override suspend fun sessions(cursor: String?) = CursorPage(
            listOf(
                SessionInfo("s1", "bearer", 1, 2, 3, app = true, label = "This laptop", current = true),
                SessionInfo("s2", "cookie", 1, 2, 3, userAgent = "Mozilla/5.0 (X11; Linux x86_64) Firefox/140.0"),
            ),
        )
        override suspend fun revokeSession(id: String) {
            calls += "revoke $id"
        }
        override suspend fun revokeOtherSessions() {}
        override suspend fun invites(cursor: String?) = CursorPage<Invite>()
        override suspend fun createInvite(body: InviteBody) =
            CreatedInvite(Invite("n1", "pending", 1, 2, body.note), "CODE", "https://tunes.example/register?invite=CODE")
        override suspend fun revokeInvite(id: String) = Invite(id, "revoked")
        override suspend fun deleteAccount(body: JsonObject) {}
        override suspend fun sendDiagnostics(report: JsonObject) {}
        override fun absoluteUrl(path: String) = "https://tunes.example$path"
    }

    private class Host(api: FakeApi) : SettingsHost {
        override var me: Me? = api.me
        var prefs by mutableStateOf(UserPrefs.DEFAULT)
        override fun meChanged(me: Me) {
            this.me = me
        }
        override fun prefsChanged(prefs: UserPrefs) {
            this.prefs = prefs
        }
        override fun signedOut() {}
        override fun diagnostics() = JsonObject(emptyMap())
    }

    private class Env {
        val api = FakeApi()
        val host = Host(api)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val vm = SettingsViewModel(api, scope, host)
    }

    @Test
    fun thePreferencesApplyAtOnceTheAppearanceToo() = runDesktopComposeUiTest(width = 1000, height = 1600) {
        val env = Env()
        var background = 1f
        setContent {
            // The app's theme follows the Appearance as the app's root does (AppTheme).
            TogetherTunesTheme(darkTheme = env.host.prefs.theme.dark(systemDark = false), appearance = env.host.prefs.appearance) {
                background = MaterialTheme.colorScheme.background.luminance()
                SettingsContent(env.vm, { _, _, _ -> }, wide = true)
            }
        }
        env.vm.load()
        waitUntil(timeoutMillis = 5_000) { env.vm.state.value.prefs.loaded }
        onNodeWithTag("settings.theme").performClick()
        onNodeWithTag("settings.theme.dark").performClick()
        waitForIdle()
        assertEquals(ThemePref.DARK, env.host.prefs.theme)
        assertTrue(background < 0.5f, "the app turns dark at once")
        waitUntil(timeoutMillis = 5_000) { env.api.patches.isNotEmpty() }
        assertEquals("dark", env.api.patches.single()["theme"].toString().trim('"'))

        // The accent: Custom shows the swatches, the mode and the sliders; a slider saves when let go.
        onNodeWithTag("settings.colour.ACCENT.select").performClick()
        onNodeWithTag("settings.colour.ACCENT.select.custom").performClick()
        waitForIdle()
        onNodeWithTag("settings.colour.ACCENT.swatch.0").assertIsDisplayed()
        onNodeWithTag("settings.colour.ACCENT.slider.H").performSemanticsAction(SemanticsActions.SetProgress) { it(200f) }
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) { (env.host.prefs.appearance.accent as? ColourPref.Simple)?.h == 200 }
        onNodeWithTag("settings.colour.ACCENT.value.H").assertIsDisplayed()
        onNodeWithText("200").assertIsDisplayed()
        // Advanced: the light and dark sliders.
        onNodeWithTag("settings.colour.ACCENT.mode").performClick()
        onNodeWithTag("settings.colour.ACCENT.mode.advanced").performClick()
        waitForIdle()
        onNodeWithTag("settings.colour.ACCENT.slider.DARK_B").assertIsDisplayed()
        // Default puts the platform's accent back.
        onNodeWithTag("settings.colour.ACCENT.default").performClick()
        waitForIdle()
        assertEquals(null, env.host.prefs.appearance.accent)
        // The light and dark previews of the liked heart.
        onNodeWithTag("settings.colour.HEART_LIKED.preview.light").assertIsDisplayed()
        onNodeWithTag("settings.colour.HEART_LIKED.preview.dark").assertIsDisplayed()

        // Debug mode shows Send diagnostics.
        onNodeWithTag("settings.debug").performClick()
        waitForIdle()
        onNodeWithTag("settings.diagnostics").assertIsDisplayed()
        env.scope.cancel()
    }

    @Test
    fun theProfilePictureIsCroppedToASquare() = runDesktopComposeUiTest(width = 1000, height = 1200) {
        val env = Env()
        val png = run {
            val surface = Surface.makeRasterN32Premul(400, 200)
            surface.canvas.clear(0xFF3366CC.toInt())
            surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes
        }
        val picker = io.siggi.togethertunes.ui.library.ImagePicker { done -> done(PickedImage("me.png", "image/png", png.size.toLong()) { png }) }
        setContent {
            TogetherTunesTheme {
                ProvideItemToolsEnv(ItemToolsEnv(avatarPicker = picker)) {
                    SettingsContent(env.vm, { _, _, _ -> }, wide = true)
                }
            }
        }
        env.vm.hostChanged()
        env.vm.selectTab(SettingsTab.ACCOUNT)
        waitForIdle()
        onNodeWithTag("settings.avatar.letter").assertIsDisplayed()
        onNodeWithTag("settings.username").assertIsDisplayed()
        onNodeWithTag("settings.link.Work").assertIsDisplayed()
        onNodeWithTag("settings.avatar.change").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("crop.stage").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("crop.preview").assertIsDisplayed()
        onNodeWithTag("crop.save").performClick()
        waitUntil(timeoutMillis = 5_000) { env.api.avatars.isNotEmpty() }
        val uploaded = Image.makeFromEncoded(env.api.avatars.single())
        assertEquals(200, uploaded.width, "the largest centred square of 400×200")
        assertEquals(200, uploaded.height)
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("crop.dialog").fetchSemanticsNodes().isEmpty() }
        assertNotNull(env.vm.state.value.account.pictureStatus)
        env.scope.cancel()
    }

    @Test
    fun sessionsAndInvites() = runDesktopComposeUiTest(width = 1000, height = 1200) {
        val env = Env()
        setContent { TogetherTunesTheme { SettingsContent(env.vm, { _, _, _ -> }, wide = true) } }
        env.vm.hostChanged()
        waitForIdle()
        onNodeWithTag("settings.tab.SESSIONS").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("settings.session.s1").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("settings.session.s1.current").assertIsDisplayed()
        onNodeWithText("App: This laptop").assertIsDisplayed()
        onNodeWithText("Firefox on Linux").assertIsDisplayed()
        onNodeWithTag("settings.session.s2.revoke").performClick()
        waitUntil(timeoutMillis = 5_000) { "revoke s2" in env.api.calls }

        onNodeWithTag("settings.tab.INVITES").performClick()
        waitForIdle()
        onNodeWithTag("settings.invite.note").performTextInput("for Carl")
        onNodeWithTag("settings.invite.create").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("settings.invite.new").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithTag("settings.invite.copy").performClick()
        onNodeWithTag("settings.invite.copied").assertIsDisplayed()
        env.scope.cancel()
    }

    @Test
    fun theFramesShowTheSettingsAndTheProfilePicture() = runDesktopComposeUiTest(width = 1280, height = 900) {
        val env = Env()
        val actions = object : FrameActions by WideFrameTest.Recorder() {
            override val settings: SettingsViewModel = env.vm
        }
        var narrow by mutableStateOf(false)
        val state = FrameState(
            user = FrameUser("u1", "Alice", "alice"),
            accountMenu = accountMenu(null),
            sidebar = SidebarState(),
            panel = null,
            player = PlayerBarState(title = "Nothing", titleRoute = Route.Rooms, artist = ""),
        )
        setContent {
            TogetherTunesTheme {
                if (narrow) {
                    val nav = io.siggi.togethertunes.shared.viewmodel.Navigator().also { it.setNarrow(true, null); it.navigate(Route.Account()) }
                    NarrowFrame(state, { PlayerProgress() }, nav.state.value, actions, {})
                } else {
                    WideFrame(state, { PlayerProgress() }, Route.Account(), actions, {})
                }
            }
        }
        env.vm.hostChanged()
        env.vm.open(null)
        waitForIdle()
        onNodeWithTag("frame.account.avatar.letter", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("settings.tab.PREFERENCES").assertIsDisplayed()
        narrow = true
        waitForIdle()
        onNodeWithTag("settings").assertExists()
        env.scope.cancel()
    }
}
