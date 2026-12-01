package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.nav.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The frame's rules, with the cases of the web's `panels.test.mjs`. */
class FrameRulesTest {
    @Test
    fun playerBarControlsForPeopleWhoMayControlTheRoomElseMuteAndHeart() {
        assertEquals(PlayerControls.LISTENER, playerControls(null))
        assertEquals(PlayerControls.LISTENER, playerControls(RoomStateYou()))
        assertEquals(PlayerControls.CONTROLS, playerControls(RoomStateYou(canSkip = true)))
        assertEquals(PlayerControls.LISTENER, playerControls(RoomStateYou(canSkip = true, restriction = RoomRestriction("ban"))))
        assertTrue(canHeart("user"))
        assertFalse(canHeart("guest"))
        assertFalse(canHeart("anonymous"))
    }

    @Test
    fun muteUntilEndOfSongUnmutesWhenAnotherEntryOrNothingIsCurrent() {
        val m = MuteState()
        assertFalse(m.current("e1"))
        m.muteUntilEndOf(null) // nothing playing: nothing to mute
        assertFalse(m.muted)
        m.muteUntilEndOf("e1")
        assertTrue(m.untilEndOfSong)
        assertTrue(m.current("e1"))
        assertFalse(m.current("e2"))
        m.muteUntilEndOf("e2")
        assertFalse(m.current(null))
        m.mute()
        assertTrue(m.current("e3"), "a plain mute stays")
        assertFalse(m.untilEndOfSong)
        m.toggle()
        assertFalse(m.muted)
        m.toggle()
        assertTrue(m.muted)
        m.unmute()
        assertFalse(m.muted)
    }

    @Test
    fun volume() {
        assertEquals(1.0, volumeGain(100.0))
        assertEquals(0.25, volumeGain(50.0))
        assertEquals(0.0, volumeGain(0.0))
        assertEquals(1.0, volumeGain(150.0))
        assertEquals(1.0, volumeGain(Double.NaN))
        assertEquals(100, parseVolume(null))
        assertEquals(100, parseVolume(""))
        assertEquals(100, parseVolume("abc"))
        assertEquals(42, parseVolume("42.4"))
        assertEquals(43, parseVolume("42.5"))
        assertEquals(0, parseVolume("-3"))
        assertEquals(100, parseVolume("300"))
    }

    @Test
    fun linksAndSearchAndPeople() {
        assertEquals(listOf("All My Songs", "Movies", "Shows", "Videos", "Uncategorized Items", "Liked Songs"), LIBRARY_LINKS.map { it.label })
        assertEquals(listOf("/songs", "/movies", "/shows", "/videos", "/uncategorized", "/liked"), LIBRARY_LINKS.map { it.route.path })
        assertEquals("/search?q=a%20b", searchRoute("  a b ").path)
        val actor = Actor("user", "u", "U")
        assertEquals("Requests-only", personModeText(PresentPerson(actor, mode = "remote")))
        assertEquals("Listening", personModeText(PresentPerson(actor, mode = "listen")))
        assertEquals("3 listening · 5 requests-only", presenceText(3, 5, 0))
        assertEquals("1 listening · 0 requests-only · +2 anonymous", presenceText(1, 0, 2))
    }

    @Test
    fun theAccountMenuByPermissions() {
        val plain = Me(kind = "user", id = "u")
        assertEquals(
            listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.DEBUG, AccountAction.LOG_OUT),
            accountMenu(plain),
        )
        val admin = Me(kind = "user", id = "u", permissions = listOf("admin.settings", "users.invite"))
        assertEquals(
            listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.INVITES, AccountAction.ADMINISTRATION,
                AccountAction.LOG_OUT),
            accountMenu(admin, debug = false),
        )
        assertTrue(canInvite(Me(kind = "user", permissions = listOf("admin.users"))))
        assertFalse(isAdmin(Me(kind = "guest", permissions = listOf("admin.users"))))
        assertEquals(listOf("Settings", "Rooms", "Encodes", "Invites", "Administration", "Send diagnostics", "Servers and accounts", "Debug", "Log out"), AccountAction.entries.map { it.label })
        assertEquals(Route.Account(Route.INVITES), AccountAction.INVITES.route)
        assertEquals(listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.DEBUG, AccountAction.LOG_OUT), accountMenu(null))
        // Debug mode (the user's preference) adds Send diagnostics.
        assertEquals(
            listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.SEND_DIAGNOSTICS, AccountAction.LOG_OUT),
            accountMenu(null, debug = false, diagnostics = true),
        )
        assertEquals(
            listOf(AccountAction.SETTINGS, AccountAction.ROOMS, AccountAction.ENCODES, AccountAction.SERVERS, AccountAction.DEBUG, AccountAction.LOG_OUT),
            accountMenu(null, servers = true),
        )
    }

    @Test
    fun durationsLikeTheWeb() {
        assertEquals("0:00", formatDuration(0.0))
        assertEquals("0:01", formatDuration(500.0))
        assertEquals("3:07", formatDuration(187_000.0))
        assertEquals("1:02:03", formatDuration(3_723_000.0))
        assertEquals("", formatDuration(null))
        assertEquals("", formatDuration(-1.0))
        assertEquals("", formatDuration(Double.NaN))
    }
}
