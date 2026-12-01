package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PresenceRulesTest {
    private val origin = "https://tunes.example"

    private fun item(
        title: String = "Song", artist: String? = "Band", album: String? = "Record", kind: String = "audio",
        mediaType: String? = MediaType.AUDIO, durationMs: Long? = 200_000, coverUrl: String? = "/media/i1/v/3/cover.jpg", show: ShowInfo? = null,
    ) = RoomItem(id = "i1", kind = kind, mediaType = mediaType, title = title, artist = artist, album = album, durationMs = durationMs, coverUrl = coverUrl, show = show)

    private val playing = Timeline(TimelineState.PLAYING, "e1", anchorServerMs = 10_000, anchorPositionMs = 5_000)

    private fun state(item: RoomItem = item(), timeline: Timeline = playing) =
        RoomState(version = 1, room = RoomInfo(id = "r1", name = "Secret room", controlMode = "owner"), timeline = timeline, current = CurrentEntry("e1", item = item))

    private fun activity(
        s: RoomState? = state(), heard: Boolean = true, muted: Boolean = false, video: Boolean = false,
        serverNow: Double = 12_000.0, wallNow: Double = 1_000_000.0, base: String = origin,
    ) = PresenceRules.activity(PresenceInput(s, heard, muted, video, serverNow, wallNow) { base + it })

    @Test
    fun aSongIsListeningWithTitleArtistProgressAndCover() {
        val a = activity()!!
        assertEquals(PresenceRules.LISTENING, a.type)
        assertEquals("Song", a.details)
        assertEquals("Band", a.state)
        // 7 s in at wall clock 1 000 000: started at 993 000, ends 200 s later.
        assertEquals(993_000, a.startMs)
        assertEquals(1_193_000, a.endMs)
        assertEquals("https://tunes.example/media/i1/v/3/cover.jpg", a.largeImage)
        assertEquals("Record", a.largeText)
        val json = a.toJson()
        assertEquals(2, json["type"]!!.jsonPrimitive.long.toInt())
        assertEquals(2, json["status_display_type"]!!.jsonPrimitive.long.toInt())
        assertEquals(993_000, json["timestamps"]!!.jsonObject["start"]!!.jsonPrimitive.long)
        assertEquals("Record", json["assets"]!!.jsonObject["large_text"]!!.jsonPrimitive.content)
        // Never the room's name, links or buttons.
        assertFalse(json.toString().contains("Secret room"))
        assertNull(json["buttons"])
    }

    @Test
    fun watchingOnlyWhileAnotherVideoTypeIsShown() {
        for (type in listOf(MediaType.MOVIE, MediaType.SHOW, MediaType.VIDEO, MediaType.UNCATEGORIZED, null)) {
            val s = state(item(kind = "video", mediaType = type))
            assertEquals(PresenceRules.WATCHING, activity(s, video = true)!!.type, "$type shown")
            assertEquals(PresenceRules.LISTENING, activity(s, video = false)!!.type, "$type audio-only")
        }
        // A music video is listened to, also while it's shown.
        assertEquals(PresenceRules.LISTENING, activity(state(item(kind = "video", mediaType = MediaType.MUSIC_VIDEO)), video = true)!!.type)
    }

    @Test
    fun anEpisodeShowsTheShowAndEpisode() {
        val ep = item(artist = null, kind = "video", mediaType = MediaType.SHOW, show = ShowInfo("The Show", season = 2, episode = 5))
        assertEquals("The Show · S2 E5", activity(state(ep))!!.state)
        assertEquals("The Show · E5", activity(state(ep.copy(show = ShowInfo("The Show", episode = 5))))!!.state)
        assertNull(activity(state(item(artist = null)))!!.state)
        assertNull(activity(state(item(album = null)))!!.largeText)
    }

    @Test
    fun clearedWhenNotHeardMutedPausedOrIdle() {
        assertNull(activity(heard = false))
        assertNull(activity(muted = true))
        assertNull(activity(state(timeline = playing.copy(state = TimelineState.PAUSED))))
        assertNull(activity(state(timeline = Timeline(TimelineState.IDLE))))
        assertNull(activity(state(timeline = playing.copy(entryId = "other"))))
        assertNull(activity(s = null))
    }

    @Test
    fun noEndWithoutADurationAndThePositionIsClamped() {
        val a = activity(state(item(durationMs = null)))!!
        assertNull(a.endMs)
        assertEquals(993_000, a.startMs)
        // Past the end: clamped to the duration.
        val b = activity(serverNow = 10_000.0 + 400_000)!!
        assertEquals(1_000_000 - 200_000, b.startMs)
    }

    @Test
    fun theCoverOnlyFromAPublicHttpsServerAndNeverSigned() {
        assertEquals(PresenceRules.ICON_ASSET, activity(state(item(coverUrl = null)))!!.largeImage)
        assertEquals(PresenceRules.ICON_ASSET, activity(base = "http://tunes.example")!!.largeImage)
        for (host in listOf("localhost:8080", "127.0.0.1", "10.0.0.5", "172.20.1.1", "192.168.1.10", "169.254.3.3", "[::1]:8443", "[fd00::5]", "[fe80::1]", "tunes.local", "nas")) {
            assertEquals(PresenceRules.ICON_ASSET, activity(base = "https://$host")!!.largeImage, host)
        }
        for (host in listOf("tunes.example:8443", "172.32.0.1", "8.8.8.8", "[2001:db8::1]")) {
            assertTrue(activity(base = "https://$host")!!.largeImage.startsWith("https://$host/media/"), host)
        }
        // A signed URL loses its query: cover.jpg needs no credentials.
        assertEquals(
            "https://tunes.example/media/i1/v/3/cover.jpg",
            activity(state(item(coverUrl = "/media/i1/v/3/cover.jpg?sig=secret")))!!.largeImage,
        )
        // Too long for Discord: the icon.
        assertEquals(PresenceRules.ICON_ASSET, activity(base = "https://" + "a".repeat(250) + ".example")!!.largeImage)
    }

    @Test
    fun textsAreTrimmedToDiscordsLimits() {
        assertEquals(128, PresenceRules.text("x".repeat(300))!!.length)
        assertTrue(PresenceRules.text("x".repeat(300))!!.endsWith("…"))
        assertEquals("x".repeat(128), PresenceRules.text("x".repeat(128)))
        assertEquals(2, PresenceRules.text("A")!!.length)
        assertEquals("ab", PresenceRules.text("  ab  "))
        assertNull(PresenceRules.text("   "))
        // Never cut inside a surrogate pair.
        val emoji = "x".repeat(126) + "🎵" + "tail"
        val cut = PresenceRules.text(emoji)!!
        assertFalse(cut.dropLast(1).last().isHighSurrogate())
        assertEquals("Song", activity(state(item(title = "  Song  ")))!!.details)
        assertNull(activity(state(item(title = " "))))
    }

    @Test
    fun onlyASeekOverTwoSecondsIsAChange() {
        val a = activity()!!
        assertTrue(a.sameAs(activity(serverNow = 12_000.0, wallNow = 1_001_500.0)), "clock jitter")
        assertFalse(a.sameAs(activity(serverNow = 12_000.0, wallNow = 1_003_000.0)), "a seek")
        assertFalse(a.sameAs(activity(state(item(title = "Other")))))
        assertFalse(a.sameAs(activity(state(item(durationMs = null)))))
        assertFalse(a.sameAs(null))
    }
}
