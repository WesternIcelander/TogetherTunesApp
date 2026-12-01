package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.ShowInfo
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.UploadState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The upload rules: every case of the web's `dragdrop.test.mjs` (files, library targets) and `episodedrop.test.mjs`. */
class UploadRulesTest {
    @Test
    fun whichFilesAreMedia() {
        assertTrue(isMediaFile(FileInfo("a.mp3", "audio/mpeg")))
        assertTrue(isMediaFile(FileInfo("a.mp4", "video/mp4")))
        assertTrue(isMediaFile(FileInfo("a.flac", "")))
        assertTrue(isMediaFile(FileInfo("a.mkv", "application/octet-stream")))
        assertFalse(isMediaFile(FileInfo("a.pdf", "application/pdf")))
        assertFalse(isMediaFile(FileInfo("a.txt", "")))
        assertFalse(isMediaFile(FileInfo("noext", "")))
    }

    @Test
    fun whichFilesAreVideosAndTheTypeQuestion() {
        assertTrue(isVideoFile(FileInfo("a.mp4", "video/mp4")))
        assertTrue(isVideoFile(FileInfo("a.mkv", "")))
        assertTrue(isVideoFile(FileInfo("a.MOV", "application/octet-stream")))
        assertFalse(isVideoFile(FileInfo("a.mp3", "audio/mpeg")))
        assertFalse(isVideoFile(FileInfo("a.flac", "")))
        assertFalse(isVideoFile(FileInfo("noext", "")))
        assertEquals(FileQuestion(0, FileQuestion.Ask.NONE), fileQuestion(listOf(FileInfo("a.mp3", "audio/mpeg"))))
        assertEquals(
            FileQuestion(1, FileQuestion.Ask.ONE, "v.mp4"),
            fileQuestion(listOf(FileInfo("a.mp3", "audio/mpeg"), FileInfo("v.mp4", "video/mp4"))),
        )
        assertEquals(FileQuestion(2, FileQuestion.Ask.SEVERAL), fileQuestion(listOf(FileInfo("v.webm", ""), FileInfo("w.mp4", "video/mp4"))))
    }

    @Test
    fun uploadLines() {
        assertEquals("Checking 50%…", uploadLine(UploadState.CHECKING, 0, 100, 0.5))
        assertEquals("Checking…", uploadLine(UploadState.CHECKING, 0, 100))
        assertEquals("Uploading 25%", uploadLine(UploadState.UPLOADING, 25, 100))
        assertEquals("Uploading 0%", uploadLine(UploadState.UPLOADING, 0, 0))
        assertEquals("Finishing…", uploadLine(UploadState.PROCESSING, 100, 100))
        assertEquals("Uploaded", uploadLine(UploadState.DONE, 100, 100))
        assertEquals("Starting…", uploadLine(UploadState.STARTING, 0, 100))
        assertEquals("Paused", uploadLine(UploadState.PAUSED, 0, 100))
        assertEquals("Retrying…", uploadLine(UploadState.RETRYING, 0, 100))
        assertEquals("Failed", uploadLine(UploadState.FAILED, 0, 100))
    }

    @Test
    fun theLibraryViewsAsTargets() {
        assertEquals(LibraryTarget.SONGS, libraryTargetOf(Route.Songs))
        assertEquals(LibraryTarget.MOVIES, libraryTargetOf(Route.Movies))
        assertEquals(LibraryTarget.SHOWS, libraryTargetOf(Route.Shows))
        assertEquals(LibraryTarget.SHOWS, libraryTargetOf(Route.Show("Name")))
        assertEquals(LibraryTarget.VIDEOS, libraryTargetOf(Route.Videos))
        assertEquals(LibraryTarget.UNCATEGORIZED, libraryTargetOf(Route.Uncategorized))
        for (r in listOf(Route.Liked, Route.Search("x"), Route.Playlist("p"), Route.Rooms)) assertNull(libraryTargetOf(r), r.path)
        assertEquals("All My Songs", LibraryTarget.SONGS.title)
        assertEquals("Uncategorized Items", LibraryTarget.UNCATEGORIZED.title)
    }

