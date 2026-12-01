package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.AdminRole
import io.siggi.togethertunes.shared.admin.AdminUser
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Administration → Users (the web's `admin.ts` users part): the table with profile pictures (search, Show deleted
// users with Purge…, Load more, Create a user), and a user's panel: the picture (change with the square crop, remove),
// display name, roles, a temporary password, disable / enable, Import a music library, the live sessions with their
// IP addresses (only for `ip.view`), and Delete user… / Delete and purge… with the username typed out.

/** A row of the users table. */
data class AdminUserRow(
    val id: String,
    val username: String,
    val displayName: String,
    val roles: String,
    val status: String,
    /** The profile picture (absolute), or null for the letter avatar. */
    val pictureUrl: String?,
    val letter: String,
    val colour: Int,
    /** A deleted account in "Show deleted users": no personal data, [deletedText] and Purge…. */
    val deleted: Boolean = false,
    val deletedText: String = "",
    val selected: Boolean = false,
)

/** A role's checkbox in the user's panel. */
data class RoleChoice(val id: String, val name: String, val held: Boolean)

/** A live session in the user's panel (`ip.view` only). */
data class IpSessionRow(val id: String, val lines: List<String>)

/** The user's panel. */
data class AdminUserPanel(
    val id: String,
    val username: String,
    val displayName: String,
    /** "Created … · active · email". */
    val detail: String,
    val pictureUrl: String?,
    val letter: String,
    val colour: Int,
    val roles: List<RoleChoice>,
    val disabled: Boolean,
    /** The user is the signed-in admin. */
    val self: Boolean,
    val pictureBusy: Boolean = false,
    val pictureError: String? = null,
    val cropError: String? = null,
    val nameError: String? = null,
    val rolesError: String? = null,
    val passwordError: String? = null,
    val disableError: String? = null,
    val busy: Boolean = false,
    /** The live sessions with their IP addresses: only for `ip.view` holders (null: not offered). */
    val ipSessions: IpSessionsState? = null,
)

/** The user's live sessions (loaded on request). */
data class IpSessionsState(val loaded: Boolean = false, val loading: Boolean = false, val rows: List<IpSessionRow> = emptyList(), val error: String? = null)

/** A question over the users section. */
sealed class AdminUserDialog {
    /** Disable [username]? */
    data class Disable(val username: String) : AdminUserDialog() {
        val text: String get() = AdminRules.disableQuestion(username)
    }

    /** Remove [username]'s profile picture? */
    data class RemovePicture(val username: String) : AdminUserDialog() {
        val text: String get() = AdminRules.removePictureQuestion(username)
    }

    /** Delete user… ([purge]: Delete and purge…), the username typed out. */
    data class Delete(val username: String, val purge: Boolean, val error: String? = null, val busy: Boolean = false) : AdminUserDialog() {
        val title: String get() = if (purge) AdminRules.DELETE_AND_PURGE_TITLE else AdminRules.DELETE_USER
        val text: String get() = if (purge) AdminRules.deleteAndPurgeText(username) else AdminRules.deleteUserText(username)
        val okLabel: String get() = if (purge) AdminRules.DELETE_AND_PURGE else AdminRules.DELETE_USER
    }

    /** Purge the deleted account [id]? */
    data class Purge(val id: String, val error: String? = null, val busy: Boolean = false) : AdminUserDialog() {
        val text: String get() = AdminRules.PURGE_TEXT
    }
}

/** What the users section shows. */
data class AdminUsersState(
    val query: String = "",
    val showDeleted: Boolean = false,
    val rows: List<AdminUserRow> = emptyList(),
    val loaded: Boolean = false,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    /** What the last action did ("Deleted bob."). */
    val notice: String? = null,
    val panel: AdminUserPanel? = null,
    val dialog: AdminUserDialog? = null,
    val createError: String? = null,
    val creating: Boolean = false,
    /** Bumped when a user is created, so the form empties. */
    val createdCount: Int = 0,
) {
    val emptyText: String get() = if (showDeleted) AdminRules.NO_DELETED_USERS else AdminRules.NO_USERS
}

class AdminUsersViewModel(
    private val api: AdminApi,
    scope: CoroutineScope,
    private val host: AdminHost,
    private val store: KeyValueStore,
    private val timeText: (Long) -> String,
    private val nowMs: () -> Long,
    private val importPollMs: (Long) -> Long,
) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminUsersState())
    val state: StateFlow<AdminUsersState> = mutableState.asStateFlow()

    private var users: List<AdminUser> = emptyList()
    private var cursor: String? = null
    private var selected: AdminUser? = null
    private var allRoles: List<AdminRole>? = null

    /** One import view model per user opened, kept while Administration lives (an upload goes on in the background). */
    private val importers = mutableMapOf<String, LibraryImportViewModel>()
    private val uploads = ZipUploadGuard()

    private fun update(f: (AdminUsersState) -> AdminUsersState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    // ---- The list ----

    /** Loads the first page again (the section opened). */
    fun load() = reload()

    /** Search by username or display name. */
    fun search(query: String) {
        update { it.copy(query = query.trim()) }
        reload()
    }

    /** Show deleted users (no personal data, Purge…) instead, or back to the users. */
    fun setShowDeleted(show: Boolean) {
        if (show == mutableState.value.showDeleted) return
        selected = null
        update { it.copy(showDeleted = show, panel = null, rows = emptyList(), loaded = false) }
        reload()
    }

    fun loadMore() {
        val c = cursor ?: return
        if (mutableState.value.loadingMore) return
        update { it.copy(loadingMore = true) }
        launchGuarded({ e -> update { it.copy(error = e, loadingMore = false) } }, load = true) {
            fetch(c)
            update { it.copy(loadingMore = false) }
        }
    }

    private fun reload() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch(null) }

    private suspend fun fetch(from: String?) {
        val s = mutableState.value
        val page = api.users(s.query, s.showDeleted, from, PAGE)
        if (closed) return
        users = if (from == null) page.items else users + page.items
        cursor = page.nextCursor
        update { it.copy(loaded = true, error = null) }
        redrawRows()
    }

    private fun redrawRows() = update { s ->
        s.copy(rows = users.map { row(it) }, hasMore = cursor != null)
    }

    private fun row(u: AdminUser): AdminUserRow {
        val name = u.displayName.ifEmpty { u.username }
        return if (u.deletedAt != null) {
            AdminUserRow(
                u.id, "", AdminRules.DELETED_USER, "", "", null, "", 0, deleted = true,
                deletedText = AdminRules.deletedRowText(u.deletedAt, timeText),
            )
        } else {
            AdminUserRow(
                u.id, u.username, u.displayName, AdminRules.rolesText(u), AdminRules.userStatus(u),
                u.avatarUrl?.let { api.absoluteUrl(it) }, avatarLetter(name), avatarColourIndex(u.id), selected = u.id == selected?.id,
            )
        }
    }

    /** A user changed: their row and the panel follow. */
    private fun changed(u: AdminUser) {
        users = users.map { if (it.id == u.id) u else it }
        if (selected?.id == u.id) selected = u
        redrawRows()
        update { it.copy(panel = it.panel?.let { p -> if (p.id == u.id) panelOf(u, p) else p }) }
    }

    // ---- Create a user ----

    /** Create a user with a temporary password; their panel opens. */
    fun createUser(username: String, displayName: String, password: String) {
        if (mutableState.value.creating) return
        AdminRules.checkPassword(password)?.let { e ->
            update { it.copy(createError = e) }
            return
        }
        update { it.copy(creating = true, createError = null) }
        launchGuarded({ e -> update { it.copy(createError = e, creating = false) } }) {
            val u = api.createUser(username.trim(), displayName.trim(), password)
            update { it.copy(creating = false, notice = AdminRules.createdText(u.username), createdCount = it.createdCount + 1) }
            fetch(null)
            openPanel(u)
        }
    }

    // ---- The user's panel ----

    /** Opens [id]'s panel (fetched fresh). */
    fun select(id: String) {
        val row = users.firstOrNull { it.id == id } ?: return
        if (row.deletedAt != null) return
        launchGuarded({ e -> update { it.copy(error = e) } }) { openPanel(api.user(id)) }
    }

    /** Back to the list (the narrow layout's panel). */
    fun closePanel() {
        selected = null
        update { it.copy(panel = null, dialog = null) }
        redrawRows()
    }

    private suspend fun openPanel(u: AdminUser) {
        if (allRoles == null) allRoles = api.roles().items
        selected = u
        update { it.copy(panel = panelOf(u, null), error = null) }
        redrawRows()
    }

    private fun panelOf(u: AdminUser, old: AdminUserPanel?): AdminUserPanel {
        val held = u.roles.map { it.id }.toSet()
        val name = u.displayName.ifEmpty { u.username }
        val keepErrors = old != null && old.id == u.id
        return AdminUserPanel(
            id = u.id,
            username = u.username,
            displayName = u.displayName,
            detail = AdminRules.userDetailLine(u, timeText),
            pictureUrl = u.avatarUrl?.let { api.absoluteUrl(it) },
            letter = avatarLetter(name),
            colour = avatarColourIndex(u.id),
            roles = (allRoles ?: u.roles.map { AdminRole(it.id, it.name) }).map { RoleChoice(it.id, it.name, it.id in held) },
            disabled = u.disabled,
            self = u.id == host.me?.id,
            ipSessions = if (AdminRules.canViewIps(host.me)) (if (keepErrors) old?.ipSessions else null) ?: IpSessionsState() else null,
        )
    }

    private fun panel(f: (AdminUserPanel) -> AdminUserPanel) = update { s -> s.copy(panel = s.panel?.let(f)) }

    /** Runs an action of the panel: busy meanwhile, a failure shown by [onError]. */
    private fun panelAction(onError: (AdminUserPanel, String) -> AdminUserPanel, block: suspend (AdminUser) -> Unit) {
        val u = selected ?: return
        if (mutableState.value.panel?.busy == true) return
        panel { it.copy(busy = true, nameError = null, rolesError = null, passwordError = null, disableError = null) }
        scope.launch {
            try {
                block(u)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) panel { onError(it, message(e)) }
            } finally {
                panel { it.copy(busy = false) }
            }
        }
    }

    fun saveDisplayName(name: String) = panelAction({ p, e -> p.copy(nameError = e) }) { u ->
        changed(api.patchUser(u.id, JsonObject(mapOf("displayName" to JsonPrimitive(name)))))
    }

    /** Save roles: [roleIds] are the ticked ones. */
    fun saveRoles(roleIds: List<String>) = panelAction({ p, e -> p.copy(rolesError = e) }) { u ->
        api.setUserRoles(u.id, roleIds)
        changed(api.user(u.id))
    }

    /** Set password: a temporary one (checked for length first; the user is logged out everywhere). */
    fun setTemporaryPassword(password: String) {
        AdminRules.checkPassword(password)?.let { e ->
            panel { it.copy(passwordError = e) }
            return
        }
        panelAction({ p, e -> p.copy(passwordError = e) }) { u ->
            api.setTemporaryPassword(u.id, password)
            update { it.copy(notice = AdminRules.passwordSetText(u.username)) }
            changed(api.user(u.id))
        }
    }

    /** Disable account (asked first) or Enable account (at once). */
    fun toggleDisabled() {
        val u = selected ?: return
        if (u.disabled) setDisabled(false) else update { it.copy(dialog = AdminUserDialog.Disable(u.username)) }
    }

    private fun setDisabled(disabled: Boolean) = panelAction({ p, e -> p.copy(disableError = e) }) { u ->
        changed(api.patchUser(u.id, JsonObject(mapOf("disabled" to JsonPrimitive(disabled)))))
    }

    /** The picture picked couldn't be read. */
    fun pictureUnreadable() = panel { it.copy(pictureError = SettingsRules.NOT_A_PICTURE) }

    /** A picture was picked (the crop opens): old errors go. */
    fun pictureChosen() = panel { it.copy(pictureError = null, cropError = null) }

    /** Saves the cropped square ([png]); [done] closes the crop once it is saved (an error keeps it open). */
    fun savePicture(png: ByteArray, done: () -> Unit) {
        val u = selected ?: return
        panel { it.copy(pictureBusy = true, cropError = null) }
        scope.launch {
            try {
                val url = api.putUserAvatar(u.id, png)
                pictureChanged(u.id, url)
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                panel { it.copy(cropError = message(e)) }
            } finally {
                panel { it.copy(pictureBusy = false) }
            }
        }
    }

    fun askRemovePicture() {
        val u = selected ?: return
        update { it.copy(dialog = AdminUserDialog.RemovePicture(u.username)) }
    }

    private fun removePicture() {
        val u = selected ?: return
        panel { it.copy(pictureBusy = true, pictureError = null) }
        scope.launch {
            try {
                api.deleteUserAvatar(u.id)
                pictureChanged(u.id, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                panel { it.copy(pictureError = message(e)) }
            } finally {
                panel { it.copy(pictureBusy = false) }
            }
        }
    }

    private fun pictureChanged(id: String, url: String?) {
        val u = users.firstOrNull { it.id == id } ?: selected?.takeIf { it.id == id } ?: return
        changed(u.copy(avatarUrl = url))
        if (id == host.me?.id) host.meChanged()
    }

    /** The live sessions with their IP addresses (`ip.view` only; the server checks it too). */
    fun loadIpSessions() {
        val u = selected ?: return
        if (!AdminRules.canViewIps(host.me)) return
        panel { it.copy(ipSessions = IpSessionsState(loading = true)) }
        scope.launch {
            try {
                val s = api.ipSessions(u.id)
                panel { p ->
                    if (p.id != u.id) p else p.copy(ipSessions = IpSessionsState(true, rows = s.items.map { IpSessionRow(it.id, AdminRules.ipSessionLines(it, timeText)) }))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                panel { p -> if (p.id != u.id) p else p.copy(ipSessions = IpSessionsState(true, error = loadMessage(e))) }
            }
        }
    }

    fun askDelete() {
        val u = selected ?: return
        update { it.copy(dialog = AdminUserDialog.Delete(u.username, purge = false)) }
    }

    fun askDeleteAndPurge() {
        val u = selected ?: return
        update { it.copy(dialog = AdminUserDialog.Delete(u.username, purge = true)) }
    }

    /** Purge… on a deleted account's row. */
    fun askPurge(id: String) = update { it.copy(dialog = AdminUserDialog.Purge(id)) }

    fun cancelDialog() {
        val d = mutableState.value.dialog
        if (d is AdminUserDialog.Delete && d.busy || d is AdminUserDialog.Purge && d.busy) return
        update { it.copy(dialog = null) }
    }

    /** The open question's OK; [typed] is the username typed out for a delete. */
    fun confirm(typed: String = "") {
        when (val d = mutableState.value.dialog) {
            is AdminUserDialog.Disable -> {
                update { it.copy(dialog = null) }
                setDisabled(true)
            }
            is AdminUserDialog.RemovePicture -> {
                update { it.copy(dialog = null) }
                removePicture()
            }
            is AdminUserDialog.Delete -> delete(d, typed)
            is AdminUserDialog.Purge -> purge(d)
            null -> Unit
        }
    }

    private fun delete(d: AdminUserDialog.Delete, typed: String) {
        val u = selected ?: return
        if (d.busy) return
        AdminRules.checkUser(typed, u.username)?.let { e ->
            update { it.copy(dialog = d.copy(error = e)) }
            return
        }
        update { it.copy(dialog = d.copy(busy = true, error = null)) }
        scope.launch {
            try {
                api.deleteUser(u.id)
                if (d.purge) api.purgeUser(u.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(dialog = d.copy(busy = false, error = AdminRules.deleteError((e as? ApiException)?.code, message(e)))) }
                return@launch
            }
            if (u.id == host.me?.id) {
                // Deleted their own account: logged out.
                update { it.copy(dialog = null) }
                host.signedOut()
                return@launch
            }
            selected = null
            update {
                it.copy(dialog = null, panel = null, notice = if (d.purge) AdminRules.deletedAndPurgedText(u.username) else AdminRules.deletedText(u.username))
            }
            try {
                fetch(null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(error = loadMessage(e)) }
            }
        }
    }

    private fun purge(d: AdminUserDialog.Purge) {
        if (d.busy) return
        update { it.copy(dialog = d.copy(busy = true, error = null)) }
        scope.launch {
            try {
                api.purgeUser(d.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update { it.copy(dialog = d.copy(busy = false, error = AdminRules.deleteError((e as? ApiException)?.code, message(e)))) }
                return@launch
            }
            users = users.filter { it.id != d.id }
            update { it.copy(dialog = null, notice = AdminRules.purgedText(d.id)) }
            redrawRows()
        }
    }

    // ---- Import a music library ----

    /** The Import a music library section of [userId]'s panel (one per user, kept while Administration lives). */
    fun importer(userId: String): LibraryImportViewModel = importers.getOrPut(userId) {
        LibraryImportViewModel(api, scope, userId, store, uploads, nowMs, importPollMs)
    }

    override fun close() {
        super.close()
        importers.values.forEach { it.close() }
    }

    companion object {
        const val PAGE = 50
    }
}
