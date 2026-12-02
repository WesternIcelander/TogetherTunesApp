package io.siggi.togethertunes.shared.frame

import io.siggi.togethertunes.shared.alone.AloneFixture
import io.siggi.togethertunes.shared.alone.DoubleClickAction
import io.siggi.togethertunes.shared.alone.currentId
import io.siggi.togethertunes.shared.alone.song
import io.siggi.togethertunes.shared.alone.waitingIds
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.ItemSummary
import io.siggi.togethertunes.shared.offline.Availability
import io.siggi.togethertunes.shared.offline.LocalItemSet
import io.siggi.togethertunes.shared.offline.NOT_ON_DEVICE
import io.siggi.togethertunes.shared.player.FakePlayerFactory
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** [AloneFrameRoom] offline (PLAN.md A10 "Alone mode offline"): songs not on the device are refused, and the session follows what can play. */
@OptIn(ExperimentalCoroutinesApi::class)
class AloneFrameRoomOfflineTest {
    private fun summary(id: String) =
        ItemSummary(id = id, kind = "audio", title = "Song $id", source = "upload", status = "ready", mediaType = "audio", mediaVersion = 1)

    @Test
    fun songsNotOnTheDeviceAreRefusedAndAutoplayFollowsTheAvailability() = runTest {
        val f = AloneFixture()
        val availability = MutableStateFlow(Availability.ONLINE)
        f.local = setOf("a")
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val room = AloneFrameRoom(
            session = f.session,
            players = FakePlayerFactory(f.clock),
            media = { AloneMedia(ChosenSourceResolver { _, chosen -> MediaSource.Url("https://tt.test" + chosen.url) }) },
            scope = scope,
            now = { f.clock.now },
            availability = availability,
        )
        room.start()
        // online: autoplay draws from the whole playlist
        room.localAutoplay.setPlaylists(setOf("pl"))
        room.localAutoplay.setSongs("pl", listOf(song("a"), song("b"), song("c")))
        assertEquals(setOf("a", "b", "c"), f.session.waitingIds.toSet())
        // offline with only a on the device
        f.online = false
        availability.value = Availability(offline = true, local = LocalItemSet(audio = setOf("a")))
        assertEquals(listOf("a"), f.session.waitingIds, "the picks that can't play here went")
        val e = assertFailsWith<ApiException> { room.queueItem(summary("b"), DoubleClickAction.QUEUE) }
        assertEquals(NOT_ON_DEVICE, e.message)
        room.queueItem(summary("a"), DoubleClickAction.PLAY_NOW)
        assertEquals("a", f.session.currentId)
        // Add All leaves out what isn't here
        val r = room.addPlaylist("pl", listOf(summary("a"), summary("b")), shuffle = false)
        assertEquals(1, r.added)
        assertEquals(1, r.leftOut)
        // back online
        f.online = true
        availability.value = Availability(offline = false, local = LocalItemSet(audio = setOf("a")))
        assertTrue("b" in f.session.waitingIds || "c" in f.session.waitingIds, "autoplay draws from everything again")
        room.close()
    }
}
