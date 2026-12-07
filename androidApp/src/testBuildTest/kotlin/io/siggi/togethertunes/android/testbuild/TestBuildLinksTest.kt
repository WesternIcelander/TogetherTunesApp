package io.siggi.togethertunes.android.testbuild

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Test builds only (`:androidApp:testDebugUnitTest -Ptogethertunes.testBuild=true`).
class TestBuildLinksTest {
    @Test
    fun updateOpensTheApkInTheBrowser() {
        assertEquals("https://siggi.io/togethertunes/TogetherTunes.apk", TestBuildLinks.UPDATE_URL)
    }

    @Test
    fun theBuildNumberAndCommitAreEmbedded() {
        assertTrue(TestBuildInfo.BUILD > 0)
        assertTrue(Regex("[0-9a-f]{7}").matches(TestBuildInfo.COMMIT), TestBuildInfo.COMMIT)
    }
}
