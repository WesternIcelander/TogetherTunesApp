package io.siggi.togethertunes.shared.api.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The models parse what a real server sent ([ServerSamples]). */
class ServerSamplesTest {
    private inline fun <reified T> decode(text: String): T = ApiJson.decodeFromString<T>(text)

    @Test
    fun libraryPage() {
        val page = decode<CursorPage<LibraryEntry>>(ServerSamples.LIBRARY_PAGE)
        assertEquals(3, page.items.size)
        assertEquals("1795892602788_01a2238a-67a3-7b4b-82ff-7f6664cfa3a8", page.nextCursor)
        val first = page.items[0]
        assertEquals("Headerless MP3", first.item.title)
        assertEquals("Test Artist", first.item.artist)
        assertEquals(ItemKind.AUDIO, first.item.kind)
        assertEquals(ItemSource.UPLOAD, first.item.source)
        assertEquals(ItemStatus.READY, first.item.status)
        assertEquals(MediaType.AUDIO, first.item.mediaType)
        assertEquals(5041L, first.item.durationMs)
        assertEquals(1, first.item.mediaVersion)
        assertEquals(1795892603214L, first.addedAt)
        assertEquals("upload", first.via)
        // Missing optional fields get their defaults.
        assertNull(page.items[1].item.artist)
        assertNull(page.items[1].item.album)
        assertEquals(MediaType.UNCATEGORIZED, page.items[1].item.mediaType)
    }

    @Test
    fun searchPage() {
        val page = decode<CursorPage<SearchResult>>(ServerSamples.SEARCH_PAGE)
        assertEquals(2, page.items.size)
        assertTrue(page.items.all { it.inYourLibrary })
        assertEquals("1_01a2238a-67a3-7b4b-82ff-7f6664cfa3a8", page.nextCursor)
    }

    @Test
    fun itemDetails() {
        val item = decode<ItemDetails>(ServerSamples.ITEM_AUDIO_WITH_COVER)
        assertEquals("Test Tone With Cover", item.title)
        assertTrue(item.hasCover)
        assertTrue(item.you.inLibrary)
        assertTrue(item.you.canEdit)
        assertFalse(item.you.canRetry)
        assertFalse(item.you.canLookUp) // only sent when true
        assertEquals(ItemTrim(videoStartMs = 0, originalMs = 4000), item.trim)
        assertEquals(emptyList(), item.links)
        assertEquals(emptyList(), item.artists)
        assertNull(item.undo)
        assertNull(item.pinned)

        val episode = decode<ItemDetails>(ServerSamples.ITEM_SHOW_EPISODE)
        assertEquals(MediaType.SHOW, episode.mediaType)
        assertEquals(ShowInfo(name = "Test Show", season = 1, episode = 2), episode.show)
        assertEquals(60, episode.trim?.firstGopFrames)
    }

    @Test
    fun playlists() {
        val page = decode<CursorPage<Playlist>>(ServerSamples.PLAYLISTS_PAGE)
        assertEquals(listOf("Liked Songs", "Test Playlist"), page.items.map { it.name })
        assertEquals(PlaylistBuiltin.LIKES, page.items[0].builtin)
        assertNull(page.items[1].builtin)
        assertEquals(4, page.items[1].entryCount)
        assertNull(page.nextCursor)

        val playlist = decode<PlaylistWithEntries>(ServerSamples.PLAYLIST)
        assertEquals("Test Playlist", playlist.name)
        assertEquals(4, playlist.entries.size)
        assertEquals("Landscape Music Video", playlist.entries[2].item.title)
        assertEquals(MediaType.MUSIC_VIDEO, playlist.entries[2].item.mediaType)
        assertEquals(1L, playlist.version)
        assertEquals(page.items[1], playlist.playlist)

        val likes = decode<PlaylistWithEntries>(ServerSamples.LIKES)
        assertEquals(PlaylistBuiltin.LIKES, likes.builtin)
        assertEquals(2, likes.entries.size)
    }

