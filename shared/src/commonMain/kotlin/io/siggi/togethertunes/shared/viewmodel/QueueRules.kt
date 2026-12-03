package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.ItemSource
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.floor

// The right panel's rules (Queue, Recents, Room), ported from the web's DOM-free modules: `panels.ts` (the queue's
// sections, suggestions, the entry buttons, vote to skip, "Autoplay stopped…", the moderation menu and
// `parseDurationInput`), `interactions.ts` (a queue entry's menu and its socket messages), `dragdrop.ts` (who may
// move the queue), `jobtext.ts` (`canRetryEntry`), `alone.ts` (Recents alone) and `avatarletter.ts` (letter
// avatars), with the web's texts. The server enforces every rule; these only decide what to offer.

// ---- The queue ----

/** A number of minutes as "45 min", "2 h" or "1 h 30 min" (`formatMinutes`). */
fun formatMinutes(minutes: Double): String {
    val m = maxOf(0, floor(minutes + 0.5).toInt())
    if (m < 60) return "$m min"
    val hours = m / 60
    val rest = m % 60
    return if (rest == 0) "$hours h" else "$hours h $rest min"
}

/** The notice in From Playlist while autoplay is stopped (`autoplayStoppedText`), or null while it runs. */
fun autoplayStoppedText(stopped: AutoplayStopped?): String? {
    if (stopped == null) return null
    if (stopped.reason == "nobody") return "Autoplay stopped: nobody was here for " + formatMinutes(stopped.minutes.toDouble())
    return "Autoplay stopped"
}

/** Where pending suggestions go (`suggestionsPlace`). */
enum class SuggestionsPlace { ABOVE, BELOW, NONE }

/** Above the queue for people who may edit it (they accept or reject them), below it for everyone else, nowhere without any. */
fun suggestionsPlace(s: RoomState): SuggestionsPlace = when {
    s.suggestions.isEmpty() -> SuggestionsPlace.NONE
    s.room.you.canModerate -> SuggestionsPlace.ABOVE
    else -> SuggestionsPlace.BELOW
}

/** Whether [addedBy] is [actor] (for an autoplay entry: the person whose playlist it came from). */
fun addedBy(addedBy: Actor?, actor: Actor?): Boolean =
    actor != null && addedBy != null && addedBy.kind == actor.kind && addedBy.id == actor.id

/** What a queued entry's row offers (`EntryButtons`). */
data class EntryButtons(
    /** The ↑ vote button (requests in vote mode); disabled unless [canVote]. */
    val vote: Boolean,
    val canVote: Boolean,
    /** ↑ on a From Playlist entry: make it the caller's request (`queue.request`). */
    val request: Boolean,
    /** × (`queue.remove`). */
    val remove: Boolean,
    /** Retry on a failed entry fetched from a link (`queue.retry`). */
    val retry: Boolean,
)

/** Whether the viewer may remove [e]: the owner, a moderator, its adder, or anyone requesting in open mode (`canRemove`). */
fun canRemove(s: RoomState, e: WaitingEntry, actor: Actor?): Boolean {
    val you = s.room.you
    if (you.restriction != null) return false
    return you.canModerate || addedBy(e.addedBy, actor) || (s.room.controlMode == "open" && you.canRequest && you.identified)
}

/**
 * Whether a room entry gets Retry (`jobtext.ts` `canRetryEntry`): a failed entry fetched from a link, for the owner
 * and moderators, and for whoever requested it while they may still add links in the room. A failed upload never
 * does (its file isn't kept). Nor does anything in a store build (Retry fetches the link again; [StoreBuild]).
 */
fun canRetryEntry(status: String, source: String?, canModerate: Boolean, mine: Boolean, canYoutube: Boolean): Boolean {
    if (status != EntryStatus.FAILED || source != ItemSource.YOUTUBE || StoreBuild.enabled) return false
    return canModerate || (mine && canYoutube)
}

