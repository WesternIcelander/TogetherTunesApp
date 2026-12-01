package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.MediaType
import io.siggi.togethertunes.shared.nav.Route
import io.siggi.togethertunes.shared.upload.UploadState
import kotlin.math.floor

// Which files are uploaded where, with which type (the web's `dragdrop.ts` "dropped files" and "the library views
// as drop targets" parts, and `episodedrop.ts`; ui.md "Library rules"). The file pickers (this step) and the
// drops (the drag-and-drop steps) both go through these rules and UploadsViewModel. Pure logic, no UI.

/** A file as the rules see it: its name and MIME type ("" when unknown). */
data class FileInfo(val name: String, val type: String = "")

private val VIDEO_EXTENSIONS = listOf(
    "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "mpg", "mpeg", "ts", "m2ts", "mts", "3gp", "ogv", "vob",
)

private val AUDIO_EXTENSIONS = listOf(
    "mp3", "m4a", "aac", "flac", "wav", "ogg", "oga", "opus", "wma", "aif", "aiff", "alac", "mka", "ape", "wv",
)

private fun extension(name: String): String? {
    val dot = name.lastIndexOf('.')
    return if (dot >= 0) name.substring(dot + 1).lowercase() else null
}

private fun untyped(type: String) = type == "" || type == "application/octet-stream"

/** Whether a file looks like a video (its type, else its extension): only videos get a type (`isVideoFile`). */
fun isVideoFile(f: FileInfo): Boolean {
    if (f.type.startsWith("video/")) return true
    if (!untyped(f.type)) return false
    return extension(f.name) in VIDEO_EXTENSIONS
}

/** Whether a file looks like audio or video (its type, else its extension): what the queue takes (`isMediaFile`). */
fun isMediaFile(f: FileInfo): Boolean {
    if (f.type.startsWith("audio/") || isVideoFile(f)) return true
    if (!untyped(f.type)) return false
    return extension(f.name) in AUDIO_EXTENSIONS
}

/** The type question for files going into a playlist: none (no videos), for one video, or one type for several. */
data class FileQuestion(val videos: Int, val ask: Ask, val name: String? = null) {
    enum class Ask { NONE, ONE, SEVERAL }
}

/** The type question for [files] (`fileDropQuestion`). */
fun fileQuestion(files: List<FileInfo>): FileQuestion {
    val videos = files.filter(::isVideoFile)
    return when (videos.size) {
        0 -> FileQuestion(0, FileQuestion.Ask.NONE)
        1 -> FileQuestion(1, FileQuestion.Ask.ONE, videos[0].name)
        else -> FileQuestion(videos.size, FileQuestion.Ask.SEVERAL)
    }
}

/** One file's line in the uploads box (`uploadLine`). */
fun uploadLine(state: UploadState, sent: Long, size: Long, checked: Double? = null): String = when (state) {
    UploadState.CHECKING -> "Checking" + (if (checked != null) " " + floor(checked * 100).toInt() + "%" else "") + "…"
    UploadState.STARTING -> "Starting…"
    UploadState.UPLOADING -> "Uploading " + (if (size > 0) floor(sent.toDouble() / size * 100).toInt() else 0) + "%"
    UploadState.PAUSED -> "Paused"
    UploadState.RETRYING -> "Retrying…"
    UploadState.PROCESSING -> "Finishing…"
    UploadState.DONE -> "Uploaded"
    UploadState.FAILED -> "Failed"
}

/**
 * The library views that take files (`LibraryTarget`): All My Songs, Movies, Shows, Videos and Uncategorized Items.
 * They have no order of their own, so files go in without a position.
 */
enum class LibraryTarget(val title: String) {
    SONGS("All My Songs"),
    MOVIES("Movies"),
    SHOWS("Shows"),
    VIDEOS("Videos"),
    UNCATEGORIZED("Uncategorized Items"),
}