    @Test
    fun rooms() {
        val page = decode<CursorPage<Room>>(ServerSamples.ROOMS_PAGE)
        val room = page.items.single()
        assertEquals("testroom", room.slug)
        assertEquals(0, room.listeners)
        assertEquals("Alice", room.owner.name)
        assertEquals(ActorKind.USER, room.owner.kind)
        assertEquals(ControlMode.VOTE, room.controlMode)
        assertEquals(RoomRole.OWNER, room.you.role)
        assertTrue(room.you.canEdit)
        assertNull(room.you.restriction)
        // Every setting, nested groups included.
        val s = room.settings
        assertEquals(RoomSettings(), s)
        assertEquals(0.5, s.voteSkipThreshold.fraction)
        assertEquals(EstimatedDelays(rtmp = 5000, ts = 2000, hls = 8000, mp3 = 3000), s.estimatedDelayMs)

        val one = decode<Room>(ServerSamples.ROOM)
        assertNull(one.listeners) // only in the list
        assertEquals(room.copy(listeners = null), one)
    }

    @Test
    fun histories() {
        val roomHistory = decode<RoomHistoryPage>(ServerSamples.ROOM_HISTORY_PAGE)
        assertEquals(10, roomHistory.noRepeatWindow)
        val row = roomHistory.items.single()
        assertEquals("skipped", row.state)
        assertEquals("library", row.via)
        assertEquals(true, row.inYourLibrary)
        assertTrue(row.recentlyPlayed)
        assertEquals("Alice", row.addedBy?.name)
        assertEquals("Portrait Music Video", row.item.title)

        val mine = decode<CursorPage<PlayHistoryEntry>>(ServerSamples.PLAY_HISTORY_PAGE)
        assertEquals(2, mine.items.size)
        assertEquals(PlaySource.ROOM, mine.items[0].source)
        assertEquals(PlayHistoryRoom(id = "01a2238a-64f7-7380-baa7-a4d1b78a3e33", name = "Test Room"), mine.items[0].room)
        assertTrue(mine.items[0].playedAt > mine.items[1].playedAt)
    }

    @Test
    fun errors() {
        assertEquals(ApiError("item_not_found", "No such item"), decode<ApiErrorBody>(ServerSamples.ERROR_NOT_FOUND).error)
        assertEquals("not_authenticated", decode<ApiErrorBody>(ServerSamples.ERROR_NOT_AUTHENTICATED).error.code)
        val oauth = decode<OAuthError>(ServerSamples.OAUTH_ERROR_INVALID_REQUEST)
        assertEquals(OAuthErrorCode.INVALID_REQUEST, oauth.error)
        assertEquals("code, redirect_uri, client_id and code_verifier are required", oauth.errorDescription)
        assertEquals(OAuthError(OAuthErrorCode.INVALID_GRANT, "Unknown code"), decode<OAuthError>(ServerSamples.OAUTH_ERROR_INVALID_GRANT))
    }

    @Test
    fun socketHandshakeMessages() {
        assertEquals(ServerMessage.Identity(null), ServerMessage.parse(ServerSamples.WS_IDENTITY_ANONYMOUS))
        val identity = assertIs<ServerMessage.Identity>(ServerMessage.parse(ServerSamples.WS_IDENTITY_USER))
        assertEquals("01a2238a-637d-7d66-a837-f80840500c5d", identity.actor?.id)
        assertEquals(ServerMessage.Time(t0 = 1.5, ts = 1795982984282), ServerMessage.parse(ServerSamples.WS_TIME))
        assertEquals(ServerMessage.Sound(holder = true), ServerMessage.parse(ServerSamples.WS_SOUND))
        val ack = assertIs<ServerMessage.Ack>(ServerMessage.parse(ServerSamples.WS_ACK_QUEUE_ADD))
        assertEquals("4", ack.rid)
        assertEquals(setOf("entryId", "itemId", "state"), ack.result.keys)
        assertEquals(
            ServerMessage.Error(rid = "99", status = 404, code = "entry_not_found", message = "No such entry in the queue"),
            ServerMessage.parse(ServerSamples.WS_ERROR),
        )
    }