/** Whether a failed entry may be fetched again (`canRetry`). */
fun canRetry(s: RoomState, e: WaitingEntry, actor: Actor?): Boolean {
    val you = s.room.you
    return canRetryEntry(e.status, e.item.source, you.canModerate, addedBy(e.addedBy, actor), you.canYoutube)
}

/** The buttons of a queued entry's row (`entryButtons`). */
fun entryButtons(s: RoomState, e: WaitingEntry, actor: Actor?): EntryButtons {
    val you = s.room.you
    val autoplay = e.section == QueueSection.AUTOPLAY
    val readOnly = you.restriction != null
    return EntryButtons(
        vote = !autoplay && s.room.controlMode == "vote",
        canVote = you.canVote && !readOnly,
        request = autoplay && you.canRequest && you.canRequestLibrary && !readOnly,
        remove = canRemove(s, e, actor),
        retry = canRetry(s, e, actor),
    )
}

/** The Now Playing × (a skip, by its rules): only for people who may skip (`canSkipNow`). */
fun canSkipNow(you: RoomStateYou?): Boolean = you != null && you.canSkip && you.restriction == null

/** The vote-to-skip button (`voteSkip`). */
data class VoteSkipButton(val show: Boolean, val enabled: Boolean, val label: String)

/** In vote mode while vote-skip is on and something plays, for people who may vote; "Vote to skip (1/3)". */
fun voteSkip(s: RoomState, playing: Boolean): VoteSkipButton {
    val sv = s.skipVotes
    if (s.room.controlMode != "vote" || sv == null || !playing) return VoteSkipButton(false, false, "")
    val you = s.room.you
    return VoteSkipButton(true, you.canVote && you.restriction == null, "Vote to skip (" + sv.votes + "/" + sv.needed + ")")
}

/** What a queue entry's menu (right-click, ⋯, long press) offers (`interactions.ts` `EntryAction`). */
enum class EntryAction(val label: String) {
    VOTE_UP("Vote up"),
    UNVOTE("Take back your vote"),
    PIN("Pin to top"),
    UNPIN("Unpin"),
    REQUEST("Request it"),
    REMOVE("Remove from the queue"),
    WITHDRAW("Withdraw"),
    ACCEPT("Accept"),
    REJECT("Reject"),
    RETRY("Retry"),
    SKIP("Skip"),
    OPEN("Open"),
}

/**
 * The menu of a waiting entry (`entryMenu`): what its buttons do plus **Pin to top** / Unpin (vote mode, owner and
 * moderators, requests only) and Open. Suggestions: Accept / Reject (owner and moderators) or Withdraw (the one who
 * suggested it).
 */
fun entryMenu(s: RoomState, e: WaitingEntry, actor: Actor?, suggestion: Boolean): List<EntryAction> {
    val you = s.room.you
    val readOnly = you.restriction != null
    val out = ArrayList<EntryAction>()
    if (suggestion) {
        if (you.canModerate && !readOnly) {
            out += EntryAction.ACCEPT
            out += EntryAction.REJECT
        } else if (canRemove(s, e, actor)) {
            out += EntryAction.WITHDRAW
        }
        out += EntryAction.OPEN
        return out
    }
    val autoplay = e.section == QueueSection.AUTOPLAY
    if (!autoplay && s.room.controlMode == "vote" && you.canVote && !readOnly) {
        out += if (e.yourVote == 1) EntryAction.UNVOTE else EntryAction.VOTE_UP
    }
    if (!autoplay && s.room.controlMode == "vote" && you.canModerate && !readOnly) {
        out += if (e.pinned) EntryAction.UNPIN else EntryAction.PIN
    }
    if (autoplay && you.canRequest && you.canRequestLibrary && !readOnly) out += EntryAction.REQUEST
    if (canRetry(s, e, actor)) out += EntryAction.RETRY
    if (canRemove(s, e, actor)) out += EntryAction.REMOVE
    out += EntryAction.OPEN
    return out
}

