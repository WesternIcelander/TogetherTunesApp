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

    @Test
    fun theReportedModelIsManufacturerAndModel() {
        assertEquals("Google Pixel 7", TestBuildLinks.model("Google", "Pixel 7"))
        assertEquals("samsung SM-G991B", TestBuildLinks.model("samsung", "SM-G991B"))
        assertEquals("OnePlus KB2003", TestBuildLinks.model("OnePlus", "OnePlus KB2003"))
        assertEquals("sdk_gphone64_arm64", TestBuildLinks.model("", "sdk_gphone64_arm64"))
        assertEquals("Google", TestBuildLinks.model("Google", null))
    }
}