    @Test
    fun idleState() {
        val state = assertIs<ServerMessage.State>(ServerMessage.parse(ServerSamples.WS_STATE_IDLE)).state
        assertEquals(0L, state.version)
        assertEquals(TimelineState.IDLE, state.timeline.state)
        assertNull(state.timeline.entryId)
        assertNull(state.current)
        assertEquals(emptyList(), state.queue)
        assertEquals(emptyList(), state.outputs)
        assertEquals("01a2238a-637d-7d66-a837-f80840500c5d", state.room.ownerId)
        assertEquals(RoomSettings(), state.room.settings)
        val you = state.room.you
        assertTrue(you.identified && you.canVote && you.canRequest && you.canRequestLibrary && you.canSkip && you.canModerate)
        assertFalse(you.canResumeAutoplay)
        assertEquals(1, state.presence.listening)
        assertEquals("listen", state.presence.people.single().mode)

        val presence = assertIs<ServerMessage.Presence>(ServerMessage.parse(ServerSamples.WS_PRESENCE))
        assertEquals(1L, presence.version)
        assertEquals(state.presence, presence.presence)
    }

    @Test
    fun playingState() {
        val state = assertIs<ServerMessage.State>(ServerMessage.parse(ServerSamples.WS_STATE_PLAYING)).state
        assertEquals(4L, state.version)
        assertEquals(TimelineState.PLAYING, state.timeline.state)
        assertEquals(1795982984800L, state.timeline.anchorServerMs)
        val current = assertNotNull(state.current)
        assertEquals(state.timeline.entryId, current.entryId)
        assertEquals("off", current.overlay)
        assertEquals(QueueSection.MANUAL, current.section)
        assertEquals("/media/01a2238a-6693-7d69-930d-c92e1ebb344d/v/1/mezz.mp4", current.item.videoUrl)
        assertEquals("/media/01a2238a-6693-7d69-930d-c92e1ebb344d/v/1/audio.m4a", current.item.audioUrl)
        assertNull(current.item.coverUrl)
        assertEquals(2, state.queue.size)
        val withOriginal = state.queue[1]
        assertEquals("/media/01a2238a-6592-714f-a966-36c176ac00cd/v/1/cover.jpg", withOriginal.item.coverUrl)
        assertEquals("/media/01a2238a-6592-714f-a966-36c176ac00cd/original", withOriginal.item.originalUrl)
        assertEquals(7.76, withOriginal.item.originalGainDb)
        assertEquals("audio/mpeg", withOriginal.item.originalType)
        assertEquals(0, withOriginal.votes)
        assertFalse(withOriginal.pinned)
        assertEquals(SkipVotes(current.entryId, votes = 0, needed = 1), state.skipVotes)

        val after = assertIs<ServerMessage.State>(ServerMessage.parse(ServerSamples.WS_STATE_AFTER_SKIP)).state
        val skipped = after.history.single()
        assertEquals(current.entryId, skipped.entryId)
        assertEquals("skipped", skipped.state)
        assertEquals("library", skipped.via)
    }

    @Test
    fun queueDeltas() {
        val vote = assertIs<ServerMessage.Queue>(ServerMessage.parse(ServerSamples.WS_QUEUE_DELTA_VOTE))
        assertEquals(205L, vote.version)
        val upserted = vote.upsert.single()
        assertEquals(1, upserted.votes)
        assertEquals(1, upserted.yourVote)
        assertEquals(ShowInfo("Test Show", 1, 2), upserted.item.show)
        assertEquals(upserted.entryId, vote.order.first())
        assertEquals(emptyList(), vote.removed)
        assertEquals(emptyList(), vote.suggestionOrder)
        assertEquals(emptyList(), vote.history)
        assertNotNull(vote.presence)
        assertNotNull(vote.current)

        val remove = assertIs<ServerMessage.Queue>(ServerMessage.parse(ServerSamples.WS_QUEUE_DELTA_REMOVE))
        assertEquals(206L, remove.version)
        assertEquals(listOf(upserted.entryId), remove.removed)
        assertEquals(emptyList(), remove.upsert)
        assertFalse(upserted.entryId in remove.order)
    }
}
