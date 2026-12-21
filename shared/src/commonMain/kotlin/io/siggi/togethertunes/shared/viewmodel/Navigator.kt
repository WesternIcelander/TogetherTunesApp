package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.nav.Route
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

// Where the user is in the app: the wide layout's history and the narrow layout's tabs with a back stack
// each, kept side by side so switching layouts keeps the place. The narrow rules are the web's
// `mobile.ts` (`mobileTab`, `mobileBack`, `tabAction`, `roomSubTab`); the wide layout's are the web's
// browser history with `router.ts`'s `exitNowPlaying`. UI-free, so every platform uses the same.

/** The most screens the wide history keeps (back and forward together); the oldest go first, as in a browser. */
const val MAX_HISTORY = 50

/** Below this width (pt / dp) the narrow layout is used; an iPad in landscape gets the wide one (the web's `MOBILE_MAX_WIDTH`). */
const val NARROW_MAX_WIDTH = 800

/** Whether a window [width] (pt / dp) gets the narrow layout. */
fun isNarrow(width: Float): Boolean = width < NARROW_MAX_WIDTH

/**
 * Whether the narrow top bar shows the screen's title (the web's `showBarTitle`): once the screen's own
 * large title has scrolled under the bar, its bottom edge at or above the bar's bottom edge (both in the
 * same coordinates). Without a large title ([largeTitleBottom] null) it always shows.
 */
fun showBarTitle(largeTitleBottom: Float?, barBottom: Float): Boolean =
    largeTitleBottom == null || largeTitleBottom <= barBottom

/** The narrow layout's bottom tabs, in the drawing's order (the web's `MOBILE_TABS`). */
enum class MobileTab(val label: String) {
    LIBRARY("Library"),
    NOW("Now Playing"),
    ROOM("Room"),
    SEARCH("Search"),
    ACCOUNT("Account"),
}

/**
 * A screen of the narrow layout that isn't a route (the web's `MobilePane`): the library's list (the
 * wide sidebar's Library tab), Now Playing, the room list (Room tab → Rooms) and the account menu.
 */
enum class MobilePane(val title: String) {
    LIBRARY("Library"),
    NOW("Now Playing"),
    ROOMS("Room"),
    ACCOUNT("Account"),
}

/** One screen of a narrow tab's back stack: a pane or a route. */
sealed class NavEntry {
    data class Pane(val pane: MobilePane) : NavEntry()

    data class Screen(val route: Route) : NavEntry()
}

/** Where the top bar's back button goes (the web's `BackTarget`): a tab's first pane, or one screen back ([history]). */
data class BackTarget(val label: String, val pane: MobilePane? = null, val history: Boolean = false)

/** The bottom tab a route belongs to (the web's `mobileTab` for a place without a pane). */
fun mobileTab(route: Route): MobileTab = when (route) {
    is Route.Search -> MobileTab.SEARCH
    is Route.Rooms, is Route.Room, is Route.RoomManage -> MobileTab.ROOM
    // The Now Playing View's URL is the Now Playing tab on a phone (the web's `shownPane`).
    is Route.NowPlaying -> MobileTab.NOW
    is Route.Account, is Route.Encodes, is Route.Admin -> MobileTab.ACCOUNT
    else -> MobileTab.LIBRARY
}

/** The bottom tab a pane belongs to. */
fun mobileTab(pane: MobilePane): MobileTab = when (pane) {
    MobilePane.LIBRARY -> MobileTab.LIBRARY
    MobilePane.NOW -> MobileTab.NOW
    MobilePane.ROOMS -> MobileTab.ROOM
    MobilePane.ACCOUNT -> MobileTab.ACCOUNT
}

/**
 * The top bar's back button for a screen (the web's `mobileBack`), or null (a tab's own first screen, and
 * the search screen, have none): a list → "Library", the room view and the room list → "Rooms", the account
 * pages → "Account", an item page, Manage Room or Not found → "Back" (one screen back).
 */
