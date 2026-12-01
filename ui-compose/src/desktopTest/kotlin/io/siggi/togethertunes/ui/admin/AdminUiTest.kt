package io.siggi.togethertunes.ui.admin

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.DesktopComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.foundation.verticalScroll
import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.AdminGuest
import io.siggi.togethertunes.shared.admin.AdminRole
import io.siggi.togethertunes.shared.admin.AdminUser
import io.siggi.togethertunes.shared.admin.AuditEntry
import io.siggi.togethertunes.shared.admin.ImportProblem
import io.siggi.togethertunes.shared.admin.ImportSource
import io.siggi.togethertunes.shared.admin.ImportStatus
import io.siggi.togethertunes.shared.admin.IpSessions
import io.siggi.togethertunes.shared.admin.LibraryImport
import io.siggi.togethertunes.shared.admin.LoginProvider
import io.siggi.togethertunes.shared.admin.PermissionInfo
import io.siggi.togethertunes.shared.admin.RoleList
import io.siggi.togethertunes.shared.admin.RoleRef
import io.siggi.togethertunes.shared.admin.ZipUploadStatus
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import io.siggi.togethertunes.shared.viewmodel.AdminHost
import io.siggi.togethertunes.shared.viewmodel.AdminViewModel
import io.siggi.togethertunes.shared.viewmodel.FrameState
import io.siggi.togethertunes.shared.viewmodel.FrameUser
import io.siggi.togethertunes.shared.viewmodel.Navigator
import io.siggi.togethertunes.shared.viewmodel.PlayerBarState
import io.siggi.togethertunes.shared.viewmodel.PlayerProgress
import io.siggi.togethertunes.shared.viewmodel.SidebarState
import io.siggi.togethertunes.shared.viewmodel.accountMenu
import io.siggi.togethertunes.ui.TogetherTunesTheme
import io.siggi.togethertunes.ui.frame.CoverImage
import io.siggi.togethertunes.ui.frame.CoverPlaceholder
import io.siggi.togethertunes.ui.frame.FrameActions
import io.siggi.togethertunes.ui.frame.NarrowFrame
import io.siggi.togethertunes.ui.frame.WideFrame
import io.siggi.togethertunes.ui.frame.WideFrameTest
import io.siggi.togethertunes.ui.library.FilePicker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertTrue

/** Administration's Compose UI on a fake server: users with their panel and questions, the import upload, the other sections, both frames. */
@OptIn(ExperimentalTestApi::class)
class AdminUiTest {
    private class FakeApi : AdminApi {
        val calls = CopyOnWriteArrayList<String>()
        val users = mutableListOf(
            AdminUser("u1", "alice", "Alice", createdAt = 1, roles = listOf(RoleRef("r-admin", "admin"))),
            AdminUser("u2", "bob", "Bob", createdAt = 2, roles = listOf(RoleRef("r-member", "member"))),
        )
        val roles = mutableListOf(
            AdminRole("r-admin", "admin", builtin = true, editable = false, permissions = listOf("admin.users")),
            AdminRole("r-dj", "dj", permissions = emptyList()),
        )
        val providers = mutableListOf(LoginProvider("p1", "corp", "Corp", clientId = "abc", redirectUri = "https://tt/cb"))
        @Volatile var importStatus = ImportStatus()

        override suspend fun users(query: String, deleted: Boolean, cursor: String?, limit: Int) =
            CursorPage(if (deleted) emptyList() else users.toList()).also { calls += "users" }

        override suspend fun user(id: String) = users.first { it.id == id }

        override suspend fun createUser(username: String, displayName: String, password: String) = AdminUser("u3", username, displayName).also { users += it }

        override suspend fun patchUser(id: String, patch: JsonObject): AdminUser {
            calls += "patch $id $patch"
            val i = users.indexOfFirst { it.id == id }
            patch["disabled"]?.jsonPrimitive?.booleanOrNull?.let { users[i] = users[i].copy(disabled = it) }
            return users[i]
        }

        override suspend fun setUserRoles(id: String, roleIds: List<String>) {
            calls += "roles $id $roleIds"
        }

        override suspend fun setTemporaryPassword(id: String, password: String) = Unit
        override suspend fun deleteUser(id: String) {
            calls += "delete $id"
            users.removeAll { it.id == id }
        }

