package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.ImportCounts
import io.siggi.togethertunes.shared.admin.ImportProblem
import io.siggi.togethertunes.shared.admin.ImportSource
import io.siggi.togethertunes.shared.admin.ImportState
import io.siggi.togethertunes.shared.admin.ImportStatus
import io.siggi.togethertunes.shared.admin.LibraryImport
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

// "Import a music library" in a user's panel (the web's `libimport.ts`; library-and-ingest.md#library-import): what
// the section shows for `GET /api/admin/users/{id}/library-import` (which parts, the count texts, the progress text,
// the problems) and the zip upload's arithmetic. User-visible text says "music library", "Library.xml" and "media
// folder", never an app's name.

/** Where the section is. */
enum class ImportPhase { IDLE, OTHER, CHECKING, READY, RUNNING, FINISHED }

/** A button of the section. */
enum class ImportAction(val label: String) {
    IMPORT("Import"),
    CANCEL("Cancel"),
    CANCEL_IMPORT("Cancel import"),
}

/** The progress bar while importing. */
data class ImportProgress(val value: Int, val max: Int, val text: String)

/** What the section shows (`ImportView`). */
data class ImportView(
    val phase: ImportPhase = ImportPhase.IDLE,
    /** The source form (choice, smart playlists, Check). */
    val showForm: Boolean = true,
    /** "Folder or zip on the server": only when the server allows paths. */
    val showPathOption: Boolean = false,
    /** The allowed paths, as a hint under the path box. */
    val pathHint: String? = null,
    /** "Another import is running (for …)." */
    val otherText: String? = null,
    val heading: String? = null,
    /** Count lines (the check's counts, the counts so far, or the result). */
    val lines: List<String> = emptyList(),
    val progress: ImportProgress? = null,
    val actions: List<ImportAction> = emptyList(),
    /** Whether the problems list (and Show all) belongs on screen. */
    val showProblems: Boolean = false,
    val error: String? = null,
)

/** The zip upload's phases. */
enum class ZipPhase { STARTING, UPLOADING, RETRYING, FINISHING, FAILED }

object LibraryImportRules {
    const val HEADING = "Import a music library"
    const val INTRO = "A Library.xml export and its media folder, as one zip or as a folder on the server."
    const val UPLOAD_ZIP = "Upload a zip file"
    const val CHOOSE_ZIP = "Choose a zip file…"
    const val SERVER_PATH = "Folder or zip on the server"
    const val PATH_PLACEHOLDER = "/path/to/export"
    const val SMART_PLAYLISTS = "Also import smart playlists"
    const val CHECK = "Check"
    const val CANCEL = "Cancel"
    const val ENTER_PATH = "Enter a folder or zip file on the server."
    const val CHOOSE_A_ZIP = "Choose a zip file."
    const val NOT_A_ZIP = "Choose a .zip file."
    const val ANOTHER_UPLOAD = "Another upload is running."
    const val CANCEL_IMPORT_QUESTION = "Cancel the import? What is imported so far stays."
    const val KEEP_IMPORTING = "Keep importing"
    const val PICKER_TITLE = "Music library export"

    private val SKIP_REASONS = mapOf(
        "protected" to "protected",
        "unsupported_format" to "unsupported format",
        "unreadable" to "unreadable",
        "too_long" to "too long",
        "too_large" to "too large",
        "suspicious_compression" to "suspicious compression",
    )

    /** "1 track", "2 tracks". */
    fun plural(n: Int, one: String, many: String): String = "$n ${if (n == 1) one else many}"

    fun reasonText(reason: String?): String {
        if (reason == null) return "unknown reason"
        return SKIP_REASONS[reason] ?: reason.replace('_', ' ')
    }