fun mobileBack(entry: NavEntry): BackTarget? {
    val route = (entry as? NavEntry.Screen)?.route ?: return null
    return when (route) {
        is Route.Search -> null
        is Route.Songs, is Route.Movies, is Route.Shows, is Route.Show, is Route.Videos, is Route.Uncategorized, is Route.Liked,
        is Route.Playlist -> BackTarget(BACK_LIBRARY, pane = MobilePane.LIBRARY)
        is Route.Room, is Route.Rooms -> BackTarget(BACK_ROOMS, pane = MobilePane.ROOMS)
        is Route.Account, is Route.Encodes, is Route.Admin -> BackTarget(BACK_ACCOUNT, pane = MobilePane.ACCOUNT)
        is Route.Item, is Route.RoomManage, is Route.NotFound -> BackTarget(BACK, history = true)
        // Shown as the Now Playing pane, the Now Playing tab's first screen.
        is Route.NowPlaying -> null
    }
}

/** The Room tab's sub-tab shown on [entry] (the web's `roomSubTab`): Rooms (the list) or This Room (the room view). */
enum class RoomSubTab(val label: String) {
    ROOMS("Rooms"),
    THIS_ROOM("This Room"),
}

/** The Room tab's sub-tab for the top of its stack, or null when [entry] isn't in the Room tab. */
fun roomSubTab(entry: NavEntry): RoomSubTab? = when (entry) {
    is NavEntry.Pane -> if (entry.pane == MobilePane.ROOMS) RoomSubTab.ROOMS else null
    is NavEntry.Screen -> when (entry.route) {
        is Route.Room, is Route.RoomManage -> RoomSubTab.THIS_ROOM
        is Route.Rooms -> RoomSubTab.ROOMS
        else -> null
    }
}

/**
 * Where the user is.
 *
 * @property history the wide layout's screens, oldest first; the last one is shown ([route])
 * @property forward the wide layout's screens that Forward goes to, the next one first (a browser's forward list)
 * @property tab the narrow layout's tab shown
 * @property stacks each narrow tab's back stack, its first screen first (never empty)
 * @property narrow the narrow layout shows ([Navigator.setNarrow])
 */
data class NavState(
    val history: List<Route>,
    val tab: MobileTab,
    val stacks: Map<MobileTab, List<NavEntry>>,
    val narrow: Boolean = false,
    val forward: List<Route> = emptyList(),
) {
    /** The wide layout's screen. */
    val route: Route get() = history.last()

    /** The wide layout can go back. */
    val canGoBack: Boolean get() = history.size > 1

    /** The wide layout can go forward (after going back, until a new navigation). */
    val canGoForward: Boolean get() = forward.isNotEmpty()

    /** The wide layout's screens Back goes to, the previous one first (for a back button's menu). */
    val backList: List<Route> get() = history.dropLast(1).asReversed()

    /** The narrow layout can go back: the shown tab's stack is above its first screen. */
    val canGoBackNarrow: Boolean get() = stack(tab).size > 1

    /** The layout shown can go back (the system Back button). */
    val canGoBackHere: Boolean get() = if (narrow) canGoBackNarrow else canGoBack

    /** The narrow layout's screen: the top of the shown tab's stack. */
    val top: NavEntry get() = stack(tab).last()

    /** A narrow tab's back stack. */
    fun stack(tab: MobileTab): List<NavEntry> = stacks[tab] ?: listOf(rootOf(tab))

    /** The top bar's back button on the narrow layout (the web's `mobileBack`). */
    val back: BackTarget? get() = mobileBack(top)

    /** The Room tab's sub-tab, when the Room tab shows. */
    val roomSubTab: RoomSubTab? get() = if (tab == MobileTab.ROOM) roomSubTab(top) else null
}

