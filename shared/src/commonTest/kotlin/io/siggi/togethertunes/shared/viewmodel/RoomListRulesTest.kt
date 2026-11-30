package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.viewmodel.RoomListRules as R
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The web's `roomlist.test.mjs`, ported (the room page's path is [io.siggi.togethertunes.shared.nav.Route.Room]'s). */
class RoomListRulesTest {
    @Test
    fun labelsKnownValuesGetNamesUnknownOnesAreShownAsTheyAre() {
        assertEquals("Public", R.visibilityLabel("public"))
        assertEquals("Unlisted", R.visibilityLabel("unlisted"))
        assertEquals("Private", R.visibilityLabel("private"))
        assertEquals("secret", R.visibilityLabel("secret"))
        assertEquals("Request and approve", R.controlModeLabel("owner"))
        assertEquals("Request without approval", R.controlModeLabel("request"))
        assertEquals("Vote", R.controlModeLabel("vote"))
        assertEquals("Open (anyone can edit the queue)", R.controlModeLabel("open"))
        assertEquals("chaos", R.controlModeLabel("chaos"))
        assertEquals("Owner", R.roleLabel("owner"))
        assertEquals("Moderator", R.roleLabel("moderator"))
        assertEquals("Member", R.roleLabel("member"))
        assertEquals("", R.roleLabel(null))
    }

    @Test
    fun slugHintsFollowTheServersRulesBlankIsFine() {
        assertNull(R.slugProblem(""))
        assertNull(R.slugProblem("   "))
        assertNull(R.slugProblem("lounge"))
        assertNull(R.slugProblem(" Lounge-2 "), "trimmed and lower-cased like the server")
        assertNull(R.slugProblem("abc"))
        assertNull(R.slugProblem("a".repeat(40)))
        assertNotNull(R.slugProblem("ab"))
        assertNotNull(R.slugProblem("a".repeat(41)))
        assertNotNull(R.slugProblem("-room"))
        assertNotNull(R.slugProblem("room-"))
        assertNotNull(R.slugProblem("my room"))
        assertNotNull(R.slugProblem("röom"))
        assertNotNull(R.slugProblem("my_room"))
        assertNotNull(R.slugProblem("0190ABCD-ef01-7000-8000-000000000001"))
    }

    @Test
    fun createBodyNameTrimmedSlugNormalisedAndLeftOutWhenBlank() {
        assertEquals(CreateRoomBody("Lounge", null, "public", "vote"), R.createBody("  Lounge ", "", "public", "vote"))
        assertEquals(CreateRoomBody("Lounge", "my-room", "unlisted", "owner"), R.createBody("Lounge", " My-Room ", "unlisted", "owner"))
        assertNull(R.createBody("x", "   ", "private", "open").slug)
        val json = io.siggi.togethertunes.shared.api.model.ApiJson.encodeToString(CreateRoomBody.serializer(), R.createBody("x", "", "private", "open"))
        assertEquals("""{"name":"x","visibility":"private","controlMode":"open"}""", json, "no slug and never moveAloneSession")
    }

    @Test
    fun createErrorsMapToTheirFieldOthersAreFormWide() {
        assertEquals(CreateRoomField.NAME, R.fieldForError("invalid_name"))
        assertEquals(CreateRoomField.NAME, R.fieldForError("name_too_long"))
        assertEquals(CreateRoomField.SLUG, R.fieldForError("invalid_slug"))
        assertEquals(CreateRoomField.SLUG, R.fieldForError("slug_taken"))
        assertEquals(CreateRoomField.VISIBILITY, R.fieldForError("invalid_visibility"))
        assertEquals(CreateRoomField.CONTROL_MODE, R.fieldForError("invalid_control_mode"))
        assertNull(R.fieldForError("too_many_rooms"))
        assertNull(R.fieldForError("forbidden"))
        assertNull(R.fieldForError("network_error"))
    }

    @Test
    fun onlyUsersWithRoomsCreateGetTheForm() {
        assertTrue(R.canCreateRooms(Me(kind = "user", id = "u", permissions = listOf("rooms.create"))))
        assertFalse(R.canCreateRooms(Me(kind = "user", id = "u", permissions = listOf("library.upload"))))
        assertFalse(R.canCreateRooms(Me(kind = "guest", id = "g")))
        assertFalse(R.canCreateRooms(Me(kind = "anonymous", id = "")))
        assertFalse(R.canCreateRooms(Me(kind = "guest", id = "g", permissions = listOf("rooms.create"))))
        assertFalse(R.canCreateRooms(null))
    }

    @Test
    fun theEmptyLineSaysWhetherASearchFoundNothing() {
        assertEquals("No rooms yet.", R.emptyText(""))
        assertEquals("No room matches.", R.emptyText("jazz"))
    }
}