    /** "Skipped: 3 (2 protected, 1 unreadable)", "Skipped: 0". */
    fun skippedText(skipped: Map<String, Int>?): String {
        val s = skipped.orEmpty()
        val parts = s.entries.filter { it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .map { "${it.value} ${reasonText(it.key)}" }
        return "Skipped: ${s.values.sum()}" + if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else ""
    }

    /** "Playlists: 31 regular, 195 smart, 7 folders" (and whether the smart ones are included). */
    fun playlistsText(c: ImportCounts, smartPlaylists: Boolean): String {
        val p = c.playlists
        var s = "Playlists: ${p.regular} regular, ${p.smart} smart, ${plural(p.folders, "folder", "folders")}"
        if (p.smart > 0) s += if (smartPlaylists) " (smart ones included)" else " (smart ones not included)"
        return s
    }

    /** The check's counts. [checking]: the "already in the library" count isn't known yet. */
    fun checkLines(c: ImportCounts, smartPlaylists: Boolean, checking: Boolean = false): List<String> = buildList {
        add("Tracks: ${c.tracks}")
        add("Matched to a file: ${c.matched}")
        add("Missing (no file for it): ${c.missing}")
        add(skippedText(c.skipped))
        add(if (checking) "Already in the library: still checking…" else "Already in the library: ${c.alreadyInLibrary}")
        if (c.videos > 0) add("Videos (imported as uncategorized): ${c.videos}")
        add("To import: ${plural(c.toImport, "file", "files")}")
        add(playlistsText(c, smartPlaylists))
        add("Files not in the list: ${c.unreferencedFiles}")
    }

    /** The counts while importing. */
    fun progressLines(c: ImportCounts): List<String> = listOf("Imported: ${c.imported}", "Already there: ${c.already}", skippedText(c.skipped))

    /** "Importing: 12 of 100 files", "Paused for disk space: 12 of 100 files. …". */
    fun progressText(i: LibraryImport): String {
        val of = "${i.counts.done} of ${plural(i.counts.toImport, "file", "files")}"
        return if (i.state == ImportState.PAUSED) "Paused for disk space: $of. It goes on by itself when there is room." else "Importing: $of"
    }

    /** The result of a finished (or cancelled) import. */
    fun resultLines(c: ImportCounts): List<String> = buildList {
        var playlists = "Playlists made: ${c.playlistsMade}"
        if (c.playlistsUpdated > 0) playlists += ", updated: ${c.playlistsUpdated}"
        add("Imported: ${c.imported}")
        add("Already there: ${c.already}")
        add(skippedText(c.skipped))
        add("Missing: ${c.missing}")
        add(playlists)
        if (c.liked > 0) add("Added to Liked Songs: ${c.liked}")
    }

    /** "Alice (alice)", or just the username when the display name is the same. */
    fun userText(username: String, displayName: String): String =
        if (displayName.isEmpty() || displayName == username) username else "$displayName ($username)"

    fun sourceText(source: ImportSource): String = source.path?.let { "From the server: $it" } ?: "From an uploaded zip file"

    /** What the section shows for the API's answer (`importView`). */
    fun importView(status: ImportStatus): ImportView {
        val i = status.import
        var v = ImportView(
            showPathOption = status.pathOption.enabled,
            pathHint = if (status.pathOption.enabled && status.pathOption.allowedPaths.isNotEmpty()) {
                "Allowed: " + status.pathOption.allowedPaths.joinToString(", ")
            } else {
                null
            },
        )
        if (i != null) {
            v = when (i.state) {
                ImportState.CHECKING -> v.copy(
                    phase = ImportPhase.CHECKING, heading = "Checking the export…", lines = checkLines(i.counts, i.smartPlaylists, true),
                    actions = listOf(ImportAction.CANCEL), showProblems = true,
                )
                ImportState.READY -> v.copy(
                    phase = ImportPhase.READY, heading = "Checked. Import these?", lines = checkLines(i.counts, i.smartPlaylists),
                    actions = listOf(ImportAction.IMPORT, ImportAction.CANCEL), showProblems = true,
                )
                ImportState.IMPORTING, ImportState.PAUSED -> v.copy(
                    phase = ImportPhase.RUNNING,
                    heading = if (i.state == ImportState.PAUSED) "Import paused" else "Importing",
                    progress = ImportProgress(i.counts.done, max(1, i.counts.toImport), progressText(i)),
                    lines = progressLines(i.counts),
                    actions = listOf(ImportAction.CANCEL_IMPORT),
                    showProblems = true,
                )
                else -> v.copy(
                    phase = ImportPhase.FINISHED,
                    heading = when (i.state) {
                        ImportState.DONE -> "Last import finished"
                        ImportState.CANCELLED -> "Last import was cancelled"
                        else -> "Last import failed"
                    },
                    error = if (i.state == ImportState.FAILED) i.error else null,
                    lines = if (i.startedAt != null) resultLines(i.counts) else emptyList(),
                    showProblems = i.startedAt != null,
                )
            }
        }
        val other = status.otherImport
        if (v.phase == ImportPhase.CHECKING || v.phase == ImportPhase.READY || v.phase == ImportPhase.RUNNING) {
            v = v.copy(showForm = false)
        } else if (other != null) {
            v = v.copy(
                phase = if (v.phase == ImportPhase.FINISHED) ImportPhase.FINISHED else ImportPhase.OTHER,
                otherText = "Another import is running (for ${userText(other.username, other.displayName)}).",
                showForm = false,
            )
        }
        return v
    }

    /** How long to wait before asking again: often while something runs, seldom otherwise. */
    fun pollDelayMs(status: ImportStatus?): Long {
        val state = status?.import?.state
        return if (state == ImportState.CHECKING || state == ImportState.IMPORTING || state == ImportState.PAUSED || status?.otherImport != null) 3000 else 15000
    }

    private val MISSING = mapOf(
        "not_found" to "no file for it in the export",
        "no_file" to "the list names no file for it",
        "ambiguous" to "several files could be it",
    )

    /** One problem as a line of text. */
    fun problemText(p: ImportProblem): String {
        val who = if (p.title != null) "“${p.title}”" + (p.artist?.let { " by $it" } ?: "") else p.path ?: "A track"
        val where = if (p.path != null && p.title != null) " (${p.path})" else ""
        return when (p.kind) {
            "missing" -> "Missing: $who: ${MISSING[p.reason ?: ""] ?: reasonText(p.reason)}"
            "skipped" -> "Skipped: $who$where: ${reasonText(p.reason)}"
            "liked" -> "Not added to Liked Songs: $who"
            "playlist" -> {
                val name = "“${p.playlist ?: "Untitled playlist"}”"
                when (p.reason) {
                    "too_many_entries" -> "Playlist $name: too many entries, only the first ones were kept"
                    "too_many_playlists" -> "Playlist $name wasn't made: the user has too many playlists"
                    else -> "Playlist $name: ${reasonText(p.reason)}"
                }
            }
            else -> "$who: ${reasonText(p.reason)}"
        }
    }

    /** "Problems (37):". */
    fun problemsHeading(count: Int): String = "Problems ($count):"

    /** "Show all 37 problems" when there are more than shown. */
    fun moreProblemsText(i: LibraryImport): String? =
        if (i.counts.problems > i.problems.size) "Show all ${i.counts.problems} problems" else null

    /** The most problems Show all fetches. */
    const val MAX_PROBLEMS = 5000

    // ---- The zip upload ----

    /** The key an unfinished upload of this file is remembered under (to resume it later). */
    fun uploadKey(name: String, size: Long, lastModified: Long): String = "tt.libimport.upload.$size:$lastModified:$name" // not-ui

    /** The chunk to send next, from what the server has. */
    fun nextChunk(receivedBytes: Long, chunkSize: Long): Long = receivedBytes / chunkSize

    /** Bytes `[start, end)` of chunk [n]. */
    fun chunkRange(n: Long, chunkSize: Long, size: Long): Pair<Long, Long> {
        val start = n * chunkSize
        return start to min(size, start + chunkSize)
    }

    /** "1.5 GB", "820 MB", "12 kB". */
    fun bytesText(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> if (bytes >= 100_000_000_000) "${(bytes / 1e9).roundToLong()} GB" else "${oneDecimal(bytes / 1e9)} GB"
        bytes >= 1_000_000 -> "${(bytes / 1e6).roundToLong()} MB"
        else -> "${max(0L, (bytes / 1e3).roundToLong())} kB"
    }

    /** JavaScript's `toFixed(1)` for the sizes shown. */
    private fun oneDecimal(x: Double): String {
        val tenths = floor(x * 10 + 0.5).toLong()
        return "${tenths / 10}.${tenths % 10}"
    }

    /** The upload's line under its progress bar. */
    fun uploadText(phase: ZipPhase, sent: Long, size: Long, error: String? = null): String {
        val pct = if (size > 0) floor(sent.toDouble() / size * 100).toInt() else 100
        return when (phase) {
            ZipPhase.STARTING -> "Starting the upload…"
            ZipPhase.UPLOADING -> "Uploading: ${bytesText(sent)} of ${bytesText(size)} ($pct%)"
            ZipPhase.RETRYING -> "Uploading: ${bytesText(sent)} of ${bytesText(size)} ($pct%). ${error ?: "Connection lost"}; trying again…"
            ZipPhase.FINISHING -> "Upload complete; checking the zip file…"
            ZipPhase.FAILED -> "Upload failed: ${error ?: "unknown error"}"
        }
    }

    /** Only `.zip` files can be uploaded (the server refuses others too). */
    fun isZipName(name: String): Boolean = name.lowercase().endsWith(".zip")

    /** The delays between retries of a failed upload (ms), the last repeating. */
    val RETRY_DELAYS_MS: List<Long> = listOf(1000, 2000, 5000, 10000, 30000)

    /** A remembered upload older than this is forgotten (the server drops unused ones after 7 days). */
    const val STORE_MAX_AGE_MS = 7L * 24 * 3600 * 1000
}
