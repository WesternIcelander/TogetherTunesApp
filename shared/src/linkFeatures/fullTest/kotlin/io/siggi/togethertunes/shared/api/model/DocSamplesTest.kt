package io.siggi.togethertunes.shared.api.model

import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The models parse the shapes `../plan/docs/api.md` describes, including the fields the test
 * server's fixture never produces (deleted accounts, restrictions, song details, links, deltas, …).
 */
class DocSamplesTest {
    private inline fun <reified T> decode(text: String): T = ApiJson.decodeFromString<T>(text)

    @Test
    fun actors() {
        val guest = decode<Actor>("""{"kind":"guest","id":"g1","name":"Quiet Walrus","isGuest":true}""")
        assertEquals(Actor(ActorKind.GUEST, "g1", "Quiet Walrus", isGuest = true), guest)
        assertFalse(guest.deleted)
        val deleted = decode<Actor>("""{"kind":"user","id":"u1","name":"Deleted user","isGuest":false,"deleted":true}""")
        assertTrue(deleted.deleted)
        assertNull(deleted.avatarUrl)
        val withPicture = decode<Actor>("""{"kind":"user","id":"u2","name":"Alice","isGuest":false,"avatarUrl":"/avatars/u2.jpg?v=3"}""")
        assertEquals("/avatars/u2.jpg?v=3", withPicture.avatarUrl)
    }

    @Test
    fun unknownKeysAreIgnoredAndNullsFallBackToDefaults() {
        val actor = decode<Actor>("""{"kind":"user","id":"u1","name":"A","isGuest":null,"futureField":{"x":[1,2]},"ip":"never"}""")
        assertEquals(Actor("user", "u1", "A"), actor)
        val page = decode<CursorPage<Actor>>("""{"items":null,"total":3}""")
        assertEquals(CursorPage(emptyList(), null), page)
    }

    @Test
    fun missingRequiredFieldFails() {
        assertFailsWith<IllegalArgumentException> { decode<Actor>("""{"kind":"user","name":"A"}""") }
    }

    @Test
    fun errors() {
        val classify = decode<ApiErrorBody>(
            """{"error":{"code":"needs_classification","message":"Choose what kind of video this is before adding it to a library",
               "itemId":"i1","suggested":{"mediaType":"show","show":{"name":"Some Show","episode":3}}}}""",
        ).error
        assertEquals("needs_classification", classify.code)
        assertEquals("i1", classify.itemId)
        assertEquals(ClassificationSuggestion(MediaType.SHOW, SuggestedShow(name = "Some Show", episode = 3)), classify.suggested)

        val upload = decode<ApiErrorBody>("""{"error":{"code":"needs_classification","message":"…","itemId":"i2","uploadId":"up1"}}""").error
        assertEquals("up1", upload.uploadId)
        assertNull(upload.suggested)

        val link = decode<ApiErrorBody>("""{"error":{"code":"invalid_link","message":"Bad link","reason":"duplicate","index":2}}""").error
        assertEquals("duplicate", link.reason)
        assertEquals(2, link.index)

        val storage = decode<ApiErrorBody>(
            """{"error":{"code":"insufficient_storage","message":"The server is low on disk space; adding media is paused."}}""",
        ).error
        assertEquals("insufficient_storage", storage.code)

        assertEquals(OAuthError(OAuthErrorCode.AUTHORIZATION_PENDING), decode<OAuthError>("""{"error":"authorization_pending"}"""))
        assertEquals(OAuthErrorCode.SLOW_DOWN, decode<OAuthError>("""{"error":"slow_down","error_description":"Poll less often"}""").error)
    }

