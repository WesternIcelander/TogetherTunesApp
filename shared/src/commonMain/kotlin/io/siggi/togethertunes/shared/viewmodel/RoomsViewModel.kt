package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.frame.RoomsApi
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// The room list (the web's Rooms tab in `frame.ts` and the rooms view `rooms.ts`, rules in RoomListRules):
// the rooms of `GET /api/rooms` with their listener counts, a search (`?q=`, 250 ms after typing; the
// server puts a room whose exact slug, id or link was typed first, unlisted ones too), Load more, and New
// Room's form for users with `rooms.create`. A created room is handed to the frame, which joins it and
// moves the local alone state in (RoomSwitcher.newRoom).

/** A room in the list. */
data class RoomRow(
    val id: String,
    val name: String,
    /** Its room view (by slug, else id). */
    val route: Route,
    val owner: String,
    val ownerIsGuest: Boolean = false,
    val visibility: String,
    val control: String,
    /** The caller's role ("" without one). */
    val role: String,
    /** People in it now. */
    val listeners: Int,
    /** The room open here. */
    val current: Boolean = false,
)

/** New Room's form. */
data class NewRoomForm(
    val name: String = "",
    val slug: String = "",
    val visibility: String = RoomListRules.DEFAULT_VISIBILITY,
    val controlMode: String = RoomListRules.DEFAULT_CONTROL_MODE,
    /** Errors under the fields. */
    val errors: Map<CreateRoomField, String> = emptyMap(),
    /** A form-wide error. */
    val error: String? = null,
    /** Being created (the button is disabled). */
    val busy: Boolean = false,
)

/** What the room list shows. */
data class RoomsState(
    val query: String = "",
    val rows: List<RoomRow> = emptyList(),
    /** "Loading…", the empty line, or why the list couldn't be loaded; null while it shows rooms. */
    val status: String? = RoomsViewModel.LOADING,
    /** Load more shows. */
    val more: Boolean = false,
    val loadingMore: Boolean = false,
    /** The line above the list (the web's rooms view). */
    val intro: String = RoomsViewModel.INTRO_USER,
    /** New Room shows (`rooms.create`). */
    val canCreate: Boolean = false,
    val form: NewRoomForm = NewRoomForm(),
    /** Grows each time New Room is chosen: the screen scrolls to the form and focuses its name. */
    val focusCreate: Int = 0,
    /** The Rooms tab's Open link dialog, while it shows. */
    val openLink: OpenLinkForm? = null,
)

/** Open link's dialog: the link pasted and why it couldn't be opened. */
data class OpenLinkForm(val text: String = "", val error: String? = null)

/** What the room list needs from the frame. */
interface RoomsHost {
    /** Who is signed in (null until known). */
    val me: Me?

    /** Whether [ref] (id or slug) is the room open here. */
    fun isThisRoom(ref: String): Boolean

    fun navigate(route: Route)

    /** A room was created: join it and move the local alone state in. */
    fun created(room: Room)

    /**
     * Opens a pasted link (a room or item URL of a server added here, a `togethertunes://` link, a path on this
     * server), switching servers or accounts where it leads there; null when it opened, else why it couldn't.
     */
    fun openLink(link: String): String?
}

/**
 * The room list and New Room ([state]). [load] fills it; [setQuery] searches; [loadMore] adds the next page;
 * [openNewRoom] shows the form (the Rooms screen), [editForm] and [create] fill and send it. Runs on [scope]
 * (the main thread). The server decides what is listed and whether a room may be created.
 */
