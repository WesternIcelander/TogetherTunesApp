package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.NotFoundException
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomBan
import io.siggi.togethertunes.shared.api.model.RoomMember
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.frame.ManageRoomApi
import io.siggi.togethertunes.shared.frame.ManagedRoom
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

// Manage Room (the web's `roommanage.ts` with `outputspanel.ts`; ui.md "Manage Room", rooms.md): the tabs Settings
// (the room's name, link name, visibility and control, and the room settings by group with the server's greyed-out
// switches and caps; only the owner saves, moderators see them read-only; deleting the room for the owner or
// `rooms.moderateAny`), Members (roles as the viewer may give them, handing the room over, adding by username, timeouts,
// removing, leaving), Bans (users and guests, bans and timeouts, Unban) and Outputs (the stream URLs with Copy and Share,
// rotating a private room's token, the plain-HTTP URL and warning, the RTMP push with its target, key and live status,
// then the output and QR overlay settings). A member who doesn't moderate gets only Leave. UI-free: the platforms draw
// [ManageRoomState] and call the actions; questions are [ManageQuestion]s. The server enforces every rule.
//
// Not in the app (yet): the web's Card images tab (the room's own card images) and the QR overlay's preview image.

/** Manage Room's tabs. */
enum class ManageTab(val label: String) {
    SETTINGS("Settings"),
    MEMBERS("Members"),
    BANS("Bans"),
    OUTPUTS("Outputs"),
}

/** Where loading the room got to. */
enum class ManageLoad {
    LOADING,

    /** The tabs show. */
    READY,

    /** A member who doesn't moderate: only Leave ([ManageRoomState.membership]). */
    MEMBERSHIP,

    /** Neither managing nor a member ([ManageRoomViewModel.NOT_MANAGER]). */
    NOT_MANAGER,

    /** The room couldn't be loaded ([ManageRoomState.failure]). */
    FAILED,
}

/** One room setting's field. */
data class SettingField(
    val key: String,
    val label: String,
    val kind: SettingKind,
    /** The field's text (the select's value; `"true"` / `"false"` for a switch). */
    val text: String,
    /** The choices of a select (value to label). */
    val options: List<Pair<String, String>> = emptyList(),
    /** Editable: the owner, and the server doesn't turn it off. */
    val enabled: Boolean,
    /** "default: …". */
    val defaultText: String,
    /** Why the server greys it out ("Guests are disabled by the server admin"), or null. */
    val disabledReason: String? = null,
    /** The server's cap on it ("This server turns unused outputs off after at most 60 minutes."), or null. */
    val capNote: String? = null,
    val help: String? = null,
    /** The field's placeholder ("Off" for the threshold, "none" for a URL). */
    val placeholder: String? = null,
) {
    val checked: Boolean get() = text == "true"
}

/** A group of settings ("Requests and voting", …) with the notes under it (the QR overlay's). */
data class SettingGroup(val id: String, val title: String, val fields: List<SettingField>, val notes: List<String> = emptyList())

/** A settings form (the Settings tab's, or the Outputs tab's output and overlay settings). */
data class SettingsForm(
    /** Moderators see the settings without saving them ([readOnlyText]). */
    val readOnly: Boolean,
    val readOnlyText: String,
    val groups: List<SettingGroup>,
    val saveLabel: String,
    val saving: Boolean = false,
    /** "Saved.", "Nothing changed.", the coupling notice. */
    val saved: String? = null,
    val error: String? = null,
)

/** The Settings tab's room fields. */
data class RoomFields(
    val name: String,
    val slug: String,
    /** The link name as the server will read it (trimmed, lower case), for the address under the field. */
    val slugPreview: String,
    val visibility: String,
    val controlMode: String,
    val enabled: Boolean,
) {
    val visibilityChoices: List<Pair<String, String>> get() = ManageRoomViewModel.VISIBILITY_CHOICES
    val controlChoices: List<Pair<String, String>> get() = RoomListRules.CONTROL_MODE_CHOICES
    val addressText: String get() = "/rooms/$slugPreview"
}

/** One row of the Members tab. */
data class MemberRow(
    val user: Actor,
    val role: String,
    val roleText: String,
    /** When they joined. */
    val since: String,
    /** The roles the viewer may give them (value to label); empty: no role menu. */
    val roleChoices: List<Pair<String, String>> = emptyList(),
    /** Make owner (the owner, for anyone not banned). */
    val canMakeOwner: Boolean = false,
    /** Time out (members). */
    val canTimeOut: Boolean = false,
    /** "Remove" or "Lift ban"; null: neither. */
    val removeLabel: String? = null,
    /** The viewer's own row (not the owner's): Leave. */
    val canLeave: Boolean = false,
    val busy: Boolean = false,
) {
    val id: String get() = user.id
}

/** The Members tab. */
data class MembersState(
    val rows: List<MemberRow> = emptyList(),
    val loading: Boolean = false,
    val more: Boolean = false,
    val error: String? = null,
    /** The roles Add may give (value to label); empty: no Add form. */
    val addRoles: List<Pair<String, String>> = emptyList(),
    val addUsername: String = "",
    val addRole: String = RoomRole.MEMBER,
    val adding: Boolean = false,
    val addError: String? = null,
)

/** One row of the Bans tab. */
data class BanRow(
    val person: Actor,
    /** "Ban" or "Timeout until …". */
    val restriction: String,
    /** "Account", "Browser cookie" or "IP address". */
    val identifiedBy: String,
    /** A guest's last IP address: only ever sent to viewers with `ip.view`. */
    val ip: String? = null,
    /** "Their IP address is covered too." or null. */
    val coveredNote: String? = null,
    val since: String,
) {
    /** The row's key: kind and id. */
    val key: String get() = person.kind + ":" + person.id
}

/** The Bans tab. */
data class BansState(
    val rows: List<BanRow> = emptyList(),
    val loaded: Boolean = false,
    val more: Boolean = false,
    val error: String? = null,
) {
    val intro: String get() = ManageRoomViewModel.BANS_INTRO

    /** "Nobody is banned or timed out in this room." once loaded without rows. */
    val emptyText: String? get() = if (loaded && rows.isEmpty() && error == null) ManageRoomViewModel.NO_BANS else null
}