/** The library target of a list's screen (a show's own list is Shows), or null for the others (`libraryTargetOf`). */
fun libraryTargetOf(route: Route): LibraryTarget? = when (route) {
    is Route.Songs -> LibraryTarget.SONGS
    is Route.Movies -> LibraryTarget.MOVIES
    is Route.Shows, is Route.Show -> LibraryTarget.SHOWS
    is Route.Videos -> LibraryTarget.VIDEOS
    is Route.Uncategorized -> LibraryTarget.UNCATEGORIZED
    else -> null
}

/** The media type a file going into a library view gets, or why it is skipped. */
sealed class LibraryFileType {
    data class Type(val mediaType: String) : LibraryFileType()
    data class Skip(val reason: String) : LibraryFileType()
}

/**
 * The media type a file going into [t] is uploaded with, or the reason it is skipped (`libraryFileType`):
 * All My Songs: audio → `audio`, video → `music_video`; Movies → `movie`, Shows → `show`, Videos → `video` (video
 * files only); Uncategorized Items → `uncategorized`. Files that aren't audio or video are skipped everywhere.
 */
fun libraryFileType(t: LibraryTarget, f: FileInfo): LibraryFileType {
    if (!isMediaFile(f)) return LibraryFileType.Skip(NOT_MEDIA)
    val video = isVideoFile(f)
    return when (t) {
        LibraryTarget.SONGS -> LibraryFileType.Type(if (video) MediaType.MUSIC_VIDEO else MediaType.AUDIO)
        LibraryTarget.UNCATEGORIZED -> LibraryFileType.Type(MediaType.UNCATEGORIZED)
        LibraryTarget.MOVIES -> if (video) LibraryFileType.Type(MediaType.MOVIE) else LibraryFileType.Skip(onlyVideos(t))
        LibraryTarget.SHOWS -> if (video) LibraryFileType.Type(MediaType.SHOW) else LibraryFileType.Skip(onlyVideos(t))
        LibraryTarget.VIDEOS -> if (video) LibraryFileType.Type(MediaType.VIDEO) else LibraryFileType.Skip(onlyVideos(t))
    }
}

/** What goes into a library view: the uploads (with their type, in order) and what is skipped ("name: reason"). */
data class LibraryPlan<F>(val uploads: List<Pair<F, String>>, val skipped: List<String>)

/** Files going into [t] (`libraryDropPlan`); [info] says what each file is. */
fun <F> libraryPlan(t: LibraryTarget, files: List<F>, info: (F) -> FileInfo): LibraryPlan<F> {
    val uploads = mutableListOf<Pair<F, String>>()
    val skipped = mutableListOf<String>()
    for (file in files) {
        val i = info(file)
        when (val r = libraryFileType(t, i)) {
            is LibraryFileType.Skip -> skipped += i.name + ": " + r.reason
            is LibraryFileType.Type -> uploads += file to r.mediaType
        }
    }
    return LibraryPlan(uploads, skipped)
}

/** "not an audio or video file". */
const val NOT_MEDIA = "not an audio or video file"

/** "Only video files can go in Movies". */
fun onlyVideos(t: LibraryTarget): String = "Only video files can go in " + t.title

// ---- Show episodes (`episodedrop.ts`) ----

/** The largest season or episode number the server takes (MediaType.Show.MAX_NUMBER). */
private const val MAX_NUMBER = 1_000_000

/** `S01E02`, `s1e2`, `S01.E02`, `S01 E02`, not inside a longer word. */
private val SXXEYY = Regex("(^|[^A-Za-z0-9])[Ss](\\d{1,4})[ ._-]?[Ee](\\d{1,5})(?![0-9])")

/** What a file name says about the episode (any part may be missing). */
data class EpisodeGuess(val name: String? = null, val season: Int? = null, val episode: Int? = null)

private fun number(digits: String): Int? {
    val n = digits.toLongOrNull() ?: return null
    return if (n <= MAX_NUMBER) n.toInt() else null
}

/**
 * The show, season and episode in a file name (`guessEpisode`): with `SxxEyy`, the season and episode from it and the
 * show name from what comes before (dots and underscores become spaces; trailing separators and brackets go). Null
 * when the name has no `SxxEyy`.
 */
