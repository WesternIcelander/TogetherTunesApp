package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.offline.FakeMediaFileSystem
import io.siggi.togethertunes.shared.offline.FakeMediaServer
import io.siggi.togethertunes.shared.offline.FixedNetworkMonitor
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.offline.MediaStore
import io.siggi.togethertunes.shared.offline.OfflineStore
import io.siggi.togethertunes.shared.offline.testDatabasePath
import io.siggi.togethertunes.shared.offline.testDriverFactory
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.sync.ChosenSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * Play while downloading, the source choice (PLAN.md A10): the server's versioned media files are read through the
 * account's range cache ([cachedMedia]); anything else, or no download manager yet, falls back to streaming.
 */
class CachedMediaTest {
    private val base = "https://tt.example/sub"
    private val item = RoomItem(id = "i1", kind = "audio", status = "ready", title = "Song", audioUrl = "/media/i1/v/3/audio.m4a")

    @Test
    fun versionedMediaFilesAreRecognised() {
        assertEquals(MediaRef("i1", 3, "audio.m4a"), mediaRefOf(base, "https://tt.example/sub/media/i1/v/3/audio.m4a"))
        assertEquals(MediaRef("i1", 0, "mezz.mp4"), mediaRefOf("https://tt.example", "https://TT.example/media/i1/v/0/mezz.mp4"))
        // Another origin, the unversioned current file, a query (a signed URL), a leading zero, a bad name.
        assertNull(mediaRefOf(base, "https://other.example/sub/media/i1/v/3/audio.m4a"))
        assertNull(mediaRefOf(base, "https://tt.example/sub/media/i1/audio.m4a"))
        assertNull(mediaRefOf(base, "https://tt.example/sub/media/i1/v/3/audio.m4a?sig=x"))
        assertNull(mediaRefOf(base, "https://tt.example/sub/media/i1/v/03/audio.m4a"))
        assertNull(mediaRefOf(base, "https://tt.example/sub/media/i1/v/3/.hidden"))
        assertNull(mediaRefOf(base, "https://tt.example/media/i1/v/3/audio.m4a"))
    }

    @Test
    fun theDownloadManagerReadsOwnFilesAndEverythingElseStreams() = runTest {
        val index = OfflineStore(testDriverFactory().open(testDatabasePath()))
        try {
            val d = StandardTestDispatcher(testScheduler)
            val downloads = MediaDownloads(
                store = MediaStore(FakeMediaFileSystem(), "/p", "/c", index),
                index = index,
                source = FakeMediaServer(1024, 1),
                network = FixedNetworkMonitor(),
                parentScope = CoroutineScope(SupervisorJob() + d),
                control = d,
                io = d,
            )
            var current: MediaDownloads? = null
            val streamed = MediaSource.Url("streamed")
            val media = cachedOr(base, { current }, { _, _ -> streamed })
            val chosen = ChosenSource(item.audioUrl!!, 0.0, video = false, original = false)

            // No download manager yet (the media store is being checked): streamed.
            assertEquals(streamed, media(item, chosen))

            current = downloads
            val a = assertIs<MediaSource.Cached>(media(item, chosen))
            assertEquals(MediaRef("i1", 3, "audio.m4a"), a.ref)
            // Resolved again: the same source, so the player isn't reloaded.
            assertEquals(a, media(item, chosen))
            assertEquals(a.hashCode(), media(item, chosen).hashCode())
            assertNotEquals<MediaSource?>(a, media(item, chosen.copy(url = "/media/i1/v/3/mezz.mp4", video = true)))
            assertEquals("audio.m4a", describeSource(a, original = false, gainDb = 0.0))

            // A file elsewhere streams.
            assertEquals(streamed, media(item, chosen.copy(url = "https://cdn.example/x.m4a")))
            downloads.close()
        } finally {
            index.close()
        }
    }
}
