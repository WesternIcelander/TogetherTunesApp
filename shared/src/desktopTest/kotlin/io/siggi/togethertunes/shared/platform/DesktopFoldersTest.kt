package io.siggi.togethertunes.shared.platform

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The desktop app's folders per OS, with a fake `os.name`, home and environment, and never the 2016 app's folders. */
class DesktopFoldersTest {
    private fun folders(os: String, home: String, vararg env: Pair<String, String>) =
        DesktopFolders(os, home, mapOf(*env)::get)

    private fun p(path: String) = File(path).path

    @Test
    fun macUsesTheBundleIdInApplicationSupportAndCaches() {
        val f = folders("Mac OS X", "/Users/siggi", "APPDATA" to "/nope", "XDG_DATA_HOME" to "/nope")
        assertEquals(p("/Users/siggi/Library/Application Support/io.siggi.togethertunes"), f.dataDir)
        assertEquals(p("/Users/siggi/Library/Caches/io.siggi.togethertunes"), f.cacheDir)
        assertNotOld(f, "/Users/siggi", appData = null)
    }

    @Test
    fun windowsUsesLocalAppDataWithTheCacheInside() {
        val f = folders(
            "Windows 11", "C:\\Users\\Siggi",
            "APPDATA" to "C:\\Users\\Siggi\\AppData\\Roaming", "LOCALAPPDATA" to "C:\\Users\\Siggi\\AppData\\Local",
        )
        assertEquals(p("C:\\Users\\Siggi\\AppData\\Local/io.siggi/TogetherTunes"), f.dataDir)
        assertEquals(p("C:\\Users\\Siggi\\AppData\\Local/io.siggi/TogetherTunes/Cache"), f.cacheDir)
        assertNotOld(f, "C:\\Users\\Siggi", appData = "C:\\Users\\Siggi\\AppData\\Roaming")
        assertTrue(!f.dataDir.contains("Roaming") && !f.cacheDir.contains("Roaming"))
    }

    @Test
    fun windowsWithoutLocalAppDataFallsBackUnderHome() {
        val f = folders("Windows 10", "C:\\Users\\Siggi", "LOCALAPPDATA" to "")
        assertEquals(p("C:\\Users\\Siggi/AppData/Local/io.siggi/TogetherTunes"), f.dataDir)
        assertEquals(p("C:\\Users\\Siggi/AppData/Local/io.siggi/TogetherTunes/Cache"), f.cacheDir)
        assertNotOld(f, "C:\\Users\\Siggi", appData = null)
    }

    @Test
    fun linuxFollowsXdgOrItsDefaults() {
        val set = folders("Linux", "/home/siggi", "XDG_DATA_HOME" to "/data", "XDG_CACHE_HOME" to "/cache")
        assertEquals(p("/data/togethertunes"), set.dataDir)
        assertEquals(p("/cache/togethertunes"), set.cacheDir)
        assertNotOld(set, "/home/siggi", appData = null)

        val unset = folders("Linux", "/home/siggi", "XDG_DATA_HOME" to "")
        assertEquals(p("/home/siggi/.local/share/togethertunes"), unset.dataDir)
        assertEquals(p("/home/siggi/.cache/togethertunes"), unset.cacheDir)
        assertNotOld(unset, "/home/siggi", appData = null)

        // Another Unix the same way.
        assertEquals(p("/home/siggi/.local/share/togethertunes"), folders("FreeBSD", "/home/siggi").dataDir)
    }

    @Test
    fun theRealSystemsFoldersAreNotTheOldAppsEither() {
        val f = DesktopFolders()
        assertNotOld(f, System.getProperty("user.home"), System.getenv("APPDATA"))
    }

    /** Neither folder is, or is inside, the 2016 TogetherTunes's data folders. */
    private fun assertNotOld(f: DesktopFolders, home: String, appData: String?) {
        val old = listOfNotNull(
            File(home, "Library/Application Support/TogetherTunes"),
            File(home, ".togethertunes"),
            appData?.let { File(it, "TogetherTunes") },
        ).map { norm(it.path) }
        for (dir in listOf(f.dataDir, f.cacheDir)) {
            val d = norm(dir)
            for (o in old) assertTrue(d != o && !d.startsWith("$o/"), "$dir is the old app's folder $o")
        }
    }

    private fun norm(path: String) = path.replace('\\', '/').lowercase()
}