    @Test
    fun theMediaTypePerLibraryTargetAndFile() {
        val audio = FileInfo("song.mp3", "audio/mpeg")
        val video = FileInfo("clip.mp4", "video/mp4")
        val bareVideo = FileInfo("ep.mkv", "")
        val bareAudio = FileInfo("x.flac", "")
        val text = FileInfo("notes.txt", "text/plain")
        fun type(t: String) = LibraryFileType.Type(t)
        assertEquals(type("audio"), libraryFileType(LibraryTarget.SONGS, audio))
        assertEquals(type("audio"), libraryFileType(LibraryTarget.SONGS, bareAudio))
        assertEquals(type("music_video"), libraryFileType(LibraryTarget.SONGS, video))
        assertEquals(type("movie"), libraryFileType(LibraryTarget.MOVIES, video))
        assertEquals(type("show"), libraryFileType(LibraryTarget.SHOWS, bareVideo))
        assertEquals(type("video"), libraryFileType(LibraryTarget.VIDEOS, video))
        assertEquals(type("uncategorized"), libraryFileType(LibraryTarget.UNCATEGORIZED, video))
        assertEquals(type("uncategorized"), libraryFileType(LibraryTarget.UNCATEGORIZED, audio))
        assertEquals(LibraryFileType.Skip("Only video files can go in Movies"), libraryFileType(LibraryTarget.MOVIES, audio))
        assertEquals(LibraryFileType.Skip("Only video files can go in Shows"), libraryFileType(LibraryTarget.SHOWS, audio))
        assertEquals(LibraryFileType.Skip("Only video files can go in Videos"), libraryFileType(LibraryTarget.VIDEOS, bareAudio))
        for (t in LibraryTarget.entries) assertEquals(LibraryFileType.Skip("not an audio or video file"), libraryFileType(t, text), t.name)
    }

    @Test
    fun aLibraryPlanKeepsTheOrderAndNamesWhatIsSkipped() {
        val files = listOf(FileInfo("a.mp4", "video/mp4"), FileInfo("b.mp3", "audio/mpeg"), FileInfo("c.pdf", "application/pdf"), FileInfo("d.webm", ""))
        val p = libraryPlan(LibraryTarget.MOVIES, files) { it }
        assertEquals(listOf("a.mp4" to "movie", "d.webm" to "movie"), p.uploads.map { it.first.name to it.second })
        assertEquals(listOf("b.mp3: Only video files can go in Movies", "c.pdf: not an audio or video file"), p.skipped)
        val s = libraryPlan(LibraryTarget.SONGS, files) { it }
        assertEquals(listOf("music_video", "audio", "music_video"), s.uploads.map { it.second })
        assertEquals(listOf("c.pdf: not an audio or video file"), s.skipped)
        val none = libraryPlan(LibraryTarget.VIDEOS, emptyList<FileInfo>()) { it }
        assertEquals(LibraryPlan(emptyList(), emptyList()), none)
    }

    // ---- episodedrop.test.mjs ----

    @Test
    fun theEpisodeInAFileName() {
        assertEquals(EpisodeGuess("My Great Show", 2, 5), guessEpisode("My.Great_Show.S02E05.1080p.mp4"))
        assertEquals(EpisodeGuess("Some Show", 1, 12), guessEpisode("Some_Show - s1e12 [720p].mkv"))
        assertEquals(EpisodeGuess("Show", 3, 4), guessEpisode("Show S03 E04.webm"))
        assertEquals(EpisodeGuess("Show", 10, 100), guessEpisode("Show.S10.E100"))
        assertEquals(EpisodeGuess("Show", 1, 2), guessEpisode("Show (S01E02).mp4"))
        assertEquals(EpisodeGuess(null, 1, 2), guessEpisode("S01E02.mp4"), "no name before it")
        assertNull(guessEpisode("Movie Night (2020).mkv"))
        assertNull(guessEpisode("ABS01E02.mp4"), "part of a longer word")
        assertNull(guessEpisode("S01E023456789"), "too many digits for an episode")
        assertEquals(EpisodeGuess("Show", 1, 99999), guessEpisode("Show S01E99999.mp4"))
    }