/** The first screen of a narrow tab (the web's `tabAction` without a room): its pane, or the search screen. */
fun rootOf(tab: MobileTab): NavEntry = when (tab) {
    MobileTab.LIBRARY -> NavEntry.Pane(MobilePane.LIBRARY)
    MobileTab.NOW -> NavEntry.Pane(MobilePane.NOW)
    MobileTab.ROOM -> NavEntry.Pane(MobilePane.ROOMS)
    MobileTab.SEARCH -> NavEntry.Screen(Route.Search())
    MobileTab.ACCOUNT -> NavEntry.Pane(MobilePane.ACCOUNT)
}

/**
 * The app's navigation ([state]): [navigate] to a route (a link, a sidebar entry, a pasted web URL through
 * [Route.parse]), [back], and on the narrow layout [selectTab] and [up] (the top bar's back button).
 *
 * - **Wide:** one history, like the browser's: [navigate] pushes (not the screen already shown) and clears the
 *   forward list, [back] moves the shown screen to the forward list, [forward] moves it back, [go] jumps several
 *   at once (a back / forward button's menu). [navigate] with `replace` swaps the shown screen like the web's
 *   `history.replaceState` (a redirect, a deleted room's screen): the forward list stays. At most [MAX_HISTORY]
 *   screens are kept.
 *   [exitNowPlaying] goes back when the Now Playing View was opened from a screen here, else shows the room
 *   view (the web's `exitNowPlaying`: a link opened the view directly).
 * - **Narrow:** a back stack per tab, the tab's first screen at the bottom ([rootOf]). [navigate] pushes onto
 *   the route's tab ([mobileTab]) and shows it; an item page and Not found belong to no tab of their own and
 *   open in the tab shown (a native per-tab stack, where the web's single history highlights Library). A
 *   search replaces the search screen on top (its query changes in place, as on the web). [back] pops one screen of the shown tab; [up] follows
 *   [mobileBack] (to the tab's first pane, or one screen back). [selectTab] shows a tab's stack as it was;
 *   choosing the shown tab again goes to its first screen. With a room open ([roomRef]) the Room tab shows
 *   This Room (the web's `tabAction`): choosing it shows the room view, and choosing it on the room view shows
 *   the room list.
 *
 * Both are updated by [navigate], so a window crossing [NARROW_MAX_WIDTH] keeps its place. The moves of
 * one layout alone (the narrow tabs, [up] and [back] there; [back] on the wide layout) are caught up by the
 * other one when the layout changes ([setNarrow]). Call from one thread (the main thread).
 */
class Navigator(start: Route = Route.Songs) {
    private val mutableState = MutableStateFlow(
        NavState(
            history = listOf(start),
            tab = mobileTab(start),
            stacks = initialStacks(start),
        ),
    )

    /** Where the user is. */
    val state: StateFlow<NavState> = mutableState.asStateFlow()

    /** Called after every change with the new state (the frame follows the room routes). */
    var onChange: ((NavState) -> Unit)? = null

    // A layout moved on its own since the last navigate: the other one catches up when it shows.
    private var wideBehind = false
    private var narrowBehind = false

    /**
     * The layout shown changed (the window crossed [NARROW_MAX_WIDTH]). The layout coming in catches up
     * with the moves made on the other one alone: going **wide**, the narrow screen (a route) is pushed on
     * the wide history, and the Now Playing pane becomes [nowPlaying] (the room's Now Playing View, as on the
     * web; null without a room: the wide screen stays); the Library, Rooms and Account panes have no wide
     * screen, so it stays. Going **narrow**, the wide screen is shown in its tab as [navigate] would.
     */
    fun setNarrow(narrow: Boolean, nowPlaying: Route.NowPlaying? = null) {
        val s = mutableState.value
        if (s.narrow == narrow) return
        var next = s.copy(narrow = narrow)
        if (narrow && narrowBehind) {
            next = narrowTo(next, s.route)
        } else if (!narrow && wideBehind) {
            val target = when (val top = s.top) {
                is NavEntry.Screen -> top.route
                is NavEntry.Pane -> if (top.pane == MobilePane.NOW) nowPlaying else null
            }
            if (target != null && target != s.route) next = next.copy(history = capped(s.history + target), forward = emptyList())
        }
        // The layout that showed has caught up; the one hidden now may still be behind.
        if (narrow) narrowBehind = false else wideBehind = false
        set(next)
    }