class RoomsViewModel(
    private val api: RoomsApi,
    private val scope: CoroutineScope,
    private val host: RoomsHost,
    private val debounceMs: Long = DEBOUNCE_MS,
    private val limit: Int = LIMIT,
) {
    private val mutableState = MutableStateFlow(RoomsState())

    /** What the list shows. */
    val state: StateFlow<RoomsState> = mutableState.asStateFlow()

    private var rooms: List<Room> = emptyList()
    private var loaded = false
    private var cursor: String? = null
    private var error: String? = null
    private var searchJob: Job? = null
    private var generation = 0

    /** Loads the first page again for the search shown (the list stays until the answer). */
    fun load() {
        searchJob?.cancel()
        searchJob = scope.launch { fetch(reset = true) }
    }

    /** The search box changed: the list for [q] 250 ms later (an answer for an older search is dropped). */
    fun setQuery(q: String) {
        val text = q.take(MAX_QUERY)
        if (text == mutableState.value.query) return
        mutableState.value = mutableState.value.copy(query = text)
        searchJob?.cancel()
        generation++
        searchJob = scope.launch {
            if (debounceMs > 0) delay(debounceMs)
            fetch(reset = true)
        }
    }

    /** Load more: the next page after the rows shown. */
    fun loadMore() {
        if (cursor == null || mutableState.value.loadingMore) return
        mutableState.value = mutableState.value.copy(loadingMore = true)
        scope.launch {
            try {
                fetch(reset = false)
            } finally {
                mutableState.value = mutableState.value.copy(loadingMore = false)
            }
        }
    }

    /** New Room: the Rooms screen with the form, its name field focused. */
    fun openNewRoom() {
        host.navigate(Route.Rooms)
        mutableState.value = mutableState.value.copy(focusCreate = mutableState.value.focusCreate + 1)
        redraw()
    }

    /** A change in the form; the link name is checked as it is typed. */
    fun editForm(
        name: String = mutableState.value.form.name,
        slug: String = mutableState.value.form.slug,
        visibility: String = mutableState.value.form.visibility,
        controlMode: String = mutableState.value.form.controlMode,
    ) {
        val f = mutableState.value.form
        val errors = f.errors.toMutableMap()
        if (slug != f.slug) {
            val problem = RoomListRules.slugProblem(slug)
            if (problem != null) errors[CreateRoomField.SLUG] = problem else errors.remove(CreateRoomField.SLUG)
        }
        if (name != f.name) errors.remove(CreateRoomField.NAME)
        mutableState.value = mutableState.value.copy(
            form = f.copy(name = name.take(RoomListRules.NAME_MAX_LENGTH), slug = slug.take(RoomListRules.SLUG_MAX), visibility = visibility, controlMode = controlMode, errors = errors),
        )
    }

    /** Create room: checked here first (a name, the slug's shape), then `POST /api/rooms`; the frame joins the new room. */
    fun create() {
        val f = mutableState.value.form
        if (f.busy) return
        val body = RoomListRules.createBody(f.name, f.slug, f.visibility, f.controlMode)
        if (body.name.isEmpty()) {
            setForm(f.copy(errors = mapOf(CreateRoomField.NAME to NAME_REQUIRED), error = null))
            return
        }
        RoomListRules.slugProblem(body.slug.orEmpty())?.let { problem ->
            setForm(f.copy(errors = mapOf(CreateRoomField.SLUG to problem), error = null))
            return
        }
        setForm(f.copy(errors = emptyMap(), error = null, busy = true))
        scope.launch {
            try {
                val room = api.create(body)
                setForm(NewRoomForm())
                host.created(room)
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = message(e)
                val field = (e as? ApiException)?.let { RoomListRules.fieldForError(it.code) }
                val now = mutableState.value.form.copy(busy = false)
                setForm(if (field != null) now.copy(errors = mapOf(field to text)) else now.copy(error = text))
            }
        }
    }

    /** The Rooms tab's Open link: the dialog to paste a room or item URL into. */
    fun showOpenLink() {
        mutableState.value = mutableState.value.copy(openLink = OpenLinkForm())
    }

    /** The link in Open link's dialog changed. */
    fun editOpenLink(text: String) {
        val f = mutableState.value.openLink ?: return
        mutableState.value = mutableState.value.copy(openLink = f.copy(text = text.take(MAX_LINK), error = null))
    }

    /** Open link's Open: the dialog closes once the link opened; else it says why. */
    fun submitOpenLink() {
        val f = mutableState.value.openLink ?: return
        if (f.text.isBlank()) {
            mutableState.value = mutableState.value.copy(openLink = f.copy(error = LINK_REQUIRED))
            return
        }
        // Closed first: opening may switch to another account, whose frame has its own room list.
        mutableState.value = mutableState.value.copy(openLink = null)
        val problem = host.openLink(f.text) ?: return
        mutableState.value = mutableState.value.copy(openLink = f.copy(error = problem))
    }

    /** Open link's Cancel. */
    fun closeOpenLink() {
        if (mutableState.value.openLink == null) return
        mutableState.value = mutableState.value.copy(openLink = null)
    }

    /** Who is signed in or the room open here changed: the rows and the form follow. */
    fun redraw() {
        val q = mutableState.value.query
        val me = host.me
        mutableState.value = mutableState.value.copy(
            rows = rooms.map(::row),
            status = when {
                error != null -> error
                !loaded -> LOADING
                rooms.isEmpty() -> RoomListRules.emptyText(q)
                else -> null
            },
            more = cursor != null,
            canCreate = RoomListRules.canCreateRooms(me),
            intro = if (me == null || me.kind == "user") INTRO_USER else INTRO_OTHERS,
        )
    }

    /** Stops the search on its way. */
    fun close() {
        searchJob?.cancel()
    }

    private fun setForm(f: NewRoomForm) {
        mutableState.value = mutableState.value.copy(form = f)
    }

    private suspend fun fetch(reset: Boolean) {
        val q = mutableState.value.query.trim()
        val gen = generation
        val after = if (reset) null else cursor
        if (!reset && after == null) return
        try {
            val page = api.rooms(q.ifEmpty { null }, after, limit)
            if (gen != generation || q != mutableState.value.query.trim()) return // overtaken by a newer search
            rooms = if (reset) page.items else (rooms + page.items).distinctBy { it.id }
            cursor = page.nextCursor
            loaded = true
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen != generation) return
            error = message(e)
        }
        redraw()
    }

    private fun row(r: Room): RoomRow {
        val ref = r.slug.ifEmpty { r.id }
        return RoomRow(
            id = r.id,
            name = r.name,
            route = Route.Room(ref),
            owner = r.owner.name,
            ownerIsGuest = r.owner.isGuest,
            visibility = RoomListRules.visibilityLabel(r.visibility),
            control = RoomListRules.controlModeLabel(r.controlMode),
            role = RoomListRules.roleLabel(r.you.role),
            listeners = r.listeners ?: 0,
            current = host.isThisRoom(r.id) || (r.slug.isNotEmpty() && host.isThisRoom(r.slug)),
        )
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** How long after typing the search runs (the web's 250 ms). */
        const val DEBOUNCE_MS = 250L

        /** Rooms per page (the web frame's Rooms tab asks for 100). */
        const val LIMIT = 100

        /** The server's longest `q`. */
        const val MAX_QUERY = 200

        const val LOADING = "Loading…"
        const val NEW_ROOM = "New Room"
        const val OPEN_LINK = "Open link"
        const val OPEN_LINK_LABEL = "Room or item link"
        const val OPEN_LINK_HINT = "Paste a link to a room or an item, from this server or another one you've added."
        const val OPEN = "Open"
        const val CANCEL = "Cancel"
        const val LINK_REQUIRED = "Paste a link first."

        /** Longest link Open link takes. */
        const val MAX_LINK = 4000
        const val ROOMS = "Rooms"
        const val FIND_A_ROOM = "Find a room (or its link)"
        const val LOAD_MORE = "Load more"
        const val IN_THE_ROOM_NOW = "In the room now"
        const val INTRO_USER = "Public rooms and the rooms you own, moderate or are a member of."
        const val INTRO_OTHERS = "Public rooms. Unlisted rooms are reached through their link."
        const val CREATE_ROOM = "Create room"
        const val NAME = "Name"
        const val LINK_NAME = "Link name (optional)"
        const val LINK_NAME_PLACEHOLDER = "made from the name"
        const val LINK_NAME_HINT = "3–40 characters of a–z, 0–9 and -. The room's address is /rooms/<link name>."
        const val VISIBILITY = "Visibility"
        const val CONTROL = "Control"
        const val OWNER = "Owner"
        const val YOUR_ROLE = "Your role"
        const val LISTENING = "Listening"
        const val GUEST = "Guest"
        const val NAME_REQUIRED = "A name is required"
    }
}