/** The Now Playing entry's menu: Skip for people who may skip, and Open. */
fun nowPlayingMenu(you: RoomStateYou?): List<EntryAction> =
    if (canSkipNow(you)) listOf(EntryAction.SKIP, EntryAction.OPEN) else listOf(EntryAction.OPEN)

/** The room socket message for an entry action (`entryMessage`); null for Open, which navigates. */
fun entryMessage(a: EntryAction, entryId: String): JsonObject? = when (a) {
    EntryAction.VOTE_UP -> buildJsonObject { put("type", "vote"); put("entryId", entryId); put("value", 1) }
    EntryAction.UNVOTE -> buildJsonObject { put("type", "vote"); put("entryId", entryId); put("value", 0) }
    EntryAction.PIN -> buildJsonObject { put("type", "queue.pin"); put("entryId", entryId); put("pinned", true) }
    EntryAction.UNPIN -> buildJsonObject { put("type", "queue.pin"); put("entryId", entryId); put("pinned", false) }
    EntryAction.REQUEST -> buildJsonObject { put("type", "queue.request"); put("entryId", entryId) }
    EntryAction.REMOVE, EntryAction.WITHDRAW -> buildJsonObject { put("type", "queue.remove"); put("entryId", entryId) }
    EntryAction.ACCEPT -> buildJsonObject { put("type", "suggest.accept"); put("entryId", entryId) }
    EntryAction.REJECT -> buildJsonObject { put("type", "suggest.reject"); put("entryId", entryId) }
    EntryAction.RETRY -> buildJsonObject { put("type", "queue.retry"); put("entryId", entryId) }
    EntryAction.SKIP -> buildJsonObject { put("type", "next") }
    EntryAction.OPEN -> null
}

/**
 * Whether the viewer may reorder the queue and move entries between its sections (`dragdrop.ts` `canMoveQueue`):
 * never in vote mode (votes order the requests); in owner and request mode the owner and moderators; in open mode
 * anyone with request rights; alone always. Banned or timed-out people can't.
 */
fun canMoveQueue(s: RoomState): Boolean {
    val you = s.room.you
    if (you.restriction != null) return false
    if (s.room.alone) return true
    return when (s.room.controlMode) {
        "owner", "request" -> you.canModerate
        "open" -> you.canModerate || (you.canRequest && you.identified)
        else -> false
    }
}

/** Why the queue can't be reordered here (`queueMoveRefusal`). */
fun queueMoveRefusal(s: RoomState): String {
    if (s.room.you.restriction != null) return "You can't change this room's queue right now."
    if (s.room.controlMode == "vote" && !s.room.alone) {
        return "The queue is ordered by votes in this room, so it can't be reordered by dragging."
    }
    return "Only the room's owner and moderators can reorder its queue."
}

/** `queue.move`: [entryIds] go before [before] (null: the end of [section]) in [section] (`manual` or `autoplay`). */
fun queueMoveMessage(entryIds: List<String>, before: String?, section: String): JsonObject = JsonObject(
    mapOf(
        "type" to JsonPrimitive("queue.move"),
        "entryIds" to JsonArray(entryIds.map { JsonPrimitive(it) }),
        "beforeEntryId" to (before?.let { JsonPrimitive(it) } ?: JsonNull),
        "section" to JsonPrimitive(section),
    ),
)

// ---- Read-only ----

/**
 * The notice for a banned or timed-out person (the web room view's header): they can listen, nothing else. Null
 * without a restriction. [formatTime] formats the end of a timeout.
 */
fun restrictionText(r: RoomRestriction?, formatTime: (Long) -> String = ::dateTimeText): String? {
    if (r == null) return null
    val until = r.until
    return if (r.kind == "timeout" && until != null) {
        "You are timed out until " + formatTime(until) + ": you can listen, nothing else"
    } else {
        "You are banned here: you can listen, nothing else"
    }
}

