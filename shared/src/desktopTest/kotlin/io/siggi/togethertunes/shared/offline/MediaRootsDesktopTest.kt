package io.siggi.togethertunes.shared.offline

import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The desktop app's media folders: pinned with the data, cached in the OS cache folder (or the one given). */
class MediaRootsDesktopTest {
    @Test
    fun pinnedGoesWithTheDataAndTheCacheInTheOsCacheFolder() {
        val data = File(System.getProperty("java.io.tmpdir"), "tt-data").path
        val given = mediaRoots(MediaPlatform(data, File(System.getProperty("java.io.tmpdir"), "tt-cache").path))
        assertEquals(File(data, "media").path.replace('\\', '/'), given.pinned)
        assertEquals(File(System.getProperty("java.io.tmpdir"), "tt-cache/media").path.replace('\\', '/'), given.cache)
        assertEquals(null, given.cacheQuotaBytes())

        val os = System.getProperty("os.name").lowercase(Locale.ROOT)
        val cache = mediaRoots(MediaPlatform(data)).cache
        val expected = when {
            os.startsWith("mac") -> "/Library/Caches/io.siggi.togethertunes/media"
            os.startsWith("windows") -> "/io.siggi/TogetherTunes/Cache/media"
            else -> "/togethertunes/media"
        }
        assertTrue(cache.endsWith(expected), cache)
        assertTrue(!cache.contains('\\'))
    }
}