    @Test
    fun rowsArePrefilledPerFile() {
        assertEquals(
            listOf(
                EpisodeRow("Name S01E01.mp4", "Name", "1", "1"),
                EpisodeRow("Name S01E02.mp4", "Name", "1", "2"),
                EpisodeRow("extra.mp4", "Fallback", "", ""),
            ),
            episodeRows(listOf("Name S01E01.mp4", "Name S01E02.mp4", "extra.mp4"), "Fallback"),
        )
        assertEquals(listOf(EpisodeRow("x.mp4", "", "", "")), episodeRows(listOf("x.mp4")))
    }

    @Test
    fun theShowNameForAll() {
        assertEquals("Name", commonShowName(episodeRows(listOf("Name S01E01.mp4", "name s01e02.mp4"))))
        assertEquals("", commonShowName(episodeRows(listOf("A S01E01.mp4", "B S01E02.mp4"))))
        assertEquals("", commonShowName(episodeRows(listOf("x.mp4", "y.mp4"))))
        assertEquals("", commonShowName(emptyList()))
        val filled = fillShowName(episodeRows(listOf("A S01E01.mp4", "b.mp4")), "The Show")
        assertEquals(listOf("The Show", "The Show"), filled.map { it.showName })
        assertEquals(listOf("1", ""), filled.map { it.episode }, "only the names change")
        assertEquals("A", fillShowName(episodeRows(listOf("A S01E01.mp4")), "  ")[0].showName, "a blank field wipes nothing")
    }

    @Test
    fun whatIsMissing() {
        assertEquals(emptyList(), rowProblems(EpisodeRow("f", "S", "", "3")))
        assertEquals(listOf("the show's name", "an episode number"), rowProblems(EpisodeRow("f", " ", "", "")))
        assertEquals(
            listOf("a season number (0 or more, or empty)", "an episode number (0 or more)"),
            rowProblems(EpisodeRow("f", "S", "x", "-1")),
        )
        assertEquals(listOf("an episode number (0 or more)"), rowProblems(EpisodeRow("f", "S", "", "1000001")))
        assertEquals(
            "ep2.mp4 needs the show's name and an episode number.",
            formProblem(listOf(EpisodeRow("ok.mp4", "S", "1", "1"), EpisodeRow("ep2.mp4", "", "", ""))),
        )
        assertEquals(
            "e.mp4 needs the show's name, a season number (0 or more, or empty) and an episode number.",
            formProblem(listOf(EpisodeRow("e.mp4", "", "x", ""))),
        )
        assertEquals("", formProblem(emptyList()))
    }

    @Test
    fun theClassifyBodiesInTheFilesOrder() {
        assertEquals(
            EpisodeBodies.Ok(
                listOf(
                    MediaTypeChoice("show", ShowInfo("Name", 1, 1)),
                    MediaTypeChoice("show", ShowInfo("Name", 1, 2)),
                ),
            ),
            episodeBodies(episodeRows(listOf("Name S01E01.mp4", "Name S01E02.mp4"))),
        )
        assertEquals(EpisodeBodies.Ok(listOf(MediaTypeChoice("show", ShowInfo("S", null, 0)))), episodeBodies(listOf(EpisodeRow("e.mp4", " S ", "", "0"))))
        assertEquals(EpisodeBodies.Problem("e.mp4 needs an episode number."), episodeBodies(listOf(EpisodeRow("e.mp4", "S", "", ""))))
    }
}
