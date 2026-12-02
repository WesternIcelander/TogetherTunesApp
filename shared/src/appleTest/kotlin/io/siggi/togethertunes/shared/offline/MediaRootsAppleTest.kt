package io.siggi.togethertunes.shared.offline

import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.Test
import kotlin.test.assertTrue

/** Apple's media folders: Application Support (made, excluded from backup) and Caches. */
class MediaRootsAppleTest {
    @OptIn(ExperimentalNativeApi::class)
    @Test
    fun pinnedInApplicationSupportAndTheCacheInCaches() {
        // Only in the simulator's own home: on a Mac this would make the folder in the user's real Application Support.
        if (Platform.osFamily != OsFamily.IOS) return
        val roots = mediaRoots(MediaPlatform())
        assertTrue(roots.pinned.endsWith("/Application Support/io.siggi.togethertunes/Media"), roots.pinned)
        assertTrue(roots.cache.endsWith("/Caches/io.siggi.togethertunes/Media"), roots.cache)
        assertTrue(platformMediaFileSystem().isDirectory(roots.pinned))
    }
}
