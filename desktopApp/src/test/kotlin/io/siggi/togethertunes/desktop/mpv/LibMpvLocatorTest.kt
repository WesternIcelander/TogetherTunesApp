package io.siggi.togethertunes.desktop.mpv

import io.siggi.togethertunes.desktop.mpv.LibMpvLocator.Os
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LibMpvLocatorTest {
    @Test
    fun macTriesHomebrewBeforeTheSystemSearch() {
        val c = LibMpvLocator.candidates(Os.MAC, explicit = null, bundledDirs = emptyList())
        assertEquals("/opt/homebrew/lib/libmpv.2.dylib", c.first())
        assertTrue(c.indexOf("/usr/local/lib/libmpv.2.dylib") < c.indexOf("libmpv.2.dylib"))
        assertEquals("mpv", c.last())
    }

    @Test
    fun bundledComesBeforeHomebrewAndExplicitBeforeBundled() {
        val c = LibMpvLocator.candidates(Os.MAC, explicit = "/x/libmpv.2.dylib", bundledDirs = listOf("/app/res"))
        assertEquals(listOf("/x/libmpv.2.dylib", File("/app/res", "libmpv.2.dylib").path), c.take(2))
        assertTrue(c.indexOf(File("/app/res", "libmpv.2.dylib").path) < c.indexOf("/opt/homebrew/lib/libmpv.2.dylib"))
    }

    @Test
    fun explicitFolderExpandsToFileNames() {
        val dir = Files.createTempDirectory("libmpv").toFile()
        try {
            val c = LibMpvLocator.candidates(Os.LINUX, explicit = dir.path, bundledDirs = emptyList())
            assertEquals(File(dir, "libmpv.so.2").path, c.first())
        } finally {
            dir.delete()
        }
    }

    @Test
    fun windowsAndLinuxNeverLookInHomebrew() {
        for (os in listOf(Os.WINDOWS, Os.LINUX)) {
            val c = LibMpvLocator.candidates(os, explicit = null, bundledDirs = listOf("/app"))
            assertTrue(c.none { it.contains("homebrew") || it.startsWith("/usr/local") }, "$os: $c")
            assertEquals(File("/app", LibMpvLocator.fileNames(os).first()).path, c.first())
        }
        assertEquals("libmpv-2.dll", LibMpvLocator.fileNames(Os.WINDOWS).first())
        assertEquals("libmpv.so.2", LibMpvLocator.fileNames(Os.LINUX).first())
    }

    @Test
    fun failureNamesTheLoadersReasonNotJnasHeader() {
        val windows = "Unable to load library 'C:\\app\\libmpv-2.dll':\r\nThe specified module could not be found.\r\n\r\n" +
            "Native library (win32-x86-64/C:\\app\\libmpv-2.dll) not found in resource path"
        assertEquals(
            "C:\\app\\libmpv-2.dll (exists: The specified module could not be found.)",
            LibMpvLocator.describeFailure("C:\\app\\libmpv-2.dll", windows, existing = true),
        )
        val linux = "Unable to load library 'libmpv.so.2':\nlibva.so.2: cannot open shared object file: No such file or directory\n" +
            "libmpv.so.2: cannot open shared object file: No such file or directory"
        assertEquals(
            "libmpv.so.2 (libva.so.2: cannot open shared object file: No such file or directory)",
            LibMpvLocator.describeFailure("libmpv.so.2", linux, existing = false),
        )
        assertEquals("mpv", LibMpvLocator.describeFailure("mpv", null, existing = false))
        assertEquals("mpv (Unable to load library 'mpv':)", LibMpvLocator.describeFailure("mpv", "Unable to load library 'mpv':", existing = false))
    }
}
