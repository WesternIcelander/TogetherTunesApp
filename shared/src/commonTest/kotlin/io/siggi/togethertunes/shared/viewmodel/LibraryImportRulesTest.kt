package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.ImportCounts
import io.siggi.togethertunes.shared.admin.ImportPlaylists
import io.siggi.togethertunes.shared.admin.ImportProblem
import io.siggi.togethertunes.shared.admin.ImportSource
import io.siggi.togethertunes.shared.admin.ImportStatus
import io.siggi.togethertunes.shared.admin.LibraryImport
import io.siggi.togethertunes.shared.admin.OtherImport
import io.siggi.togethertunes.shared.admin.PathOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of `libimport.test.mjs`: what the Import a music library section shows per state, the texts, the upload maths. */
class LibraryImportRulesTest {
    private val L = LibraryImportRules

    private fun counts(
        done: Int = 0, imported: Int = 0, already: Int = 0, liked: Int = 0, playlistsMade: Int = 0, playlistsUpdated: Int = 0,
        problems: Int = 3, toImport: Int = 7, videos: Int = 0,
    ) = ImportCounts(
        tracks = 10, matched = 8, missing = 2, skipped = mapOf("protected" to 1), alreadyInLibrary = 3, videos = videos,
        playlists = ImportPlaylists(2, 3, 1), unreferencedFiles = 4, toImport = toImport, done = done, imported = imported,
        already = already, liked = liked, playlistsMade = playlistsMade, playlistsUpdated = playlistsUpdated, problems = problems,
    )

    private fun imp(state: String, counts: ImportCounts = counts(), smart: Boolean = false, startedAt: Long? = null, error: String? = null) = LibraryImport(
        "i1", "u1", state, ImportSource(uploadId = "x"), smart, counts,
        listOf(ImportProblem("missing", "not_found", "Song", "Band")), error, 1, 2, startedAt,
    )

    private val off = PathOption(false, emptyList())
    private val on = PathOption(true, listOf("/srv/exports", "/mnt/music"))

    @Test
    fun noImportYet() {
        var v = L.importView(ImportStatus(pathOption = off))
        assertEquals(ImportPhase.IDLE, v.phase)
        assertTrue(v.showForm)
        assertFalse(v.showPathOption)
        assertNull(v.pathHint)
        assertEquals(emptyList(), v.actions)
        v = L.importView(ImportStatus(pathOption = on))
        assertTrue(v.showPathOption)
        assertEquals("Allowed: /srv/exports, /mnt/music", v.pathHint)
    }

    @Test
    fun checking() {
        val v = L.importView(ImportStatus(imp("checking"), pathOption = on))
        assertEquals(ImportPhase.CHECKING, v.phase)
        assertFalse(v.showForm)
        assertEquals(listOf(ImportAction.CANCEL), v.actions)
        assertTrue("Already in the library: still checking…" in v.lines)
    }

    @Test
    fun ready() {
        val v = L.importView(ImportStatus(imp("ready"), pathOption = off))
        assertEquals(ImportPhase.READY, v.phase)
        assertFalse(v.showForm)
        assertEquals(listOf(ImportAction.IMPORT, ImportAction.CANCEL), v.actions)
        assertTrue(v.showProblems)
        assertEquals(
            listOf(
                "Tracks: 10", "Matched to a file: 8", "Missing (no file for it): 2", "Skipped: 1 (1 protected)", "Already in the library: 3",
                "To import: 7 files", "Playlists: 2 regular, 3 smart, 1 folder (smart ones not included)", "Files not in the list: 4",
            ),
            v.lines,
        )
        val smart = L.importView(ImportStatus(imp("ready", counts(videos = 2), smart = true), pathOption = off))
        assertTrue("Playlists: 2 regular, 3 smart, 1 folder (smart ones included)" in smart.lines)
        assertTrue("Videos (imported as uncategorized): 2" in smart.lines)
    }

    @Test
    fun skippedByReason() {
        assertEquals("Skipped: 5 (3 protected, 1 suspicious compression, 1 unreadable)", L.skippedText(mapOf("unreadable" to 1, "protected" to 3, "suspicious_compression" to 1)))
        assertEquals("Skipped: 0", L.skippedText(emptyMap()))
        assertEquals("Skipped: 0", L.skippedText(null))
        assertEquals("something new", L.reasonText("something_new"))
    }

    @Test
    fun importingAndPaused() {
        val running = imp("importing", counts(done = 3, imported = 2, already = 1), startedAt = 5)
        var v = L.importView(ImportStatus(running, pathOption = off))
        assertEquals(ImportPhase.RUNNING, v.phase)
        assertEquals(listOf(ImportAction.CANCEL_IMPORT), v.actions)
        assertEquals(ImportProgress(3, 7, "Importing: 3 of 7 files"), v.progress)
        assertEquals(listOf("Imported: 2", "Already there: 1", "Skipped: 1 (1 protected)"), v.lines)
        v = L.importView(ImportStatus(running.copy(state = "paused"), pathOption = off))
        assertEquals("Import paused", v.heading)
        assertEquals("Paused for disk space: 3 of 7 files. It goes on by itself when there is room.", v.progress?.text)
        assertEquals("Importing: 0 of 1 file", L.progressText(imp("importing", counts(toImport = 1))))
        v = L.importView(ImportStatus(imp("importing", counts(toImport = 0)), pathOption = off))
        assertEquals(1, v.progress?.max, "nothing to import: the bar still has a maximum")
    }

