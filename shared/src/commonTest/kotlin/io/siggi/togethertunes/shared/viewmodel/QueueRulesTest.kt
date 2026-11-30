package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.AutoplayStopped
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.api.model.PlayHistoryEntry
import io.siggi.togethertunes.shared.api.model.PlayHistoryRoom
import io.siggi.togethertunes.shared.api.model.PresentPerson
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRestriction
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.SkipVotes
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.nav.Route
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The right panel's rules, with the cases of the web's `panels.test.mjs`, `interactions.test.mjs` (queue entry
 * menus), `dragdrop.test.mjs` (who may move the queue), `alone.test.mjs` (Recents alone) and
 * `avatarletter.test.mjs`.
 */
class QueueRulesTest {
    private val me = Actor("user", "u1", "Me")
    private val other = Actor("user", "u2", "Other")

    private fun you(
        canVote: Boolean = true, canYoutube: Boolean = true, canModerate: Boolean = false, canRequestLibrary: Boolean = true,
        canRequest: Boolean = true, identified: Boolean = true, canSkip: Boolean = false, role: String? = null,
        restriction: RoomRestriction? = null,
    ) = RoomStateYou(
        role = role, identified = identified, canVote = canVote, canRequest = canRequest, canRequestLibrary = canRequestLibrary,
        canYoutube = canYoutube, canSkip = canSkip, canModerate = canModerate, restriction = restriction,
    )

    private fun state(
        controlMode: String = "vote", you: RoomStateYou = you(), suggestions: List<WaitingEntry> = emptyList(),
        skipVotes: SkipVotes? = null, alone: Boolean = false,
    ) = RoomState(
        version = 1, room = RoomInfo(id = "r", name = "R", controlMode = controlMode, alone = alone, you = you),
        timeline = Timeline("idle"), suggestions = suggestions, skipVotes = skipVotes,
    )

    private fun entry(
        id: String = "e1", section: String = "manual", addedBy: Actor? = null, status: String = "ready", source: String = "youtube",
        pinned: Boolean = false, yourVote: Int = 0,
    ) = WaitingEntry(id, status = status, item = RoomItem(id = "i$id", source = source), addedBy = addedBy, section = section, pinned = pinned, yourVote = yourVote)

    @Test
    fun suggestionsGoAboveForEditorsBelowForTheRest() {
        assertEquals(SuggestionsPlace.NONE, suggestionsPlace(state()))
        assertEquals(SuggestionsPlace.BELOW, suggestionsPlace(state(suggestions = listOf(entry("s")))))
        assertEquals(SuggestionsPlace.ABOVE, suggestionsPlace(state(you = you(canModerate = true), suggestions = listOf(entry("s")))))
    }

    @Test
    fun entryButtonsFollowTheRights() {
        val s = state()
        assertEquals(EntryButtons(vote = true, canVote = true, request = false, remove = false, retry = false), entryButtons(s, entry("a"), me))
        var b = entryButtons(s, entry("p", section = "autoplay"), me)
        assertFalse(b.vote)
        assertTrue(b.request)
        // the adder (for autoplay: whose playlist it came from) may remove
        assertTrue(entryButtons(s, entry("p", section = "autoplay", addedBy = me), me).remove)
        // moderators remove anything; open mode lets requesters remove
        assertTrue(entryButtons(state(you = you(canModerate = true)), entry("a"), me).remove)
        assertTrue(entryButtons(state("open"), entry("a"), me).remove)
        assertFalse(entryButtons(state("owner"), entry("a"), me).vote)
        // request mode: no votes, and only moderators or the adder remove
        assertFalse(entryButtons(state("request"), entry("a"), me).vote)
        assertFalse(entryButtons(state("request"), entry("a"), me).remove)
        assertTrue(entryButtons(state("request"), entry("a", addedBy = me), me).remove)
        // no library request right: no ↑ on From Playlist
        assertFalse(entryButtons(state(you = you(canRequestLibrary = false)), entry("p", section = "autoplay"), me).request)
        // read-only (banned / timed out): nothing but looking
        b = entryButtons(state(you = you(canModerate = true, restriction = RoomRestriction("timeout", 5))), entry("p", section = "autoplay"), me)
        assertEquals(listOf(false, false, false), listOf(b.canVote, b.request, b.remove))
        // retry: a failed entry fetched from a link, for moderators, or its requester who may still add links
        val failed = entry("f", status = "failed", addedBy = me)
        assertTrue(entryButtons(state(), failed, me).retry)
        assertFalse(entryButtons(state(you = you(canYoutube = false)), failed, me).retry)
        assertFalse(entryButtons(state(), entry("f", status = "failed", addedBy = me, source = "upload"), me).retry)
        assertFalse(entryButtons(state(), failed, null).retry)
    }

