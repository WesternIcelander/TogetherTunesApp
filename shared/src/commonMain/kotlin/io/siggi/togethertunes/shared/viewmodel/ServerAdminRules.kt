package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.admin.AdminSetting
import io.siggi.togethertunes.shared.admin.CardOutput
import io.siggi.togethertunes.shared.admin.CardScreen
import io.siggi.togethertunes.shared.admin.CardsInfo
import io.siggi.togethertunes.shared.admin.ConnectionTest
import io.siggi.togethertunes.shared.admin.EncodingInfo
import io.siggi.togethertunes.shared.admin.FontsInfo
import io.siggi.togethertunes.shared.admin.ScriptFont
import io.siggi.togethertunes.shared.admin.ServiceStatus
import io.siggi.togethertunes.shared.admin.StorageStatus
import io.siggi.togethertunes.shared.admin.UpdateLog
import io.siggi.togethertunes.shared.admin.UpdateStarted
import io.siggi.togethertunes.shared.jobs.JobRow
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

// Administration's server half, without UI: the web's `admin.ts` settings form (field values, the PATCH body of what
// changed, defaults, the encoding question), `storage.ts`, `fonts.ts`, `customcards.ts`, `youtubeservice.ts` (in
// generic words: an app string never names the service, CLAUDE.md) and `jobs.ts`'s admin actions. The server checks
// every value again.

/** One field of the settings form: the setting and what is typed or picked now. */
data class SettingDraft(
    val text: String = "",
    val checked: Boolean = false,
    val perHour: String = "",
    val maxItemBytes: String = "",
)

/** The settings form's body, or what is wrong with it. */
data class SettingsChanges(val changes: JsonObject = JsonObject(emptyMap()), val error: String? = null)

/** A font choice of the card font picker. */
data class CardFontChoice(val value: String, val label: String)

object ServerAdminRules {
    const val ADMIN_SETTINGS = "admin.settings" // not-ui
    const val ADMIN_JOBS = "admin.jobs" // not-ui

    // Setting keys the forms treat specially (never shown from here: the form shows the server's keys).
    const val SERVICE_URL = "youtube.serviceUrl" // not-ui
    const val SERVICE_TOKEN = "youtube.serviceToken" // not-ui
    const val OUTPUT_PROFILE = "output.profile" // not-ui
    const val OUTPUT_BITRATE = "output.videoBitrateKbps" // not-ui
    const val CARD_FONT_KEY = "cards.font" // not-ui
    const val FONTS_AUTO = "fonts.autoDownload" // not-ui
    const val FONTS_CJK = "fonts.cjkVariant" // not-ui
    private const val FONTS_GROUP = "fonts" // not-ui

    // ---- Storage (storage.ts) ----

    private const val GIB = 1024.0 * 1024.0 * 1024.0

    /** Bytes as GiB for display and inputs: up to 3 decimals, no trailing zeros (`formatGib`). */
    fun formatGib(bytes: Long): String = number((bytes / GIB * 1000).roundToLong() / 1000.0)

