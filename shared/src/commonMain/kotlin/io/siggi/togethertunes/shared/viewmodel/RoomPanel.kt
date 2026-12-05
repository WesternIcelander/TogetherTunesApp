package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.alone.LocalPlay
import io.siggi.togethertunes.shared.alone.roomItemOf
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.smallCoverUrl
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.RoomPanelApi
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.room.QueueSections
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// The right panel of the room open here (the web's `frame.ts` panel with the rules of `panels.ts`,
// `interactions.ts`, `dragdrop.ts` and `alone.ts`; ui.md "Layout (desktop)"): Queue (suggestions, Now Playing,
// Requests, From Playlist), Recents (the room's history, or the user's own plays while alone), and Room (Manage
// Room, the presence line and the people with their moderation menus). UI-free: the frame puts [PanelState] in its
// state, every platform draws it (the wide right panel, the narrow Now Playing and This Room screens) and calls the
// actions here. The server enforces every rule; refusals show in the frame's error line.

/** The right panel's tabs; [narrowLabel] is the Now Playing tab's name for the queue ("Up Next"). */
enum class PanelTab(val label: String, val narrowLabel: String) {
    QUEUE("Queue", "Up Next"),
    RECENTS("Recents", "Recents"),
    ROOM("Room", "Room"),
}

/** The ↑ vote button of a request in vote mode. */
data class VoteButton(val votes: Int, val voted: Boolean, val enabled: Boolean) {
    /** Its tooltip and accessibility label. */
    val label: String get() = if (voted) RoomPanel.TAKE_BACK_VOTE else RoomPanel.VOTE_UP
}

/** A song in the right panel (Now Playing, a queued entry or suggestion, a play in Recents). */
data class PanelRow(
    val key: String,
    val itemId: String,
    val title: String,
    val artist: String,
    val coverUrl: String?,
    /** The missing-cover picture for its media type. */
    val coverKind: CoverKind = CoverKind.MUSIC,
    /** Skipped (Recents). */
    val skipped: Boolean = false,
    /** The room entry (Now Playing, the queue, suggestions); null for plays. */
    val entryId: String? = null,
    /** Its queue section ([QueueSection]) for a waiting entry. */
    val section: String? = null,
    /** The line under title and artist while it isn't ready: what ingest is doing, "Failed", "Media deleted". */
    val status: String? = null,
    /** [status] is "Failed" (drawn as an error). */
    val failed: Boolean = false,
    /** Retry after Failed (`queue.retry`). */
    val retry: Boolean = false,
    /** "Pinned" (vote mode). */
    val pinned: Boolean = false,
    /** The ↑ vote button with the count (requests in vote mode). */
    val vote: VoteButton? = null,
    /** ↑ on a From Playlist entry: request it (`queue.request`). */
    val request: Boolean = false,
    /** × Remove (or Withdraw on a suggestion). */
    val remove: Boolean = false,
    /** Accept / Reject on a suggestion (owner and moderators). */
    val accept: Boolean = false,
    /** × Skip on Now Playing. */
    val skip: Boolean = false,
    /** The heart shows (users). */
    val heart: Boolean = false,
    val liked: Boolean = false,
    /** The row's menu (right-click, ⋯, long press); empty: none. */
    val menu: List<EntryAction> = emptyList(),
    /** Recents alone: "in <room>" for a song that played in a room ("" alone). */
    val place: String? = null,
    /** The room [place] links to, if it still exists. */
    val placeRoute: Route? = null,
    /** It drags to another place in its queue section ([PanelState.canMoveQueue]). */
    val movable: Boolean = false,
    /** Selected in the panel's multi-select (Shift / Ctrl / Cmd-click within the queue or within Recents). */
    val selected: Boolean = false,
) {
    /** × 's label: Withdraw on a suggestion (no section), else Remove. */
    val removeLabel: String get() = if (section == null) RoomPanel.WITHDRAW else RoomPanel.REMOVE

    /** The heart's label. */
    val heartLabel: String get() = if (liked) FrameViewModel.UNLIKE else FrameViewModel.LIKE

    /** The ⋯ button's label. */
    val moreLabel: String get() = "More for " + title
}

