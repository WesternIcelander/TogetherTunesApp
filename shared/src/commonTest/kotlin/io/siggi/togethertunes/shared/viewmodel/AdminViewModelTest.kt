package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.AdminGuest
import io.siggi.togethertunes.shared.admin.AdminRole
import io.siggi.togethertunes.shared.admin.AdminUser
import io.siggi.togethertunes.shared.admin.AuditEntry
import io.siggi.togethertunes.shared.admin.ImportProblem
import io.siggi.togethertunes.shared.admin.ImportSource
import io.siggi.togethertunes.shared.admin.ImportStatus
import io.siggi.togethertunes.shared.admin.IpSession
import io.siggi.togethertunes.shared.admin.IpSessions
import io.siggi.togethertunes.shared.admin.LibraryImport
import io.siggi.togethertunes.shared.admin.LoginProvider
import io.siggi.togethertunes.shared.admin.PermissionInfo
import io.siggi.togethertunes.shared.admin.RoleList
import io.siggi.togethertunes.shared.admin.RoleRef
import io.siggi.togethertunes.shared.admin.ZipUploadStatus
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.ForbiddenException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.CursorPage
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import io.siggi.togethertunes.shared.upload.ByteArrayUploadSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Administration's people half over a fake server: sections by permission, users and their panel, guests, roles, providers, the audit log, the library import. */
@OptIn(ExperimentalCoroutinesApi::class)
class AdminViewModelTest {
    class FakeAdminApi : AdminApi {
        val calls = mutableListOf<String>()
        val users = mutableListOf(
            AdminUser("u1", "alice", "Alice", createdAt = 1, roles = listOf(RoleRef("r-admin", "admin"))),
            AdminUser("u2", "bob", "Bob", createdAt = 2, roles = listOf(RoleRef("r-member", "member")), avatarUrl = "/avatars/u2.jpg?v=1"),
        )
        val deleted = mutableListOf(AdminUser("u9", deletedAt = 50))
        val roles = mutableListOf(
            AdminRole("r-admin", "admin", builtin = true, editable = false, permissions = listOf("admin.users")),
            AdminRole("r-member", "member", builtin = true, isDefault = true, permissions = listOf("room.create")),
        )
        val permissions = listOf(PermissionInfo("room.create", "Create rooms"), PermissionInfo("guests.join", "Guests", "guests", false), PermissionInfo("admin.users", "Users"))
        val providers = mutableListOf(LoginProvider("p1", "corp", "Corp", clientId = "abc", hasClientSecret = true, redirectUri = "https://tt/cb", identities = 2))
        val guests = (1..3).map { AdminGuest("g$it", "Guest $it", "guest", true, false, it.toLong(), 10L + it, ip = "198.51.100.$it") }
        val audit = (1..3).map { AuditEntry("a$it", it * 1000L, Actor("user", "u$it", "User $it"), "auth.login", "t$it", JsonObject(mapOf("n" to JsonPrimitive(it))), "192.0.2.$it") }
        var forbidden = mutableSetOf<String>()
        var fail: ApiException? = null
        var importStatus = ImportStatus()
        val chunks = mutableListOf<Long>()
        var chunkFailures = 0
        var nextUpload = 0

        private fun check(name: String) {
            calls += name
            if (name.substringBefore(' ') in forbidden) throw ForbiddenException("forbidden", "You don't have permission")
            fail?.let { throw it }
        }

        private fun <T> page(all: List<T>, cursor: String?, limit: Int): CursorPage<T> {
            val start = cursor?.toInt() ?: 0
            val end = minOf(all.size, start + limit)
            return CursorPage(all.subList(start, end).toList(), if (end < all.size) end.toString() else null)
        }

        override suspend fun users(query: String, deleted: Boolean, cursor: String?, limit: Int): CursorPage<AdminUser> {
            check("users ${if (deleted) "deleted" else query} ${cursor ?: "-"}")
            val list = if (deleted) this.deleted else users.filter { query.isEmpty() || query in it.username }
            return page(list, cursor, limit)
        }

        override suspend fun user(id: String): AdminUser = users.first { it.id == id }.also { check("user $id") }

        override suspend fun createUser(username: String, displayName: String, password: String): AdminUser {
            check("createUser $username")
            return AdminUser("u3", username, displayName).also { users += it }
        }

