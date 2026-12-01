package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.AdminGuest
import io.siggi.togethertunes.shared.admin.AdminRole
import io.siggi.togethertunes.shared.admin.AuditEntry
import io.siggi.togethertunes.shared.admin.LoginProvider
import io.siggi.togethertunes.shared.admin.PermissionInfo
import io.siggi.togethertunes.shared.api.model.ActorKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Administration's other people sections: Guests (the app's own list of `GET /api/admin/guests`, with search),
// Roles, Login providers and the Audit log (the web's `admin.ts` tabs and `audit.ts`).

// ---- Guests ----

/** A guest's row. */
data class AdminGuestRow(val id: String, val name: String, val line: String, val letter: String, val colour: Int)

data class AdminGuestsState(
    val query: String = "",
    val rows: List<AdminGuestRow> = emptyList(),
    val loaded: Boolean = false,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
)

class AdminGuestsViewModel(
    private val api: AdminApi,
    scope: CoroutineScope,
    private val host: AdminHost,
    private val timeText: (Long) -> String,
) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminGuestsState())
    val state: StateFlow<AdminGuestsState> = mutableState.asStateFlow()

    private var guests: List<AdminGuest> = emptyList()
    private var cursor: String? = null

    private fun update(f: (AdminGuestsState) -> AdminGuestsState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch(null) }

    fun search(query: String) {
        update { it.copy(query = query.trim()) }
        load()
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

    private suspend fun fetch(from: String?) {
        val page = api.guests(mutableState.value.query, from, PAGE)
        if (closed) return
        guests = if (from == null) page.items else guests + page.items
        cursor = page.nextCursor
        val ips = AdminRules.canViewIps(host.me)
        update { s ->
            s.copy(
                loaded = true, error = null, hasMore = cursor != null,
                rows = guests.map { g -> AdminGuestRow(g.id, g.name, AdminRules.guestLine(g, timeText, ips), avatarLetter(g.name), avatarColourIndex(g.id)) },
            )
        }
    }

    companion object {
        const val PAGE = 50
    }
}

// ---- Roles ----

/** A permission's checkbox on a role. */
data class PermissionRow(val name: String, val description: String, val held: Boolean, val offText: String?)

/** A role's card. */
data class RoleCard(
    val id: String,
    val title: String,
    val name: String,
    /** The name can be changed (an editable role that isn't built in). */
    val nameEditable: Boolean,
    val isDefault: Boolean,
    val editable: Boolean,
    val deletable: Boolean,
    val permissions: List<PermissionRow>,
    val error: String? = null,
    val busy: Boolean = false,
)

data class AdminRolesState(
    val intro: String = AdminRules.ROLES_INTRO,
    val roles: List<RoleCard> = emptyList(),
    val loaded: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val createError: String? = null,
    val creating: Boolean = false,
    val createdCount: Int = 0,
    /** Delete the role …? (its id), asked first. */
    val confirmDelete: RoleCard? = null,
)