// ---- Recents alone ----

/** Where a song of the user's play history played (`historyPlace`): "" alone, otherwise "in <room>". */
fun historyPlace(r: PlayHistoryEntry): String {
    val room = r.room ?: return ""
    return "in " + room.name.ifEmpty { "a room" } + (if (room.id == null) " (deleted)" else "")
}

/** The room a history row played in, if it still exists (`historyRoomPath`). */
fun historyRoomRoute(r: PlayHistoryEntry): Route? = r.room?.id?.let { Route.Room(it) }

// ---- People and the moderation menu ----

/** What a person's moderation menu offers (`PersonAction`). */
enum class PersonAction(val label: String) {
    ADD_MODERATOR("Add Moderator"),
    REMOVE_MODERATOR("Remove Moderator"),
    TIMEOUT("Timeout…"),
    BAN("Ban"),
    BAN_FROM_SERVER("Ban from server"),
}

/** Who opens the menu: their rights in the room, their own identity, and whether they hold `admin.users`. */
data class PersonViewer(val you: RoomStateYou, val actor: Actor?, val adminUsers: Boolean)

/**
 * The moderation menu's items for [person] (`personActions`), whose stored room role (`owner`, `moderator`,
 * `member`, `banned`) is [targetRole] when known (guests have none). Only the owner names or removes moderators;
 * the owner and moderators time out and ban, never the owner, a moderator only by the owner (a ban) and never
 * themselves; Ban from server for holders of `admin.users`, users only.
 */
fun personActions(v: PersonViewer, person: PresentPerson, targetRole: String?): List<PersonAction> {
    val a = person.actor
    if (v.actor != null && v.actor.kind == a.kind && v.actor.id == a.id) return emptyList()
    val out = ArrayList<PersonAction>()
    val user = a.kind == ActorKind.USER
    val owner = v.you.role == RoomRole.OWNER
    val free = v.you.restriction == null
    if (free && v.you.canModerate && targetRole != RoomRole.OWNER) {
        if (owner && user && targetRole != null && targetRole != "banned") {
            out += if (targetRole == RoomRole.MODERATOR) PersonAction.REMOVE_MODERATOR else PersonAction.ADD_MODERATOR
        }
        if (targetRole != RoomRole.MODERATOR) out += PersonAction.TIMEOUT
        if (targetRole != RoomRole.MODERATOR || owner) out += PersonAction.BAN
    }
    if (v.adminUsers && user) out += PersonAction.BAN_FROM_SERVER
    return out
}

/** Whether the person's ⋯ shows: the menu can have something with either room role (looked up when it opens). */
fun mayModerate(v: PersonViewer, person: PresentPerson): Boolean =
    personActions(v, person, RoomRole.MEMBER).isNotEmpty() || personActions(v, person, RoomRole.MODERATOR).isNotEmpty()

/** A timeout's shortest and longest length (the server's limits). */
const val MIN_TIMEOUT_MS = 1000L
const val MAX_TIMEOUT_MS = 315_360_000_000L

private val DURATION_UNITS: Map<String, Long> = buildMap {
    for (u in listOf("s", "sec", "secs", "second", "seconds")) put(u, 1000L)
    for (u in listOf("m", "min", "mins", "minute", "minutes")) put(u, 60_000L)
    for (u in listOf("h", "hr", "hrs", "hour", "hours")) put(u, 3_600_000L)
    for (u in listOf("d", "day", "days")) put(u, 86_400_000L)
    for (u in listOf("w", "week", "weeks")) put(u, 604_800_000L)
}

private val PLAIN_NUMBER = Regex("^\\d+(\\.\\d+)?$")
private val DURATION_PART = Regex("(\\d+(?:\\.\\d+)?)\\s*([a-z]+)\\s*")

