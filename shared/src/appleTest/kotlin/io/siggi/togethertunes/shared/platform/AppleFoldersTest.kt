package io.siggi.togethertunes.shared.platform

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Apple app's folders (only the paths: nothing is made, so this is safe on a Mac too). */
class AppleFoldersTest {
    @Test
    fun theBundleIdInApplicationSupportAndCachesNeverTheOldAppsFolder() {
        val support = AppleFolders.supportDir
        val caches = AppleFolders.cachesDir
        assertTrue(support.endsWith("/Library/Application Support/io.siggi.togethertunes"), support)
        assertTrue(caches.endsWith("/Library/Caches/io.siggi.togethertunes"), caches)
        for (dir in listOf(support, caches)) {
            // The 2016 TogetherTunes's folder (~/Library/Application Support/TogetherTunes on a Mac) and its Unix one.
            assertFalse(dir.lowercase().contains("/application support/togethertunes"), dir)
            assertFalse(dir.contains("/.togethertunes"), dir)
        }
    }
}