class AdminRolesViewModel(private val api: AdminApi, scope: CoroutineScope) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminRolesState())
    val state: StateFlow<AdminRolesState> = mutableState.asStateFlow()

    private var roles: List<AdminRole> = emptyList()
    private var permissions: List<PermissionInfo> = emptyList()
    private val errors = mutableMapOf<String, String>()
    private val busy = mutableSetOf<String>()

    private fun update(f: (AdminRolesState) -> AdminRolesState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch() }

    private suspend fun fetch() {
        val list = api.roles()
        if (closed) return
        roles = list.items
        permissions = list.permissions
        update { it.copy(loaded = true, error = null) }
        redraw()
    }

    private fun redraw() = update { s -> s.copy(roles = roles.map(::card)) }

    private fun card(r: AdminRole): RoleCard {
        val held = r.permissions.toSet()
        return RoleCard(
            id = r.id,
            title = AdminRules.roleTitle(r.name, r.builtin),
            name = r.name,
            nameEditable = r.editable && !r.builtin,
            isDefault = r.isDefault,
            editable = r.editable,
            deletable = r.editable && !r.builtin,
            permissions = permissions.map { p ->
                PermissionRow(p.name, p.description, p.name in held, if (p.featureEnabled == false) AdminRules.featureOffText(p.feature) else null)
            },
            error = errors[r.id],
            busy = r.id in busy,
        )
    }

    /** Save on a role: its name (when it can change), whether it is a default role, and the ticked permissions. */
    fun save(id: String, name: String, isDefault: Boolean, permissions: List<String>) {
        val role = roles.firstOrNull { it.id == id } ?: return
        if (!role.editable) return
        roleAction(id) {
            val patch = mutableMapOf<String, kotlinx.serialization.json.JsonElement>("isDefault" to JsonPrimitive(isDefault))
            if (role.editable && !role.builtin) patch["name"] = JsonPrimitive(name)
            api.patchRole(id, JsonObject(patch))
            api.setRolePermissions(id, permissions)
            update { it.copy(notice = AdminRules.roleSavedText(role.name)) }
        }
    }

    fun askDelete(id: String) {
        val card = mutableState.value.roles.firstOrNull { it.id == id } ?: return
        if (!card.deletable) return
        update { it.copy(confirmDelete = card) }
    }

    fun cancelDelete() = update { it.copy(confirmDelete = null) }

    fun confirmDelete() {
        val card = mutableState.value.confirmDelete ?: return
        update { it.copy(confirmDelete = null) }
        roleAction(card.id) {
            api.deleteRole(card.id)
            update { it.copy(notice = AdminRules.roleDeletedText(card.name)) }
        }
    }

    private fun roleAction(id: String, block: suspend () -> Unit) {
        if (closed || id in busy) return
        busy += id
        errors.remove(id)
        redraw()
        scope.launch {
            try {
                block()
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[id] = message(e)
            } finally {
                busy -= id
                redraw()
            }
        }
    }

    /** Create role (no permissions yet: they are chosen on its card). */
    fun create(name: String) {
        if (mutableState.value.creating) return
        update { it.copy(creating = true, createError = null) }
        launchGuarded({ e -> update { it.copy(createError = e, creating = false) } }) {
            val role = api.createRole(name.trim())
            update { it.copy(creating = false, notice = AdminRules.roleCreatedText(role.name), createdCount = it.createdCount + 1) }
            fetch()
        }
    }
}

// ---- Login providers ----

/** A provider's form (or, [id] null, the one that adds one). */
data class ProviderCard(
    val id: String?,
    val title: String,
    /** The redirect URI and how many accounts are linked (existing providers). */
    val info: String?,
    val form: AdminRules.ProviderForm,
    /** The kind can only be chosen when adding. */
    val kindEditable: Boolean,
    val secretPlaceholder: String,
    /** "Remove the client secret" shows (a stored one). */
    val canRemoveSecret: Boolean,
    val error: String? = null,
    val busy: Boolean = false,
    /** Bumped after a save, so the form takes the saved values. */
    val version: Int = 0,
) {
    val key: String get() = id ?: "new"
    val adding: Boolean get() = id == null
    val saveLabel: String get() = if (adding) AdminRules.ADD_PROVIDER else AdminRules.SAVE
}

data class AdminProvidersState(
    val intro: String = AdminRules.PROVIDERS_INTRO,
    val cards: List<ProviderCard> = emptyList(),
    val loaded: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val confirmDelete: ProviderCard? = null,
)

class AdminProvidersViewModel(private val api: AdminApi, scope: CoroutineScope) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminProvidersState())
    val state: StateFlow<AdminProvidersState> = mutableState.asStateFlow()

    private var providers: List<LoginProvider> = emptyList()
    private val errors = mutableMapOf<String, String>()
    private val busy = mutableSetOf<String>()
    private var version = 0

    private fun update(f: (AdminProvidersState) -> AdminProvidersState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() = launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch() }

    private suspend fun fetch() {
        providers = api.providers()
        if (closed) return
        version++
        update { it.copy(loaded = true, error = null) }
        redraw()
    }

    private fun redraw() = update { s -> s.copy(cards = providers.map { card(it) } + card(null)) }

    private fun card(p: LoginProvider?): ProviderCard {
        val key = p?.id ?: "new"
        return ProviderCard(
            id = p?.id,
            title = p?.displayName ?: AdminRules.ADD_PROVIDER_HEADING,
            info = p?.let(AdminRules::providerInfo),
            form = AdminRules.providerForm(p),
            kindEditable = p == null,
            secretPlaceholder = AdminRules.secretPlaceholder(p),
            canRemoveSecret = p?.hasClientSecret == true,
            error = errors[key],
            busy = key in busy,
            version = version,
        )
    }

    /** Add provider / Save with [form]'s fields ([id] null: a new one). */
    fun save(id: String?, form: AdminRules.ProviderForm) {
        val key = id ?: "new"
        if (closed || key in busy) return
        val body = try {
            AdminRules.providerBody(form, adding = id == null)
        } catch (e: IllegalArgumentException) {
            errors[key] = e.message ?: AdminRules.BAD_CLAIM_MAPPING
            redraw()
            return
        }
        providerAction(key) {
            val name = form.displayName.trim()
            if (id == null) {
                api.createProvider(body)
                update { it.copy(notice = AdminRules.providerAddedText(name)) }
            } else {
                api.patchProvider(id, body)
                update { it.copy(notice = AdminRules.providerSavedText(name)) }
            }
        }
    }

    fun askDelete(id: String) {
        val card = mutableState.value.cards.firstOrNull { it.id == id } ?: return
        update { it.copy(confirmDelete = card) }
    }

    fun cancelDelete() = update { it.copy(confirmDelete = null) }

    fun confirmDelete() {
        val card = mutableState.value.confirmDelete ?: return
        val id = card.id ?: return
        update { it.copy(confirmDelete = null) }
        providerAction(id) {
            api.deleteProvider(id)
            update { it.copy(notice = AdminRules.providerDeletedText(card.title)) }
        }
    }

    private fun providerAction(key: String, block: suspend () -> Unit) {
        busy += key
        errors.remove(key)
        redraw()
        scope.launch {
            try {
                block()
                errors.remove(key)
                fetch()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                errors[key] = message(e)
            } finally {
                busy -= key
                redraw()
            }
        }
    }
}