fun guessEpisode(fileName: String): EpisodeGuess? {
    val m = SXXEYY.find(fileName) ?: return null
    val start = m.range.first + m.groupValues[1].length
    val name = fileName.substring(0, start)
        .replace(Regex("[._]+"), " ")
        .replace(Regex("[\\s\\-\\[(]+$"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
    return EpisodeGuess(name.ifEmpty { null }, number(m.groupValues[2]), number(m.groupValues[3]))
}

/** One row of the Show episodes dialog: the file and the form's values (as typed). */
data class EpisodeRow(val fileName: String, val showName: String, val season: String, val episode: String)

/** The dialog's rows, prefilled from each file name; [fallbackName] (the show open) fills a missing show name. */
fun episodeRows(fileNames: List<String>, fallbackName: String = ""): List<EpisodeRow> = fileNames.map { f ->
    val g = guessEpisode(f)
    EpisodeRow(f, g?.name ?: fallbackName.trim(), g?.season?.toString().orEmpty(), g?.episode?.toString().orEmpty())
}

/** The "Show name for all" field's starting value: the name every row has (ignoring case), else empty. */
fun commonShowName(rows: List<EpisodeRow>): String {
    val first = rows.firstOrNull()?.showName?.trim().orEmpty()
    if (first.isEmpty()) return ""
    return if (rows.all { it.showName.trim().lowercase() == first.lowercase() }) first else ""
}

/** The rows after typing [name] into "Show name for all": every row gets it (a blank field changes nothing). */
fun fillShowName(rows: List<EpisodeRow>, name: String): List<EpisodeRow> =
    if (name.isBlank()) rows.toList() else rows.map { it.copy(showName = name) }

/** What a row is missing or has wrong, as short texts; empty when fine. */
fun rowProblems(r: EpisodeRow): List<String> {
    val out = mutableListOf<String>()
    if (r.showName.isBlank()) out += "the show's name"
    val season = r.season.trim()
    if (season.isNotEmpty() && !validNumber(season)) out += "a season number (0 or more, or empty)"
    val episode = r.episode.trim()
    if (episode.isEmpty()) out += "an episode number" else if (!validNumber(episode)) out += "an episode number (0 or more)"
    return out
}

private fun validNumber(s: String): Boolean =
    s.length in 1..7 && s.all { it in '0'..'9' } && s.toLong() <= MAX_NUMBER

/** The first problem of the form as one line ("ep2.mp4 needs the show's name and an episode number."), or "". */
fun formProblem(rows: List<EpisodeRow>): String {
    for (r in rows) {
        val p = rowProblems(r)
        if (p.isEmpty()) continue
        val list = if (p.size == 1) p[0] else p.dropLast(1).joinToString(", ") + " and " + p.last()
        return r.fileName + " needs " + list + "."
    }
    return ""
}

/** The rows' `{mediaType: "show", show}` choices in order, or the problem text. */
sealed class EpisodeBodies {
    data class Ok(val choices: List<MediaTypeChoice>) : EpisodeBodies()
    data class Problem(val error: String) : EpisodeBodies()
}

/** The classify choices for the rows (`episodeBodies`). */
fun episodeBodies(rows: List<EpisodeRow>): EpisodeBodies {
    val problem = formProblem(rows)
    if (problem.isNotEmpty()) return EpisodeBodies.Problem(problem)
    val out = mutableListOf<MediaTypeChoice>()
    for (r in rows) {
        when (val b = mediaTypeBody(MediaType.SHOW, r.showName, r.season, r.episode)) {
            is MediaTypeBody.Problem -> return EpisodeBodies.Problem(r.fileName + ": " + b.error)
            is MediaTypeBody.Ok -> {
                if (b.body.show == null) return EpisodeBodies.Problem(r.fileName + ": " + SHOW_NEEDS_NAME)
                out += b.body
            }
        }
    }
    return EpisodeBodies.Ok(out)
}