        override suspend fun purgeUser(id: String) = Unit
        override suspend fun putUserAvatar(id: String, png: ByteArray): String? = null
        override suspend fun deleteUserAvatar(id: String) = Unit
        override suspend fun ipSessions(userId: String) = IpSessions()
        override suspend fun guests(query: String, cursor: String?, limit: Int) =
            CursorPage(listOf(AdminGuest("g1", "Visitor", "guest", true, false, 1, 2, ip = "198.51.100.7")))

        override suspend fun roles() = RoleList(roles.toList(), listOf(PermissionInfo("room.create", "Create rooms"), PermissionInfo("admin.users", "Manage users")))
        override suspend fun createRole(name: String) = AdminRole("r-$name", name).also { roles += it }
        override suspend fun patchRole(id: String, patch: JsonObject) {
            calls += "patchRole $id $patch"
        }

        override suspend fun setRolePermissions(id: String, permissions: List<String>) {
            calls += "perms $id $permissions"
            val i = roles.indexOfFirst { it.id == id }
            roles[i] = roles[i].copy(permissions = permissions)
        }

        override suspend fun deleteRole(id: String) = Unit
        override suspend fun providers() = providers.toList()
        override suspend fun createProvider(body: JsonObject) {
            calls += "createProvider $body"
            providers += LoginProvider("p2", body["slug"]!!.jsonPrimitive.content, body["displayName"]!!.jsonPrimitive.content)
        }

        override suspend fun patchProvider(id: String, body: JsonObject) = Unit
        override suspend fun deleteProvider(id: String) = Unit
        override suspend fun audit(action: String, actor: String, cursor: String?, limit: Int): CursorPage<AuditEntry> {
            calls += "audit $action|$actor"
            val all = listOf(
                AuditEntry("a1", 1_000, Actor("user", "u1", "Alice"), "auth.login", null, null, "192.0.2.1"),
                AuditEntry("a2", 2_000, Actor("guest", "g1", "Visitor", isGuest = true), "guest.created", "g1", JsonObject(mapOf("name" to JsonPrimitive("Visitor")))),
            )
            return CursorPage(all.filter { (action.isEmpty() || it.action == action) && (actor.isEmpty() || it.actor?.id == actor) })
        }

        override suspend fun libraryImport(userId: String) = importStatus
        override suspend fun checkImport(userId: String, source: ImportSource, smartPlaylists: Boolean) {
            calls += "check $source"
            importStatus = ImportStatus(LibraryImport("i1", userId, "ready", source, smartPlaylists, problems = listOf(ImportProblem("missing", "not_found", "Song"))))
        }

        override suspend fun startImport(userId: String) = Unit
        override suspend fun cancelImport(userId: String) = Unit
        override suspend fun importProblems(userId: String, cursor: String?) = CursorPage<ImportProblem>()
        override suspend fun createZipUpload(size: Long, filename: String) = ZipUploadStatus("up1", 5, size)
        override suspend fun zipUpload(uploadId: String) = ZipUploadStatus(uploadId, 5, 10)
        override suspend fun putZipChunk(uploadId: String, n: Long, bytes: ByteArray, onSent: (Long) -> Unit): ZipUploadStatus {
            calls += "chunk $n"
            return ZipUploadStatus(uploadId, 5, 10, (n + 1) * 5)
        }

        override suspend fun completeZipUpload(uploadId: String) = ZipUploadStatus(uploadId, 5, 10, 10, true)
        override suspend fun deleteZipUpload(uploadId: String) = Unit
        override fun absoluteUrl(path: String) = "https://tt$path"
    }

    private class Env(permissions: List<String> = listOf("admin.users", "admin.roles", "admin.providers", "ip.view")) {
        val api = FakeApi()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = object : AdminHost {
            override val me = Me(kind = "user", id = "u1", username = "alice", permissions = permissions)
            override fun meChanged() = Unit
            override fun signedOut() = Unit
        }
        val vm = AdminViewModel(api, scope, host, timeText = { "t$it" }).also { it.open() }
    }

    private val cover: CoverImage = { _, size, kind -> CoverPlaceholder(size, kind) }