// ---- Audit log ----

/** An audit row. */
data class AuditRow(
    val id: String,
    val time: String,
    /** The actor's name, or "(none)". */
    val actor: String,
    /** The actor's id (tapping it filters by it), or null for none. */
    val actorId: String?,
    val actorIsGuest: Boolean,
    val actorDeleted: Boolean,
    val action: String,
    val target: String,
    val details: String,
    /** Only for `ip.view` holders. */
    val ip: String?,
)

data class AdminAuditState(
    val intro: String = AdminRules.AUDIT_INTRO,
    val action: String = "",
    val actor: String = "",
    val rows: List<AuditRow> = emptyList(),
    val loaded: Boolean = false,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    /** The IP column shows (`ip.view`). */
    val showIp: Boolean = false,
) {
    val empty: Boolean get() = loaded && rows.isEmpty() && error == null
}

class AdminAuditViewModel(private val api: AdminApi, scope: CoroutineScope, private val host: AdminHost) : AdminPart(scope) {
    private val mutableState = MutableStateFlow(AdminAuditState())
    val state: StateFlow<AdminAuditState> = mutableState.asStateFlow()

    private var entries: List<AuditEntry> = emptyList()
    private var cursor: String? = null
    private var generation = 0

    private fun update(f: (AdminAuditState) -> AdminAuditState) {
        if (!closed) mutableState.value = f(mutableState.value)
    }

    fun load() {
        val g = ++generation
        launchGuarded({ e -> update { it.copy(error = e, loaded = true) } }, load = true) { fetch(null, g) }
    }

    /** Filter by an exact action and a user or guest id (empty: any). */
    fun setFilter(action: String, actor: String) {
        update { it.copy(action = action.trim(), actor = actor.trim()) }
        load()
    }

    /** Clear the filters. */
    fun clear() = setFilter("", "")

    /** Show only this actor's entries (keeps the action filter). */
    fun filterByActor(actorId: String) = setFilter(mutableState.value.action, actorId)

    /** Show only this action (keeps the actor filter). */
    fun filterByAction(action: String) = setFilter(action, mutableState.value.actor)

    fun loadMore() {
        val c = cursor ?: return
        if (mutableState.value.loadingMore) return
        val g = generation
        update { it.copy(loadingMore = true) }
        launchGuarded({ e -> update { it.copy(error = e, loadingMore = false) } }, load = true) {
            fetch(c, g)
            update { it.copy(loadingMore = false) }
        }
    }

    private suspend fun fetch(from: String?, g: Int) {
        val s = mutableState.value
        val page = api.audit(s.action, s.actor, from, PAGE)
        if (closed || g != generation) return
        entries = if (from == null) page.items else entries + page.items
        cursor = page.nextCursor
        val ips = AdminRules.canViewIps(host.me)
        update { st -> st.copy(loaded = true, error = null, hasMore = cursor != null, showIp = ips, rows = entries.map { row(it, ips) }) }
    }

    private fun row(e: AuditEntry, ips: Boolean) = AuditRow(
        id = e.id,
        time = AdminRules.formatTime(e.at),
        actor = e.actor?.name ?: AdminRules.NO_ACTOR,
        actorId = e.actor?.id,
        actorIsGuest = e.actor?.let { it.isGuest || it.kind == ActorKind.GUEST } == true,
        actorDeleted = e.actor?.deleted == true,
        action = e.action,
        target = e.target.orEmpty(),
        details = AdminRules.detailsText(e.details),
        ip = if (ips) e.ip else null,
    )

    companion object {
        const val PAGE = 50
    }
}
