package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.nav.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The narrow tabs' rules (`mobile.test.mjs`) and the back stacks of both layouts. */
class NavigatorTest {
    private fun screen(r: Route) = NavEntry.Screen(r)
    private fun pane(p: MobilePane) = NavEntry.Pane(p)

    @Test
    fun theLayoutSwitchesBelow800() {
        assertEquals(800, NARROW_MAX_WIDTH)
        assertTrue(isNarrow(799.9f))
        assertFalse(isNarrow(800f))
    }

    @Test
    fun fiveBottomTabsInTheDrawingsOrder() {
        assertEquals(listOf("Library", "Now Playing", "Room", "Search", "Account"), MobileTab.entries.map { it.label })
        assertEquals(listOf("Library", "Now Playing", "Room", "Account"), MobilePane.entries.map { it.title })
    }

    @Test
    fun eachScreenBelongsToATab() {
        assertEquals(MobileTab.LIBRARY, mobileTab(Route.Songs))
        assertEquals(MobileTab.LIBRARY, mobileTab(Route.Playlist("p")))
        assertEquals(MobileTab.SEARCH, mobileTab(Route.Search("x")))
        assertEquals(MobileTab.LIBRARY, mobileTab(Route.Item("i")))
        assertEquals(MobileTab.ROOM, mobileTab(Route.Room("a")))
        assertEquals(MobileTab.ROOM, mobileTab(Route.Rooms))
        assertEquals(MobileTab.ROOM, mobileTab(Route.RoomManage("a")))
        assertEquals(MobileTab.NOW, mobileTab(Route.NowPlaying("a")))
        for (r in listOf(Route.Account(), Route.Admin, Route.Encodes)) assertEquals(MobileTab.ACCOUNT, mobileTab(r), r.toString())
        assertEquals(MobileTab.ROOM, mobileTab(MobilePane.ROOMS))
        assertEquals(MobileTab.NOW, mobileTab(MobilePane.NOW))
    }

    @Test
    fun theBackButtonListsToTheLibraryRoomsToTheRoomListAccountPagesToTheAccountMenu() {
        assertEquals(BackTarget("Library", pane = MobilePane.LIBRARY), mobileBack(screen(Route.Playlist("p"))))
        assertEquals(BackTarget("Library", pane = MobilePane.LIBRARY), mobileBack(screen(Route.Show("The Show"))))
        assertEquals(MobileTab.LIBRARY, mobileTab(Route.Show("The Show")))
        assertNull(mobileBack(screen(Route.Search("x"))))
        assertEquals(BackTarget("Rooms", pane = MobilePane.ROOMS), mobileBack(screen(Route.Room("a"))))
        assertEquals(BackTarget("Account", pane = MobilePane.ACCOUNT), mobileBack(screen(Route.Admin)))
        assertEquals(BackTarget("Back", history = true), mobileBack(screen(Route.Item("i"))))
        assertEquals(BackTarget("Back", history = true), mobileBack(screen(Route.RoomManage("a"))))
        assertEquals(BackTarget("Back", history = true), mobileBack(screen(Route.NotFound("/nope"))))
        for (p in MobilePane.entries) assertNull(mobileBack(pane(p)), p.name)
    }

    @Test
    fun theRoomTabsSubTabs() {
        assertEquals(RoomSubTab.THIS_ROOM, roomSubTab(screen(Route.Room("a"))))
        assertEquals(RoomSubTab.THIS_ROOM, roomSubTab(screen(Route.RoomManage("a"))))
        assertEquals(RoomSubTab.ROOMS, roomSubTab(screen(Route.Rooms)))
        assertEquals(RoomSubTab.ROOMS, roomSubTab(pane(MobilePane.ROOMS)))
        assertNull(roomSubTab(screen(Route.Songs)))
        assertNull(roomSubTab(pane(MobilePane.NOW)))
        assertEquals(listOf("Rooms", "This Room"), RoomSubTab.entries.map { it.label })
    }

    @Test
    fun wideHistoryPushesAndPops() {
        val n = Navigator()
        assertEquals(Route.Songs, n.state.value.route)
        assertFalse(n.back())
        n.navigate(Route.Liked)
        n.navigate(Route.Liked) // the screen shown: not pushed again
        n.navigate(Route.Item("i"))
        assertEquals(listOf(Route.Songs, Route.Liked, Route.Item("i")), n.state.value.history)
        assertTrue(n.back())
        assertEquals(Route.Liked, n.state.value.route)
        assertTrue(n.back())
        assertFalse(n.back())
    }