    @Test
    fun finished() {
        val done = imp("done", counts(done = 7, imported = 5, already = 1, playlistsMade = 2, liked = 1), startedAt = 3)
        var v = L.importView(ImportStatus(done, pathOption = off))
        assertEquals(ImportPhase.FINISHED, v.phase)
        assertTrue(v.showForm)
        assertEquals("Last import finished", v.heading)
        assertEquals(listOf("Imported: 5", "Already there: 1", "Skipped: 1 (1 protected)", "Missing: 2", "Playlists made: 2", "Added to Liked Songs: 1"), v.lines)
        assertTrue(v.showProblems)
        assertEquals(listOf("Playlists made: 0, updated: 3"), L.resultLines(counts(playlistsUpdated = 3)).drop(4))
        v = L.importView(ImportStatus(imp("failed", error = "The source can't be read"), pathOption = off))
        assertEquals("Last import failed", v.heading)
        assertEquals("The source can't be read", v.error)
        assertEquals(emptyList(), v.lines, "a check that failed or was cancelled imported nothing")
        v = L.importView(ImportStatus(imp("cancelled"), pathOption = off))
        assertEquals("Last import was cancelled", v.heading)
        assertFalse(v.showProblems)
    }

    @Test
    fun anotherUsersImport() {
        val other = OtherImport("u2", "alice", "Alice", "importing")
        var v = L.importView(ImportStatus(otherImport = other, pathOption = on))
        assertEquals(ImportPhase.OTHER, v.phase)
        assertFalse(v.showForm)
        assertEquals("Another import is running (for Alice (alice)).", v.otherText)
        v = L.importView(ImportStatus(imp("done", startedAt = 1), other.copy(displayName = "alice"), on))
        assertEquals(ImportPhase.FINISHED, v.phase)
        assertFalse(v.showForm)
        assertEquals("Another import is running (for alice).", v.otherText)
        v = L.importView(ImportStatus(imp("importing"), other, on))
        assertEquals(ImportPhase.RUNNING, v.phase, "the user's own running import wins")
        assertNull(v.otherText)
    }

    @Test
    fun polling() {
        assertEquals(3000, L.pollDelayMs(ImportStatus(imp("importing"), pathOption = off)))
        assertEquals(3000, L.pollDelayMs(ImportStatus(imp("checking"), pathOption = off)))
        assertEquals(3000, L.pollDelayMs(ImportStatus(imp("paused"), pathOption = off)))
        assertEquals(3000, L.pollDelayMs(ImportStatus(otherImport = OtherImport(state = "checking"), pathOption = off)))
        assertEquals(15000, L.pollDelayMs(ImportStatus(imp("ready"), pathOption = off)))
        assertEquals(15000, L.pollDelayMs(null))
    }

    @Test
    fun problemTexts() {
        assertEquals("Missing: “Song” by Band: no file for it in the export", L.problemText(ImportProblem("missing", "not_found", "Song", "Band")))
        assertEquals("Missing: “Song”: several files could be it", L.problemText(ImportProblem("missing", "ambiguous", "Song")))
        assertEquals("Skipped: “Song” (Media/a.m4p): protected", L.problemText(ImportProblem("skipped", "protected", "Song", path = "Media/a.m4p")))
        assertEquals("Skipped: Media/b.mp3: unreadable", L.problemText(ImportProblem("skipped", "unreadable", path = "Media/b.mp3")))
        assertEquals("Playlist “Dir / Evening”: too many entries, only the first ones were kept", L.problemText(ImportProblem("playlist", "too_many_entries", playlist = "Dir / Evening")))
        assertEquals("Playlist “X” wasn't made: the user has too many playlists", L.problemText(ImportProblem("playlist", "too_many_playlists", playlist = "X")))
        assertEquals("Not added to Liked Songs: “Song”", L.problemText(ImportProblem("liked", "x", "Song")))
        assertEquals("Show all 3 problems", L.moreProblemsText(imp("ready")))
        assertNull(L.moreProblemsText(imp("ready", counts(problems = 1))))
    }

    @Test
    fun sourceTexts() {
        assertEquals("From an uploaded zip file", L.sourceText(ImportSource(uploadId = "abc")))
        assertEquals("From the server: /srv/exports/a", L.sourceText(ImportSource(path = "/srv/exports/a")))
    }

    @Test
    fun theZipUpload() {
        assertEquals("tt.libimport.upload.20:7:export.zip", L.uploadKey("export.zip", 20, 7))
        assertNotEquals(L.uploadKey("export.zip", 20, 8), L.uploadKey("export.zip", 20, 7))
        assertEquals(0, L.nextChunk(0, 8))
        assertEquals(2, L.nextChunk(16, 8))
        assertEquals(2, L.nextChunk(17, 8))
        assertEquals(16L to 20L, L.chunkRange(2, 8, 20))
        assertEquals(0L to 8L, L.chunkRange(0, 8, 20))
        assertEquals("Uploading: 1.5 GB of 3.0 GB (50%)", L.uploadText(ZipPhase.UPLOADING, 1_500_000_000, 3_000_000_000))
        assertEquals("Uploading: 0 kB of 820 MB (0%)", L.uploadText(ZipPhase.UPLOADING, 0, 820_000_000))
        assertTrue("Connection lost; trying again" in L.uploadText(ZipPhase.RETRYING, 1_000_000, 2_000_000, "Connection lost"))
        assertEquals("Upload failed: Not a zip", L.uploadText(ZipPhase.FAILED, 0, 1, "Not a zip"))
        assertEquals("250 GB", L.bytesText(250_000_000_000))
        assertTrue(L.isZipName("Export.ZIP"))
        assertFalse(L.isZipName("export.tar"))
    }
}
