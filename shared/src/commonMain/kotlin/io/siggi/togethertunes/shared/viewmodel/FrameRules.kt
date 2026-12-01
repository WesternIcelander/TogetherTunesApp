package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ActorKind
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.nav.Route
import kotlin.math.floor
import kotlin.math.roundToLong

// The frame's rules, ported from the web's DOM-free `panels.ts` (player bar, mute, volume, the sidebar's
// lists, the Room tab's texts), `session.ts` (the account menu) and `dom.ts` (`formatDuration`), with the
// web's texts. The server enforces every rule as well; these only decide what to offer.

/** The player bar's middle (`panels.ts` `playerControls`): previous / play-pause / next and seeking, or only the listener's parts. */
enum class PlayerControls { CONTROLS, LISTENER }

/**
 * Previous / play-pause / next and the seek bar for people who may control the room (`canSkip`, not
 * banned or timed out), otherwise the listener's mute and heart. Volume and the menu are always there.
 */
fun playerControls(you: RoomStateYou?): PlayerControls =
    if (you != null && you.canSkip && you.restriction == null) PlayerControls.CONTROLS else PlayerControls.LISTENER

/** Whether the viewer can heart songs: users only (guests and anonymous visitors can't). */
fun canHeart(meKind: String): Boolean = meKind == ActorKind.USER

/** The volume slider (0..100) as a linear gain: squared, so the slider feels even to the ear (`volumeGain`). */
fun volumeGain(slider: Double): Double {
    if (!slider.isFinite()) return 1.0
    val v = slider.coerceIn(0.0, 100.0) / 100.0
    return v * v
}

/** A remembered volume as a slider value: 0..100, 100 when missing or broken (`parseVolume`). */
fun parseVolume(stored: String?): Int {
    if (stored == null || stored.isBlank()) return 100
    val n = stored.trim().toDoubleOrNull() ?: return 100
    if (!n.isFinite()) return 100
    return jsRound(n).coerceIn(0, 100)
}

/**
 * The player's mute (`panels.ts` `MuteState`): "Mute player" until unmuted, or "Mute only until end of
 * song", which unmutes by itself as soon as another entry (or nothing) is current.
 */
class MuteState {
    var muted: Boolean = false
        private set

    /** Muted until this entry stops being current; null: muted until unmuted (or not muted). */
    private var untilEntry: String? = null

    /** Whether the mute ends with the current song. */
    val untilEndOfSong: Boolean get() = muted && untilEntry != null

    fun mute() {
        muted = true
        untilEntry = null
    }

    /** Mutes until [entryId] (the current entry) ends; with nothing current there is nothing to mute. */
    fun muteUntilEndOf(entryId: String?) {
        if (entryId == null) return
        muted = true
        untilEntry = entryId
    }

    fun unmute() {
        muted = false
        untilEntry = null
    }

    fun toggle() {
        if (muted) unmute() else mute()
    }

    /** The current entry changed (or not): returns whether the player is muted now. */
    fun current(entryId: String?): Boolean {
        if (muted && untilEntry != null && entryId != untilEntry) unmute()
        return muted
    }
}

/** A sidebar entry of the Library tab (`panels.ts` `LIBRARY_LINKS`). */
data class LibraryLink(val route: Route, val label: String)

/** The sidebar's Library entries in its order; + New Playlist and the playlists follow. */
val LIBRARY_LINKS: List<LibraryLink> = listOf(
    LibraryLink(Route.Songs, "All My Songs"),
    LibraryLink(Route.Movies, "Movies"),
    LibraryLink(Route.Shows, "Shows"),
    LibraryLink(Route.Videos, "Videos"),
    LibraryLink(Route.Uncategorized, "Uncategorized Items"),
    LibraryLink(Route.Liked, "Liked Songs"),
)