    @Test
    fun fullItemPage() {
        val item = decode<ItemDetails>(
            """{"id":"i1","kind":"video","title":"Song","artist":"A, B","album":"Album","artists":["A","B"],"albumArtist":"A",
               "track":3,"trackTotal":12,"disc":1,"discTotal":2,"isrc":"USABC1234567","date":"2024-05","genre":"Pop",
               "copyright":"(c) 2024","label":"Label","barcode":"0123456789012","durationMs":215000,"source":"youtube",
               "youtubeId":"dQw4w9WgXcQ","status":"ready","presentAsAudio":true,"mediaType":"audio","addedAt":1762530000000,
               "mediaVersion":3,"hasCover":true,
               "you":{"inLibrary":true,"canEdit":true,"canPurge":false,"canRetry":false,"canPin":true,"canDeleteRecord":false,"canLookUp":true},
               "undo":{"changedAt":1762530001000},"stillImage":{"videoDeletedAt":1762616400000},"pinned":{"pinnedAt":1762530002000},
               "trim":{"videoStartMs":1500,"videoEndMs":200000,"originalMs":215000,"audioStartMs":0,"audioEndMs":190000,"audioOnlyMs":190000,"firstGopFrames":15},
               "links":[{"id":"l1","type":"music_video","item":{"id":"i2","title":"Song (Video)","artist":"A","coverUrl":"/media/i2/v/1/cover.jpg","status":"ready","mediaType":"music_video"}},
                        {"id":"l2","type":"lyric_video","item":{"id":"i3","title":"Song (Lyrics)","status":"purged","mediaType":"music_video"}},
                        {"id":"l3","type":"external","url":"https://example.com/song","label":"Official site"}]}""",
        )
        assertEquals(listOf("A", "B"), item.artists)
        assertEquals(3, item.track)
        assertEquals("USABC1234567", item.isrc)
        assertTrue(item.presentAsAudio)
        assertEquals("dQw4w9WgXcQ", item.youtubeId)
        assertTrue(item.you.canLookUp)
        assertEquals(ItemUndo(1762530001000), item.undo)
        assertEquals(StillImage(1762616400000), item.stillImage)
        assertEquals(ItemPin(1762530002000), item.pinned)
        assertEquals(200000L, item.trim?.videoEndMs)
        assertEquals(15, item.trim?.firstGopFrames)
        assertEquals(listOf("music_video", "lyric_video", "external"), item.links.map { it.type })
        assertEquals("/media/i2/v/1/cover.jpg", item.links[0].item?.coverUrl)
        assertEquals(ItemStatus.PURGED, item.links[1].item?.status)
        assertNull(item.links[2].item)
        assertEquals("https://example.com/song", item.links[2].url)
        assertEquals("Official site", item.links[2].label)

        val failed = decode<ItemDetails>(
            """{"id":"i4","kind":"video","title":"Gone","source":"youtube","status":"failed","presentAsAudio":false,
               "mediaType":"uncategorized","addedAt":1,"error":"Video unavailable","mediaVersion":0,"hasCover":false,
               "you":{"inLibrary":false,"canEdit":false,"canPurge":false,"canRetry":true,"canPin":false,"canDeleteRecord":false},"links":[]}""",
        )
        assertEquals("Video unavailable", failed.error)
        assertTrue(failed.you.canRetry)
        assertNull(failed.trim)
    }

    @Test
    fun roomSearchItemHasNoMediaVersion() {
        val page = decode<CursorPage<ItemSummary>>(
            """{"items":[{"id":"i1","kind":"audio","title":"T","source":"upload","status":"ready","presentAsAudio":false,"mediaType":"audio"}]}""",
        )
        assertEquals(0, page.items.single().mediaVersion)
        assertNull(page.nextCursor)
    }

    @Test
    fun playlistWithDescription() {
        val p = decode<Playlist>(
            """{"id":"p1","name":"Road trip","description":"Line one\nLine two","entryCount":2,"createdAt":1,"updatedAt":2,"version":7}""",
        )
        assertEquals("Line one\nLine two", p.description)
        assertNull(p.builtin)
        assertEquals(7L, p.version)
    }

    @Test
    fun roomWithRestrictionAndOffThreshold() {
        val room = decode<Room>(
            """{"id":"r1","slug":"party","name":"Party","owner":{"kind":"user","id":"u1","name":"Owner","isGuest":false},
               "visibility":"unlisted","controlMode":"request","settings":{"voteSkipThreshold":"off","guests":{"canYoutube":true}},
               "createdAt":5,"you":{"canEdit":false,"canDelete":false,"canModerate":false,"restriction":{"kind":"timeout","until":1762531000000}},
               "adjusted":["libraryRequests"]}""",
        )
        assertTrue(room.settings.voteSkipThreshold.isOff)
        assertTrue(room.settings.guests.canYoutube)
        assertTrue(room.settings.guests.canVote) // missing: the default
        assertNull(room.you.role)
        assertEquals(RoomRestriction("timeout", 1762531000000), room.you.restriction)
        assertEquals(listOf("libraryRequests"), room.adjusted)
        assertFalse(room.alone)

        // The threshold writes back the way it came.
        assertEquals("\"off\"", ApiJson.encodeToString(VoteSkipThreshold.serializer(), VoteSkipThreshold.OFF))
        assertEquals("0.75", ApiJson.encodeToString(VoteSkipThreshold.serializer(), VoteSkipThreshold(0.75)))
    }