        override suspend fun patchUser(id: String, patch: JsonObject): AdminUser {
            check("patchUser $id $patch")
            val i = users.indexOfFirst { it.id == id }
            var u = users[i]
            patch["displayName"]?.jsonPrimitive?.contentOrNull?.let { u = u.copy(displayName = it) }
            patch["disabled"]?.jsonPrimitive?.booleanOrNull?.let { u = u.copy(disabled = it) }
            users[i] = u
            return u
        }

        override suspend fun setUserRoles(id: String, roleIds: List<String>) {
            check("roles $id $roleIds")
            val i = users.indexOfFirst { it.id == id }
            users[i] = users[i].copy(roles = roleIds.map { r -> RoleRef(r, roles.first { it.id == r }.name) })
        }

        override suspend fun setTemporaryPassword(id: String, password: String) = check("password $id")

        override suspend fun deleteUser(id: String) {
            check("delete $id")
            users.removeAll { it.id == id }
        }

        override suspend fun purgeUser(id: String) {
            check("purge $id")
            deleted.removeAll { it.id == id }
        }

        override suspend fun putUserAvatar(id: String, png: ByteArray): String? {
            check("avatar $id ${png.size}")
            return "/avatars/$id.jpg?v=2"
        }

        override suspend fun deleteUserAvatar(id: String) = check("removeAvatar $id")

        override suspend fun ipSessions(userId: String): IpSessions {
            check("ip $userId")
            return IpSessions(null, listOf(IpSession("s1", "app", 1, 2, 3, "TogetherTunes", "203.0.113.9")))
        }

        override suspend fun guests(query: String, cursor: String?, limit: Int): CursorPage<AdminGuest> {
            check("guests $query ${cursor ?: "-"}")
            return page(guests.filter { query in it.name }, cursor, limit)
        }

        override suspend fun roles(): RoleList {
            check("roles")
            return RoleList(roles.toList(), permissions)
        }

        override suspend fun createRole(name: String): AdminRole {
            check("createRole $name")
            return AdminRole("r-$name", name).also { roles += it }
        }

        override suspend fun patchRole(id: String, patch: JsonObject) = check("patchRole $id $patch")

        override suspend fun setRolePermissions(id: String, permissions: List<String>) {
            check("perms $id $permissions")
            val i = roles.indexOfFirst { it.id == id }
            roles[i] = roles[i].copy(permissions = permissions)
        }

        override suspend fun deleteRole(id: String) {
            check("deleteRole $id")
            roles.removeAll { it.id == id }
        }

        override suspend fun providers(): List<LoginProvider> {
            check("providers")
            return providers.toList()
        }

        override suspend fun createProvider(body: JsonObject) {
            check("createProvider $body")
            providers += LoginProvider("p2", body["slug"]!!.jsonPrimitive.content, body["displayName"]!!.jsonPrimitive.content)
        }

        override suspend fun patchProvider(id: String, body: JsonObject) = check("patchProvider $id $body")

        override suspend fun deleteProvider(id: String) {
            check("deleteProvider $id")
            providers.removeAll { it.id == id }
        }

        override suspend fun audit(action: String, actor: String, cursor: String?, limit: Int): CursorPage<AuditEntry> {
            check("audit $action|$actor ${cursor ?: "-"}")
            return page(audit.filter { (action.isEmpty() || it.action == action) && (actor.isEmpty() || it.actor?.id == actor) }, cursor, 2)
        }

        override suspend fun libraryImport(userId: String): ImportStatus {
            check("import $userId")
            return importStatus
        }

        override suspend fun checkImport(userId: String, source: ImportSource, smartPlaylists: Boolean) {
            check("check $userId $source $smartPlaylists")
            importStatus = importStatus.copy(import = LibraryImport("i1", userId, "checking", source, smartPlaylists))
        }

        override suspend fun startImport(userId: String) = check("start $userId")

        override suspend fun cancelImport(userId: String) = check("cancelImport $userId")

        override suspend fun importProblems(userId: String, cursor: String?): CursorPage<ImportProblem> {
            check("problems ${cursor ?: "-"}")
            val all = (1..5).map { ImportProblem("missing", "not_found", "Song $it") }
            return page(all, cursor, 2)
        }