    @Test
    fun skipAndVoteToSkip() {
        assertTrue(canSkipNow(you(canSkip = true)))
        assertFalse(canSkipNow(you()))
        assertFalse(canSkipNow(you(canSkip = true, restriction = RoomRestriction("ban"))))
        assertFalse(canSkipNow(null))
        val s = state(skipVotes = SkipVotes("e", 1, 3))
        assertEquals(VoteSkipButton(true, true, "Vote to skip (1/3)"), voteSkip(s, true))
        assertFalse(voteSkip(s, false).show)
        assertFalse(voteSkip(state("owner", skipVotes = SkipVotes("e", 1, 3)), true).show)
        assertFalse(voteSkip(state(you = you(canVote = false), skipVotes = SkipVotes("e", 0, 1)), true).enabled)
        assertFalse(voteSkip(state(), true).show)
        assertEquals(listOf(EntryAction.SKIP, EntryAction.OPEN), nowPlayingMenu(you(canSkip = true)))
        assertEquals(listOf(EntryAction.OPEN), nowPlayingMenu(you()))
    }

    @Test
    fun queueEntryMenuVotePinRequestRemoveOpen() {
        val e = entry(addedBy = other, source = "upload")
        assertEquals(listOf(EntryAction.VOTE_UP, EntryAction.OPEN), entryMenu(state(you = you(canYoutube = false)), e, me, false))
        assertEquals(listOf(EntryAction.UNVOTE, EntryAction.OPEN), entryMenu(state(), e.copy(yourVote = 1), me, false))
        val mod = you(canModerate = true)
        assertEquals(listOf(EntryAction.VOTE_UP, EntryAction.PIN, EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state(you = mod), e, me, false))
        assertEquals(listOf(EntryAction.VOTE_UP, EntryAction.UNPIN, EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state(you = mod), e.copy(pinned = true), me, false))
        // no pin outside vote mode, nor on autoplay entries (they get "request it")
        assertEquals(listOf(EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state("open", mod), e, me, false))
        assertEquals(listOf(EntryAction.REQUEST, EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state(you = mod), e.copy(section = "autoplay"), me, false))
        // request mode: no votes or pins; moderators and the adder remove
        assertEquals(listOf(EntryAction.OPEN), entryMenu(state("request"), e, me, false))
        assertEquals(listOf(EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state("request"), e.copy(addedBy = me), me, false))
        assertEquals(listOf(EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state("request", mod), e, me, false))
        assertEquals(listOf(EntryAction.REMOVE, EntryAction.OPEN), entryMenu(state("open"), e.copy(addedBy = me), me, false))
        // read-only: no pin, no vote
        val banned = you(canModerate = true, restriction = RoomRestriction("ban"))
        assertTrue(entryMenu(state(you = banned), e, me, false).none { it == EntryAction.PIN || it == EntryAction.VOTE_UP })
        // suggestions
        assertEquals(listOf(EntryAction.ACCEPT, EntryAction.REJECT, EntryAction.OPEN), entryMenu(state("owner", mod), e, me, true))
        assertEquals(listOf(EntryAction.WITHDRAW, EntryAction.OPEN), entryMenu(state("owner"), e.copy(addedBy = me), me, true))
        assertEquals(listOf(EntryAction.OPEN), entryMenu(state("owner"), e, me, true))
        assertEquals("Pin to top", EntryAction.PIN.label)
    }