    @Test
    fun exitNowPlayingGoesBackOrShowsTheRoomViewWhenOpenedDirectly() {
        val n = Navigator()
        n.navigate(Route.Room("a"))
        n.navigate(Route.NowPlaying("a"))
        n.exitNowPlaying("a")
        assertEquals(Route.Room("a"), n.state.value.route)
        val direct = Navigator(Route.NowPlaying("a"))
        direct.exitNowPlaying("a")
        assertEquals(listOf(Route.NowPlaying("a"), Route.Room("a")), direct.state.value.history)
        // not on the view: nothing happens
        direct.exitNowPlaying("a")
        assertEquals(Route.Room("a"), direct.state.value.route)
    }

    @Test
    fun narrowTabsKeepAStackEach() {
        val n = Navigator()
        val s0 = n.state.value
        assertEquals(MobileTab.LIBRARY, s0.tab)
        assertEquals(listOf(pane(MobilePane.LIBRARY), screen(Route.Songs)), s0.stack(MobileTab.LIBRARY))
        n.navigate(Route.Playlist("p"))
        n.navigate(Route.Item("i"))
        assertEquals(listOf(pane(MobilePane.LIBRARY), screen(Route.Songs), screen(Route.Playlist("p")), screen(Route.Item("i"))),
            n.state.value.stack(MobileTab.LIBRARY))
        assertEquals(BackTarget("Back", history = true), n.state.value.back)
        // another tab: its own stack; the library's stays
        n.navigate(Route.Room("a"))
        assertEquals(MobileTab.ROOM, n.state.value.tab)
        assertEquals(listOf(pane(MobilePane.ROOMS), screen(Route.Room("a"))), n.state.value.stack(MobileTab.ROOM))
        assertEquals(RoomSubTab.THIS_ROOM, n.state.value.roomSubTab)
        // an item page opens in the tab shown
        n.navigate(Route.Item("j"))
        assertEquals(MobileTab.ROOM, n.state.value.tab)
        assertEquals(screen(Route.Item("j")), n.state.value.top)
        assertTrue(n.back(narrow = true))
        assertEquals(screen(Route.Room("a")), n.state.value.top)
        n.selectTab(MobileTab.LIBRARY)
        assertEquals(screen(Route.Item("i")), n.state.value.top, "kept as it was")
        // the top bar's back: one screen back, then to the library's pane
        assertTrue(n.up())
        assertEquals(screen(Route.Playlist("p")), n.state.value.top)
        assertTrue(n.up())
        assertEquals(listOf(pane(MobilePane.LIBRARY)), n.state.value.stack(MobileTab.LIBRARY))
        assertFalse(n.up(), "a tab's first screen has no back button")
        assertFalse(n.back(narrow = true))
    }

    @Test
    fun choosingTheShownTabAgainGoesToItsFirstScreen() {
        val n = Navigator()
        n.navigate(Route.Admin)
        assertEquals(MobileTab.ACCOUNT, n.state.value.tab)
        n.selectTab(MobileTab.ACCOUNT)
        assertEquals(listOf(pane(MobilePane.ACCOUNT)), n.state.value.stack(MobileTab.ACCOUNT))
        n.selectTab(MobileTab.SEARCH)
        assertEquals(screen(Route.Search()), n.state.value.top)
        n.navigate(Route.Search("a"))
        n.navigate(Route.Search("b")) // the search screen's query changes in place (it has no back button)
        assertEquals(listOf(screen(Route.Search("b"))), n.state.value.stack(MobileTab.SEARCH))
        n.navigate(Route.Item("i"))
        assertEquals(listOf(screen(Route.Search("b")), screen(Route.Item("i"))), n.state.value.stack(MobileTab.SEARCH))
        n.navigate(Route.Search("c")) // under an item page: pushed, so Back returns to the item
        assertEquals(screen(Route.Search("c")), n.state.value.top)
        assertEquals(3, n.state.value.stack(MobileTab.SEARCH).size)
        n.navigate(Route.Search()) // the search screen itself: back to the tab's first screen
        assertEquals(listOf(screen(Route.Search())), n.state.value.stack(MobileTab.SEARCH))
    }