        val uploads = mutableMapOf<String, ZipUploadStatus>()

        override suspend fun createZipUpload(size: Long, filename: String): ZipUploadStatus {
            check("createUpload $size $filename")
            val s = ZipUploadStatus("up${++nextUpload}", 4, size, 0, false)
            uploads[s.uploadId] = s
            return s
        }

        override suspend fun zipUpload(uploadId: String): ZipUploadStatus {
            check("getUpload $uploadId")
            return uploads[uploadId] ?: throw io.siggi.togethertunes.shared.api.NotFoundException("upload_not_found", "gone")
        }

        override suspend fun putZipChunk(uploadId: String, n: Long, bytes: ByteArray, onSent: (Long) -> Unit): ZipUploadStatus {
            if (chunkFailures > 0) {
                chunkFailures--
                calls += "chunk $n failed"
                throw io.siggi.togethertunes.shared.api.NetworkException("Connection lost")
            }
            check("chunk $n ${bytes.size}")
            onSent(bytes.size.toLong())
            chunks += n
            val s = uploads.getValue(uploadId)
            return s.copy(receivedBytes = s.receivedBytes + bytes.size).also { uploads[uploadId] = it }
        }

        override suspend fun completeZipUpload(uploadId: String): ZipUploadStatus {
            check("complete $uploadId")
            return uploads.getValue(uploadId).copy(complete = true).also { uploads[uploadId] = it }
        }

        override suspend fun deleteZipUpload(uploadId: String) {
            check("deleteUpload $uploadId")
            uploads.remove(uploadId)
        }

        override fun absoluteUrl(path: String): String = "https://tt$path"
    }

    private fun admin(vararg extra: String) = Me(kind = "user", id = "u1", username = "alice", permissions = listOf("admin.users", "admin.roles", "admin.providers") + extra)

    @Test
    fun sectionsFollowThePermissionsAndA403ShowsTheWebsText() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(Me(kind = "user", id = "u5", permissions = listOf("admin.roles")))
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        runCurrent()
        assertEquals(listOf(AdminSection.ROLES), vm.state.value.sections)
        assertEquals(AdminSection.ROLES, vm.state.value.section)
        assertEquals(listOf("roles"), api.calls, "only the open section loads")
        vm.select(AdminSection.USERS)
        assertEquals(AdminSection.ROLES, vm.state.value.section, "a section without its permission doesn't open")

        host.me = Me(kind = "user", id = "u5", permissions = listOf("room.create"))
        vm.open()
        assertEquals(emptyList(), vm.state.value.sections)
        assertEquals("You don't have permission for this page.", vm.state.value.message)