    /**
     * Shows [route]: pushed on the wide history (the forward list goes) and on its narrow tab, which is shown. With
     * [replace] it takes the shown screen's place instead (the web's `history.replaceState`): on the wide history (the
     * forward list stays), and on the narrow layout the shown tab's top screen goes before [route] is shown.
     */
    fun navigate(route: Route, replace: Boolean = false) {
        val s = mutableState.value
        if (replace) {
            var history = s.history.dropLast(1)
            if (history.lastOrNull() != route) history = history + route
            // The narrow layout shows the replaced screen first (when it was behind), then it goes from its tab.
            val shown = if (narrowBehind) narrowTo(s, s.route) else s
            val stack = shown.stack(shown.tab)
            val popped = if (stack.size > 1 && stack.last() == entryOf(s.route)) {
                shown.copy(stacks = shown.stacks + (shown.tab to stack.dropLast(1)))
            } else {
                shown
            }
            wideBehind = false
            narrowBehind = false
            set(narrowTo(popped.copy(history = history), route))
            return
        }
        wideBehind = false
        narrowBehind = false
        val pushed = s.route != route
        val history = if (pushed) capped(s.history + route) else s.history
        set(narrowTo(s.copy(history = history, forward = if (pushed) emptyList() else s.forward), route))
    }

    /** [s] with [route] shown on the narrow layout: pushed on its tab's stack (see [navigate]). */
    private fun narrowTo(s: NavState, route: Route): NavState {
        val tab = when (route) {
            is Route.Item, is Route.NotFound -> s.tab
            else -> mobileTab(route)
        }
        val stack = s.stack(tab)
        val entry = entryOf(route)
        val newStack = when {
            stack.last() == entry -> stack
            entry == rootOf(tab) -> listOf(rootOf(tab))
            route is Route.Search && (stack.last() as? NavEntry.Screen)?.route is Route.Search -> stack.dropLast(1) + entry
            else -> stack + entry
        }
        return s.copy(tab = tab, stacks = s.stacks + (tab to newStack))
    }

    /**
     * Back on the wide layout (the previous screen; false when there is none) or, with [narrow], one
     * screen back in the shown tab (false on its first screen: the system may leave the app then).
     */
    fun back(narrow: Boolean = false): Boolean {
        val s = mutableState.value
        if (narrow) {
            val stack = s.stack(s.tab)
            if (stack.size <= 1) return false
            wideBehind = true
            set(s.copy(stacks = s.stacks + (s.tab to stack.dropLast(1))))
            return true
        }
        return go(-1)
    }

    /** Forward on the wide layout (the screen Back left; false when there is none). */
    fun forward(): Boolean = go(1)

    /**
     * [steps] screens back (negative) or forward (positive) on the wide layout, as a browser's back / forward menu
     * does; false when there are fewer.
     */
    fun go(steps: Int): Boolean {
        val s = mutableState.value
        if (steps == 0) return false
        val next = if (steps < 0) {
            val n = -steps
            if (s.history.size <= n) return false
            s.copy(history = s.history.dropLast(n), forward = s.history.takeLast(n) + s.forward)
        } else {
            if (s.forward.size < steps) return false
            s.copy(history = s.history + s.forward.take(steps), forward = s.forward.drop(steps))
        }
        narrowBehind = true
        set(next)
        return true
    }