    private fun DesktopComposeUiTest.waitFor(tag: String) =
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun usersThePanelItsQuestionsAndTheImport() = runDesktopComposeUiTest(width = 1280, height = 2400) {
        val env = Env()
        val zip = FilePicker { done -> done(listOf(ByteArrayUploadSource("export.zip", ByteArray(10), lastModified = 3))) }
        setContent {
            TogetherTunesTheme {
                CompositionLocalProvider(LocalZipPicker provides zip) { Scrolling { AdminContent(env.vm, cover, wide = true) } }
            }
        }
        waitFor("admin.user.u2")
        onNodeWithTag("admin.tab.USERS").assertIsDisplayed()
        onNodeWithTag("admin.user.u2.status", useUnmergedTree = true).assertTextEquals("member · active")
        onNodeWithTag("admin.user.u2").performClick()
        waitFor("admin.user.panel")
        onNodeWithTag("admin.user.panel.title").assertTextEquals("bob")
        onNodeWithTag("admin.user.ip.show").assertExists()

        // Disable asks first.
        onNodeWithTag("admin.user.disable").performScrollTo().performClick()
        onNodeWithTag("admin.user.disable.confirm.text").assertTextContains("Disable bob?", substring = true)
        onNodeWithTag("admin.user.disable.confirm.ok").performClick()
        waitUntil(timeoutMillis = 5_000) { env.api.users[1].disabled }
        waitForIdle()
        onNodeWithTag("admin.user.u2.status", useUnmergedTree = true).assertTextEquals("member · disabled")
        onNodeWithTag("admin.user.disable").assertTextEquals("Enable account")

        // The import: pick the zip, Check uploads it in chunks and starts the check.
        onNodeWithTag("admin.import.choose").performScrollTo().performClick()
        onNodeWithTag("admin.import.file").assertTextEquals("export.zip")
        onNodeWithTag("admin.import.check").performClick()
        waitFor("admin.import.action.IMPORT")
        assertTrue(env.api.calls.containsAll(listOf("chunk 0", "chunk 1", "check ImportSource(path=null, uploadId=up1)")), "${env.api.calls}")
        onNodeWithTag("admin.import.heading").assertTextEquals("Checked. Import these?")
        onNodeWithTag("admin.import.problems").assertExists()
        screenshot("admin-users-wide.png")

        // Delete user… needs the username typed out.
        onNodeWithTag("admin.user.delete").performScrollTo().performClick()
        onNodeWithTag("admin.user.delete.text").assertTextContains("Delete the account \"bob\"?", substring = true)
        onNodeWithTag("admin.user.delete.field").performTextInput("bobby")
        onNodeWithTag("admin.user.delete.ok").performClick()
        onNodeWithTag("admin.user.delete.error").assertTextEquals("Type the username exactly.")
        onNodeWithTag("admin.user.delete.field").performTextReplacement("Bob")
        onNodeWithTag("admin.user.delete.ok").performClick()
        waitFor("admin.users.notice")
        onNodeWithTag("admin.users.notice").assertTextEquals("Deleted bob.")
        onNodeWithTag("admin.user.panel").assertDoesNotExist()
        onNodeWithTag("admin.user.u2").assertDoesNotExist()
        env.scope.cancel()
    }