        // The server still refuses (e.g. the role changed meanwhile): the section says so.
        host.me = admin()
        api.forbidden += "users"
        vm.open()
        runCurrent()
        assertEquals(AdminSection.USERS, vm.state.value.section)
        assertEquals("You don't have permission for this page.", vm.users.state.value.error)
    }

    @Test
    fun usersTableSearchDeletedAndPurge() = runTest {
        val api = FakeAdminApi()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), timeText = { "@$it" })
        vm.open()
        runCurrent()
        val s = vm.users.state.value
        assertEquals(listOf("alice", "bob"), s.rows.map { it.username })
        assertEquals("admin", s.rows[0].roles)
        assertEquals("active", s.rows[0].status)
        assertNull(s.rows[0].pictureUrl)
        assertEquals("A", s.rows[0].letter)
        assertEquals("https://tt/avatars/u2.jpg?v=1", s.rows[1].pictureUrl)

        vm.users.search(" bo ")
        runCurrent()
        assertEquals("users bo -", api.calls.last())
        assertEquals(listOf("bob"), vm.users.state.value.rows.map { it.username })

        vm.users.setShowDeleted(true)
        runCurrent()
        val d = vm.users.state.value.rows.single()
        assertTrue(d.deleted)
        assertEquals("Deleted user", d.displayName)
        assertEquals("Deleted @50", d.deletedText)
        vm.users.askPurge("u9")
        assertEquals("Remove every trace of this user, including their audit log entries? This can't be undone.",
            (vm.users.state.value.dialog as AdminUserDialog.Purge).text)
        vm.users.confirm()
        runCurrent()
        assertTrue("purge u9" in api.calls)
        assertNull(vm.users.state.value.dialog)
        assertEquals("Purged the deleted user u9.", vm.users.state.value.notice)
        assertTrue(vm.users.state.value.rows.isEmpty())
        assertEquals("No deleted users.", vm.users.state.value.emptyText)
    }

    @Test
    fun theUserPanel() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(admin())
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        runCurrent()
        val users = vm.users
        users.select("u2")
        runCurrent()
        var p = assertNotNull(users.state.value.panel)
        assertEquals("bob", p.username)
        assertEquals("Created @2 · active", p.detail)
        assertEquals(listOf(RoleChoice("r-admin", "admin", false), RoleChoice("r-member", "member", true)), p.roles)
        assertTrue(users.state.value.rows.first { it.id == "u2" }.selected)
        assertNull(p.ipSessions, "no IP sessions without ip.view")

        users.saveDisplayName("Bobby")
        runCurrent()
        assertEquals("Bobby", users.state.value.panel?.displayName)
        assertEquals("Bobby", users.state.value.rows.first { it.id == "u2" }.displayName)

        users.saveRoles(listOf("r-admin", "r-member"))
        runCurrent()
        assertEquals("admin, member", users.state.value.rows.first { it.id == "u2" }.roles)

        users.setTemporaryPassword("short")
        assertEquals("At least 10 characters.", users.state.value.panel?.passwordError)
        users.setTemporaryPassword("long enough pw")
        runCurrent()
        assertEquals("Set a temporary password for bob; they were logged out everywhere.", users.state.value.notice)

        // Disable asks first; Enable doesn't.
        users.toggleDisabled()
        assertIs<AdminUserDialog.Disable>(users.state.value.dialog)
        users.confirm()
        runCurrent()
        assertTrue(users.state.value.panel!!.disabled)
        assertEquals("disabled", users.state.value.rows.first { it.id == "u2" }.status)
        users.toggleDisabled()
        runCurrent()
        assertNull(users.state.value.dialog)
        assertFalse(users.state.value.panel!!.disabled)

        // The picture: saved (the crop closes), removed after a question.
        var closed = false
        users.savePicture(ByteArray(10)) { closed = true }
        runCurrent()
        assertTrue(closed)
        assertEquals("https://tt/avatars/u2.jpg?v=2", users.state.value.panel?.pictureUrl)
        assertEquals(0, host.meChanges, "another user's picture doesn't touch the header")
        users.askRemovePicture()
        assertEquals("Remove bob's profile picture?", (users.state.value.dialog as AdminUserDialog.RemovePicture).text)
        users.confirm()
        runCurrent()
        assertNull(users.state.value.panel?.pictureUrl)
        assertNull(users.state.value.rows.first { it.id == "u2" }.pictureUrl)

        // An error stays in its form.
        api.fail = ApiException(400, "invalid_display_name", "Too long")
        users.saveDisplayName("x".repeat(100))
        runCurrent()
        p = users.state.value.panel!!
        assertEquals("Too long", p.nameError)
        assertFalse(p.busy)
    }

    @Test
    fun ownPictureAndIpSessions() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(admin("ip.view"))
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        runCurrent()
        vm.users.select("u1")
        runCurrent()
        val p = vm.users.state.value.panel!!
        assertTrue(p.self)
        assertEquals(IpSessionsState(), p.ipSessions)
        vm.users.loadIpSessions()
        runCurrent()
        val rows = vm.users.state.value.panel!!.ipSessions!!.rows
        assertEquals("IP address: 203.0.113.9", rows.single().lines.last())
        vm.users.savePicture(ByteArray(1)) {}
        runCurrent()
        assertEquals(1, host.meChanges, "the admin's own picture: the header follows")
    }

    @Test
    fun deleteAndDeleteAndPurgeNeedTheUsernameTyped() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(admin())
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        runCurrent()
        val users = vm.users
        users.select("u2")
        runCurrent()
        users.askDelete()
        val d = users.state.value.dialog as AdminUserDialog.Delete
        assertEquals("Delete user", d.title)
        assertTrue(d.text.startsWith("Delete the account \"bob\"?"))
        users.confirm("bobby")
        assertEquals("Type the username exactly.", (users.state.value.dialog as AdminUserDialog.Delete).error)
        assertFalse(api.calls.any { it.startsWith("delete ") })

        api.fail = ApiException(409, "last_admin", "No")
        users.confirm("BOB")
        runCurrent()
        assertEquals("The last administrator can't be deleted.", (users.state.value.dialog as AdminUserDialog.Delete).error)
        api.fail = null
        users.cancelDialog()

        users.askDeleteAndPurge()
        assertEquals("Delete and purge", (users.state.value.dialog as AdminUserDialog.Delete).okLabel)
        users.confirm("bob")
        runCurrent()
        assertTrue(api.calls.containsAll(listOf("delete u2", "purge u2")))
        val s = users.state.value
        assertNull(s.dialog)
        assertNull(s.panel)
        assertEquals("Deleted and purged bob.", s.notice)
        assertEquals(listOf("alice"), s.rows.map { it.username })
        assertEquals(0, host.signedOut)

        // Their own account: logged out.
        users.select("u1")
        runCurrent()
        users.askDelete()
        users.confirm("alice")
        runCurrent()
        assertEquals(1, host.signedOut)
    }

    @Test
    fun createUser() = runTest {
        val api = FakeAdminApi()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), timeText = { "@$it" })
        vm.open()
        runCurrent()
        vm.users.createUser("carl", "", "short")
        assertEquals("At least 10 characters.", vm.users.state.value.createError)
        vm.users.createUser(" carl ", " Carl ", "temporary-pw")
        runCurrent()
        val s = vm.users.state.value
        assertEquals("Created carl.", s.notice)
        assertEquals(1, s.createdCount)
        assertEquals("carl", s.panel?.username)
        assertTrue("createUser carl" in api.calls)
    }

    @Test
    fun guestsWithSearchAndTheAddressOnlyWithIpView() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(admin())
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        vm.select(AdminSection.GUESTS)
        runCurrent()
        val rows = vm.guests.state.value.rows
        assertEquals(3, rows.size)
        assertEquals("Last seen @11 · first seen @1", rows[0].line)
        host.me = admin("ip.view")
        vm.guests.search("Guest 2")
        runCurrent()
        assertEquals("guests Guest 2 -", api.calls.last())
        assertEquals("Last seen @12 · first seen @2 · 198.51.100.2", vm.guests.state.value.rows.single().line)
    }

    @Test
    fun rolesSaveCreateAndDelete() = runTest {
        val api = FakeAdminApi()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), timeText = { "@$it" })
        vm.open()
        vm.select(AdminSection.ROLES)
        runCurrent()
        val cards = vm.roles.state.value.roles
        assertEquals(listOf("admin (built-in)", "member (built-in)"), cards.map { it.title })
        assertFalse(cards[0].editable)
        assertFalse(cards[1].nameEditable)
        assertFalse(cards[1].deletable)
        assertEquals(" (off: guests is disabled)", cards[1].permissions[1].offText)
        assertEquals(listOf(true, false, false), cards[1].permissions.map { it.held })

        vm.roles.save("r-member", "ignored", isDefault = false, permissions = listOf("room.create", "guests.join"))
        runCurrent()
        assertTrue(api.calls.contains("patchRole r-member {\"isDefault\":false}"), "a built-in role's name isn't sent")
        assertEquals(listOf(true, true, false), vm.roles.state.value.roles[1].permissions.map { it.held })
        assertEquals("Saved member.", vm.roles.state.value.notice)

        vm.roles.create(" dj ")
        runCurrent()
        assertEquals("Created dj; choose its permissions below.", vm.roles.state.value.notice)
        val dj = vm.roles.state.value.roles.last()
        assertTrue(dj.nameEditable && dj.deletable)
        vm.roles.save("r-dj", "DJs", isDefault = true, permissions = emptyList())
        runCurrent()
        assertTrue(api.calls.any { it.startsWith("patchRole r-dj") && "\"name\":\"DJs\"" in it })

        vm.roles.askDelete("r-dj")
        assertEquals("r-dj", vm.roles.state.value.confirmDelete?.id)
        vm.roles.confirmDelete()
        runCurrent()
        assertEquals(2, vm.roles.state.value.roles.size)

        api.fail = ApiException(409, "role_in_use", "Can't")
        vm.roles.save("r-member", "", true, emptyList())
        runCurrent()
        assertEquals("Can't", vm.roles.state.value.roles[1].error)
    }

    @Test
    fun providersAddSaveDelete() = runTest {
        val api = FakeAdminApi()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), timeText = { "@$it" })
        vm.open()
        vm.select(AdminSection.PROVIDERS)
        runCurrent()
        var cards = vm.providers.state.value.cards
        assertEquals(listOf("Corp", "Add a login provider"), cards.map { it.title })
        assertEquals("Redirect URI to register at the provider: https://tt/cb · 2 linked accounts", cards[0].info)
        assertTrue(cards[0].canRemoveSecret)
        assertFalse(cards[0].kindEditable)
        assertTrue(cards[1].kindEditable)
        assertEquals("Add provider", cards[1].saveLabel)

        vm.providers.save(null, cards[1].form.copy(claimMapping = "{"))
        assertEquals("The claim mapping isn't valid JSON.", vm.providers.state.value.cards[1].error)
        vm.providers.save(null, cards[1].form.copy(slug = "gh", displayName = "Hub", clientId = "c", kind = "oauth2", claimMapping = "{\"sub\":\"id\"}"))
        runCurrent()
        assertEquals("Added Hub.", vm.providers.state.value.notice)
        cards = vm.providers.state.value.cards
        assertEquals(listOf("Corp", "Hub", "Add a login provider"), cards.map { it.title })
        assertNull(cards.last().error)
        assertTrue(api.calls.any { it.startsWith("createProvider") && "\"kind\":\"oauth2\"" in it })

        vm.providers.save("p1", cards[0].form.copy(removeSecret = true))
        runCurrent()
        assertTrue(api.calls.any { it.startsWith("patchProvider p1") && "\"clientSecret\":null" in it })
        assertEquals("Saved Corp.", vm.providers.state.value.notice)

        vm.providers.askDelete("p1")
        vm.providers.confirmDelete()
        runCurrent()
        assertEquals("Deleted Corp.", vm.providers.state.value.notice)
        assertEquals(listOf("Hub", "Add a login provider"), vm.providers.state.value.cards.map { it.title })
    }

    @Test
    fun auditFiltersAndLoadMore() = runTest {
        val api = FakeAdminApi()
        val host = TestHost(admin())
        val vm = AdminViewModel(api, backgroundScope, host, timeText = { "@$it" })
        vm.open()
        vm.select(AdminSection.AUDIT)
        runCurrent()
        var s = vm.audit.state.value
        assertEquals(2, s.rows.size)
        assertTrue(s.hasMore)
        assertFalse(s.showIp)
        assertNull(s.rows[0].ip, "no address without ip.view")
        assertEquals("n: 1", s.rows[0].details)
        assertEquals("User 1", s.rows[0].actor)
        vm.audit.loadMore()
        runCurrent()
        s = vm.audit.state.value
        assertEquals(3, s.rows.size)
        assertFalse(s.hasMore)

        vm.audit.filterByActor("u2")
        runCurrent()
        assertEquals("audit |u2 -", api.calls.last())
        assertEquals(listOf("a2"), vm.audit.state.value.rows.map { it.id })
        vm.audit.filterByAction("auth.logout")
        runCurrent()
        assertEquals("audit auth.logout|u2 -", api.calls.last())
        assertTrue(vm.audit.state.value.empty)
        host.me = admin("ip.view")
        vm.audit.clear()
        runCurrent()
        s = vm.audit.state.value
        assertEquals("", s.action)
        assertTrue(s.showIp)
        assertEquals("192.0.2.1", s.rows[0].ip)
    }

    @Test
    fun libraryImportUploadsTheZipInChunksAndChecksIt() = runTest {
        val api = FakeAdminApi()
        val store = MemoryKeyValueStore()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), store, timeText = { "@$it" }, nowMs = { 1000 })
        val imp = vm.users.importer("u2")
        imp.show()
        runCurrent()
        assertTrue(imp.state.value.formShown)
        imp.uploadZip(ByteArrayUploadSource("export.txt", ByteArray(3)), false)
        assertEquals("Choose a .zip file.", imp.state.value.error)

        api.chunkFailures = 1
        imp.uploadZip(ByteArrayUploadSource("export.zip", ByteArray(10), lastModified = 7), smartPlaylists = true)
        runCurrent()
        assertTrue("Connection lost; trying again" in imp.state.value.upload!!.text, imp.state.value.upload!!.text)
        advanceTimeBy(1001)
        runCurrent()
        assertEquals(listOf(0L, 1L, 2L), api.chunks)
        assertTrue("complete up1" in api.calls)
        assertTrue("check u2 ImportSource(path=null, uploadId=up1) true" in api.calls)
        assertNull(imp.state.value.upload)
        assertEquals(ImportPhase.CHECKING, imp.state.value.view.phase)
        assertNull(store.get(LibraryImportRules.uploadKey("export.zip", 10, 7)), "a finished upload is forgotten")
        imp.hide()
    }

    @Test
    fun libraryImportResumesCancelsAndShowsAllProblems() = runTest {
        val api = FakeAdminApi()
        val store = MemoryKeyValueStore()
        val vm = AdminViewModel(api, backgroundScope, TestHost(admin()), store, timeText = { "@$it" }, nowMs = { 1000 })
        val imp = vm.users.importer("u2")
        // An earlier upload of the same file with 4 bytes on the server: it goes on from there.
        api.uploads["old"] = ZipUploadStatus("old", 4, 10, 4, false)
        store.set(LibraryImportRules.uploadKey("export.zip", 10, 7), """{"uploadId":"old","savedAt":900}""")
        imp.uploadZip(ByteArrayUploadSource("export.zip", ByteArray(10), lastModified = 7), false)
        runCurrent()
        assertEquals(listOf(1L, 2L), api.chunks)
        assertFalse(api.calls.any { it.startsWith("createUpload") })

        // Cancel deletes the server's copy.
        api.chunks.clear()
        api.importStatus = ImportStatus()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slow = object : io.siggi.togethertunes.shared.upload.UploadSource {
            override val name = "big.zip"
            override val size = 100L
            override val lastModified = 1L
            override suspend fun read(start: Long, end: Long): ByteArray {
                gate.await()
                return ByteArray((end - start).toInt())
            }
        }
        imp.uploadZip(slow, false)
        runCurrent()
        assertTrue(imp.state.value.uploading)
        val other = vm.users.importer("u1")
        other.uploadZip(ByteArrayUploadSource("x.zip", ByteArray(1)), false)
        assertEquals("Another upload is running.", other.state.value.error, "one upload at a time")
        imp.cancelUpload()
        runCurrent()
        assertNull(imp.state.value.upload)
        assertTrue(api.calls.any { it.startsWith("deleteUpload up") })

        // Ready: Import / Cancel; the problems, Show all fetches every page.
        api.importStatus = ImportStatus(LibraryImport("i1", "u2", "ready", counts = io.siggi.togethertunes.shared.admin.ImportCounts(problems = 5), problems = listOf(ImportProblem("missing", "not_found", "Song 1"))))
        imp.refresh()
        runCurrent()
        var s = imp.state.value
        assertEquals(listOf(ImportAction.IMPORT, ImportAction.CANCEL), s.view.actions)
        assertEquals("Show all 5 problems", s.moreProblems)
        assertEquals("Problems (5):", s.problemsHeading)
        imp.showAllProblems()
        runCurrent()
        s = imp.state.value
        assertEquals(5, s.problems.size)
        assertNull(s.moreProblems)
        imp.action(ImportAction.IMPORT)
        runCurrent()
        assertTrue("start u2" in api.calls)
        imp.action(ImportAction.CANCEL_IMPORT)
        assertTrue(imp.state.value.confirmCancelImport)
        imp.confirmCancelImport(true)
        runCurrent()
        assertTrue("cancelImport u2" in api.calls)

        imp.checkPath(" ", false)
        assertEquals("Enter a folder or zip file on the server.", imp.state.value.error)
        imp.checkPath(" /srv/exports/a ", false)
        runCurrent()
        assertTrue("check u2 ImportSource(path=/srv/exports/a, uploadId=null) false" in api.calls)
    }

    private class TestHost(override var me: Me?) : AdminHost {
        var meChanges = 0
        var signedOut = 0

        override fun meChanged() {
            meChanges++
        }

        override fun signedOut() {
            signedOut++
        }
    }
}