/** Manage Room (owner and moderators) or Membership (a member who doesn't moderate) above the people. */
enum class ManageLink(val label: String) {
    MANAGE("Manage Room"),
    MEMBERSHIP("Membership"),
}

/** A person in the Room tab. */
data class PanelPerson(
    val key: String,
    val name: String,
    val modeText: String,
    /** The profile picture (absolute), or null: the letter avatar. */
    val avatarUrl: String? = null,
    /** The letter avatar's letter ([avatarLetter]). */
    val letter: String = "?",
    /** The letter avatar's colour ([AvatarPalette], [avatarColourIndex]). */
    val colour: Int = 0,
    /** A guest (the guest badge). */
    val guest: Boolean = false,
    /** A deleted account: no picture, no letter. */
    val deleted: Boolean = false,
    /** ⋯ (the moderation menu) shows. */
    val moderate: Boolean = false,
) {
    /** The ⋯ button's label. */
    val moderateLabel: String get() = "Moderate $name"
}

/** A person's open moderation menu: what can be done ([actions] empty: "Nothing you can do here."). */
data class PersonMenuState(val key: String, val name: String, val actions: List<PersonAction>)

/** A moderation question: the timeout's length ([input]) or a ban's yes / no ([danger]). */
data class PersonDialog(
    val action: PersonAction,
    val key: String,
    val text: String,
    val okLabel: String,
    /** The field's starting text (a timeout's length). */
    val value: String = "",
    /** Why the typed length isn't one (the field stays open). */
    val error: String? = null,
) {
    val input: Boolean get() = action == PersonAction.TIMEOUT
    val danger: Boolean get() = action == PersonAction.BAN || action == PersonAction.BAN_FROM_SERVER
}

/** The right panel of the room open here. */
data class PanelState(
    /** The room's name, or "On your own" in local alone mode. */
    val title: String,
    /** The room view (the title is its link; a double-click on a tab heading opens it). */
    val roomRoute: Route,
    /** Leave is offered (not in local alone mode: there is nothing to leave). */
    val canLeave: Boolean,
    val tabs: List<PanelTab> = PanelTab.entries,
    val tab: PanelTab = PanelTab.QUEUE,
    /** "Connecting…" until the first state, or why the room stopped. */
    val status: String? = null,
    val nowPlaying: PanelRow? = null,
    val requests: List<PanelRow> = emptyList(),
    val fromPlaylist: List<PanelRow> = emptyList(),
    val earlier: List<PanelRow> = emptyList(),
    val people: List<PanelPerson> = emptyList(),
    /** "3 listening · 5 requests-only". */
    val presence: String = "",
    /** The video pane shows (a video plays here and isn't in Audio Only); it collapses otherwise. */
    val video: Boolean = false,
    /** Pending suggestions and where they go (above the queue for editors, below for everyone else). */
    val suggestions: List<PanelRow> = emptyList(),
    val suggestionsPlace: SuggestionsPlace = SuggestionsPlace.NONE,
    /** The vote-to-skip button under Now Playing (vote mode with vote-skip on). */
    val voteSkip: VoteSkipButton? = null,
    /** Next episode under Now Playing (owner and moderators, a show episode or nothing playing). */
    val nextEpisode: Boolean = false,
    /** "Autoplay stopped: nobody was here for 2 h" in From Playlist while autoplay is stopped. */
    val autoplayStopped: String? = null,
    /** Resume autoplay next to [autoplayStopped]. */
    val resumeAutoplay: Boolean = false,
    /** The queue's entries drag to other places ([queueMoveRefusal] otherwise). */
    val canMoveQueue: Boolean = false,
    /** Banned or timed out: what they can still do (they listen, nothing else). */
    val readOnly: String? = null,
    /** Manage Room or Membership above the people. */
    val manage: ManageLink? = null,
    /** The management view's route. */
    val manageRoute: Route? = null,
    /** "Loading…" while Recents alone loads the play history. */
    val earlierStatus: String? = null,
    /** A person's open moderation menu. */
    val personMenu: PersonMenuState? = null,
    /** A moderation question waiting for an answer. */
    val personDialog: PersonDialog? = null,
) {
    /** The section titles' counts: "Suggestions (2)". */
    val suggestionsTitle: String get() = RoomPanel.SUGGESTIONS + " (" + suggestions.size + ")"
}