/**
 * A timeout length as a moderator types it (`parseDurationInput`): "10" (minutes), "30s", "10m", "2h", "1d", "1w",
 * or combined ("1h 30m", "1d12h"); decimals allowed ("1.5h"). Null when it doesn't parse or is outside the
 * server's limits (1 s to 10 years).
 */
fun parseDurationInput(text: String): Long? {
    val t = text.trim().lowercase()
    if (t.isEmpty()) return null
    var ms: Double
    if (PLAIN_NUMBER.matches(t)) {
        ms = t.toDouble() * 60_000
    } else {
        ms = 0.0
        var pos = 0
        while (pos < t.length) {
            val m = DURATION_PART.find(t, pos)?.takeIf { it.range.first == pos } ?: return null
            val unit = DURATION_UNITS[m.groupValues[2]] ?: return null
            ms += m.groupValues[1].toDouble() * unit
            pos = m.range.last + 1
        }
    }
    val rounded = floor(ms + 0.5)
    if (!rounded.isFinite() || rounded < MIN_TIMEOUT_MS || rounded > MAX_TIMEOUT_MS) return null
    return rounded.toLong()
}

// ---- Letter avatars ----

/** The letter avatars' circle colours (light and dark scheme) and letter colours (`AVATAR_PALETTE`). */
object AvatarPalette {
    val light: List<String> = listOf("#c62828", "#b23c00", "#2e7d32", "#00796b", "#1565c0", "#3949ab", "#7b1fa2", "#ad1457", "#6d4c41")
    val dark: List<String> = listOf("#ef9a9a", "#ffb74d", "#a5d6a7", "#80cbc4", "#90caf9", "#9fa8da", "#ce93d8", "#f48fb1", "#bcaaa4")
    const val LETTER_LIGHT = "#ffffff"
    const val LETTER_DARK = "#121212"

    /** A deleted user's circle (no letter). */
    const val DELETED_LIGHT = "#bdbdbd"
    const val DELETED_DARK = "#5f5f5f"

    val size: Int get() = light.size
}

/** The graphemes of [name], roughly: each character with the combining marks (and joiners) after it. */
private fun graphemes(name: String): List<String> {
    val out = ArrayList<String>()
    var i = 0
    while (i < name.length) {
        val c = name[i]
        val len = if (c.isHighSurrogate() && i + 1 < name.length && name[i + 1].isLowSurrogate()) 2 else 1
        val cp = name.substring(i, i + len)
        val mark = len == 1 && (c.category == CharCategory.NON_SPACING_MARK || c.category == CharCategory.ENCLOSING_MARK ||
            c.category == CharCategory.COMBINING_SPACING_MARK)
        if (out.isNotEmpty() && mark) out[out.size - 1] = out.last() + cp else out += cp
        i += len
    }
    return out
}

/**
 * The letter a person without a picture shows (`avatarLetter`): the first grapheme of [name] that is a letter or a
 * digit (skipping spaces, punctuation and emoji), upper-cased (kept as it is when that would make it longer, e.g.
 * ß), or `?` when there is none.
 */
fun avatarLetter(name: String?): String {
    for (g in graphemes(name.orEmpty())) {
        val first = g[0]
        if (first.isSurrogate() || !first.isLetterOrDigit()) continue
        // Keycap (1️⃣) and emoji-presentation sequences start with a digit but are emoji.
        if (g.contains('⃣') || g.contains('️')) continue
        val upper = g.uppercase()
        return if (upper.length > g.length) g else upper
    }
    return "?"
}

/** A stable hash (FNV-1a, 32 bit) of [id] over its UTF-16 units (`idHash`). */
fun idHash(id: String): Long {
    var h = 0x811c9dc5L
    for (c in id) {
        h = h xor c.code.toLong()
        h = (h * 0x01000193L) and 0xffffffffL
    }
    return h
}

/** The palette index for the person with [id]: the same id always gets the same colour (`avatarColourIndex`). */
fun avatarColourIndex(id: String): Int = (idHash(id) % AvatarPalette.size).toInt()
