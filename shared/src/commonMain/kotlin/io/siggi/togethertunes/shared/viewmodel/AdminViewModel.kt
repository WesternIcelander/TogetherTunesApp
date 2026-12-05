package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminApi
import io.siggi.togethertunes.shared.admin.ServerAdminApi
import io.siggi.togethertunes.shared.jobs.AdminJobsApi
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.MemoryKeyValueStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Clock

// Administration (the web's `/admin/`, `admin.ts`): the people half (Users with a user's panel and Import a music
// library, Guests, Roles, Login providers, the Audit log) and the server half (Settings, Fonts, Card images, Jobs).
// Each section shows only with its permission
// ([AdminRules.sections]); a section the server still refuses shows the API's 401 / 403 text. Every rule is the
// server's: the screens only show what it answers.

/** What Administration needs from the frame. */
interface AdminHost {
    /** The signed-in user (`GET /api/me`), once known: the sections and `ip.view` follow its permissions. */
    val me: Me?

    /** The admin changed their own profile picture here: the header follows (the frame loads `/api/me` again). */
    fun meChanged()

    /** The admin deleted their own account here: this device is logged out. */
    fun signedOut()
}

/** Administration's frame: which sections show and which one is open. */
data class AdminState(
    val sections: List<AdminSection> = emptyList(),
    val section: AdminSection? = null,
    /** "You don't have permission for this page." when no section shows. */
    val message: String? = null,
)

/**
 * Administration for one signed-in account, on [scope] (the main thread). [open] shows it (the sections from the
 * host's user, loading the open one); the sections' own view models do the rest. [store] remembers an unfinished zip
 * upload's id, so picking the same file again continues it. [server] and [jobs] are the server half's calls (null: an
 * app without them shows only the people half).
 */
class AdminViewModel(
    private val api: AdminApi,
    private val scope: CoroutineScope,
    private val host: AdminHost,
    store: KeyValueStore = MemoryKeyValueStore(),
    timeText: (Long) -> String = ::dateTimeText,
    nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    importPollMs: (Long) -> Long = { it },
    server: ServerAdminApi? = null,
    jobs: AdminJobsApi? = null,
    pollMs: Long = AdminSettingsViewModel.POLL_MS,
    extraApis: io.siggi.togethertunes.shared.ExtraApis = io.siggi.togethertunes.shared.ExtraApis(),
) {
    private val mutableState = MutableStateFlow(AdminState())
    val state: StateFlow<AdminState> = mutableState.asStateFlow()

    val users = AdminUsersViewModel(api, scope, host, store, timeText, nowMs, importPollMs)
    val guests = AdminGuestsViewModel(api, scope, host, timeText)
    val roles = AdminRolesViewModel(api, scope)
    val providers = AdminProvidersViewModel(api, scope)
    val audit = AdminAuditViewModel(api, scope, host)

    /** Settings, Fonts and Card images (*admin.settings*), or null without their calls. */
    val settings: AdminSettingsViewModel? = server?.let { AdminSettingsViewModel(it, scope, pollMs, extraApis) }
    val fonts: AdminFontsViewModel? = server?.let { AdminFontsViewModel(it, scope, pollMs = pollMs) }
    val cards: AdminCardsViewModel? = server?.let { AdminCardsViewModel(it, scope) }

    /** Jobs (*admin.jobs*): the Encodes screen over every job, with logs, Retry and Cancel; it polls while it shows. */
    val jobs: EncodesViewModel? = jobs?.let { EncodesViewModel(it, scope, admin = true, timeText = timeText) }

    private val hasServer = server != null && jobs != null

    private var closed = false

    /** Administration shows: the sections follow the user's permissions now; the open one (or the first) loads. */
    fun open() {
        if (closed) return
        val sections = AdminRules.sections(host.me, hasServer)
        val current = mutableState.value.section?.takeIf { it in sections } ?: sections.firstOrNull()
        mutableState.value = AdminState(sections, current, if (sections.isEmpty()) AdminRules.NO_SECTIONS else null)
        current?.let { load(it) }
    }

    /** The user (their permissions) changed while Administration shows: the sections follow. */
    fun hostChanged() {
        if (AdminRules.sections(host.me, hasServer) != mutableState.value.sections) open()
    }

    /** Opens [section] and loads it. */
    fun select(section: AdminSection) {
        if (closed || section !in mutableState.value.sections) return
        mutableState.value = mutableState.value.copy(section = section)
        load(section)
    }

    private fun load(section: AdminSection) = when (section) {
        AdminSection.USERS -> users.load()
        AdminSection.GUESTS -> guests.load()
        AdminSection.ROLES -> roles.load()
        AdminSection.PROVIDERS -> providers.load()
        AdminSection.AUDIT -> audit.load()
        AdminSection.SETTINGS -> settings?.load()
        AdminSection.FONTS -> fonts?.load()
        AdminSection.CARDS -> cards?.load()
        // Shown by the Encodes screen's parts, which fetch and poll while they show.
        AdminSection.JOBS -> Unit
    }

    /** Stops for good (the frame closed): polling stops, an upload pauses (picking the file again continues it). */
    fun close() {
        closed = true
        users.close()
        settings?.close()
        fonts?.close()
        cards?.close()
        jobs?.close()
    }
}

/** The common parts of Administration's sections: a load error with the 401 / 403 texts, closing. */
abstract class AdminPart(protected val scope: CoroutineScope) {
    protected var closed = false

    open fun close() {
        closed = true
    }

    /** Runs [block] on the scope unless closed; failures go to [onError] ([load]: with the 401 / 403 texts). */
    protected fun launchGuarded(onError: (String) -> Unit, load: Boolean = false, block: suspend () -> Unit) {
        if (closed) return
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!closed) onError(if (load) loadMessage(e) else message(e))
            }
        }
    }

    /** What a failed action shows: the server's message. */
    protected fun message(e: Exception): String = when (e) {
        is ApiException -> e.message.ifEmpty { FrameViewModel.ERROR }
        else -> e.message ?: FrameViewModel.ERROR
    }

    /** What a failed load shows: the web's texts for 401 and 403, else the server's message. */
    protected fun loadMessage(e: Exception): String =
        if (e is ApiException && (e.status == 401 || e.status == 403)) AdminRules.loadError(e.status, e.message) else message(e)
}