/** What the panel needs from the frame. */
interface PanelHost {
    /** The room open here. */
    val room: FrameRoom?

    /** The signed-in account (its kind and permissions), once loaded. */
    val me: Me?

    /** The absolute URL of a server path (covers, profile pictures). */
    fun absoluteUrl(path: String): String

    /** Whether hearts show (users). */
    val canHeart: Boolean

    /** Whether [itemId] is liked, as far as known (the frame asks the server for the hearts it shows). */
    fun liked(itemId: String): Boolean

    fun navigate(route: Route)

    /** Shows [text] in the error line (null: clears it). */
    fun showError(text: String?)

    /** Something shown changed: draw again. */
    fun changed()
}

/**
 * The right panel's queue, Recents and people for one account ([PanelState], built by [build]) and their actions:
 * the entries' buttons and menus ([entryAction]), vote to skip, Next episode, Resume autoplay, moving the queue
 * by control mode ([moveQueue]), and the moderation menu ([openPersonMenu], [personAction], [submitPersonDialog]).
 * Recents alone shows the user's own play history from [api] (`GET /api/me/history`), loaded again when another song
 * starts, or the device's own plays when the server can't be reached. Runs on [scope] (the main thread).
 */
class RoomPanel(
    private val api: RoomPanelApi?,
    private val scope: CoroutineScope,
    private val host: PanelHost,
    private val formatTime: (Long) -> String = ::dateTimeText,
) {
    /** The tab shown. */
    var tab: PanelTab = PanelTab.QUEUE

    private var history: List<PlayHistoryEntry>? = null
    private var historyKey: String? = null
    private var historyJob: Job? = null

    /** The server's history couldn't be read: the device's own plays show. */
    private var historyOffline = false
    private var personMenu: PersonMenuState? = null
    private var personDialog: PersonDialog? = null
    private var menuJob: Job? = null

    /** The multi-select of the queue's rows or of Recents' rows (one list at a time), and its anchor. */
    private val selection = RowSelection()
    private var anchor: String? = null

    /** The last built rows, for selecting and dragging: the queue's and Recents' keys in order, and every row by key. */
    private var queueKeys: List<String> = emptyList()
    private var earlierKeys: List<String> = emptyList()
    private var rowsByKey: Map<String, PanelRow> = emptyMap()

    /** Another room is open here (or none): Recents alone loads again, menus and questions close. */
    fun roomChanged() {
        historyJob?.cancel()
        historyJob = null
        historyKey = null
        history = null
        historyOffline = false
        menuJob?.cancel()
        personMenu = null
        personDialog = null
        selection.clear()
        anchor = null
    }

    /** The panel of [r] (state [st], null until it arrives), with the [video] pane shown or not. */
    fun build(r: FrameRoom, st: RoomState?, stopped: String?, video: Boolean): PanelState {
        val alone = st?.room?.alone == true
        val title = if (alone) FrameViewModel.ON_YOUR_OWN else st?.room?.name ?: r.ref
        val ref = st?.room?.slug?.takeIf { it.isNotEmpty() } ?: r.ref
        val roomRoute = Route.Room(ref)
        if (st == null) {
            return PanelState(title, roomRoute, canLeave = !alone, tab = tab, status = stopped ?: FrameViewModel.CONNECTING)
        }
        val you = st.room.you
        val actor = r.actor.value
        val ingest = r.ingest.value
        val movable = canMoveQueue(st)
        val sections = QueueSections.of(st.queue)
        val c = st.current
        val viewer = PersonViewer(you, actor, adminUsers = me()?.let { it.kind == ActorKind.USER && ADMIN_USERS in it.permissions } == true)
        val manage = when {
            alone -> null
            you.canModerate -> ManageLink.MANAGE
            you.role == RoomRole.MEMBER -> ManageLink.MEMBERSHIP
            else -> null
        }
        val vs = voteSkip(st, c != null)
        val stoppedText = autoplayStoppedText(st.room.autoplayStopped)
        val (earlier, earlierStatus) = if (alone) aloneEarlier(r, st) else st.history.map { h ->
            row("h:" + h.entryId, h.item, skipped = h.state == "skipped", heart = true)
        } to null
        return selected(PanelState(
            title = title,
            roomRoute = roomRoute,
            canLeave = !alone,
            tab = tab,
            status = stopped,
            nowPlaying = c?.let { nowRow(st, it, ingest) },
            requests = sections.requests.map { waitingRow(st, it, actor, ingest, suggestion = false, movable) },
            fromPlaylist = sections.fromPlaylist.map { waitingRow(st, it, actor, ingest, suggestion = false, movable) },
            earlier = earlier,
            people = st.presence.people.map { p -> person(p, viewer, alone) },
            presence = presenceText(st.presence.listening, st.presence.remote, st.presence.anonymous),
            video = video,
            suggestions = st.suggestions.map { waitingRow(st, it, actor, ingest, suggestion = true, movable = false) },
            suggestionsPlace = suggestionsPlace(st),
            voteSkip = vs.takeIf { it.show },
            nextEpisode = !alone && offersNextEpisode(you.canModerate, c != null, c?.item?.mediaType),
            autoplayStopped = stoppedText,
            resumeAutoplay = stoppedText != null && you.canResumeAutoplay,
            canMoveQueue = movable,
            readOnly = restrictionText(you.restriction, formatTime),
            manage = manage,
            manageRoute = manage?.let { Route.RoomManage(ref) },
            earlierStatus = earlierStatus,
            personMenu = personMenu,
            personDialog = personDialog,
        ))
    }

    /** Remembers [p]'s rows for selecting and dragging, drops selected rows that went, and marks the selected ones. */
    private fun selected(p: PanelState): PanelState {
        queueKeys = (p.requests + p.fromPlaylist).map { it.key }
        earlierKeys = p.earlier.map { it.key }
        rowsByKey = (listOfNotNull(p.nowPlaying) + p.requests + p.fromPlaylist + p.earlier + p.suggestions).associateBy { it.key }
        for (k in selection.toSet()) if (k !in queueKeys && k !in earlierKeys) selection.toggle(k)
        if (selection.size == 0) return p
        fun mark(rows: List<PanelRow>) = rows.map { if (selection.has(it.key)) it.copy(selected = true) else it }
        return p.copy(requests = mark(p.requests), fromPlaylist = mark(p.fromPlaylist), earlier = mark(p.earlier))
    }

    // ---- Multi-select and dragging (the web's panel selection and `draggableItem`) ----

    /** The rows of the list [key] is in (the queue's, or Recents'), or null when it doesn't take part in the multi-select. */
    private fun selectableRows(key: String): List<String>? = when (key) {
        in queueKeys -> queueKeys
        in earlierKeys -> earlierKeys
        else -> null
    }

    /**
     * A click with [mods] on the row [key]: Shift-click selects the range from the anchor, Ctrl / Cmd-click toggles the
     * row (within the queue, or within Recents: a click in the other list starts over). Returns false for a plain
     * click (the row opens as before; the selection is cleared) and for rows outside the multi-select.
     */
    fun click(key: String, mods: Mods): Boolean {
        if (!mods.shift && !mods.toggle) {
            clearSelection()
            return false
        }
        val rows = selectableRows(key) ?: return false
        if (selection.toSet().any { it !in rows }) {
            selection.clear()
            anchor = null
        }
        anchor = clickSelect(selection, rows, key, mods, anchor)
        host.changed()
        return true
    }

    /** A plain click elsewhere, or Escape: the multi-select ends. */
    fun clearSelection() {
        if (selection.size == 0 && anchor == null) return
        selection.clear()
        anchor = null
        host.changed()
    }

    /** Whether rows are selected (Escape clears them). */
    val hasSelection: Boolean get() = selection.size > 0

    /** The rows a drag starting on [key] carries: the selected rows of its list (in order) when it is one of them. */
    private fun dragRows(key: String): List<PanelRow> {
        val rows = selectableRows(key) ?: return listOfNotNull(rowsByKey[key])
        return draggedKeys({ selection.has(it) }, rows, key).mapNotNull { rowsByKey[it] }
    }

    /**
     * What a drag starting on [key] carries: its song (with the selected rows of its list), with the queue entry ids
     * for queue rows (Requests and From Playlist; dropping them on the queue moves them where the rights allow, and
     * dragging out never needs them). Now Playing and suggestions drag their song only; Recents its songs.
     */
    fun dragPayload(key: String): DragPayload.Items? {
        val rows = dragRows(key)
        if (rows.isEmpty()) return null
        val queue = key.startsWith("q:") || key.startsWith("now:") || key.startsWith("s:")
        val source = if (queue) DragSource.QUEUE else DragSource.RECENTS
        val entryIds = if (key.startsWith("q:") && rows.all { it.key.startsWith("q:") && it.entryId != null }) rows.map { it.entryId!! } else null
        return DragPayload.Items(source, rows.map { it.itemId }, entryIds = entryIds)
    }

    /** The links a drag starting on [key] carries to other apps (each song's page). */
    fun dragLinks(key: String): List<String> = dragRows(key).map { host.absoluteUrl(Route.Item(it.itemId).path) }

    /** The titles of what a drag starting on [key] carries (the label beside the pointer, the classify question). */
    fun dragTitles(key: String): List<String> = dragRows(key).map { it.title }

    // ---- Actions ----

    /** A tab heading double-clicked: the room view. */
    fun openRoomView() {
        val r = host.room ?: return
        val ref = r.state.value?.room?.slug?.takeIf { it.isNotEmpty() } ?: r.ref
        host.navigate(Route.Room(ref))
    }

    /** An entry's button or menu item: [action] on [entryId] (Open shows the item [itemId]). */
    fun entryAction(entryId: String?, itemId: String, action: EntryAction) {
        if (action == EntryAction.OPEN) {
            host.navigate(Route.Item(itemId))
            return
        }
        val msg = entryMessage(action, entryId ?: return) ?: return
        act(msg)
    }

    /** [row]'s ↑ vote: votes up, or takes the vote back. */
    fun vote(row: PanelRow) {
        val v = row.vote ?: return
        entryAction(row.entryId, row.itemId, if (v.voted) EntryAction.UNVOTE else EntryAction.VOTE_UP)
    }

    /** Vote to skip the current song. */
    fun voteSkip() = act(buildJsonObject { put("type", "voteSkip") })

    /** Next episode: queue the next episode of the show to play next. */
    fun nextEpisode() = act(buildJsonObject { put("type", "queue.nextEpisode") })

    /** Resume autoplay after it stopped. */
    fun resumeAutoplay() = act(buildJsonObject { put("type", "autoplay.resume") })

    /**
     * Queue entries dragged before [before] (null: the end) of [section] (`manual` = Requests, `autoplay` = From
     * Playlist): `queue.move` with the rights (refused with the reason otherwise; a move that changes nothing isn't
     * sent).
     */
    fun moveQueue(entryIds: List<String>, before: String?, section: String) {
        val r = host.room ?: return
        val st = r.state.value ?: return
        if (entryIds.isEmpty()) return
        if (!canMoveQueue(st)) {
            host.showError(queueMoveRefusal(st))
            return
        }
        val order = st.queue.filter { it.section == section }.map { it.entryId }
        if (moveIsNoop(order, entryIds, before)) return
        act(queueMoveMessage(entryIds, before, section))
    }

    /** Opens [key]'s moderation menu (a user's room role is looked up first, for the owner and moderators). */
    fun openPersonMenu(key: String) {
        val r = host.room ?: return
        val st = r.state.value ?: return
        val p = st.presence.people.firstOrNull { personKey(it) == key } ?: return
        menuJob?.cancel()
        menuJob = scope.launch {
            val role = when {
                p.actor.kind == ActorKind.USER && st.room.you.canModerate -> try {
                    api?.memberRole(st.room.id, p.actor.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                p.actor.kind != ActorKind.USER -> RoomRole.MEMBER // guests have no room role
                else -> null
            }
            if (host.room !== r) return@launch
            val viewer = PersonViewer(st.room.you, r.actor.value, adminUsers = isAdminUsers())
            personMenu = PersonMenuState(key, p.actor.name, personActions(viewer, p, role))
            host.changed()
        }
    }

    fun closePersonMenu() {
        menuJob?.cancel()
        if (personMenu == null) return
        personMenu = null
        host.changed()
    }

    /** A moderation menu item chosen: moderators change at once, a timeout asks how long, bans ask first. */
    fun personAction(action: PersonAction) {
        val m = personMenu ?: return
        personMenu = null
        if (action !in m.actions) {
            host.changed()
            return
        }
        val name = m.name
        when (action) {
            PersonAction.ADD_MODERATOR, PersonAction.REMOVE_MODERATOR -> moderate(m.key, action, null)
            PersonAction.TIMEOUT -> personDialog = PersonDialog(action, m.key, timeoutQuestion(name), TIME_OUT, value = "10m")
            PersonAction.BAN -> personDialog = PersonDialog(action, m.key, banQuestion(name), BAN)
            PersonAction.BAN_FROM_SERVER -> personDialog = PersonDialog(action, m.key, banFromServerQuestion(name), BAN)
        }
        host.changed()
    }

    /** The moderation question answered with OK (and the typed length for a timeout). */
    fun submitPersonDialog(text: String? = null) {
        val d = personDialog ?: return
        var ms: Long? = null
        if (d.input) {
            val typed = text ?: d.value
            ms = parseDurationInput(typed)
            if (ms == null) {
                personDialog = d.copy(value = typed, error = badDuration(typed))
                host.changed()
                return
            }
        }
        personDialog = null
        host.changed()
        moderate(d.key, d.action, ms)
    }

    fun cancelPersonDialog() {
        if (personDialog == null) return
        personDialog = null
        host.changed()
    }

    // ---- Internals ----

    private fun me(): Me? = host.me

    private fun isAdminUsers(): Boolean = me()?.let { it.kind == ActorKind.USER && ADMIN_USERS in it.permissions } == true

    private fun moderate(key: String, action: PersonAction, durationMs: Long?) {
        val a = api ?: return
        val r = host.room ?: return
        val st = r.state.value ?: return
        val p = st.presence.people.firstOrNull { personKey(it) == key } ?: return
        val roomId = st.room.id
        host.showError(null)
        scope.launch {
            try {
                when (action) {
                    PersonAction.ADD_MODERATOR -> a.setMemberRole(roomId, p.actor.id, RoomRole.MODERATOR)
                    PersonAction.REMOVE_MODERATOR -> a.setMemberRole(roomId, p.actor.id, RoomRole.MEMBER)
                    PersonAction.TIMEOUT -> a.restrict(roomId, p.actor, durationMs ?: return@launch)
                    PersonAction.BAN -> a.restrict(roomId, p.actor, null)
                    PersonAction.BAN_FROM_SERVER -> a.disableUser(p.actor.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.showError(message(e))
            }
        }
    }

    /** Sends a room action and shows a refusal. */
    private fun act(msg: JsonObject) {
        val r = host.room ?: return
        host.showError(null)
        scope.launch {
            try {
                r.request(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                host.showError(message(e))
            }
        }
    }

    private fun nowRow(st: RoomState, c: CurrentEntry, ingest: Map<String, io.siggi.togethertunes.shared.api.model.IngestStatus>): PanelRow {
        val you = st.room.you
        val line = statusLine(c.status, c.item.id, ingest)
        return row("now:" + c.entryId, c.item, heart = true).copy(
            entryId = c.entryId,
            status = line,
            failed = c.status == EntryStatus.FAILED,
            skip = canSkipNow(you),
            menu = nowPlayingMenu(you),
        )
    }

    private fun waitingRow(
        st: RoomState,
        e: WaitingEntry,
        actor: io.siggi.togethertunes.shared.api.model.Actor?,
        ingest: Map<String, io.siggi.togethertunes.shared.api.model.IngestStatus>,
        suggestion: Boolean,
        movable: Boolean,
    ): PanelRow {
        val you = st.room.you
        val b = entryButtons(st, e, actor)
        val readOnly = you.restriction != null
        val retry = b.retry && !st.room.alone
        val accept = suggestion && you.canModerate && !readOnly
        return row((if (suggestion) "s:" else "q:") + e.entryId, e.item).copy(
            entryId = e.entryId,
            section = if (suggestion) null else e.section,
            status = statusLine(e.status, e.item.id, ingest),
            failed = e.status == EntryStatus.FAILED,
            retry = retry,
            pinned = e.pinned && !suggestion,
            vote = if (!suggestion && b.vote) VoteButton(e.votes, e.yourVote == 1, b.canVote) else null,
            request = !suggestion && b.request,
            remove = if (suggestion) !accept && b.remove else b.remove,
            accept = accept,
            menu = entryMenu(st, e, actor, suggestion).filter { it != EntryAction.RETRY || retry },
            movable = movable && !suggestion,
        )
    }

    /** The third line under title and artist (`statusLine`): what ingest is doing, Failed, or Media deleted. */
    private fun statusLine(status: String, itemId: String, ingest: Map<String, io.siggi.togethertunes.shared.api.model.IngestStatus>): String? = when (status) {
        EntryStatus.READY -> null
        EntryStatus.FAILED -> FAILED
        EntryStatus.PURGED -> MEDIA_DELETED
        else -> ingestText(ingest[itemId]?.takeIf { it.state != "failed" }?.let { IngestStatus(it.state, it.kind, it.position, it.step, it.progress, it.error) })
    }

    private fun row(key: String, item: RoomItem, skipped: Boolean = false, heart: Boolean = false): PanelRow {
        val h = heart && host.canHeart
        return PanelRow(
            key = key,
            itemId = item.id,
            title = item.title.ifEmpty { FrameViewModel.UNKNOWN_ITEM },
            artist = item.artist.orEmpty(),
            coverUrl = item.smallCoverUrl?.let { host.absoluteUrl(it) },
            coverKind = coverKind(item.mediaType),
            skipped = skipped,
            heart = h,
            liked = h && host.liked(item.id),
            menu = listOf(EntryAction.OPEN),
        )
    }

    private fun person(p: PresentPerson, viewer: PersonViewer, alone: Boolean): PanelPerson {
        val a = p.actor
        return PanelPerson(
            key = personKey(p),
            name = a.name,
            modeText = personModeText(p),
            avatarUrl = if (a.deleted) null else a.avatarUrl?.let { host.absoluteUrl(it) },
            letter = avatarLetter(a.name),
            colour = avatarColourIndex(a.id),
            guest = a.isGuest,
            deleted = a.deleted,
            moderate = !alone && mayModerate(viewer, p),
        )
    }

    /**
     * Recents alone: the user's own play history, each song that played in a room saying which, loaded again
     * whenever another song starts; the device's own plays when the server can't be reached.
     */
    private fun aloneEarlier(r: FrameRoom, st: RoomState): Pair<List<PanelRow>, String?> {
        val key = st.current?.entryId.orEmpty()
        if (key != historyKey) {
            historyKey = key
            loadHistory(key)
        }
        val local = r.localAutoplay?.plays?.value
        if (historyOffline || api == null) {
            return (local ?: emptyList()).map { localRow(it) } to null
        }
        val rows = history ?: return emptyList<PanelRow>() to FrameViewModel.LOADING
        val c = st.current
        val out = rows.filterIndexed { i, h ->
            // The song playing now is the newest row: Now Playing shows it already.
            !(i == 0 && c != null && h.room == null && h.item.id == c.item.id)
        }.map { h ->
            val place = historyPlace(h)
            row("h:" + h.id, roomItemOf(h.item), heart = true).copy(place = place.ifEmpty { null }, placeRoute = historyRoomRoute(h))
        }
        return out to null
    }

    private fun localRow(p: LocalPlay): PanelRow = row("l:" + p.id, p.item, heart = true)

    private fun loadHistory(key: String) {
        val a = api ?: return
        historyJob?.cancel()
        historyJob = scope.launch {
            try {
                val rows = a.playHistory()
                if (historyKey != key) return@launch
                history = rows
                historyOffline = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (historyKey != key) return@launch
                historyOffline = true
            }
            host.changed()
        }
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        const val ADMIN_USERS = "admin.users" // not-ui

        const val SUGGESTIONS = "Suggestions"
        const val NOTHING_IS_PLAYING = "Nothing is playing."
        const val NO_REQUESTS = "No requests."
        const val NOTHING_FROM_PLAYLISTS = "Nothing from playlists."
        const val NOTHING_PLAYED_YET = "Nothing played yet."
        const val PINNED = "Pinned"
        const val FAILED = "Failed"
        const val MEDIA_DELETED = "Media deleted"
        const val RETRY = "Retry"
        const val RETRY_HINT = "Fetch it again"
        const val VOTE_UP = "Vote up"
        const val TAKE_BACK_VOTE = "Take back your vote"
        const val REQUEST_IT = "Request it (moves it to Requests)"
        const val REMOVE = "Remove"
        const val WITHDRAW = "Withdraw"
        const val ACCEPT = "Accept"
        const val REJECT = "Reject"
        const val SKIP = "Skip"
        const val VOTE_SKIP_HINT = "Vote to skip this song"
        const val NEXT_EPISODE = "Next episode"
        const val NEXT_EPISODE_HINT = "Queue the next episode of this show to play next"
        const val RESUME_AUTOPLAY = "Resume autoplay"
        const val NOTHING_YOU_CAN_DO = "Nothing you can do here."
        const val GUEST = "Guest"
        const val TIME_OUT = "Time out"
        const val BAN = "Ban"
        const val OPEN_ROOM_VIEW = "Open the room view"

        fun timeoutQuestion(name: String): String =
            "Time out $name for how long? For example 10m, 2h, 1d or 1h 30m. They can keep listening, nothing else."

        fun banQuestion(name: String): String =
            "Ban $name from this room? Their IP address is banned here too. They can keep listening, nothing else, until unbanned (Manage Room)."

        fun banFromServerQuestion(name: String): String = "Ban $name from the server? This disables their account."

        fun badDuration(text: String): String = "\"$text\" isn't a length between 1 second and 10 years (e.g. 10m, 2h, 1d)."

        /** A person's key in the Room tab ("user:<id>", "guest:<id>"). */
        fun personKey(p: PresentPerson): String = p.actor.kind + ":" + p.actor.id
    }
}