    @Test
    fun theRoomTabShowsThisRoomWhileARoomIsOpen() {
        val n = Navigator()
        // without a room: the room list
        n.selectTab(MobileTab.ROOM)
        assertEquals(pane(MobilePane.ROOMS), n.state.value.top)
        assertEquals(RoomSubTab.ROOMS, n.state.value.roomSubTab)
        n.selectTab(MobileTab.LIBRARY)
        // with one: This Room
        n.selectTab(MobileTab.ROOM, roomRef = "a")
        assertEquals(screen(Route.Room("a")), n.state.value.top)
        // chosen again on the room view: the room list
        n.selectTab(MobileTab.ROOM, roomRef = "a")
        assertEquals(pane(MobilePane.ROOMS), n.state.value.top)
        // and again: This Room
        n.selectTab(MobileTab.ROOM, roomRef = "a")
        assertEquals(screen(Route.Room("a")), n.state.value.top)
        // from another tab with something deeper in the Room tab: shown as it was
        n.navigate(Route.Item("i"))
        n.selectTab(MobileTab.LIBRARY)
        n.selectTab(MobileTab.ROOM, roomRef = "a")
        assertEquals(screen(Route.Item("i")), n.state.value.top)
    }

    @Test
    fun nowPlayingIsTheNowTabsPane() {
        val n = Navigator()
        n.navigate(Route.NowPlaying("a"))
        assertEquals(MobileTab.NOW, n.state.value.tab)
        assertEquals(listOf(pane(MobilePane.NOW)), n.state.value.stack(MobileTab.NOW))
        assertEquals(Route.NowPlaying("a"), n.state.value.route, "the wide layout's Now Playing View")
        assertNull(n.state.value.back)
        val direct = Navigator(Route.NowPlaying("a"))
        assertEquals(MobileTab.NOW, direct.state.value.tab)
        assertEquals(listOf(pane(MobilePane.NOW)), direct.state.value.stack(MobileTab.NOW))
    }

    @Test
    fun aRoomLinkUpFromTheRoomViewGoesToTheRoomList() {
        val n = Navigator(Route.Room("a"))
        assertEquals(listOf(pane(MobilePane.ROOMS), screen(Route.Room("a"))), n.state.value.stack(MobileTab.ROOM))
        assertEquals(BackTarget("Rooms", pane = MobilePane.ROOMS), n.state.value.back)
        assertTrue(n.up())
        assertEquals(pane(MobilePane.ROOMS), n.state.value.top)
        var seen = 0
        n.onChange = { seen++ }
        n.navigate(Route.Rooms)
        assertEquals(1, seen)
        assertEquals(BackTarget("Rooms", pane = MobilePane.ROOMS), n.state.value.back)
    }
    @Test
    fun theBarTitleShowsOnceTheLargeTitleScrolledUnderTheBar() {
        // mobile.test.mjs showBarTitle
        assertTrue(showBarTitle(null, 56f), "no large title: always")
        assertFalse(showBarTitle(120f, 56f))
        assertTrue(showBarTitle(56f, 56f))
        assertTrue(showBarTitle(-10f, 56f))
    }

    @Test
    fun backFollowsTheLayoutShown() {
        val n = Navigator()
        n.navigate(Route.Playlist("p"))
        assertTrue(n.state.value.canGoBackHere, "wide: the history")
        n.selectTab(MobileTab.SEARCH)
        assertTrue(n.state.value.canGoBack)
        assertFalse(n.state.value.canGoBackNarrow, "the search screen is the Search tab's first")
        n.setNarrow(true)
        assertTrue(n.state.value.narrow)
        assertFalse(n.state.value.canGoBackHere)
        n.selectTab(MobileTab.LIBRARY)
        assertTrue(n.state.value.canGoBackHere, "Library pane, then the playlist")
    }

    @Test
    fun goingWideCatchesUpWithTheNarrowTabs() {
        val n = Navigator()
        n.setNarrow(true)
        n.navigate(Route.Playlist("p"))
        n.selectTab(MobileTab.SEARCH)
        n.navigate(Route.Search("abc"))
        n.selectTab(MobileTab.ACCOUNT)
        n.navigate(Route.Encodes)
        n.selectTab(MobileTab.LIBRARY)
        assertEquals(Route.Encodes, n.state.value.route)
        // the narrow screen is the playlist: the wide layout shows it too
        n.setNarrow(false)
        assertEquals(Route.Playlist("p"), n.state.value.route)
        assertEquals(listOf(Route.Songs, Route.Playlist("p"), Route.Search("abc"), Route.Encodes, Route.Playlist("p")), n.state.value.history)
        // a pane without a wide screen: the wide screen stays
        n.setNarrow(true)
        n.up()
        assertEquals(pane(MobilePane.LIBRARY), n.state.value.top)
        n.setNarrow(false)
        assertEquals(Route.Playlist("p"), n.state.value.route)
        // the Now Playing pane: the room's Now Playing View
        n.setNarrow(true)
        n.selectTab(MobileTab.NOW)
        n.setNarrow(false, Route.NowPlaying("lounge"))
        assertEquals(Route.NowPlaying("lounge"), n.state.value.route)
        // without a room: nothing to show
        n.setNarrow(true)
        n.selectTab(MobileTab.LIBRARY)
        n.selectTab(MobileTab.NOW)
        n.setNarrow(false, null)
        assertEquals(Route.NowPlaying("lounge"), n.state.value.route)
    }