    /** The narrow top bar's back button ([NavState.back]): to the tab's first pane, or one screen back. */
    fun up(): Boolean {
        val s = mutableState.value
        val target = s.back ?: return false
        if (target.history) return back(narrow = true)
        val pane = target.pane ?: return false
        val root = NavEntry.Pane(pane)
        val tab = mobileTab(pane)
        val stack = s.stack(tab)
        // The pane is the tab's first screen: everything above it goes.
        val newStack = if (stack.first() == root) listOf(root) else listOf(rootOf(tab))
        wideBehind = true
        set(s.copy(tab = tab, stacks = s.stacks + (tab to newStack)))
        return true
    }

    /**
     * A bottom tab chosen (the web's `tabAction`, with a back stack per tab). [roomRef] is the room open
     * here, if any: the Room tab shows its room view ("This Room").
     */
    fun selectTab(tab: MobileTab, roomRef: String? = null) {
        val s = mutableState.value
        val stack = s.stack(tab)
        val root = rootOf(tab)
        val newStack: List<NavEntry> = when {
            tab == MobileTab.ROOM && roomRef != null -> {
                val thisRoom = NavEntry.Screen(Route.Room(roomRef))
                when {
                    s.tab == tab && stack.last() == thisRoom -> listOf(root)
                    s.tab == tab || stack.size <= 1 -> listOf(root, thisRoom)
                    else -> stack
                }
            }
            s.tab == tab -> listOf(root)
            else -> stack
        }
        wideBehind = true
        set(s.copy(tab = tab, stacks = s.stacks + (tab to newStack)))
    }

    /**
     * Exit Now Playing View (wide): back when the screen before it is one of the app's, else (opened
     * directly by a link) the room view of [ref].
     */
    fun exitNowPlaying(ref: String) {
        val s = mutableState.value
        if (s.route !is Route.NowPlaying) return
        if (s.canGoBack) back() else navigate(Route.Room(ref))
    }

    /**
     * [route] is gone (a deleted playlist): it leaves the wide history and every narrow back stack. When the wide
     * layout showed it, [fallback] shows instead (the web replaces it with All My Songs); a narrow tab that
     * showed it shows the screen below it.
     */
    fun forget(route: Route, fallback: Route) {
        val s = mutableState.value
        val shown = s.route == route
        var history = s.history.filter { it != route }
        if (shown || history.isEmpty()) {
            history = if (history.lastOrNull() == fallback) history else history + fallback
        }
        // Adjacent copies left where it was taken out are one screen.
        history = history.filterIndexed { i, r -> i == 0 || history[i - 1] != r }
        val forward = s.forward.filter { it != route }.let { f ->
            f.filterIndexed { i, r -> r != (if (i == 0) history.last() else f[i - 1]) }
        }
        val entry = NavEntry.Screen(route)
        val stacks = s.stacks.mapValues { (tab, stack) -> stack.filter { it != entry }.ifEmpty { listOf(rootOf(tab)) } }
        set(s.copy(history = history, forward = forward, stacks = stacks))
    }

    private fun set(s: NavState) {
        mutableState.value = s
        onChange?.invoke(s)
    }

    private companion object {
        /** A route's screen on the narrow layout: the Now Playing View is the Now Playing pane. */
        fun entryOf(route: Route): NavEntry = if (route is Route.NowPlaying) NavEntry.Pane(MobilePane.NOW) else NavEntry.Screen(route)

        /** [history] without its oldest screens beyond [MAX_HISTORY]. */
        fun capped(history: List<Route>): List<Route> = if (history.size > MAX_HISTORY) history.takeLast(MAX_HISTORY) else history

        fun initialStacks(start: Route): Map<MobileTab, List<NavEntry>> {
            val stacks = MobileTab.entries.associateWith { listOf(rootOf(it)) }.toMutableMap()
            val tab = mobileTab(start)
            val entry = entryOf(start)
            if (entry != rootOf(tab)) stacks[tab] = listOf(rootOf(tab), entry)
            return stacks
        }
    }
}

/** The top bar's back labels (the web's `mobileBack`). */
const val BACK_LIBRARY = "Library"
const val BACK_ROOMS = "Rooms"
const val BACK_ACCOUNT = "Account"
const val BACK = "Back"