    /** A GiB form value as whole bytes, or null if it isn't a number (`parseGib`). */
    fun parseGib(text: String): Long? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val v = t.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return (v * GIB).roundToLong()
    }

    /** The storage box's line: free space and the minimum (`storageText`). */
    fun storageLine(s: StorageStatus): String {
        val free = if (s.freeBytes == null) {
            "Free space on the data volume: unknown (it couldn't be measured)."
        } else {
            "Free space on the data volume: " + formatGib(s.freeBytes) + " GiB" + (if (s.totalBytes == null) "." else " of " + formatGib(s.totalBytes) + " GiB.")
        }
        val min = if (s.minFreeBytes == 0L) " Minimum: off (storage.minFreeBytes is 0)." else " Minimum: " + formatGib(s.minFreeBytes) + " GiB."
        return free + min
    }

    /** The warning while free space is below the minimum (the web's names no service: "links"), or null. */
    fun storageWarning(s: StorageStatus): String? = if (!s.low) {
        null
    } else {
        "Free space is below the minimum: uploads and links are refused and queued ingest jobs wait until space is freed " +
            "(delete or purge items, or lower the minimum)."
    }

    const val STORAGE = "Storage"

    // ---- Settings (admin.ts) ----

    const val SETTINGS_TITLE = "Server settings"
    const val SAVE_SETTINGS = "Save settings"
    const val NOTHING_CHANGED = "Nothing changed."
    const val DEFAULT = "Default"
    const val CLEAR = "Clear"
    const val CLEAR_HINT = "Remove the stored value"
    const val UNIT_GIB = "GiB"
    const val PER_HOUR = "per hour,"
    const val BYTES_PER_ITEM = "bytes per item"
    const val TEXT_PLACEHOLDER = "(nothing shown)"
    const val LIST_PLACEHOLDER = "One entry per line"
    const val SECRET_SET = "(set; leave blank to keep)"
    const val SECRET_NOT_SET = "(not set)"
    const val CHANGE = "Change"

    /** Without the tool that removes personal data from uploads (`purchaseDataRemoval: false`). */
    const val CLEANING_NOTE = "TrackSplitter isn't installed (tools.tracksplitter), so personal data can't be removed from uploaded " +
        "music files: files bought from a music store can name the buyer. Uploaded .m4a files are therefore played from their " +
        "converted copy, and their original files aren't served."

    private val GROUPS = mapOf(
        "accounts" to "Accounts",
        "guests" to "Guests",
        "library" to "Library",
        "retention" to "Retention",
        "storage" to "Storage",
        "output" to "Output encoding",
        "outputs" to "Outputs",
        "autoplay" to "Autoplay",
        "overlay" to "Overlay",
    )

    /** A group's heading (the server's name when unknown). */
    fun groupLabel(group: String): String = GROUPS[group] ?: group

    /** What an unset value means, where it isn't just "none". */
    private val UNSET_TEXT = mapOf(OUTPUT_BITRATE to "the profile's default")

    /** The Settings section leaves out the card font settings (the Fonts section edits them). */
    fun withoutFonts(items: List<AdminSetting>): List<AdminSetting> = items.filter { it.group != FONTS_GROUP }

    /** A placeholder for an empty integer field ("the profile's default"), or null. */
    fun unsetPlaceholder(key: String): String? = UNSET_TEXT[key]

    /** A value for people (`describe`): "(none)", "5 GiB", "3 entries", "12 characters", "3 per hour, … bytes per item". */
    fun describe(value: JsonElement?, type: String?, key: String?): String {
        if (value == null || value is JsonNull) return key?.let { UNSET_TEXT[it] } ?: "(none)"
        if (value is JsonArray) return if (value.isEmpty()) "(empty)" else "${value.size} entries"
        if (value is JsonObject) {
            return (value["perHour"].text()) + " per hour, " + value["maxItemBytes"].text() + " bytes per item"
        }
        val p = value as JsonPrimitive
        if (type == "bytes" && !p.isString) p.longOrNull?.let { return if (it == 0L) "0 (off)" else formatGib(it) + " GiB" }
        if (type == "text" && p.isString) return if (p.content.isEmpty()) "(empty)" else "${p.content.length} characters"
        return p.content
    }

    private fun JsonElement?.text(): String = (this as? JsonPrimitive)?.content ?: "0"

    /** The line beside a field: "default: …", or for a secret whether one is set. */
    fun defaultLine(s: AdminSetting): String =
        if (s.type == "secret") (if (s.isSet == true) "set" else "not set") else "default: " + describe(s.default, s.type, s.key)

    /** The reset button's label: Clear for a secret, else Default. */
    fun resetLabel(s: AdminSetting): String = if (s.type == "secret") CLEAR else DEFAULT

    /** The reset button's hint. */
    fun resetHint(s: AdminSetting): String = if (s.type == "secret") CLEAR_HINT else "Reset to " + describe(s.default, s.type, s.key)

    /** A secret's placeholder. */
    fun secretPlaceholder(s: AdminSetting): String = if (s.isSet == true) SECRET_SET else SECRET_NOT_SET

    /** The form's starting value of [s] (`settingRow`). */
    fun draftOf(s: AdminSetting): SettingDraft {
        val v = s.value?.takeIf { it !is JsonNull }
        val p = v as? JsonPrimitive
        return when (s.type) {
            "boolean" -> SettingDraft(checked = p?.booleanOrNull == true)
            "integer" -> SettingDraft(text = p?.content.orEmpty())
            "bytes" -> SettingDraft(text = p?.longOrNull?.let { formatGib(it) }.orEmpty())
            "uploadQuota" -> {
                val o = v as? JsonObject
                SettingDraft(perHour = o?.get("perHour").text(), maxItemBytes = o?.get("maxItemBytes").text())
            }
            "stringList" -> SettingDraft(text = (v as? JsonArray)?.joinToString("\n") { (it as? JsonPrimitive)?.content.orEmpty() }.orEmpty())
            "secret" -> SettingDraft()
            else -> SettingDraft(text = if (p != null && p.isString) p.content else p?.content.orEmpty())
        }
    }

    /**
     * The settings whose form value differs from the loaded one, as a PATCH body (`changedSettings`): an empty integer
     * field resets to the default, unchanged GiB text keeps the stored bytes, a blank secret keeps the stored one. A
     * number field that isn't a number is an error (the web would send it as a reset).
     */
    fun changes(settings: List<AdminSetting>, drafts: Map<String, SettingDraft>): SettingsChanges {
        val out = LinkedHashMap<String, JsonElement>()
        for (s in settings) {
            val d = drafts[s.key] ?: draftOf(s)
            val value: JsonElement = when (s.type) {
                "boolean" -> JsonPrimitive(d.checked)
                "integer" -> {
                    val t = d.text.trim()
                    if (t.isEmpty()) JsonNull else numberOf(t) ?: return SettingsChanges(error = notANumber(s.key))
                }
                "bytes" -> {
                    val stored = (s.value as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
                    if (stored != null && d.text.trim() == formatGib(stored)) {
                        JsonPrimitive(stored)
                    } else {
                        JsonPrimitive(parseGib(d.text) ?: return SettingsChanges(error = notANumber(s.key)))
                    }
                }
                "uploadQuota" -> {
                    val perHour = quotaNumber(d.perHour) ?: return SettingsChanges(error = notANumber(s.key))
                    val bytes = quotaNumber(d.maxItemBytes) ?: return SettingsChanges(error = notANumber(s.key))
                    JsonObject(mapOf("perHour" to perHour, "maxItemBytes" to bytes))
                }
                "stringList" -> JsonArray(d.text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.map { JsonPrimitive(it) })
                "text" -> JsonPrimitive(d.text.replace("\r\n", "\n").replace("\r", "\n").trim())
                "string" -> if (d.text.isEmpty()) JsonNull else JsonPrimitive(d.text)
                "secret" -> {
                    val t = d.text.trim()
                    if (t.isNotEmpty()) out[s.key] = JsonPrimitive(t)
                    continue
                }
                else -> JsonPrimitive(d.text)
            }
            val before = s.value ?: JsonNull
            if (!sameValue(value, before)) out[s.key] = value
        }
        return SettingsChanges(JsonObject(out))
    }

    /** `JSON.stringify` equality: numbers by value (5 and 5.0 are the same), objects regardless of key order. */
    private fun sameValue(a: JsonElement, b: JsonElement): Boolean {
        if (a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString && a !is JsonNull && b !is JsonNull) {
            val x = a.content.toDoubleOrNull()
            val y = b.content.toDoubleOrNull()
            if (x != null && y != null) return x == y
        }
        return a == b
    }

    /** "15" → 15, "1.5" → 1.5, else null. */
    private fun numberOf(text: String): JsonPrimitive? {
        text.toLongOrNull()?.let { return JsonPrimitive(it) }
        val d = text.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        return if (d == floor(d) && kotlin.math.abs(d) < 9.0e15) JsonPrimitive(d.toLong()) else JsonPrimitive(d)
    }

    /** An upload quota part: empty is 0, as the web's `Number("")`. */
    private fun quotaNumber(text: String): JsonPrimitive? = if (text.trim().isEmpty()) JsonPrimitive(0) else numberOf(text.trim())

    fun notANumber(key: String): String = "$key: enter a number."

    /** The value [key] would have after [changes] (`valueAfter`; a reset gives the default). */
    fun valueAfter(settings: List<AdminSetting>, changes: JsonObject, key: String): JsonElement? {
        val s = settings.firstOrNull { it.key == key } ?: return null
        if (key !in changes) return s.value
        val v = changes[key]
        return if (v == null || v is JsonNull) s.default else v
    }

    /** Whether [changes] touch the output encoding (then the server is asked what it would re-encode first). */
    fun touchesEncoding(changes: JsonObject): Boolean = OUTPUT_PROFILE in changes || OUTPUT_BITRATE in changes

    /** The profile and bitrate to ask `/api/admin/encoding` about. */
    fun encodingQuery(settings: List<AdminSetting>, changes: JsonObject): Pair<String?, Long?> {
        val profile = (valueAfter(settings, changes, OUTPUT_PROFILE) as? JsonPrimitive)?.takeIf { it.isString }?.content
        val bitrate = (valueAfter(settings, changes, OUTPUT_BITRATE) as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.roundToLong()
        return profile to bitrate
    }

    /** The question before a change of the output encoding, or null when the encoding stays the same (`confirmEncodingChange`). */
    fun encodingQuestion(info: EncodingInfo): String? {
        if (info.encoding == info.current) return null
        val items = if (info.reencodeItems == 1) "1 item" else "${info.reencodeItems} items"
        return "Change the output encoding from ${info.current} to ${info.encoding}?\n\n" +
            "$items will re-encode (this takes a while and keeps the ingest workers busy). " +
            "Until an item is re-encoded, the program output shows “Loading…” for it; players in the apps and on the web are not affected. " +
            "Running program outputs restart: .ts viewers and RTMP pushes reconnect."
    }

    /** After Save settings: "Saved a, b." plus what the server changed on top. */
    fun savedText(keys: Collection<String>, adjusted: List<String>?, after: (String) -> Boolean?): String =
        "Saved " + keys.joinToString(", ") + "." + adjustedSuffix(adjusted, after)

    /** After Default / Clear. */
    fun resetText(key: String, adjusted: List<String>?, after: (String) -> Boolean?): String = "Reset $key." + adjustedSuffix(adjusted, after)

    private fun adjustedSuffix(adjusted: List<String>?, after: (String) -> Boolean?): String =
        RoomSettingsRules.adjustedNotice(adjusted, after) { it }?.let { " $it" }.orEmpty()

    // ---- The online video service box (youtubeservice.ts, in generic words) ----

    const val SERVICE_TITLE = "Online video service"
    const val SERVICE_INTRO = "Links, searches and downloads from online video sites go through the online video service, a " +
        "separate service that runs the downloader and keeps it, its token provider and media tools up to date. Set its URL in " +
        "the Library settings below, and its token unless this server's address is on the service's allow list. Cookies for the " +
        "sites go into the service, not here."
    const val UPDATE_NOW = "Update now"
    const val SHOW_LOG = "Show update log"
    const val TEST_CONNECTION = "Test connection"
    const val TESTING = "Testing…"
    private const val THE_SERVICE = "the online video service"

    /** While an update runs (the box polls meanwhile and Update now is off). */
    fun updating(s: ServiceStatus): Boolean = s.updating == true

    /** The first line: set up or not, reachable or not. */
    fun serviceStatusText(s: ServiceStatus): String {
        if (!s.configured) return "No online video service is set (its URL in the Library settings), so links to online videos and searches don't work."
        if (!s.reachable) return "The online video service can't be reached" + (s.error?.let { ": $it" } ?: ".")
        val jobs = s.activeJobs?.let { " $it " + (if (it == 1) "download" else "downloads") + " running." }.orEmpty()
        return (if (updating(s)) "The online video service is updating its tools…" else "The online video service is running.") + jobs
    }

    /** One line per known version, with generic labels. */
    fun versionLines(s: ServiceStatus): List<String> {
        val v = s.versions ?: return emptyList()
        return buildList {
            fun add(label: String, value: String?, extra: String? = null) {
                if (!value.isNullOrEmpty()) add("$label $value" + extra.orEmpty())
            }
            add("Downloader", v.ytdlp, v.channel?.let { " ($it)" })
            add("Downloader challenge solver", v.ytdlpEjs)
            add("Token provider plugin", v.tokenPlugin)
            add("Token provider", v.tokenProvider)
            add("JavaScript runtime", v.deno)
            add("Media tools", v.ffmpeg)
        }
    }

    /** The token providers' health, or null if unknown. */
    fun providerText(s: ServiceStatus): String? {
        val p = s.providers ?: return null
        if (p.total == 0) return "No token provider is running."
        return if (p.ready == p.total) "Token provider ready." else "Token providers ready: ${p.ready} of ${p.total}."
    }

    /** The last update's line and whether it is a warning (even the newest tools fail), or null. */
    fun lastUpdateText(s: ServiceStatus): Pair<String, Boolean>? {
        val u = s.lastUpdate ?: return null
        val result = u.result ?: return null
        val whenText = if (u.time == null) "Last update" else "Last update " + u.time
        return when (result) {
            "updated" -> "$whenText: updated to newer tools." to false
            "up_to_date" -> "$whenText: already up to date." to false
            "rejected" -> "$whenText: newer tools failed their self-test, so the current ones stay." to false
            "failing" -> "$whenText: even the newest tools fail their self-test; online video links probably don't work until a fix ships." to true
            else -> "$whenText: $result." to false
        }
    }

    /** What Update now says. */
    fun startedText(u: UpdateStarted): String =
        if (u.started) "Update started; the new tools are tested before they are used." else "No update started" + (u.reason?.let { ": $it." } ?: ".")

    /** The update log's text. */
    fun logText(l: UpdateLog): String {
        val log = l.log ?: return "The online video service hasn't updated its tools yet."
        return (if (l.truncated) "(only the end of the log)\n" else "") + log
    }

    /** Test connection's result and whether it is good (the service answers and accepts the token). */
    fun testText(t: ConnectionTest): Pair<String, Boolean> {
        val where = if (t.url == null) THE_SERVICE else "$THE_SERVICE at ${t.url}"
        if (!t.reachable) return "Can't reach $where: ${t.error ?: "no answer"}." to false
        return when (t.tokenAccepted) {
            true -> "OK: $where answers and accepts this server." to true
            false -> where.replaceFirstChar { it.uppercaseChar() } + " answers but refuses the token: set its token in the Library " +
                "settings to one of its tokens, or put this server's address on its allow list." to false
            null -> (t.error ?: "${where.replaceFirstChar { it.uppercaseChar() }} gave an unexpected answer.") to false
        }
    }

    // ---- Fonts (fonts.ts) ----

    const val FONTS_TITLE = "Card fonts"
    const val CARD_FONT = "Card font"
    const val CARD_FONT_INTRO = "The font card text is drawn with. Characters it lacks fall back to the built-in font, the downloaded " +
        "script fonts and then any installed font."
    const val USE_FONT = "Use this font"
    const val UPLOAD_FONT_TITLE = "Upload a font"
    const val UPLOAD_FONT_INTRO = "A TrueType or OpenType file (at most 32 MiB), e.g. for servers without internet access."
    const val UPLOAD_FONT = "Upload a font…"
    const val SCRIPT_FONTS = "Script fonts"
    const val AUTO_DOWNLOAD = "Download a missing script font when a card needs it"
    const val CJK_LABEL = "Han characters without kana or hangul are drawn as"
    const val DOWNLOAD = "Download"
    const val REMOVE = "Remove"
    const val UNCOVERED_TITLE = "Characters without a font"
    const val ALL_COVERED = "Every character in the library's titles, artists and albums has a font."
    const val NONE_KNOWN = "none known"
    const val COL_FONT = "Font"
    const val COL_SCRIPTS = "Scripts"
    const val COL_SIZE = "Size"
    const val COL_STATUS = "Status"
    const val COL_CHARACTER = "Character"
    const val COL_CODE_POINT = "Code point"
    const val COL_SCRIPT = "Script"
    const val COL_ITEMS = "Items"
    const val COL_FONT_HAS_IT = "Font that has it"
    const val FONT_PICKER_TITLE = "Upload a font"

    /** The largest font the server accepts. */
    const val MAX_FONT_BYTES = 32L * 1024 * 1024

    /** The CJK variants (`fonts.cjkVariant`) with their labels. */
    val CJK_VARIANTS: List<Pair<String, String>> = listOf(
        "jp" to "Japanese",
        "kr" to "Korean",
        "sc" to "Simplified Chinese",
        "tc" to "Traditional Chinese",
    )

    /** `12.3 MB` (decimal megabytes, one decimal; below 0.1 MB in kB). */
    fun formatSize(bytes: Long): String {
        if (bytes < 100_000) return "${max(1L, (bytes / 1000.0).roundToLong())} kB"
        val tenths = (bytes / 100_000.0).roundToLong()
        return "${tenths / 10}.${tenths % 10} MB"
    }

    /** What a script font's status reads as, e.g. "Failed: HTTP 404 (retrying at 14:05)". */
    fun fontStatusText(font: ScriptFont, timeText: (Long) -> String): String = when (font.status) {
        "installed" -> "Installed"
        "queued" -> "Queued"
        "downloading" -> "Downloading…"
        "failed" -> "Failed: " + (font.error ?: "unknown error") + (font.retryAt?.let { " (retrying at ${timeText(it)})" }.orEmpty())
        else -> "Not downloaded"
    }

    /** Whether a download is under way (the section refreshes until it isn't). */
    fun fontsBusy(info: FontsInfo): Boolean = info.fonts.any { it.status == "queued" || it.status == "downloading" }

    /** Whether a font's Download is off (queued or downloading). */
    fun fontPending(font: ScriptFont): Boolean = font.status == "queued" || font.status == "downloading"

    /** The card font choices: value (as stored in `cards.font`, "bundled" for the default) and label. */
    fun cardFontChoices(info: FontsInfo): List<CardFontChoice> {
        val out = mutableListOf(CardFontChoice(info.choices.bundled.value, info.choices.bundled.label))
        for (u in info.choices.uploads) out += CardFontChoice(u.value, "${u.family} (uploaded)")
        for (f in info.choices.system) out += CardFontChoice("system:$f", "$f (installed)")
        if (out.none { it.value == info.cardFont }) out += CardFontChoice(info.cardFont, "${info.cardFont} (not available; the built-in font is used)")
        return out
    }

    /** The `cards.font` value for a choice: null for the built-in font. */
    fun cardFontSetting(value: String): String? = if (value == "bundled") null else value

    /** Download all's button. */
    fun downloadAllLabel(info: FontsInfo): String = "Download all (${formatSize(info.missingBytes)})"

    /** The question before Download all. */
    fun downloadAllText(info: FontsInfo): String {
        val missing = info.fonts.count { it.status != "installed" }
        return "Download $missing font" + (if (missing == 1) "" else "s") + " (${formatSize(info.missingBytes)})?"
    }

    /** An uploaded font's line. */
    fun uploadLine(family: String, size: Long): String = "$family (${formatSize(size)})"

    fun uploadedFontText(family: String): String = "Uploaded $family. Pick it as the card font to use it."

    fun deletedFontText(family: String): String = "Deleted $family."

    fun savedSettingText(key: String): String = "Saved $key."

    /** Whether a picked file looks like a font (by type or name; the server checks it). */
    fun checkFont(name: String, size: Long): String? {
        val n = name.lowercase()
        if (!(n.endsWith(".ttf") || n.endsWith(".otf"))) return "Pick a TrueType or OpenType font file (.ttf or .otf)."
        if (size > MAX_FONT_BYTES) return "The font is larger than 32 MiB."
        if (size == 0L) return "The file is empty."
        return null
    }

    /** The MIME type a font file is sent with. */
    fun fontType(name: String, type: String): String = when {
        type.isNotEmpty() && type != "application/octet-stream" -> type
        name.lowercase().endsWith(".otf") -> "font/otf"
        else -> "font/ttf"
    }

    // ---- Custom card images (customcards.ts) ----

    const val CARDS_TITLE = "Card images"
    const val CARDS_INTRO = "Server-wide images that replace the built-in cards in every room's stream. A room's owner with a role " +
        "that allows it can set the room's own, which replace these."
    const val UPLOAD = "Upload…"
    const val REPLACE = "Replace…"
    const val CARD_PICKER_TITLE = "Pick a card image"

    /** The largest image the server accepts. */
    const val MAX_CARD_BYTES = 20L * 1024 * 1024

    /** The spec line above the screens. */
    fun specText(output: CardOutput): String =
        "Images are shown exactly as given, with no text drawn on them. Best: 16:9, at least ${output.width}×${output.height}" +
            " (the ${output.profile} output). Other sizes are scaled to fit, with black bars. PNG or JPEG, at most 20 MB."

    /** What a screen shows now; [room]: a room's view (falls back to the server's image). */
    fun screenStatus(s: CardScreen, room: Boolean = false): String {
        s.image?.let { return (if (room) "Room's image" else "Custom image") + ", ${it.width}×${it.height} ${it.format.uppercase()}" }
        if (room) s.server?.let { return "Server's image, ${it.width}×${it.height}" }
        return "Built-in card"
    }

    /** A note for a room's view when its images don't apply, or null. */
    fun roomNote(info: CardsInfo): String? =
        if (info.applies == false && info.screens.any { it.image != null }) {
            "The owner's role doesn't allow custom card images now: the stream shows the server's images or the built-in cards instead."
        } else {
            null
        }

    /** A check of a picked file before uploading (null: fine). The server checks again. */
    fun checkCardFile(name: String, size: Long, type: String): String? {
        val n = name.lowercase()
        val typeOk = type == "image/png" || type == "image/jpeg" ||
            ((type.isEmpty() || type == "application/octet-stream") && (n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")))
        if (!typeOk) return "Pick a PNG or JPEG image."
        if (size > MAX_CARD_BYTES) return "The image is larger than 20 MB."
        if (size == 0L) return "The file is empty."
        return null
    }

    /** The MIME type a card image is sent with. */
    fun cardType(name: String, type: String): String = when {
        type == "image/png" || type == "image/jpeg" -> type
        name.lowercase().endsWith(".png") -> "image/png"
        else -> "image/jpeg"
    }

    /** The question before Delete. */
    fun deleteCardText(label: String, room: Boolean = false): String =
        "Delete the ${label.lowercase()} image? The " + (if (room) "server's image or the " else "") + "built-in card is shown again."

    // ---- Jobs (jobs.ts, admin) ----

    const val JOBS_TITLE = "Encode jobs"
    const val JOBS_INTRO = "Every ingest job: uploads, downloads from links, re-encodes for a new output profile and quality " +
        "re-encodes. The queue is listed in the order the workers take it. A failed job can be retried; a queued one can be " +
        "cancelled (a new item's ingest then leaves the item failed, a re-encode is only dropped). The lists update every few seconds."
    const val LOG = "Log"
    const val HIDE_LOG = "Hide log"
    const val NO_LOG = "(no log)"
    const val CANCEL_JOB = "Cancel"
    const val CANCEL_JOB_OK = "Cancel job"
    const val KEEP_IT = "Keep it"

    /** The question before Cancel on a queued job. */
    fun cancelJobText(row: JobRow): String {
        val what = if (row.kind == "reencode" || row.kind == "quality" || row.kind == "trim") {
            "Only this job is dropped; the item keeps playing its current files."
        } else {
            "The item becomes failed; you can retry it from the Failed list."
        }
        return "Cancel the " + JobRules.kindText(row.kind).lowercase() + " of \"" + row.item.title + "\"? " + what
    }

    fun cancelledText(title: String): String = "Cancelled the job of \"$title\"."

    // ---- Helpers ----

    /** A number without a trailing ".0". */
    private fun number(v: Double): String = if (v == floor(v) && kotlin.math.abs(v) < 9.0e15) v.toLong().toString() else v.toString()
}

/** "14:05": a time of day (the device's time zone; the web's `toLocaleTimeString`, without seconds). */
@OptIn(ExperimentalTime::class)
fun clockText(ms: Long): String {
    val t = Instant.fromEpochMilliseconds(ms).toLocalDateTime(TimeZone.currentSystemDefault())
    return t.hour.toString().padStart(2, '0') + ":" + t.minute.toString().padStart(2, '0')
}