/** The RTMP push's target form (Set up RTMP push, or Change target or key). */
data class RtmpForm(
    /** Changing an existing push (else setting one up). */
    val editing: Boolean,
    val url: String = "",
    val key: String = "",
    /** Editing a push with a key: Remove the stream key. */
    val hasKey: Boolean = false,
    val removeKey: Boolean = false,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val saveLabel: String get() = if (editing) ManageRoomViewModel.SAVE else ManageRoomViewModel.START_PUSHING
    val keyPlaceholder: String get() = if (hasKey) ManageRoomViewModel.KEEP_KEY else ManageRoomViewModel.KEY_IF_NEEDED
    val note: String get() = if (editing) ManageRoomViewModel.KEY_NOTE_EDIT else ManageRoomViewModel.KEY_NOTE_NEW
}

/** The RTMP block's own parts. */
data class RtmpPart(
    /** The push's status line (an existing push). */
    val status: String? = null,
    /** Its last message. */
    val detail: String? = null,
    /** The push runs (for the status colour). */
    val active: Boolean = false,
    /** The ingest URL (the owner only). */
    val target: String? = null,
    /** The stream key (the owner only; a capability: never logged). */
    val key: String? = null,
    /** "No stream key." (the owner, a push without a key). */
    val noKey: Boolean = false,
    /** The viewer URL (the room setting). */
    val viewerUrl: String? = null,
    /** No viewer URL saved: the hint to save one. */
    val noViewerUrl: Boolean = false,
    /** Set up RTMP push (the owner, no push yet). */
    val canSetUp: Boolean = false,
    /** Change target or key (the owner). */
    val canChange: Boolean = false,
    val form: RtmpForm? = null,
)

/** One output kind's block in the Outputs tab. */
data class OutputBlock(
    val kind: String,
    val title: String,
    /** "On", "Off", the auto turn-off's line, "Disabled by the server admin", … (not for an existing RTMP push). */
    val stateLine: String? = null,
    val description: String? = null,
    /** The stream URL (`.ts`, HLS, MP3; a capability in private rooms). */
    val url: String? = null,
    /** The same URL over plain HTTP, for players that can't use HTTPS. */
    val insecureUrl: String? = null,
    /** The token URL was used over plain HTTP. */
    val cleartextWarning: String? = null,
    /** Turn on for a kind the room doesn't have yet (the owner). */
    val canCreate: Boolean = false,
    val canTurnOn: Boolean = false,
    val canTurnOff: Boolean = false,
    val canRemove: Boolean = false,
    /** Rotate URL (a private room's token URL; the owner). */
    val canRotate: Boolean = false,
    val rtmp: RtmpPart? = null,
)

/** The Outputs tab. */
data class OutputsState(
    val loading: Boolean = false,
    val error: String? = null,
    /** "Only the room's owner changes the outputs." for moderators. */
    val ownerOnly: Boolean = false,
    /** Null until loaded. */
    val blocks: List<OutputBlock>? = null,
    val notes: List<String> = emptyList(),
    /** The copy field that was copied last ([ManageRoomViewModel.copied]), for its "Copied.". */
    val copiedField: String? = null,
) {
    val intro: String get() = ManageRoomViewModel.OUTPUTS_INTRO
}

/** What a question is about. */
enum class ManageQuestionKind { BAN_MEMBER, HAND_OVER, TIME_OUT, LEAVE, REMOVE_OUTPUT, ROTATE, DELETE_ROOM }

/** A question waiting for the user ([ManageRoomViewModel.answer]); [input] for the time out's minutes. */
data class ManageQuestion(
    val kind: ManageQuestionKind,
    val text: String,
    val okLabel: String,
    val danger: Boolean = true,
    val input: String? = null,
    val inputError: String? = null,
) {
    val cancelLabel: String get() = ManageRoomViewModel.CANCEL
}

/** A member who doesn't moderate: the text and Leave the room. */
data class MembershipState(val text: String, val leaveLabel: String, val error: String? = null, val busy: Boolean = false)

/** What Manage Room shows. */
data class ManageRoomState(
    val load: ManageLoad = ManageLoad.LOADING,
    /** The room's name once loaded, else "Manage Room". */
    val title: String = ManageRoomViewModel.MANAGE_ROOM,
    /** "You own this room", "You moderate this room (settings are the owner's)", "You are a member". */
    val roleLine: String? = null,
    /** Back to the room. */
    val roomRoute: Route? = null,
    val failure: String? = null,
    val membership: MembershipState? = null,
    val tab: ManageTab = ManageTab.SETTINGS,
    val room: RoomFields? = null,
    val settings: SettingsForm? = null,
    /** Delete room (the owner or `rooms.moderateAny`). */
    val canDelete: Boolean = false,
    val deleting: Boolean = false,
    val deleteError: String? = null,
    val members: MembersState = MembersState(),
    val bans: BansState = BansState(),
    val outputs: OutputsState = OutputsState(),
    val outputSettings: SettingsForm? = null,
    val question: ManageQuestion? = null,
) {
    val tabs: List<ManageTab> get() = ManageTab.entries
    val backLabel: String get() = ManageRoomViewModel.BACK_TO_ROOM
}

/** What Manage Room needs from the frame. */
interface ManageRoomHost {
    /** The signed-in user's id. */
    val myUserId: String

    fun navigate(route: Route)

    /** Shows [route] in place of the screen shown (its back history keeps no deleted room's screen). */
    fun replace(route: Route) = navigate(route)

    /** A room was changed, deleted or left: the room list loads again. */
    fun roomsChanged()

    /** The room state's outputs while room [roomId] is open here (the freshest push status), else null. */
    fun liveOutputs(roomId: String): List<OutputView>? = null
}

/**
 * Manage Room for the room [ref] (slug or id): [state], [start] (loads the room, then the shown tab), the actions.
 * Runs on [scope] (the main thread); [close] stops it. [tickMs]: how often the Outputs tab follows the live push status
 * (0: never by itself; tests call [tick]). [wallNowMs]: the wall clock (the push's next try).
 */