    @Test
    fun goingNarrowCatchesUpWithTheWideBack() {
        val n = Navigator()
        n.navigate(Route.Playlist("p"))
        n.navigate(Route.Search("x"))
        n.back()
        assertEquals(Route.Playlist("p"), n.state.value.route)
        assertEquals(MobileTab.SEARCH, n.state.value.tab, "the narrow tabs haven't moved yet")
        n.setNarrow(true)
        assertEquals(MobileTab.LIBRARY, n.state.value.tab)
        assertEquals(screen(Route.Playlist("p")), n.state.value.top)
        assertEquals(listOf(pane(MobilePane.LIBRARY), screen(Route.Songs), screen(Route.Playlist("p"))), n.state.value.stack(MobileTab.LIBRARY))
        // nothing moved on the wide layout alone: going narrow again changes nothing
        n.setNarrow(false)
        n.setNarrow(true)
        n.up()
        n.setNarrow(false)
        n.navigate(Route.Songs)
        n.setNarrow(true)
        assertEquals(listOf(pane(MobilePane.LIBRARY), screen(Route.Songs)), n.state.value.stack(MobileTab.LIBRARY))
    }

    @Test
    fun aDeletedPlaylistLeavesTheHistoryAndTheStacks() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Playlist("p1"))
        nav.navigate(Route.Movies)
        nav.navigate(Route.Playlist("p1"))
        nav.forget(Route.Playlist("p1"), Route.Songs)
        var s = nav.state.value
        assertEquals(listOf(Route.Songs, Route.Movies, Route.Songs), s.history, "shown: All My Songs instead")
        assertEquals(listOf(NavEntry.Pane(MobilePane.LIBRARY), NavEntry.Screen(Route.Songs), NavEntry.Screen(Route.Movies)), s.stack(MobileTab.LIBRARY))
        // not shown: it only goes
        nav.navigate(Route.Playlist("p2"))
        nav.navigate(Route.Liked)
        nav.forget(Route.Playlist("p2"), Route.Songs)
        s = nav.state.value
        assertEquals(Route.Liked, s.route)
        assertEquals(listOf(Route.Songs, Route.Movies, Route.Songs, Route.Liked), s.history)
        // the last screen: the fallback stays
        val only = Navigator(Route.Playlist("p3"))
        only.forget(Route.Playlist("p3"), Route.Songs)
        assertEquals(listOf(Route.Songs), only.state.value.history)
        assertEquals(listOf(NavEntry.Pane(MobilePane.LIBRARY)), only.state.value.stack(MobileTab.LIBRARY))
    }

    @Test
    fun backMovesTheScreenToForwardAndForwardMovesItBack() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.navigate(Route.Liked)
        assertFalse(nav.state.value.canGoForward)
        assertTrue(nav.back())
        var s = nav.state.value
        assertEquals(Route.Movies, s.route)
        assertEquals(listOf(Route.Liked), s.forward)
        assertTrue(s.canGoForward)
        assertTrue(nav.back())
        s = nav.state.value
        assertEquals(Route.Songs, s.route)
        assertEquals(listOf(Route.Movies, Route.Liked), s.forward, "the next screen first")
        assertFalse(s.canGoBack)
        assertFalse(nav.back(), "nothing before the first screen")
        assertTrue(nav.forward())
        s = nav.state.value
        assertEquals(Route.Movies, s.route)
        assertEquals(listOf(Route.Songs, Route.Movies), s.history)
        assertEquals(listOf(Route.Liked), s.forward)
        assertTrue(nav.forward())
        assertEquals(listOf(Route.Songs, Route.Movies, Route.Liked), nav.state.value.history)
        assertFalse(nav.forward(), "nothing after the last screen")
        assertFalse(nav.state.value.canGoForward)
    }

    @Test
    fun aNewNavigationClearsForward() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.navigate(Route.Liked)
        nav.back()
        nav.back()
        nav.navigate(Route.Shows)
        var s = nav.state.value
        assertEquals(listOf(Route.Songs, Route.Shows), s.history)
        assertEquals(emptyList(), s.forward)
        // The screen already shown isn't a new navigation: forward stays.
        nav.back()
        nav.navigate(Route.Songs)
        s = nav.state.value
        assertEquals(listOf(Route.Songs), s.history)
        assertEquals(listOf(Route.Shows), s.forward)
    }

    @Test
    fun goJumpsSeveralScreensLikeABrowsersMenu() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.navigate(Route.Shows)
        nav.navigate(Route.Liked)
        assertEquals(listOf(Route.Shows, Route.Movies, Route.Songs), nav.state.value.backList, "the previous screen first")
        assertTrue(nav.go(-2))
        var s = nav.state.value
        assertEquals(Route.Movies, s.route)
        assertEquals(listOf(Route.Shows, Route.Liked), s.forward)
        assertFalse(nav.go(-2), "only one screen before")
        assertFalse(nav.go(3), "only two screens after")
        assertFalse(nav.go(0))
        assertTrue(nav.go(2))
        s = nav.state.value
        assertEquals(Route.Liked, s.route)
        assertEquals(emptyList(), s.forward)
    }

    @Test
    fun replaceTakesTheShownScreensPlaceAndKeepsForward() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Room("a"))
        nav.navigate(Route.RoomManage("a"))
        nav.navigate(Route.Liked)
        nav.back()
        // Manage Room shows; the room is deleted: All My Songs in its place.
        nav.navigate(Route.Songs, replace = true)
        var s = nav.state.value
        assertEquals(listOf(Route.Songs, Route.Room("a"), Route.Songs), s.history)
        assertEquals(listOf(Route.Liked), s.forward, "replaceState keeps the forward list")
        assertEquals(MobileTab.LIBRARY, s.tab)
        assertEquals(listOf(pane(MobilePane.ROOMS), screen(Route.Room("a"))), s.stack(MobileTab.ROOM), "the replaced screen leaves its tab")
        assertEquals(screen(Route.Songs), s.top)
        // A replace that lands on the screen before it: one screen, not two.
        nav.navigate(Route.Room("a"), replace = true)
        s = nav.state.value
        assertEquals(listOf(Route.Songs, Route.Room("a")), s.history)
        // On the first screen there is nothing below it: it just changes.
        val first = Navigator(Route.Songs)
        first.navigate(Route.Movies, replace = true)
        assertEquals(listOf(Route.Movies), first.state.value.history)
        assertFalse(first.state.value.canGoBack)
    }

    @Test
    fun theHistoryKeepsAtMostFiftyScreens() {
        assertEquals(50, MAX_HISTORY)
        val nav = Navigator(Route.Songs)
        for (i in 1..60) nav.navigate(Route.Playlist("p$i"))
        var s = nav.state.value
        assertEquals(MAX_HISTORY, s.history.size)
        assertEquals(Route.Playlist("p11"), s.history.first(), "the oldest went")
        assertEquals(Route.Playlist("p60"), s.route)
        // All the way back and forward again: nothing is lost on the way.
        assertTrue(nav.go(-(MAX_HISTORY - 1)))
        s = nav.state.value
        assertEquals(Route.Playlist("p11"), s.route)
        assertEquals(MAX_HISTORY - 1, s.forward.size)
        assertFalse(nav.back())
        assertTrue(nav.go(MAX_HISTORY - 1))
        assertEquals(Route.Playlist("p60"), nav.state.value.route)
    }

    @Test
    fun forwardOnTheWideLayoutIsCaughtUpByTheNarrowOne() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Movies)
        nav.back()
        nav.forward()
        nav.setNarrow(true)
        assertEquals(screen(Route.Movies), nav.state.value.top)
        // Going wide pushes the narrow screen: a new navigation, so forward goes.
        nav.setNarrow(false)
        nav.back()
        assertTrue(nav.state.value.canGoForward)
        nav.setNarrow(true)
        // The Search tab on the narrow layout alone; going wide pushes its screen.
        nav.selectTab(MobileTab.SEARCH)
        nav.setNarrow(false)
        val s = nav.state.value
        assertEquals(listOf(Route.Songs, Route.Search()), s.history)
        assertFalse(s.canGoForward)
    }

    @Test
    fun aDeletedPlaylistLeavesTheForwardListToo() {
        val nav = Navigator(Route.Songs)
        nav.navigate(Route.Playlist("p1"))
        nav.navigate(Route.Movies)
        nav.navigate(Route.Playlist("p1"))
        nav.navigate(Route.Liked)
        nav.go(-3)
        nav.forget(Route.Playlist("p1"), Route.Songs)
        val s = nav.state.value
        assertEquals(listOf(Route.Songs), s.history)
        assertEquals(listOf(Route.Movies, Route.Liked), s.forward)
    }
}