/** The title of a screen that doesn't depend on loaded data (the lists, search, the account pages). */
fun screenTitle(route: Route): String = when (route) {
    is Route.Songs -> "All My Songs"
    is Route.Movies -> "Movies"
    is Route.Shows -> "Shows"
    is Route.Show -> route.name
    is Route.Videos -> "Videos"
    is Route.Uncategorized -> "Uncategorized Items"
    is Route.Liked -> "Liked Songs"
    is Route.Playlist -> "Playlist"
    is Route.Search -> if (route.query.isEmpty()) "Search" else "Search: " + route.query
    is Route.Rooms -> "Rooms"
    is Route.Room -> route.ref
    is Route.NowPlaying -> "Now Playing"
    is Route.RoomManage -> "Manage Room"
    is Route.Item -> "Item"
    is Route.Account -> if (route.section == Route.INVITES) "Invites" else "Settings"
    is Route.Encodes -> "Encodes"
    is Route.Admin -> "Administration"
    is Route.NotFound -> "Not found"
}

/** The search results for what was typed (`panels.ts` `searchPath`): trimmed. */
fun searchRoute(q: String): Route.Search = Route.Search(q.trim())

/** Whether [me] may open Administration: any `admin.*` permission (`session.ts` `isAdmin`). */
fun isAdmin(me: Me): Boolean = me.kind == ActorKind.USER && me.permissions.any { it.startsWith("admin.") }

/** Whether [me] may create invites (`users.invite`) or sees everyone's (`admin.users`) (`session.ts` `canInvite`). */
fun canInvite(me: Me): Boolean = me.kind == ActorKind.USER && ("users.invite" in me.permissions || "admin.users" in me.permissions)

/** What an item of the header's account menu does. */
enum class AccountAction(val label: String, val route: Route?) {
    SETTINGS("Settings", Route.Account()),
    ROOMS("Rooms", Route.Rooms),
    ENCODES("Encodes", Route.Encodes),
    INVITES("Invites", Route.Account(Route.INVITES)),
    ADMINISTRATION("Administration", Route.Admin),

    /** Debug mode's Send diagnostics (the settings' Preferences, where it reports how it went). */
    SEND_DIAGNOSTICS("Send diagnostics", Route.Account()),

    /** The app's servers and accounts screen (add, switch, remove; not on the web). */
    SERVERS("Servers and accounts", null),

    /** The A3 debug screen (temporary scaffolding, kept in a debug menu). */
    DEBUG("Debug", null),
    LOG_OUT("Log out", null),
}

/**
 * The account menu (`session.ts` `renderNav`): Settings, Rooms, Encodes, Invites (`users.invite`),
 * Administration (any `admin.*` permission), Log out; the app adds Send diagnostics while the user's debug mode
 * ([diagnostics]) is on, Servers and accounts when the app has that screen ([servers]), and Debug above Log out
 * while [debug].
 */
fun accountMenu(me: Me?, debug: Boolean = true, diagnostics: Boolean = false, servers: Boolean = false): List<AccountAction> = buildList {
    add(AccountAction.SETTINGS)
    add(AccountAction.ROOMS)
    add(AccountAction.ENCODES)
    if (me != null && canInvite(me)) add(AccountAction.INVITES)
    if (me != null && isAdmin(me)) add(AccountAction.ADMINISTRATION)
    if (diagnostics) add(AccountAction.SEND_DIAGNOSTICS)
    if (servers) add(AccountAction.SERVERS)
    if (debug) add(AccountAction.DEBUG)
    add(AccountAction.LOG_OUT)
}

/** The Room tab's line under a person: how they follow the room (`personModeText`). */
fun personModeText(p: PresentPerson): String = if (p.mode == "remote") "Requests-only" else "Listening"

/** The Room tab's summary: "3 listening · 5 requests-only · +2 anonymous" (`presenceText`). */
fun presenceText(listening: Int, remote: Int, anonymous: Int): String {
    var text = "$listening listening · $remote requests-only"
    if (anonymous > 0) text += " · +$anonymous anonymous"
    return text
}

/** A time as the web shows it (`dom.ts` `formatDuration`): `3:07`, `1:02:03`; "" for nothing or a negative time. */
fun formatDuration(ms: Double?): String {
    if (ms == null || !(ms >= 0)) return ""
    val total = jsRound(ms / 1000)
    val s = total % 60
    val m = (total / 60) % 60
    val hours = total / 3600
    val ss = s.toString().padStart(2, '0')
    return if (hours > 0) "$hours:${m.toString().padStart(2, '0')}:$ss" else "$m:$ss"
}

/** JavaScript's `Math.round` (halves up, also for negatives). */
private fun jsRound(x: Double): Int = floor(x + 0.5).roundToLong().toInt()