    @Test
    fun aloneRoomState() {
        val msg = ServerMessage.parse(
            """{"type":"state","version":42,
                "room":{"id":"r1","slug":"alone-u1","name":"Alone","visibility":"private","controlMode":"owner","ownerId":"u1",
                        "settings":{},"alone":true,"awayInRoomId":"r2",
                        "autoplayStopped":{"at":1762530000000,"reason":"nobody","minutes":120},
                        "you":{"role":"owner","identified":true,"canVote":true,"canRequest":true,"canRequestLibrary":true,
                               "canUpload":true,"canYoutube":true,"canSkip":true,"canModerate":true,"canResumeAutoplay":true}},
                "timeline":{"state":"paused","entryId":"e1","anchorServerMs":1762530000123,"anchorPositionMs":61000},
                "current":{"entryId":"e1","status":"ready","item":{"id":"i1","kind":"video","presentAsAudio":false,"mediaType":"movie",
                           "title":"Film","durationMs":5400000,"status":"ready","source":"upload","audioUrl":"/media/i1/v/2/audio.m4a"},
                           "addedAt":1762529000000,"section":"autoplay","audioOnly":true,"overlay":"cards"},
                "queue":[{"entryId":"e2","status":"processing","item":{"id":"i2","title":"Pending","status":"processing","source":"youtube"},
                          "addedBy":{"kind":"guest","id":"g1","name":"Quiet Walrus","isGuest":true},"addedAt":1762529500000,
                          "votes":3,"pinned":true,"section":"manual","yourVote":-1}],
                "suggestions":[],"history":[],
                "presence":{"listening":3,"remote":5,"anonymous":4,"people":[{"actor":{"kind":"user","id":"u1","name":"Me","isGuest":false},"mode":"remote"}]},
                "outputs":[{"kind":"rtmp","status":"retrying","estimatedDelayMs":5000,"detail":"Connection refused"},{"kind":"ts","status":"ready","estimatedDelayMs":2000}],
                "overlay":{"enabled":true,"videoOverlay":true}}""",
        )
        val state = assertIs<ServerMessage.State>(msg).state
        assertEquals(42L, state.version)
        assertTrue(state.room.alone)
        assertEquals("r2", state.room.awayInRoomId)
        assertEquals(AutoplayStopped(1762530000000, "nobody", 120), state.room.autoplayStopped)
        assertTrue(state.room.you.canResumeAutoplay)
        assertEquals(Timeline(TimelineState.PAUSED, "e1", 1762530000123, 61000), state.timeline)
        assertTrue(state.current?.audioOnly == true)
        assertNull(state.current?.addedBy)
        assertEquals(QueueSection.AUTOPLAY, state.current?.section)
        assertEquals("cards", state.current?.overlay)
        val waiting = state.queue.single()
        assertEquals(EntryStatus.PROCESSING, waiting.status)
        assertEquals(-1, waiting.yourVote)
        assertTrue(waiting.pinned)
        assertTrue(waiting.addedBy?.isGuest == true)
        assertNull(waiting.item.kind)
        assertNull(state.skipVotes)
        assertEquals(PresentPerson(Actor("user", "u1", "Me"), "remote"), state.presence.people.single())
        assertEquals(listOf("rtmp", "ts"), state.outputs.map { it.kind })
        assertEquals("Connection refused", state.outputs[0].detail)
    }

    @Test
    fun deltas() {
        val timeline = assertIs<ServerMessage.Timeline>(
            ServerMessage.parse(
                """{"type":"timeline","version":43,"timeline":{"state":"playing","entryId":"e1","anchorServerMs":1762530005000,"anchorPositionMs":62000},
                    "current":{"entryId":"e1","status":"ready","item":{"id":"i1","title":"T"},"addedAt":1},"skipVotes":{"entryId":"e1","votes":1,"needed":2}}""",
            ),
        )
        assertEquals(43L, timeline.version)
        assertEquals(62000L, timeline.timeline.anchorPositionMs)
        assertEquals(SkipVotes("e1", 1, 2), timeline.skipVotes)

        val presence = assertIs<ServerMessage.Presence>(
            ServerMessage.parse("""{"type":"presence","version":44,"presence":{"listening":2,"remote":0,"anonymous":1}}"""),
        )
        assertEquals(Presence(listening = 2, anonymous = 1), presence.presence)

        // A queue delta may leave out history and presence (unchanged).
        val queue = assertIs<ServerMessage.Queue>(
            ServerMessage.parse(
                """{"type":"queue","version":45,"upsert":[],"removed":["e9"],"order":["e2","e3"],"suggestionOrder":["e7"],
                    "timeline":{"state":"idle","anchorServerMs":0,"anchorPositionMs":0}}""",
            ),
        )
        assertNull(queue.history)
        assertNull(queue.presence)
        assertNull(queue.current)
        assertEquals(listOf("e7"), queue.suggestionOrder)

        assertEquals(
            ServerMessage.OutputStatus("rtmp", "off"),
            ServerMessage.parse("""{"type":"output.status","kind":"rtmp","status":"off"}"""),
        )
        assertEquals(
            ServerMessage.OutputStatus("rtmp", "connected", 5000, "(ingest URL) ok"),
            ServerMessage.parse("""{"type":"output.status","kind":"rtmp","status":"connected","estimatedDelayMs":5000,"detail":"(ingest URL) ok"}"""),
        )
    }