    @Test
    fun entryActionsMapToRoomSocketMessages() {
        assertEquals(buildJsonObject { put("type", "queue.pin"); put("entryId", "e"); put("pinned", true) }, entryMessage(EntryAction.PIN, "e"))
        assertEquals(buildJsonObject { put("type", "queue.pin"); put("entryId", "e"); put("pinned", false) }, entryMessage(EntryAction.UNPIN, "e"))
        assertEquals(buildJsonObject { put("type", "vote"); put("entryId", "e"); put("value", 1) }, entryMessage(EntryAction.VOTE_UP, "e"))
        assertEquals(buildJsonObject { put("type", "vote"); put("entryId", "e"); put("value", 0) }, entryMessage(EntryAction.UNVOTE, "e"))
        assertEquals(buildJsonObject { put("type", "queue.request"); put("entryId", "e") }, entryMessage(EntryAction.REQUEST, "e"))
        assertEquals(buildJsonObject { put("type", "queue.remove"); put("entryId", "e") }, entryMessage(EntryAction.REMOVE, "e"))
        assertEquals(buildJsonObject { put("type", "queue.remove"); put("entryId", "e") }, entryMessage(EntryAction.WITHDRAW, "e"))
        assertEquals(buildJsonObject { put("type", "suggest.accept"); put("entryId", "e") }, entryMessage(EntryAction.ACCEPT, "e"))
        assertEquals(buildJsonObject { put("type", "suggest.reject"); put("entryId", "e") }, entryMessage(EntryAction.REJECT, "e"))
        assertEquals(buildJsonObject { put("type", "queue.retry"); put("entryId", "e") }, entryMessage(EntryAction.RETRY, "e"))
        assertEquals(buildJsonObject { put("type", "next") }, entryMessage(EntryAction.SKIP, "e"))
        assertNull(entryMessage(EntryAction.OPEN, "e"))
    }

    @Test
    fun whoMayReorderTheQueue() {
        assertTrue(canMoveQueue(state("owner", you(canModerate = true))))
        assertFalse(canMoveQueue(state("owner")))
        assertTrue(canMoveQueue(state("request", you(canModerate = true))))
        assertFalse(canMoveQueue(state("request")))
        assertTrue(canMoveQueue(state("open")))
        assertFalse(canMoveQueue(state("open", you(identified = false))))
        assertFalse(canMoveQueue(state("open", you(canRequest = false))))
        assertTrue(canMoveQueue(state("open", you(canRequest = false, canModerate = true))))
        // never in vote mode, not even the owner
        assertFalse(canMoveQueue(state("vote", you(canModerate = true))))
        // read-only
        assertFalse(canMoveQueue(state("owner", you(canModerate = true, restriction = RoomRestriction("timeout")))))
        // alone: always
        assertTrue(canMoveQueue(state("owner", alone = true)))
        assertTrue("votes" in queueMoveRefusal(state("vote", you(canModerate = true))))
        assertTrue("owner and moderators" in queueMoveRefusal(state("owner")))
        assertTrue("right now" in queueMoveRefusal(state("owner", you(restriction = RoomRestriction("ban")))))
        val msg = queueMoveMessage(listOf("e1", "e2"), null, "manual")
        assertEquals(JsonNull, msg["beforeEntryId"])
        assertEquals(JsonPrimitive("manual"), msg["section"])
        assertEquals(JsonPrimitive("e9"), queueMoveMessage(listOf("e1"), "e9", "autoplay")["beforeEntryId"])
    }

    @Test
    fun autoplayStoppedSaysForHowLongNobodyWasThere() {
        assertNull(autoplayStoppedText(null))
        assertEquals("Autoplay stopped: nobody was here for 2 h", autoplayStoppedText(AutoplayStopped(1, "nobody", 120)))
        assertEquals("Autoplay stopped: nobody was here for 15 min", autoplayStoppedText(AutoplayStopped(1, "nobody", 15)))
        assertEquals("Autoplay stopped: nobody was here for 1 h 30 min", autoplayStoppedText(AutoplayStopped(1, "nobody", 90)))
        assertEquals("Autoplay stopped", autoplayStoppedText(AutoplayStopped(1, "somethingNew", 5)))
        assertEquals("0 min", formatMinutes(0.0))
        assertEquals("24 h", formatMinutes(1440.0))
    }