@OptIn(ExperimentalTime::class)
class ManageRoomViewModel(
    val ref: String,
    private val api: ManageRoomApi,
    private val scope: CoroutineScope,
    private val host: ManageRoomHost,
    private val tickMs: Long = LIVE_TICK_MS,
    private val wallNowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private var managed: ManagedRoom? = null
    private var switches: ServerSwitches? = null
    private var load = ManageLoad.LOADING
    private var failure: String? = null
    private var tab = ManageTab.SETTINGS
    private val loadedTabs = HashSet<ManageTab>()

    /** The settings forms' values by dotted name (text; "true" / "false" for switches). */
    private val values = HashMap<String, String>()
    private var name = ""
    private var slug = ""
    private var visibility = ""
    private var controlMode = ""
    private var settingsStatus = FormStatus()
    private var outputSettingsStatus = FormStatus()
    private var deleting = false
    private var deleteError: String? = null

    private var members = MembersState()
    private var memberCursor: String? = null
    private var bans = BansState()
    private var banList: List<RoomBan> = emptyList()
    private var banCursor: String? = null

    private var rows: List<OutputRow>? = null
    private var outputsLoading = false
    private var outputsError: String? = null
    private var outputsKey: String? = null
    private var rtmpForm: RtmpForm? = null
    private var copiedField: String? = null

    private var membership: MembershipState? = null
    private var question: ManageQuestion? = null
    private var pending: (suspend (String?) -> Unit)? = null

    private var started = false
    private var closed = false
    private var tickJob: Job? = null
    private val jobs = ArrayList<Job>()

    private val mutableState = MutableStateFlow(ManageRoomState())
    val state: StateFlow<ManageRoomState> = mutableState.asStateFlow()

    private data class FormStatus(val saving: Boolean = false, val saved: String? = null, val error: String? = null)

    /** Whether [routeRef] names this room (the ref it was opened with, its id or its link name). */
    fun matches(routeRef: String): Boolean {
        if (routeRef == ref) return true
        val r = managed?.room ?: return false
        return routeRef == r.id || routeRef == r.slug
    }

    fun start() {
        if (started) return
        started = true
        launch { loadRoom() }
        if (tickMs > 0) {
            tickJob = scope.launch {
                while (isActive) {
                    delay(tickMs)
                    tick()
                }
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        tickJob?.cancel()
        for (j in jobs) j.cancel()
        jobs.clear()
    }

    // ---- Loading ----

    /** Loads the room again (Try again; after handing it over). */
    fun reload() {
        load = ManageLoad.LOADING
        loadedTabs.clear()
        redraw()
        launch { loadRoom() }
    }

    private suspend fun loadRoom() {
        val m = try {
            api.room(ref)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            load = ManageLoad.FAILED
            failure = if (e is NotFoundException) NO_ROOM else message(e)
            redraw()
            return
        }
        managed = m
        failure = null
        val you = m.room.you
        if (!you.canModerate) {
            load = if (you.role == RoomRole.MEMBER) ManageLoad.MEMBERSHIP else ManageLoad.NOT_MANAGER
            membership = if (load == ManageLoad.MEMBERSHIP) {
                MembershipState(YOU_ARE_A_MEMBER_TEXT, LEAVE_THE_ROOM)
            } else null
            redraw()
            return
        }
        switches = try {
            api.serverSwitches(m.room.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Without them nothing is greyed out; the settings still save, and the server ANDs them where used.
            null
        }
        resetRoomFields()
        resetValues(outputs = false)
        resetValues(outputs = true)
        members = MembersState(addRoles = roleChoices(RoomSettingsRules.assignableRoles(you.role)))
        bans = BansState()
        banList = emptyList()
        rows = null
        rtmpForm = null
        load = ManageLoad.READY
        redraw()
        showTab()
    }

    private fun resetRoomFields() {
        val r = managed?.room ?: return
        name = r.name
        slug = r.slug
        visibility = r.visibility
        controlMode = r.controlMode
    }

    private fun resetValues(outputs: Boolean) {
        val settings = managed?.settings
        val groups = RoomSettingsRules.groupsOfTab(outputs).map { it.first }
        for (d in RoomSettingsRules.SETTINGS) {
            if (d.group in groups) values[d.key] = RoomSettingsRules.inputText(d, RoomSettingsRules.getPath(settings, d.key))
        }
    }

    // ---- Tabs ----

    fun selectTab(t: ManageTab) {
        if (tab == t) return
        tab = t
        redraw()
        showTab()
    }

    private fun showTab() {
        if (load != ManageLoad.READY || !loadedTabs.add(tab)) return
        when (tab) {
            ManageTab.SETTINGS -> Unit
            ManageTab.MEMBERS -> launch { loadMembers(reset = true) }
            ManageTab.BANS -> launch { loadBans(reset = true) }
            ManageTab.OUTPUTS -> launch { loadOutputs() }
        }
    }

    // ---- Settings ----

    private val owner: Boolean get() = managed?.room?.you?.role == RoomRole.OWNER

    fun setName(text: String) = editRoom { name = text.take(RoomListRules.NAME_MAX_LENGTH) }

    fun setSlug(text: String) = editRoom { slug = text.take(RoomListRules.SLUG_MAX) }

    fun setVisibility(v: String) = editRoom { visibility = v }

    fun setControlMode(m: String) = editRoom { controlMode = m }

    private inline fun editRoom(change: () -> Unit) {
        if (!owner) return
        change()
        redraw()
    }

    /** A field's new text (not switches). */
    fun setValue(key: String, text: String) {
        val d = RoomSettingsRules.def(key) ?: return
        if (!fieldEnabled(d)) return
        values[key] = if (d.kind == SettingKind.TEXT && d.max != null) text.take(d.max.toInt()) else text
        redraw()
    }

    /** A switch turned on or off; uploads and library requests stay coupled (with the notice). */
    fun setChecked(key: String, on: Boolean) {
        val d = RoomSettingsRules.def(key) ?: return
        if (d.kind != SettingKind.BOOL || !fieldEnabled(d)) return
        values[key] = RoomSettingsRules.parseBool(on)
        val change = RoomSettingsRules.coupledChange(key, on, { k -> values[k]?.let { it == "true" } })
        if (change != null) {
            val other = RoomSettingsRules.def(change.key)
            if (other != null && fieldEnabled(other)) {
                values[change.key] = RoomSettingsRules.parseBool(change.value)
                val outputs = d.group in RoomSettingsRules.OUTPUT_TAB_GROUPS
                if (outputs) outputSettingsStatus = outputSettingsStatus.copy(saved = change.notice)
                else settingsStatus = settingsStatus.copy(saved = change.notice)
            }
        }
        redraw()
    }

    private fun fieldEnabled(d: SettingDef): Boolean = owner && RoomSettingsRules.serverDisabledReason(d.key, switches) == null

    /** Save settings: the room fields and the Settings tab's settings that changed. */
    fun saveSettings() {
        val r = managed?.room ?: return
        if (!owner || settingsStatus.saving) return
        val body = try {
            buildJsonObject {
                val n = name.trim()
                val s = RoomListRules.normalizeSlug(slug)
                if (n != r.name) put("name", n)
                if (s != r.slug) put("slug", s)
                if (visibility != r.visibility) put("visibility", visibility)
                if (controlMode != r.controlMode) put("controlMode", controlMode)
                settingsPatch(outputs = false)?.let { put("settings", it) }
            }
        } catch (e: SettingInputException) {
            settingsStatus = FormStatus(error = e.message)
            redraw()
            return
        }
        save(body, outputs = false)
    }

    /** Save output settings: the Outputs tab's output and overlay settings that changed. */
    fun saveOutputSettings() {
        if (managed == null || !owner || outputSettingsStatus.saving) return
        val patch = try {
            settingsPatch(outputs = true)
        } catch (e: SettingInputException) {
            outputSettingsStatus = FormStatus(error = e.message)
            redraw()
            return
        }
        save(if (patch == null) JsonObject(emptyMap()) else buildJsonObject { put("settings", patch) }, outputs = true)
    }

    private fun settingsPatch(outputs: Boolean): JsonObject? {
        val groups = RoomSettingsRules.groupsOfTab(outputs).map { it.first }
        val changed = HashMap<String, JsonElement>()
        for (d in RoomSettingsRules.SETTINGS) {
            // A greyed-out setting is left as it is (its stored value still counts once the server allows it).
            if (d.group !in groups || !fieldEnabled(d)) continue
            changed[d.key] = RoomSettingsRules.parseInput(d, values[d.key] ?: continue)
        }
        return RoomSettingsRules.buildPatch(managed?.settings, changed)
    }

    private fun setStatus(outputs: Boolean, status: FormStatus) {
        if (outputs) outputSettingsStatus = status else settingsStatus = status
    }

    private fun save(body: JsonObject, outputs: Boolean) {
        val r = managed?.room ?: return
        if (body.isEmpty()) {
            setStatus(outputs, FormStatus(saved = NOTHING_CHANGED))
            redraw()
            return
        }
        setStatus(outputs, FormStatus(saving = true))
        redraw()
        launch {
            try {
                val updated = api.update(r.id, body)
                val notice = RoomSettingsRules.adjustedNotice(updated.room.adjusted, { k ->
                    (RoomSettingsRules.getPath(updated.settings, k) as? JsonPrimitive)?.booleanOrNull
                })
                managed = updated
                if (!outputs) resetRoomFields()
                resetValues(outputs)
                setStatus(outputs, FormStatus(saved = if (notice == null) SAVED else "$SAVED $notice"))
                host.roomsChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                setStatus(outputs, FormStatus(error = message(e)))
            }
            redraw()
        }
    }

    /** Delete room: asks first. */
    fun deleteRoom() {
        val r = managed?.room ?: return
        if (!r.you.canDelete || deleting) return
        ask(ManageQuestion(ManageQuestionKind.DELETE_ROOM, "Delete the room \"" + r.name + "\"? Its queue, members and history are deleted too.", DELETE)) {
            deleting = true
            deleteError = null
            redraw()
            try {
                api.delete(r.id)
                host.roomsChanged()
                // The deleted room's Manage Room goes from the history, as a redirect would (Back doesn't show it).
                host.replace(Route.Songs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                deleteError = message(e)
            }
            deleting = false
        }
    }

    // ---- Members ----

    /** Load more members. */
    fun moreMembers() {
        if (members.loading || memberCursor == null) return
        launch { loadMembers(reset = false) }
    }

    private suspend fun loadMembers(reset: Boolean) {
        val r = managed?.room ?: return
        if (reset) memberCursor = null
        members = members.copy(loading = true, rows = if (reset) emptyList() else members.rows)
        redraw()
        try {
            val page = api.members(r.id, memberCursor)
            memberCursor = page.nextCursor
            members = members.copy(rows = members.rows + page.items.map(::memberRow), more = page.nextCursor != null, error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            members = members.copy(error = message(e))
        }
        members = members.copy(loading = false)
        redraw()
    }

    private fun memberRow(m: RoomMember): MemberRow {
        val r = managed!!.room
        val myId = host.myUserId
        val manageable = RoomSettingsRules.canManageMember(r.you.role, myId, m.user.id, m.role)
        return MemberRow(
            user = m.user,
            role = m.role,
            roleText = RoomSettingsRules.roleText(m.role),
            since = dateTimeText(m.joinedAt),
            roleChoices = if (manageable) roleChoices(RoomSettingsRules.assignableRoles(r.you.role)) else emptyList(),
            canMakeOwner = manageable && owner && m.role != RoomRole.BANNED,
            canTimeOut = manageable && m.role == RoomRole.MEMBER,
            removeLabel = if (manageable) (if (m.role == RoomRole.BANNED) LIFT_BAN else REMOVE) else null,
            canLeave = !manageable && m.user.id == myId && m.role != RoomRole.OWNER,
        )
    }

    private fun roleChoices(roles: List<String>): List<Pair<String, String>> = roles.map { it to RoomSettingsRules.roleText(it) }

    private fun memberById(userId: String): MemberRow? = members.rows.firstOrNull { it.id == userId }

    private fun replaceMember(userId: String, row: MemberRow?) {
        members = members.copy(rows = if (row == null) members.rows.filter { it.id != userId } else members.rows.map { if (it.id == userId) row else it })
    }

    private fun setBusy(userId: String, busy: Boolean) {
        memberById(userId)?.let { replaceMember(userId, it.copy(busy = busy)) }
    }

    /** A member's role menu: banning asks first. */
    fun setMemberRole(userId: String, role: String) {
        val m = memberById(userId) ?: return
        if (role == m.role || m.roleChoices.none { it.first == role }) return
        val change: suspend (String?) -> Unit = { _ -> changeRole(userId, role) }
        if (role == RoomRole.BANNED) {
            ask(ManageQuestion(ManageQuestionKind.BAN_MEMBER, "Ban " + m.user.name + " from this room?", BAN), change)
        } else {
            launch { change(null) }
        }
    }

    private suspend fun changeRole(userId: String, role: String) {
        val r = managed?.room ?: return
        setBusy(userId, true)
        members = members.copy(error = null)
        redraw()
        try {
            val updated = api.setRole(r.id, userId, role)
            replaceMember(userId, memberRow(updated))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            members = members.copy(error = message(e))
            setBusy(userId, false)
        }
        redraw()
    }

    /** Make owner: hands the room over (asks first), then loads the room again (the viewer is a moderator then). */
    fun makeOwner(userId: String) {
        val m = memberById(userId) ?: return
        if (!m.canMakeOwner) return
        ask(ManageQuestion(ManageQuestionKind.HAND_OVER, "Hand this room over to " + m.user.name + "? You become a moderator and can't undo this yourself.", HAND_OVER)) {
            val r = managed?.room ?: return@ask
            try {
                api.setRole(r.id, userId, RoomRole.OWNER)
                host.roomsChanged()
                loadedTabs.clear()
                load = ManageLoad.LOADING
                redraw()
                loadRoom()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                members = members.copy(error = message(e))
            }
        }
    }

    /** Time out: asks for the minutes. */
    fun timeOut(userId: String) {
        val m = memberById(userId) ?: return
        if (!m.canTimeOut) return
        ask(ManageQuestion(ManageQuestionKind.TIME_OUT, "Time out " + m.user.name + " for how many minutes? They can listen, nothing else.", TIME_OUT, danger = false, input = "10")) { text ->
            val r = managed?.room ?: return@ask
            val minutes = text?.trim()?.toDoubleOrNull() ?: return@ask
            try {
                api.timeOut(r.id, userId, (minutes * 60000).roundToLong())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                members = members.copy(error = message(e))
            }
        }
    }

    /** Remove (or Lift ban): at once, as on the web. */
    fun removeMember(userId: String) {
        val r = managed?.room ?: return
        if (memberById(userId)?.removeLabel == null) return
        setBusy(userId, true)
        redraw()
        launch {
            try {
                api.removeMember(r.id, userId)
                replaceMember(userId, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                members = members.copy(error = message(e))
                setBusy(userId, false)
            }
            redraw()
        }
    }

    /** Leave (the viewer's own row in Members): asks first, then shows the room. */
    fun leaveRole() {
        val r = managed?.room ?: return
        if (memberById(host.myUserId)?.canLeave != true) return
        ask(ManageQuestion(ManageQuestionKind.LEAVE, "Leave this room? You lose your role in it.", LEAVE)) {
            try {
                api.removeMember(r.id, host.myUserId)
                host.roomsChanged()
                host.navigate(Route.Room(r.slug))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                members = members.copy(error = message(e))
            }
        }
    }

    /** Leave the room (a member who doesn't moderate): asks first. */
    fun leaveMembership() {
        val r = managed?.room ?: return
        val ms = membership ?: return
        if (ms.busy) return
        val isPrivate = r.visibility == "private"
        val text = "Leave " + r.name + "? You lose your membership" +
            (if (isPrivate) " and can't open it again unless you are invited back." else ".")
        ask(ManageQuestion(ManageQuestionKind.LEAVE, text, LEAVE)) {
            membership = membership?.copy(busy = true, error = null)
            redraw()
            try {
                api.removeMember(r.id, host.myUserId)
                host.roomsChanged()
                host.navigate(if (isPrivate) Route.Rooms else Route.Room(r.slug))
                membership = membership?.copy(busy = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                membership = membership?.copy(busy = false, error = message(e))
            }
        }
    }

    fun setAddUsername(text: String) {
        members = members.copy(addUsername = text, addError = null)
        redraw()
    }

    fun setAddRole(role: String) {
        if (members.addRoles.none { it.first == role }) return
        members = members.copy(addRole = role)
        redraw()
    }

    /** Add: the user with that username gets the role; the list loads again. */
    fun addMember() {
        val r = managed?.room ?: return
        val username = members.addUsername.trim()
        if (username.isEmpty() || members.adding || members.addRoles.isEmpty()) return
        val role = members.addRole
        members = members.copy(adding = true, addError = null)
        redraw()
        launch {
            try {
                api.addMember(r.id, username, role)
                members = members.copy(adding = false, addUsername = "", addRole = RoomRole.MEMBER)
                loadMembers(reset = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = if (e is ApiException && e.code == "user_not_found") "No user called $username." else message(e)
                members = members.copy(adding = false, addError = text)
            }
            redraw()
        }
    }

    // ---- Bans ----

    fun moreBans() {
        if (banCursor == null) return
        launch { loadBans(reset = false) }
    }

    private suspend fun loadBans(reset: Boolean) {
        val r = managed?.room ?: return
        if (reset) {
            banCursor = null
            banList = emptyList()
        }
        try {
            val page = api.bans(r.id, banCursor)
            banCursor = page.nextCursor
            banList = banList + page.items
            bans = bans.copy(loaded = true, more = page.nextCursor != null, error = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            bans = bans.copy(error = message(e))
        }
        redraw()
    }

    /** Unban: lifts the ban or timeout (the account and the address together). */
    fun unban(key: String) {
        val r = managed?.room ?: return
        val b = banList.firstOrNull { banKey(it) == key } ?: return
        launch {
            try {
                api.unban(r.id, b.person)
                banList = banList.filter { banKey(it) != key }
                bans = bans.copy(error = null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                bans = bans.copy(error = message(e))
            }
            redraw()
        }
    }

    private fun banKey(b: RoomBan): String = b.person.kind + ":" + b.person.id

    private fun banRow(b: RoomBan): BanRow = BanRow(
        person = b.person,
        restriction = if (b.kind == "timeout") (b.until?.let { "Timeout until " + dateTimeText(it) } ?: "Timeout") else "Ban",
        identifiedBy = when (b.identifiedBy) {
            null -> "Account"
            "ip" -> "IP address"
            else -> "Browser cookie"
        },
        ip = b.ip,
        coveredNote = if (b.addressCovered) COVERED else null,
        since = dateTimeText(b.at),
    )

    // ---- Outputs ----

    private fun liveOutputs(): List<OutputView>? = managed?.room?.id?.let { host.liveOutputs(it) }

    private fun outputsKeyNow(): String? {
        val live = liveOutputs() ?: return null
        val r = managed?.room ?: return null
        return activeKey(live) + "|" + urlKey(r.slug, r.visibility)
    }

    private suspend fun loadOutputs() {
        val r = managed?.room ?: return
        outputsLoading = true
        redraw()
        val key = outputsKeyNow()
        try {
            val list = api.outputs(r.id)
            val sw = try {
                api.serverSwitches(r.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                switches
            }
            rows = list
            switches = sw
            outputsError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outputsError = message(e)
        }
        outputsKey = key
        outputsLoading = false
        redraw()
    }

    /**
     * Follows the room playing here: the push status redrawn, and the outputs loaded again when another moderator or
     * the server turned one on or off (or the room's link name or visibility changed).
     */
    fun tick() {
        if (closed || load != ManageLoad.READY || tab != ManageTab.OUTPUTS || rows == null || outputsLoading) return
        val key = outputsKeyNow()
        if (key != null && key != outputsKey) launch { loadOutputs() } else redraw()
    }

    private fun row(kind: String): OutputRow? = rows?.firstOrNull { it.kind == kind }

    private suspend fun act(block: suspend (roomId: String) -> Unit) {
        val r = managed?.room ?: return
        try {
            block(r.id)
            rtmpForm = null
            loadOutputs()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outputsError = message(e)
            redraw()
        }
    }

    /** Turn on: a new output of [kind], or the existing one switched on. */
    fun turnOnOutput(kind: String) {
        if (!owner) return
        val row = row(kind)
        launch {
            act { id ->
                if (row == null) api.createOutput(id, buildJsonObject { put("kind", kind) })
                else api.updateOutput(id, row.id, buildJsonObject { put("enabled", true) })
            }
        }
    }

    fun turnOffOutput(kind: String) {
        val row = row(kind) ?: return
        if (!owner) return
        launch { act { id -> api.updateOutput(id, row.id, buildJsonObject { put("enabled", false) }) } }
    }

    /** Remove: asks first. */
    fun removeOutput(kind: String) {
        val row = row(kind) ?: return
        if (!owner) return
        val text = "Remove the " + outputLabel(kind) + " output?" +
            (if (kind == "rtmp") " Its target and stream key are deleted." else " Its URL stops working for good.")
        ask(ManageQuestion(ManageQuestionKind.REMOVE_OUTPUT, text, REMOVE)) { act { id -> api.deleteOutput(id, row.id) } }
    }

    /** Rotate URL: asks first. */
    fun rotateOutput(kind: String) {
        val row = row(kind) ?: return
        if (!owner || !canRotate(row)) return
        ask(ManageQuestion(ManageQuestionKind.ROTATE, ROTATE_QUESTION, MAKE_NEW_URL)) { act { id -> api.rotateOutput(id, row.id) } }
    }

    /** Set up RTMP push, or Change target or key. */
    fun openRtmpForm() {
        if (!owner) return
        val row = row("rtmp")
        rtmpForm = RtmpForm(editing = row != null, url = row?.rtmpUrl.orEmpty(), hasKey = row?.hasRtmpKey == true)
        redraw()
    }

    fun closeRtmpForm() {
        rtmpForm = null
        redraw()
    }

    fun setRtmpUrl(text: String) = editRtmp { it.copy(url = text.take(2048), error = null) }

    fun setRtmpKey(text: String) = editRtmp { it.copy(key = text.take(512), error = null) }

    fun setRtmpRemoveKey(on: Boolean) = editRtmp { it.copy(removeKey = on) }

    private inline fun editRtmp(change: (RtmpForm) -> RtmpForm) {
        val f = rtmpForm ?: return
        rtmpForm = change(f)
        redraw()
    }

    /** Start pushing / Save: the ingest URL (checked first) and the key (blank keeps it when editing). */
    fun saveRtmp() {
        val f = rtmpForm ?: return
        val r = managed?.room ?: return
        if (f.saving) return
        val target = f.url.trim()
        if (!validRtmpUrl(target)) {
            rtmpForm = f.copy(error = RTMP_URL_PROBLEM)
            redraw()
            return
        }
        val row = row("rtmp")
        val body = buildJsonObject {
            if (row == null) put("kind", "rtmp")
            put("rtmpUrl", target)
            if (f.key.isNotEmpty()) put("rtmpKey", f.key)
            else if (row != null && f.removeKey) put("rtmpKey", JsonNull)
        }
        rtmpForm = f.copy(saving = true, error = null)
        redraw()
        launch {
            try {
                if (row == null) api.createOutput(r.id, body) else api.updateOutput(r.id, row.id, body)
                rtmpForm = null
                loadOutputs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                rtmpForm = rtmpForm?.copy(saving = false, error = message(e))
                redraw()
            }
        }
    }

    /** A copy field ([field], e.g. `ts.url`) was copied: its "Copied." shows. */
    fun copied(field: String) {
        copiedField = field
        redraw()
    }

    private fun blocks(): List<OutputBlock>? {
        val rs = rows ?: return null
        val live = liveOutputs()
        return OUTPUT_KINDS.map { kind ->
            val row = rs.firstOrNull { it.kind == kind }
            val serverOn = switches?.outputs?.enabled(kind) ?: true
            if (kind == "rtmp") rtmpBlock(row, rs, serverOn, live?.firstOrNull { it.kind == "rtmp" }) else urlBlock(kind, row, rs, serverOn)
        }
    }

    private fun urlBlock(kind: String, row: OutputRow?, rs: List<OutputRow>, serverOn: Boolean): OutputBlock {
        val title = outputLabel(kind)
        val description = OUTPUT_DESCRIPTIONS[kind]
        if (row == null) {
            return OutputBlock(
                kind, title,
                stateLine = if (serverOn) OFF else DISABLED_BY_SERVER,
                description = description,
                canCreate = owner && canCreateOutput(kind, rs, serverOn),
            )
        }
        return OutputBlock(
            kind, title,
            stateLine = stateLine(row),
            description = description,
            url = row.url,
            insecureUrl = row.insecureUrl,
            cleartextWarning = cleartextWarning(row),
            canTurnOn = owner && !row.enabled && row.serverEnabled,
            canTurnOff = owner && row.enabled,
            canRemove = owner,
            canRotate = owner && canRotate(row),
        )
    }

    private fun stateLine(row: OutputRow): String = when {
        row.active -> ON
        row.serverEnabled -> autoOffLine(row) ?: OFF
        else -> OFF_BY_SERVER
    }

    private fun rtmpBlock(row: OutputRow?, rs: List<OutputRow>, serverOn: Boolean, live: OutputView?): OutputBlock {
        val title = outputLabel("rtmp")
        val form = rtmpForm
        if (row == null) {
            val canSetUp = owner && canCreateOutput("rtmp", rs, serverOn)
            return OutputBlock(
                "rtmp", title,
                stateLine = if (serverOn) RTMP_OFF else DISABLED_BY_SERVER,
                rtmp = RtmpPart(canSetUp = canSetUp && form == null, form = form?.takeIf { canSetUp && !it.editing }),
            )
        }
        val playback = (RoomSettingsRules.getPath(managed?.settings, "outputs.rtmp.playbackUrl") as? JsonPrimitive)
            ?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }
        val ownerTarget = owner && row.rtmpUrl != null
        return OutputBlock(
            "rtmp", title,
            canTurnOn = owner && !row.enabled && row.serverEnabled,
            canTurnOff = owner && row.enabled,
            canRemove = owner,
            rtmp = RtmpPart(
                status = pushLine(live, row, wallNowMs()),
                detail = pushDetail(live, row)?.ifEmpty { null },
                active = row.active,
                target = if (ownerTarget) row.rtmpUrl else null,
                key = if (ownerTarget) row.rtmpKey else null,
                noKey = ownerTarget && row.rtmpKey == null,
                viewerUrl = playback,
                noViewerUrl = playback == null,
                canChange = owner && form?.editing != true,
                form = form?.takeIf { owner && it.editing },
            ),
        )
    }

    // ---- Questions ----

    private fun ask(q: ManageQuestion, then: suspend (String?) -> Unit) {
        question = q
        pending = then
        redraw()
    }

    /**
     * The question's field (the time out's minutes). Only a changed text clears the problem shown under it (the web's
     * `input` event): a text field may hand back the same text again, e.g. as OK takes the focus.
     */
    fun setQuestionInput(text: String) {
        val q = question ?: return
        if (q.input == null || q.input == text) return
        question = q.copy(input = text, inputError = null)
        redraw()
    }

    /** Answers the open question: [ok] runs its action (the time out checks its minutes first). */
    fun answer(ok: Boolean) {
        val q = question ?: return
        val then = pending
        if (ok && q.kind == ManageQuestionKind.TIME_OUT) {
            val minutes = q.input?.trim()?.toDoubleOrNull()
            if (minutes == null || !(minutes > 0)) {
                question = q.copy(inputError = MINUTES_PROBLEM)
                redraw()
                return
            }
        }
        question = null
        pending = null
        redraw()
        if (ok && then != null) {
            launch {
                then(q.input)
                redraw()
            }
        }
    }

    // ---- State ----

    private fun launch(block: suspend CoroutineScope.() -> Unit) {
        if (closed) return
        val job = scope.launch(block = block)
        jobs += job
        job.invokeOnCompletion { jobs.remove(job) }
    }

    private fun message(e: Exception): String = (e as? ApiException)?.message?.ifEmpty { null } ?: e.message ?: FrameViewModel.ERROR

    private fun redraw() {
        mutableState.value = build()
    }

    private fun build(): ManageRoomState {
        val m = managed
        val r = m?.room
        val you = r?.you
        val roleLine = when {
            you == null -> null
            you.role == RoomRole.OWNER -> "You own this room"
            you.canModerate -> "You moderate this room (settings are the owner's)"
            you.role == RoomRole.MEMBER -> "You are a member"
            else -> null
        }
        val base = ManageRoomState(
            load = load,
            title = r?.name ?: MANAGE_ROOM,
            roleLine = roleLine,
            roomRoute = r?.let { Route.Room(it.slug) },
            failure = if (load == ManageLoad.FAILED) failure else null,
            membership = if (load == ManageLoad.MEMBERSHIP) membership else null,
            tab = tab,
            question = question,
        )
        if (load != ManageLoad.READY || r == null) return base
        val readOnly = !owner
        return base.copy(
            room = RoomFields(name, slug, RoomListRules.normalizeSlug(slug), visibility, controlMode, enabled = !readOnly),
            settings = form(outputs = false, readOnly, settingsStatus),
            canDelete = r.you.canDelete,
            deleting = deleting,
            deleteError = deleteError,
            members = members,
            bans = bans.copy(rows = banList.map(::banRow)),
            outputs = OutputsState(
                loading = outputsLoading,
                error = outputsError,
                ownerOnly = rows != null && readOnly,
                blocks = blocks(),
                notes = rows?.let(::outputNotes).orEmpty(),
                copiedField = copiedField,
            ),
            outputSettings = form(outputs = true, readOnly, outputSettingsStatus),
        )
    }

    private fun form(outputs: Boolean, readOnly: Boolean, status: FormStatus): SettingsForm {
        val settings = managed?.settings
        val groups = RoomSettingsRules.groupsOfTab(outputs).map { (id, title) ->
            val fields = RoomSettingsRules.SETTINGS.filter { it.group == id }.map { d ->
                val reason = RoomSettingsRules.serverDisabledReason(d.key, switches)
                SettingField(
                    key = d.key,
                    label = d.label,
                    kind = d.kind,
                    text = values[d.key] ?: RoomSettingsRules.inputText(d, RoomSettingsRules.getPath(settings, d.key)),
                    options = d.options,
                    enabled = !readOnly && reason == null,
                    defaultText = "default: " + RoomSettingsRules.describeDefault(d),
                    disabledReason = reason,
                    capNote = if (reason == null) RoomSettingsRules.serverCapNote(d.key, RoomSettingsRules.getPath(settings, d.key), switches, settings) else null,
                    help = d.help,
                    placeholder = when (d.kind) {
                        SettingKind.THRESHOLD -> OFF
                        SettingKind.TEXT -> "none"
                        else -> null
                    },
                )
            }
            SettingGroup(id, title, fields, if (id == "overlay") RoomSettingsRules.overlayNotes(switches) else emptyList())
        }
        return SettingsForm(
            readOnly = readOnly,
            readOnlyText = if (outputs) OUTPUT_SETTINGS_READ_ONLY else SETTINGS_READ_ONLY,
            groups = groups,
            saveLabel = if (outputs) SAVE_OUTPUT_SETTINGS else SAVE_SETTINGS,
            saving = status.saving,
            saved = status.saved,
            error = status.error,
        )
    }

    companion object {
        /** How often the Outputs tab follows the room playing here (the web's 2 s). */
        const val LIVE_TICK_MS = 2000L

        const val MANAGE_ROOM = "Manage Room"
        const val BACK_TO_ROOM = "Back to the room"
        const val NO_ROOM = "There is no room at this link."
        const val NOT_MANAGER = "Only the room's owner and moderators manage it."
        const val TRY_AGAIN = "Try again"
        const val LOADING = "Loading…"
        const val YOU_ARE_A_MEMBER_TEXT = "You are a member of this room. Its owner and moderators manage it."
        const val LEAVE_THE_ROOM = "Leave the room"

        const val ROOM = "Room"
        const val NAME = "Name"
        const val LINK_NAME = "Link name"
        const val VISIBILITY = "Visibility"
        const val CONTROL = "Control"
        const val SETTINGS_READ_ONLY = "Only the room's owner changes its settings."
        const val OUTPUT_SETTINGS_READ_ONLY = "Only the room's owner changes these settings."
        const val SAVE_SETTINGS = "Save settings"
        const val SAVE_OUTPUT_SETTINGS = "Save output settings"
        const val SAVED = "Saved."
        const val NOTHING_CHANGED = "Nothing changed."
        const val DELETE_THE_ROOM = "Delete the room"
        const val DELETE_TEXT = "Deletes the room, its queue, members and history. This can't be undone."
        const val DELETE_ROOM = "Delete room"
        const val DELETE = "Delete"

        /** Manage Room's visibility choices (the web's select there). */
        val VISIBILITY_CHOICES: List<Pair<String, String>> = listOf(
            "public" to "Public (listed)",
            "unlisted" to "Unlisted (anyone with the link)",
            "private" to "Private (invited users only, no guests)",
        )

        const val USER = "User"
        const val ROLE = "Role"
        const val SINCE = "Since"
        const val USERNAME = "Username"
        const val ADD = "Add"
        const val LOAD_MORE = "Load more"
        const val MAKE_OWNER = "Make owner"
        const val TIME_OUT = "Time out"
        const val REMOVE = "Remove"
        const val LIFT_BAN = "Lift ban"
        const val LEAVE = "Leave"
        const val BAN = "Ban"
        const val HAND_OVER = "Hand over"
        const val MINUTES = "Minutes"
        const val MINUTES_PROBLEM = "Enter a number of minutes greater than 0."
        const val CANCEL = "Cancel"

        const val BANS_INTRO = "Ban or time out people from the ⋯ menu beside them in the room's people list. A banned or " +
            "timed-out person can still listen, nothing else. Bans follow the person's IP address too, so banning a guest " +
            "identified by IP address bans everyone sharing that address."
        const val NO_BANS = "Nobody is banned or timed out in this room."
        const val COVERED = "Their IP address is covered too."
        const val UNBAN = "Unban"

        const val OUTPUTS_INTRO = "The room's stream: URLs for video players and internet radio, and the push to an RTMP " +
            "service, then the output and QR overlay settings. Only the owner turns them on and off and changes the settings."
        const val STREAM_OUTPUTS = "Stream outputs"
        const val OWNER_ONLY = "Only the room's owner changes the outputs."
        const val ON = "On"
        const val OFF = "Off"
        const val OFF_BY_SERVER = "Off (disabled by the server admin)"
        const val DISABLED_BY_SERVER = "Disabled by the server admin"
        const val RTMP_OFF = "Off. Pushes the program to an RTMP service, whose viewer URL viewers play."
        const val TURN_ON = "Turn on"
        const val TURN_OFF = "Turn off"
        const val ROTATE_URL = "Rotate URL"
        const val MAKE_NEW_URL = "Make new URL"
        const val ROTATE_QUESTION = "Make a new URL? The current one stops working at once (open connections end); " +
            "viewers and players need the new one."
        const val COPY = "Copy"
        const val COPIED = "Copied."
        const val SHARE = "Share"
        const val REVEAL = "Reveal"
        const val HIDE = "Hide"
        const val FOR_PLAIN_HTTP = "For players that can't use HTTPS:"
        const val STATUS = "Status: "
        const val TARGET = "Target: "
        const val STREAM_KEY = "Stream key:"
        const val NO_STREAM_KEY = "No stream key."
        const val VIEWER_URL = "Viewer URL:"
        const val NO_VIEWER_URL = "No viewer URL saved. Viewers need the URL the RTMP service gives out: save it under " +
            "Output settings below."
        const val SET_UP_RTMP = "Set up RTMP push"
        const val CHANGE_TARGET = "Change target or key"
        const val INGEST_URL = "Ingest URL"
        const val INGEST_PLACEHOLDER = "rtmp://ingest.example/live"
        const val STREAM_KEY_LABEL = "Stream key"
        const val REMOVE_KEY = "Remove the stream key"
        const val KEEP_KEY = "Leave empty to keep the key"
        const val KEY_IF_NEEDED = "Stream key (if needed)"
        const val KEY_NOTE_NEW = "Only you (the owner) can see the key again, with Reveal or Copy."
        const val KEY_NOTE_EDIT = "Leave the key empty to keep the current one. Only you (the owner) can see it, with Reveal or Copy."
        const val START_PUSHING = "Start pushing"
        const val SAVE = "Save"
        const val RTMP_URL_PROBLEM = "Enter an rtmp:// or rtmps:// URL."
    }
}

/**
 * Manage Room in the middle: the view model of a [Route.RoomManage] (kept while the same room shows, by its ref, id or
 * link name). [close] stops the one open.
 */
class ManageRooms(
    private val api: ManageRoomApi,
    private val scope: CoroutineScope,
    private val host: ManageRoomHost,
    private val tickMs: Long = ManageRoomViewModel.LIVE_TICK_MS,
) {
    private var current: ManageRoomViewModel? = null

    /** The view model of [route], started; null when [route] isn't Manage Room. */
    fun page(route: Route): ManageRoomViewModel? {
        if (route !is Route.RoomManage) return null
        current?.takeIf { it.matches(route.ref) }?.let { return it }
        current?.close()
        return ManageRoomViewModel(route.ref, api, scope, host, tickMs).also {
            current = it
            it.start()
        }
    }

    fun close() {
        current?.close()
        current = null
    }
}
