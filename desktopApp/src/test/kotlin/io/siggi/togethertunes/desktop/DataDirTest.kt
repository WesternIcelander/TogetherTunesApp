package io.siggi.togethertunes.desktop

import io.siggi.togethertunes.shared.platform.DesktopFolders
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The app's data folder comes from [DesktopFolders] (unless given), never the 2016 TogetherTunes's folder. */
class DataDirTest {
    @Test
    fun theOsFolderWhenNoneIsGiven() {
        val given = System.getProperty("togethertunes.dataDir") ?: System.getenv("TOGETHERTUNES_APP_DATA")
        val dir = dataDir()
        if (given.isNullOrEmpty()) assertEquals(File(DesktopFolders().dataDir), dir) else assertEquals(File(given), dir)
        val home = System.getProperty("user.home")
        val old = listOfNotNull(
            File(home, "Library/Application Support/TogetherTunes"),
            File(home, ".togethertunes"),
            System.getenv("APPDATA")?.let { File(it, "TogetherTunes") },
        )
        for (o in old) assertTrue(dir.absoluteFile != o.absoluteFile, "$dir is the old app's folder")
    }
}