    @Test
    fun otherSocketMessages() {
        val request = assertIs<ServerMessage.RequestNew>(
            ServerMessage.parse(
                """{"type":"request.new","request":{"entryId":"e5","item":{"id":"i5","title":"New"},"by":{"kind":"guest","id":"g1","name":"Quiet Walrus","isGuest":true},"via":"youtube"}}""",
            ),
        ).request
        assertEquals("youtube", request.via)
        assertEquals("Quiet Walrus", request.by?.name)

        assertEquals(
            ServerMessage.RequestProgress("1", "page", "Reading the video page…"),
            ServerMessage.parse("""{"type":"request.progress","rid":1,"stage":"page","text":"Reading the video page…"}"""),
        )
        val ingest = assertIs<ServerMessage.Ingest>(
            ServerMessage.parse(
                """{"type":"ingest","items":{"i1":{"state":"running","kind":"youtube","step":"download","progress":0.45},
                    "i2":{"state":"queued","position":3},"i3":{"state":"failed","error":"Video unavailable"}}}""",
            ),
        )
        assertEquals(IngestStatus("running", kind = "youtube", step = "download", progress = 0.45), ingest.items["i1"])
        assertEquals(3, ingest.items["i2"]?.position)
        assertEquals("Video unavailable", ingest.items["i3"]?.error)
        assertEquals(ServerMessage.Ingest(emptyMap()), ServerMessage.parse("""{"type":"ingest","items":{}}"""))

        assertEquals(ServerMessage.Kicked("session_ended"), ServerMessage.parse("""{"type":"kicked","reason":"session_ended"}"""))
        assertEquals(ServerMessage.Sound(false), ServerMessage.parse("""{"type":"sound","holder":false}"""))
        assertEquals(ServerMessage.SoundReleased, ServerMessage.parse("""{"type":"sound.released"}"""))

        val ack = assertIs<ServerMessage.Ack>(ServerMessage.parse("""{"type":"ack","rid":"abc","votes":2,"needed":3,"skipped":false}"""))
        assertEquals("abc", ack.rid)
        assertEquals(3, ack.result.getValue("needed").jsonPrimitive.int)

        val error = assertIs<ServerMessage.Error>(
            ServerMessage.parse("""{"type":"error","status":401,"code":"identity_required","message":"Join as a guest first"}"""),
        )
        assertNull(error.rid)
        assertEquals(401, error.status)

        val unknown = assertIs<ServerMessage.Unknown>(ServerMessage.parse("""{"type":"future.thing","x":1}"""))
        assertEquals("future.thing", unknown.type)
        assertIs<ServerMessage.Unknown>(ServerMessage.parse("""{"noType":true}"""))
    }

    @Test
    fun historyRows() {
        val page = decode<RoomHistoryPage>(
            """{"items":[{"entryId":"e1","state":"played","playedAt":10,"item":{"id":"i1","kind":"audio","title":"Old","source":"upload",
               "status":"purged","presentAsAudio":false,"mediaType":"audio","mediaVersion":2},"recentlyPlayed":false}],
               "nextCursor":"c2","noRepeatWindow":0}""",
        )
        val row = page.items.single()
        assertEquals(ItemStatus.PURGED, row.item.status)
        assertNull(row.addedBy)
        assertNull(row.via)
        assertNull(row.inYourLibrary) // anonymous visitors and guests
        assertEquals("c2", page.nextCursor)

        val mine = decode<CursorPage<PlayHistoryEntry>>(
            """{"items":[{"id":"h1","playedAt":20,"item":{"id":"i1","kind":"audio","title":"A","source":"upload","status":"ready",
                 "presentAsAudio":false,"mediaType":"audio","mediaVersion":1},"source":"offline"},
               {"id":"h2","playedAt":10,"item":{"id":"i1","kind":"audio","title":"A","source":"upload","status":"ready",
                 "presentAsAudio":false,"mediaType":"audio","mediaVersion":1},"room":{"name":"Deleted room"},"source":"room"}]}""",
        )
        assertNull(mine.items[0].room)
        assertEquals(PlaySource.OFFLINE, mine.items[0].source)
        assertEquals(PlayHistoryRoom(id = null, name = "Deleted room"), mine.items[1].room)
    }
}