    @Test
    fun readOnlyNotice() {
        assertNull(restrictionText(null))
        assertEquals("You are banned here: you can listen, nothing else", restrictionText(RoomRestriction("ban")) { "x" })
        assertEquals("You are timed out until 5: you can listen, nothing else", restrictionText(RoomRestriction("timeout", 5)) { it.toString() })
    }

    // ---- The moderation menu ----

    private fun person(kind: String, id: String) = PresentPerson(Actor(kind, id, id, isGuest = kind == "guest"))
    private fun viewer(you: RoomStateYou = you(), actor: Actor? = me, adminUsers: Boolean = false) = PersonViewer(you, actor, adminUsers)

    @Test
    fun moderationMenuNothingForOneselfOrWithoutRights() {
        assertEquals(emptyList(), personActions(viewer(you(canModerate = true, role = "owner")), person("user", "u1"), "owner"))
        assertEquals(emptyList(), personActions(viewer(), person("user", "u2"), "member"))
        assertEquals(emptyList(), personActions(viewer(actor = null), person("guest", "g1"), "member"))
        assertFalse(mayModerate(viewer(), person("user", "u2")))
    }

    @Test
    fun moderationMenuTheOwner() {
        val owner = viewer(you(canModerate = true, role = "owner"))
        assertEquals(listOf(PersonAction.ADD_MODERATOR, PersonAction.TIMEOUT, PersonAction.BAN), personActions(owner, person("user", "u2"), "member"))
        assertEquals(listOf(PersonAction.REMOVE_MODERATOR, PersonAction.BAN), personActions(owner, person("user", "u2"), "moderator"))
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), personActions(owner, person("guest", "g1"), "member"))
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), personActions(owner, person("user", "u2"), null))
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), personActions(owner, person("user", "u2"), "banned"))
        assertTrue(mayModerate(owner, person("user", "u2")))
    }

    @Test
    fun moderationMenuModerators() {
        val mod = viewer(you(canModerate = true, role = "moderator"))
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), personActions(mod, person("user", "u2"), "member"))
        assertEquals(emptyList(), personActions(mod, person("user", "u2"), "moderator"))
        assertEquals(emptyList(), personActions(mod, person("user", "u2"), "owner"))
        assertEquals(listOf(PersonAction.TIMEOUT, PersonAction.BAN), personActions(mod, person("guest", "g1"), "member"))
        val restricted = viewer(you(canModerate = true, role = "moderator", restriction = RoomRestriction("timeout", 1)))
        assertEquals(emptyList(), personActions(restricted, person("user", "u2"), "member"))
    }

    @Test
    fun moderationMenuBanFromServer() {
        val admin = viewer(adminUsers = true)
        assertEquals(listOf(PersonAction.BAN_FROM_SERVER), personActions(admin, person("user", "u2"), "member"))
        assertEquals(emptyList(), personActions(admin, person("guest", "g1"), "member"))
        assertEquals(emptyList(), personActions(admin, person("user", "u1"), "member"))
        val ownerAdmin = viewer(you(canModerate = true, role = "owner"), adminUsers = true)
        assertEquals(
            listOf(PersonAction.ADD_MODERATOR, PersonAction.TIMEOUT, PersonAction.BAN, PersonAction.BAN_FROM_SERVER),
            personActions(ownerAdmin, person("user", "u2"), "member"),
        )
        assertEquals("Timeout…", PersonAction.TIMEOUT.label)
    }

    @Test
    fun timeoutLengthsAsTyped() {
        assertEquals(600_000L, parseDurationInput("10"))
        assertEquals(600_000L, parseDurationInput(" 10m "))
        assertEquals(30_000L, parseDurationInput("30s"))
        assertEquals(7_200_000L, parseDurationInput("2h"))
        assertEquals(86_400_000L, parseDurationInput("1d"))
        assertEquals(604_800_000L, parseDurationInput("1w"))
        assertEquals(5_400_000L, parseDurationInput("1h 30m"))
        assertEquals(129_600_000L, parseDurationInput("1d12h"))
        assertEquals(5_400_000L, parseDurationInput("1.5h"))
        assertEquals(7_200_000L, parseDurationInput("2 hours"))
        assertEquals(900_000L, parseDurationInput("15 MIN"))
        for (bad in listOf("", "abc", "10x", "-5", "0", "0.5s", "11000d", "m", "1h foo")) {
            assertNull(parseDurationInput(bad), bad)
        }
        assertEquals(MIN_TIMEOUT_MS, parseDurationInput("1s"))
        assertEquals(MAX_TIMEOUT_MS, parseDurationInput("3650d"))
    }

    // ---- Recents alone ----

    @Test
    fun recentsAloneThePlayHistorySongsFromRoomsSayWhichRoom() {
        val item = ItemSummary("i", "audio", "T", source = "upload", status = "ready", mediaType = "song")
        val alone = PlayHistoryEntry("1", 1, item)
        val inRoom = PlayHistoryEntry("2", 2, item, PlayHistoryRoom("r1", "Lounge"))
        val gone = PlayHistoryEntry("3", 3, item, PlayHistoryRoom(null, "Old"))
        assertEquals("", historyPlace(alone))
        assertEquals("in Lounge", historyPlace(inRoom))
        assertEquals("in Old (deleted)", historyPlace(gone))
        assertEquals("in a room", historyPlace(inRoom.copy(room = PlayHistoryRoom("r", ""))))
        assertNull(historyRoomRoute(alone))
        assertEquals(Route.Room("r1"), historyRoomRoute(inRoom))
        assertNull(historyRoomRoute(gone))
    }

    // ---- Letter avatars ----

    @Test
    fun avatarLetters() {
        assertEquals("A", avatarLetter("alice"))
        assertEquals("B", avatarLetter("Bob"))
        assertEquals("4", avatarLetter("42 guests"))
        assertEquals("C", avatarLetter("   carol"))
        assertEquals("D", avatarLetter("\"(dave)\""))
        assertEquals("E", avatarLetter("🎵🎶 eve"))
        assertEquals("F", avatarLetter("👨‍👩‍👧 family"))
        assertEquals("O", avatarLetter("1️⃣ one"))
        assertEquals("Z", avatarLetter("__-- ~zed"))
        assertEquals("É", avatarLetter("éloïse"))
        assertEquals("Ø", avatarLetter("øystein"))
        assertEquals("Å", avatarLetter("ångström"))
        assertEquals("I", avatarLetter("istanbul"))
        assertEquals("ß", avatarLetter("ßtraße"))
        assertEquals("山", avatarLetter("山田"))
        assertEquals("김", avatarLetter("김민준"))
        assertEquals("А", avatarLetter("алиса"))
        assertEquals("Ω", avatarLetter("ωmega"))
        assertEquals("?", avatarLetter(""))
        assertEquals("?", avatarLetter(null))
        assertEquals("?", avatarLetter("   "))
        assertEquals("?", avatarLetter("🎵🎶!!"))
    }

    @Test
    fun theSameIdAlwaysGetsTheSameColourInRange() {
        val id = "0192f7a2-1c3b-7e4f-9a8b-123456789abc"
        assertEquals(avatarColourIndex(id), avatarColourIndex(id))
        assertEquals(0x811c9dc5L, idHash(""))
        val seen = HashSet<Int>()
        for (i in 0 until 200) {
            val c = avatarColourIndex("0192f7a2-1c3b-7e4f-9a8b-" + i.toString().padStart(12, '0'))
            assertTrue(c in 0 until AvatarPalette.size)
            seen += c
        }
        assertEquals(AvatarPalette.size, seen.size)
        assertEquals(AvatarPalette.light.size, AvatarPalette.dark.size)
    }
}