    @Test
    fun guestsRolesProvidersAndTheAuditLog() = runDesktopComposeUiTest(width = 1280, height = 2400) {
        val env = Env()
        setContent { TogetherTunesTheme { Scrolling { AdminContent(env.vm, cover, wide = true) } } }
        waitFor("admin.user.u1")

        onNodeWithTag("admin.tab.GUESTS").performClick()
        waitFor("admin.guest.g1")
        onNodeWithTag("admin.guest.g1.line").assertTextEquals("Last seen t2 · first seen t1 · 198.51.100.7")

        onNodeWithTag("admin.tab.ROLES").performClick()
        waitFor("admin.role.r-dj")
        onNodeWithTag("admin.role.r-admin.save").assertDoesNotExist()
        onNodeWithTag("admin.role.r-dj.perm.room.create").performScrollTo().performClick()
        onNodeWithTag("admin.role.r-dj.save").performScrollTo().performClick()
        waitFor("admin.roles.notice")
        assertTrue("perms r-dj [room.create]" in env.api.calls, "${env.api.calls}")
        onNodeWithTag("admin.roles.notice").assertTextEquals("Saved dj.")
        screenshot("admin-roles.png")

        onNodeWithTag("admin.tab.PROVIDERS").performClick()
        waitFor("admin.provider.new")
        onNodeWithTag("admin.provider.p1.info").assertTextContains("https://tt/cb", substring = true)
        onNodeWithTag("admin.provider.new.slug").performScrollTo().performTextInput("gh")
        onNodeWithTag("admin.provider.new.displayName").performTextInput("Hub")
        onNodeWithTag("admin.provider.new.clientId").performTextInput("cid")
        onNodeWithTag("admin.provider.new.claimMapping").performTextInput("{bad")
        onNodeWithTag("admin.provider.new.save").performScrollTo().performClick()
        onNodeWithTag("admin.provider.new.error").assertTextEquals("The claim mapping isn't valid JSON.")
        onNodeWithTag("admin.provider.new.claimMapping").performTextReplacement("")
        onNodeWithTag("admin.provider.new.save").performClick()
        waitFor("admin.provider.p2")
        onNodeWithTag("admin.providers.notice").assertTextEquals("Added Hub.")

        onNodeWithTag("admin.tab.AUDIT").performClick()
        waitFor("admin.audit.row.a2")
        onNodeWithTag("admin.audit.row.a1.ip").assertTextEquals("192.0.2.1")
        onNodeWithTag("admin.audit.row.a2.details").assertTextEquals("name: Visitor")
        onNodeWithTag("admin.audit.row.a2.action").performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("admin.audit.row.a1").fetchSemanticsNodes().isEmpty() }
        assertTrue("audit guest.created|" in env.api.calls)
        onNodeWithTag("admin.audit.clear").performClick()
        waitFor("admin.audit.row.a1")
        onNodeWithTag("admin.audit.action").performTextInput("auth.lo")
        waitFor("admin.audit.suggest.auth.login")
        screenshot("admin-audit.png")
        env.scope.cancel()
    }

    @Test
    fun theFramesShowAdministrationBySectionAndTheNarrowPanel() = runDesktopComposeUiTest(width = 1280, height = 1200) {
        val env = Env(permissions = listOf("admin.roles"))
        val actions = object : FrameActions by WideFrameTest.Recorder() {
            override val admin: AdminViewModel = env.vm
        }
        var narrow by mutableStateOf(false)
        val state = FrameState(
            user = FrameUser("u1", "Alice", "alice"),
            accountMenu = accountMenu(env.host.me),
            sidebar = SidebarState(),
            panel = null,
            player = PlayerBarState(title = "Nothing", titleRoute = Route.Rooms, artist = ""),
        )
        setContent {
            TogetherTunesTheme {
                if (narrow) {
                    val nav = Navigator().also { it.setNarrow(true, null); it.navigate(Route.Admin) }
                    NarrowFrame(state, { PlayerProgress() }, nav.state.value, actions, {})
                } else {
                    WideFrame(state, { PlayerProgress() }, Route.Admin, actions, {})
                }
            }
        }
        waitFor("admin.role.r-dj")
        onNodeWithTag("middle.title").assertTextEquals("Administration")
        onNodeWithTag("admin.tab.ROLES").assertExists()
        onNodeWithTag("admin.tab.USERS").assertDoesNotExist()
        onNodeWithTag("admin.tab.PROVIDERS").assertDoesNotExist()
        narrow = true
        waitForIdle()
        waitFor("admin.role.r-dj")
        assertTrue(onAllNodes(hasTestTag("admin.tab.AUDIT")).fetchSemanticsNodes().isEmpty())
        env.scope.cancel()
    }

    @Test
    fun theNarrowUsersListOpensThePanelInItsPlace() = runDesktopComposeUiTest(width = 420, height = 2400) {
        val env = Env()
        setContent { TogetherTunesTheme { Scrolling { AdminContent(env.vm, cover, wide = false) } } }
        waitFor("admin.user.u2")
        onNodeWithTag("admin.user.u2").performClick()
        waitFor("admin.user.panel")
        onNodeWithTag("admin.users.search").assertDoesNotExist()
        screenshot("admin-user-narrow.png")
        onNodeWithTag("admin.user.back").performClick()
        waitFor("admin.users.search")
        onNodeWithTag("admin.user.panel").assertDoesNotExist()
        env.scope.cancel()
    }

    @androidx.compose.runtime.Composable
    private fun Scrolling(content: @androidx.compose.runtime.Composable () -> Unit) {
        androidx.compose.foundation.layout.Column(
            androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
        ) { content() }
    }

    /** Saves the screen for review when `-Dscreenshots.dir=…` or `SCREENSHOTS_DIR` is set (never into the repository). */
    private fun DesktopComposeUiTest.screenshot(name: String) {
        val dir = System.getProperty("screenshots.dir") ?: System.getenv("SCREENSHOTS_DIR") ?: return
        ImageIO.write(captureToImage().toAwtImage(), "png", File(dir, name))
    }
}
