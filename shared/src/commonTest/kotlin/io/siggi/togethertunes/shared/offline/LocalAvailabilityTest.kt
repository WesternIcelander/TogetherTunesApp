package io.siggi.togethertunes.shared.offline

import io.siggi.togethertunes.shared.api.model.RoomItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What can play on the device: the rules ([Availability]), the index read ([localItemsOf]) and [LocalAvailability]. */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalAvailabilityTest {
    private fun file(item: String, name: String, complete: Boolean = true, version: Int = 1) =
        MediaFile(item, version, name, MediaStoreKind.CACHE, 10, complete, 0)

    @Test
    fun onlyCompleteAudioAndVideoFilesCount() {
        val set = localItemsOf(
            listOf(
                file("a", "audio.m4a"),
                file("v", "mezz.mp4"),
                file("v", "audio.m4a", version = 2),
                file("p", "audio.m4a", complete = false),
                file("c", "cover.jpg"),
                file("o", "audio-only.m4a"),
            ),
        )
        assertEquals(setOf("a", "v"), set.audio)
        assertEquals(setOf("v"), set.video)
        assertTrue(set.has("a") && set.has("v"))
        assertFalse(set.has("p") || set.has("c") || set.has("o"))
        val more = set.with(MediaRef("p", 1, "audio.m4a")).with(MediaRef("c", 1, "cover.jpg"))
        assertEquals(setOf("a", "v", "p"), more.audio)
        assertEquals(set.video, more.video)
    }

    @Test
    fun onlineEverythingPlaysOfflineOnlyLocalCopiesAndVideosWithoutTheirVideoPlayAsAudio() {
        val local = LocalItemSet(audio = setOf("a", "v"), video = setOf("w"))
        val online = Availability(offline = false, local = local)
        assertTrue(online.playable("x"))
        assertFalse(online.greyed("x"))
        assertFalse(online.audioOnly(RoomItem("v", kind = "video")))
        val off = Availability(offline = true, local = local)
        assertTrue(off.playable("a") && off.playable("v") && off.playable("w"))
        assertFalse(off.playable("x"))
        assertTrue(off.greyed("x"))
        assertTrue(off.audioOnly(RoomItem("v", kind = "video")), "only its audio is here")
        assertFalse(off.audioOnly(RoomItem("w", kind = "video")), "its video is here")
        assertFalse(off.audioOnly(RoomItem("a", kind = "audio")))
        assertTrue(Availability.ONLINE.playable("anything"))
    }

    @Test
    fun theIndexIsReadAtStartAndAgainWhenTheAppGoesOffline() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val offline = MutableStateFlow(false)
        var files = listOf(file("a", "audio.m4a"), file("b", "audio.m4a"))
        var reads = 0
        var fail = false
        val scope = kotlinx.coroutines.CoroutineScope(dispatcher)
        val la = LocalAvailability(offline, {
            reads++
            if (fail) error("unreadable")
            files
        }, scope, dispatcher)
        la.start()
        assertEquals(setOf("a", "b"), la.state.value.local.audio)
        assertFalse(la.state.value.offline)
        val before = reads
        // the cache evicted b meanwhile: going offline reads the index again
        files = listOf(file("a", "audio.m4a"))
        offline.value = true
        assertTrue(la.state.value.offline)
        assertTrue(reads > before)
        assertEquals(setOf("a"), la.state.value.local.audio)
        assertFalse(la.state.value.playable("b"))
        offline.value = false
        assertTrue(la.state.value.playable("b"))
        // a failing read keeps what was known
        fail = true
        files = emptyList()
        la.refresh()
        assertEquals(setOf("a"), la.state.value.local.audio)
        la.close()
    }
}
