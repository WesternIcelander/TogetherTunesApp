package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs
import kotlin.math.roundToLong

// The room settings as Manage Room edits them (port of the web's `roomsettings.ts`, with its test cases in
// RoomSettingsRulesTest; rooms.md#room-settings-settings_json). UI-free: the definitions, reading and writing nested
// values by dotted name, turning form input into values, the merge patch for `PATCH /api/rooms/{id} {settings}`, which
// settings the server has turned off (`GET /api/rooms/{id}/server-switches`), and who may manage which member. The
// server enforces every rule. Values are JSON, as on the wire.
//
// Deviation from the web's texts (CLAUDE.md: no service names in the app): "Guests can add YouTube links" is
// "Guests can add links", and the library requests' help says "Links still work".

/** What kind of form field a setting has. */
enum class SettingKind { BOOL, INT, SELECT, TEXT, THRESHOLD }

/** One room setting. */
data class SettingDef(
    /** The dotted name (`guests.canVote`); nested objects on the wire. */
    val key: String,
    val label: String,
    val kind: SettingKind,
    val group: String,
    val default: JsonPrimitive,
    val min: Long? = null,
    val max: Long? = null,
    /** For [SettingKind.SELECT]: value to label. */
    val options: List<Pair<String, String>> = emptyList(),
    val help: String? = null,
)

/** Form input a setting can't take; [message] names the setting ("Waiting requests per person: 1 to 1000"). */
class SettingInputException(message: String) : Exception(message)

/** A change made on top of the user's to keep uploads coupled, with the notice to show. */
data class CoupledChange(val key: String, val value: Boolean, val notice: String)

object RoomSettingsRules {
    /** The groups (id to title) in the order the view shows them. */
    val GROUPS: List<Pair<String, String>> = listOf(
        "requests" to "Requests and voting",
        "guests" to "Guests",
        "playback" to "Playback",
        "autoplay" to "Autoplay",
        "outputs" to "Output settings",
        "overlay" to "QR overlay",
    )

    /** The groups Manage Room shows in its Outputs tab, after the outputs themselves; Settings shows the rest. */
    val OUTPUT_TAB_GROUPS: List<String> = listOf("outputs", "overlay")

    /** The setting groups (in [GROUPS] order) of Manage Room's Settings tab ([outputs] false) or its Outputs tab. */
    fun groupsOfTab(outputs: Boolean): List<Pair<String, String>> = GROUPS.filter { (g) -> (g in OUTPUT_TAB_GROUPS) == outputs }

    /** `overlay.mode` (media-types.md#qr-overlay-modes). */
    val OVERLAY_MODES: List<Pair<String, String>> = listOf(
        "off" to "off",
        "always" to "always",
        "idleOnly" to "only when the queue is empty",
    )

    /** The guests' link requests switch (the wire's name). */
    const val GUESTS_LINKS = "guests.canYoutube" // not-ui
    const val LIBRARY_REQUESTS = "libraryRequests" // not-ui

    private fun b(v: Boolean) = JsonPrimitive(v)
    private fun n(v: Long) = JsonPrimitive(v)
    private fun s(v: String) = JsonPrimitive(v)

    /** Every room setting, in the order the view shows them. */
    val SETTINGS: List<SettingDef> = listOf(
        SettingDef(LIBRARY_REQUESTS, "Allow library requests", SettingKind.BOOL, "requests", b(true),
            help = "Off: only you and moderators can search libraries and request items from them. Links still work; uploads need library requests, so they turn off too."),
        SettingDef("uploadRequests", "Allow uploads as requests", SettingKind.BOOL, "requests", b(true),
            help = "Off: only you and moderators can request by uploading a file. Needs library requests on."),
        SettingDef("requestsPerActor", "Waiting requests per person", SettingKind.INT, "requests", n(3), min = 1, max = 1000),
        SettingDef("noRepeatWindow", "No repeat within the last N items (0 = off)", SettingKind.INT, "requests", n(10), min = 0, max = 1000),
        SettingDef("allowDownvotes", "Allow downvotes", SettingKind.BOOL, "requests", b(false)),
        SettingDef("voteSkipThreshold", "Vote to skip: share of listeners needed (%)", SettingKind.THRESHOLD, "requests", JsonPrimitive(0.5),
            help = "Vote mode only. Empty or Off turns vote-skip off."),
        SettingDef("guests.canVote", "Guests can vote", SettingKind.BOOL, "guests", b(true)),
        SettingDef("guests.canRequestLibrary", "Guests can request from the library", SettingKind.BOOL, "guests", b(true)),
        SettingDef("guests.canUpload", "Guests can upload files", SettingKind.BOOL, "guests", b(false)),
        SettingDef(GUESTS_LINKS, if (StoreBuild.enabled) "" else LinkTexts.GUESTS_CAN_ADD_LINKS, SettingKind.BOOL, "guests", b(false)),
        SettingDef("transitionCard", "Show a card between items", SettingKind.BOOL, "playback", b(false),
            help = "The stream outputs show the next item's card during the gap between items. The gap lasts at least 2 seconds while this is on."),
        SettingDef("gapMs", "Gap between items (ms)", SettingKind.INT, "playback", n(0), min = 0, max = 10000,
            help = "Silence after an item ends by itself, before the next one starts (not after a skip)."),
        SettingDef("audioOnly", "Audio-only room", SettingKind.BOOL, "playback", b(false),
            help = "Only audio plays, for listeners and in the stream outputs (which show each item's card at a lower constant rate). A change applies from the next item."),
        SettingDef("requestsOnly", "Requests-only room", SettingKind.BOOL, "playback", b(false),
            help = "Everyone's room page plays nothing and is only for requests and votes, e.g. when the room plays on one speaker or through a stream. Visitors who aren't logged in can't fetch the room's media then."),
        SettingDef("autoplay.stopAfterMinutes", "Stop autoplay after nobody was here for (minutes)", SettingKind.INT, "autoplay", n(120), min = 1, max = 1440,
            help = "With nobody in the room for this long, autoplay stops adding songs: what is queued and every request still play, then the room goes quiet and its outputs turn off. It starts again when someone comes into the room, or with Resume autoplay."),
        SettingDef("autoplay.pullListenersCount", "Stream listeners count as people in the room", SettingKind.BOOL, "autoplay", b(false),
            help = "On: people listening through the .ts, HLS or MP3 stream keep autoplay going too. The server allows a shorter time in this mode."),
        SettingDef("overlay.mode", "Show the QR code overlay", SettingKind.SELECT, "overlay", s("off"), options = OVERLAY_MODES,
            help = "Always: on every card and on videos. Only when the queue is empty: just on the card shown while nothing is queued, so it never covers what plays. Movies and shows never get it."),
        SettingDef("overlay.corner", "Corner", SettingKind.SELECT, "overlay", s("br"),
            options = listOf("br" to "bottom right", "bl" to "bottom left", "tr" to "top right", "tl" to "top left")),
        SettingDef("overlay.heightPct", "Height (% of the frame)", SettingKind.INT, "overlay", n(22), min = 5, max = 50),
        SettingDef("overlay.margin", "Margin (% of the frame height)", SettingKind.INT, "overlay", n(3), min = 0, max = 20),
        SettingDef("outputs.rtmp.playbackUrl", "RTMP playback URL for viewers", SettingKind.TEXT, "outputs", s(""), max = 2048,
            help = "The URL your RTMP service gives viewers. Empty for none."),
        SettingDef("outputs.autoOff", "Turn outputs off automatically", SettingKind.BOOL, "outputs", b(true),
            help = "On: an output turns off after the queue was empty (nothing playing or queued) for the time below, and stays off until you turn it on again on the room page. Off: outputs stay on."),
        SettingDef("outputs.autoOffMinutes", "Turn off after (minutes)", SettingKind.INT, "outputs", n(10), min = 1, max = 1440),
        SettingDef("outputs.ts.join", ".ts viewers join at", SettingKind.SELECT, "outputs", s("next"),
            options = listOf("next" to "the next unit (clean start)", "latest" to "the latest unit (less delay)")),
        SettingDef("estimatedDelayMs.rtmp", "Estimated RTMP delay (ms)", SettingKind.INT, "outputs", n(5000), min = 0, max = 120000),
        SettingDef("estimatedDelayMs.ts", "Estimated .ts delay (ms)", SettingKind.INT, "outputs", n(2000), min = 0, max = 120000),
        SettingDef("estimatedDelayMs.hls", "Estimated HLS delay (ms)", SettingKind.INT, "outputs", n(8000), min = 0, max = 120000),
        SettingDef("estimatedDelayMs.mp3", "Estimated MP3 delay (ms)", SettingKind.INT, "outputs", n(3000), min = 0, max = 120000),
    )

    fun def(key: String): SettingDef? = SETTINGS.firstOrNull { it.key == key }

    /** Whether the form shows setting [key]: a store build has no "Guests can add links" ([StoreBuild]). */
    fun shown(key: String): Boolean = !(StoreBuild.enabled && key == GUESTS_LINKS)

    /** A setting's help; a store build's says nothing about links ([StoreBuild]). */
    fun helpOf(d: SettingDef): String? = if (StoreBuild.enabled && d.key == LIBRARY_REQUESTS) LIBRARY_REQUESTS_HELP_STORE else d.help

    /** The help of "Allow library requests" in a store build. */
    const val LIBRARY_REQUESTS_HELP_STORE =
        "Off: only you and moderators can search libraries and request items from them. Uploads need library requests, so they turn off too."

    /** Uploads need library requests (rooms.md#uploads-need-library-requests): upload switch to the library switch it needs. */
    val COUPLED: List<Pair<String, String>> = listOf(
        "uploadRequests" to "libraryRequests",
        "guests.canUpload" to "guests.canRequestLibrary",
    )

    /**
     * After a switch [key] was set to [value] in a form, the companion change that keeps uploads coupled to library
     * requests, or null: turning an upload switch on while its library switch is off turns that on; turning a library
     * switch off while its upload switch is on turns that off. [current] reads the form's value of a switch.
     */
    fun coupledChange(key: String, value: Boolean, current: (String) -> Boolean?, labelOf: (String) -> String = ::settingLabel): CoupledChange? {
        for ((upload, library) in COUPLED) {
            if (key == upload && value && current(library) != true) return CoupledChange(library, true, couplingNotice(library, true, labelOf))
            if (key == library && !value && current(upload) == true) return CoupledChange(upload, false, couplingNotice(upload, false, labelOf))
        }
        return null
    }

    /** The notice for the settings the server changed on top of a patch (`adjusted` of the response), or null. */
    fun adjustedNotice(adjusted: List<String>?, after: (String) -> Boolean?, labelOf: (String) -> String = ::settingLabel): String? {
        if (adjusted.isNullOrEmpty()) return null
        return adjusted.joinToString(" ") { couplingNotice(it, after(it) == true, labelOf) }
    }

    private fun couplingNotice(key: String, on: Boolean, labelOf: (String) -> String): String =
        "Uploads need library requests: turned \"" + labelOf(key) + "\" " + (if (on) "on" else "off") + " too."

    fun settingLabel(key: String): String = def(key)?.label ?: key

    const val SERVER_DISABLED = "disabled by the server admin"
    const val SERVER_REQUIRED = "Required by the server admin"

    private val OUTPUT_NAMES = mapOf("rtmp" to "The RTMP", "ts" to "The .ts", "hls" to "The HLS", "mp3" to "The MP3")

    /**
     * Why the server keeps this room setting from having any effect, or null if it doesn't: the effective value is
     * server AND room, so such a setting is shown greyed out. [sw] null (not loaded): nothing is greyed out.
     */
    fun serverDisabledReason(key: String, sw: ServerSwitches?): String? {
        if (sw == null) return null
        if (key.startsWith("guests.")) {
            if (!sw.guests.enabled) return "Guests are $SERVER_DISABLED"
            val on = when (key.removePrefix("guests.")) {
                "canVote" -> sw.guests.canVote
                "canRequestLibrary" -> sw.guests.canRequestLibrary
                "canUpload" -> sw.guests.canUpload
                GUESTS_LINKS.removePrefix("guests.") -> sw.guests.canYoutube
                else -> true
            }
            return if (on) null else SERVER_DISABLED.replaceFirstChar { it.uppercaseChar() }
        }
        if (key.startsWith("overlay.")) return if (sw.overlay.enabled) null else "The overlay is $SERVER_DISABLED"
        if (key == "outputs.autoOff") {
            return if (sw.outputs.forceAutoOff) "$SERVER_REQUIRED: outputs always turn off automatically" else null
        }
        for (kind in OUTPUT_KINDS) {
            if (key == "estimatedDelayMs.$kind" || key.startsWith("outputs.$kind.")) {
                return if (sw.outputs.enabled(kind)) null else OUTPUT_NAMES.getValue(kind) + " output is " + SERVER_DISABLED
            }
        }
        return null
    }

    /**
     * A note on a setting the server caps; a higher value is saved but acts as the maximum: `outputs.autoOffMinutes`
     * up to `outputs.maxAutoOffMinutes`, `autoplay.stopAfterMinutes` up to `autoplay.maxStopAfterMinutes`, or
     * `maxStopAfterMinutesWithListeners` while the room's saved [settings] have `autoplay.pullListenersCount` on.
     */
    fun serverCapNote(key: String, value: JsonElement?, sw: ServerSwitches?, settings: JsonElement? = null): String? {
        if (sw == null) return null
        val number = (value as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        if (key == "outputs.autoOffMinutes") {
            val max = sw.outputs.maxAutoOffMinutes ?: return null
            val note = "This server turns unused outputs off after at most " + minutes(max)
            return if (number != null && number > max) "$note, so $max applies." else "$note."
        }
        if (key == "autoplay.stopAfterMinutes") {
            val listeners = (getPath(settings, "autoplay.pullListenersCount") as? JsonPrimitive)?.booleanOrNull == true
            val max = (if (listeners) sw.autoplay.maxStopAfterMinutesWithListeners else sw.autoplay.maxStopAfterMinutes) ?: return null
            val note = "This server stops autoplay after at most " + minutes(max) + (if (listeners) " when stream listeners count" else "")
            return if (number != null && number > max) "$note, so $max applies." else "$note."
        }
        return null
    }

    private fun minutes(n: Int): String = n.toString() + if (n == 1) " minute" else " minutes"

    /**
     * The notes under the overlay settings: where the overlay shows, and whether music videos get it (the owner's
     * permission to re-encode them). Empty while the server has the overlay off (or [sw] isn't loaded).
     */
    fun overlayNotes(sw: ServerSwitches?): List<String> {
        if (sw == null || !sw.overlay.enabled) return emptyList()
        val notes = arrayListOf(
            "The QR code leads to this room's request page. It is shown only in the stream outputs (RTMP, .ts and HLS); people listening on the room page don't see it.",
        )
        when (sw.overlay.videoOverlay) {
            true -> notes += "With \"always\", music videos, videos and uncategorized items show it too (they are re-encoded with the overlay while the room plays them)."
            false -> notes += "Videos play without the overlay: the room owner's account may not re-encode videos. Cards (audio items, pauses, an empty queue) still show it."
            null -> Unit
        }
        notes += "Movies and shows never show it, as videos or as cards."
        return notes
    }

    /** The value at a dotted name in a nested object, or null. */
    fun getPath(obj: JsonElement?, key: String): JsonElement? {
        var cur: JsonElement? = obj
        for (part in key.split('.')) {
            cur = (cur as? JsonObject)?.get(part) ?: return null
        }
        return cur
    }

    /** [obj] with the value at a dotted name set, creating nested objects on the way. */
    fun setPath(obj: JsonObject, key: String, value: JsonElement): JsonObject {
        val parts = key.split('.')
        val head = parts.first()
        if (parts.size == 1) return JsonObject(obj + (head to value))
        val next = obj[head] as? JsonObject ?: JsonObject(emptyMap())
        return JsonObject(obj + (head to setPath(next, parts.drop(1).joinToString("."), value)))
    }

    /** A threshold (0, 1] as the percentage shown in the form ("" for off). */
    fun thresholdToPercent(value: JsonElement?): String {
        val p = value as? JsonPrimitive ?: return ""
        if (p.isString) return ""
        val d = p.doubleOrNull ?: return ""
        return jsNumber((d * 10000).roundToLong() / 100.0)
    }

    /** A number as JavaScript's `String(n)` writes it ("50", "33.33"). */
    internal fun jsNumber(d: Double): String {
        val l = d.toLong()
        return if (d == l.toDouble()) l.toString() else d.toString()
    }

    private val WHOLE = Regex("^-?\\d+$")
    private val DECIMAL = Regex("^\\d+(\\.\\d+)?$")

    /**
     * What the form's input means for this setting: [raw] is the field's text (`"true"` / `"false"` for a switch, see
     * [parseBool]). Throws [SettingInputException] naming the setting when the input is invalid.
     */
    fun parseInput(def: SettingDef, raw: String): JsonPrimitive = when (def.kind) {
        SettingKind.BOOL -> JsonPrimitive(raw == "true")
        SettingKind.SELECT -> {
            if (def.options.isNotEmpty() && def.options.none { it.first == raw }) throw SettingInputException(def.label + ": choose one of the options")
            JsonPrimitive(raw)
        }
        SettingKind.TEXT -> {
            val v = raw.trim()
            if (def.max != null && v.length > def.max) throw SettingInputException(def.label + ": at most " + def.max + " characters")
            JsonPrimitive(v)
        }
        SettingKind.INT -> {
            val v = raw.trim()
            if (!WHOLE.matches(v)) throw SettingInputException(def.label + ": enter a whole number")
            val number = v.toLongOrNull() ?: throw SettingInputException(def.label + ": " + def.min + " to " + def.max)
            if ((def.min != null && number < def.min) || (def.max != null && number > def.max)) {
                throw SettingInputException(def.label + ": " + def.min + " to " + def.max)
            }
            JsonPrimitive(number)
        }
        SettingKind.THRESHOLD -> {
            val v = raw.trim().replaceFirst(',', '.')
            if (v.isEmpty() || v.lowercase() == "off") {
                JsonPrimitive("off")
            } else {
                val problem = def.label + ": a percentage above 0, at most 100, or empty"
                if (!DECIMAL.matches(v)) throw SettingInputException(problem)
                val pct = v.toDouble()
                if (!(pct > 0) || pct > 100) throw SettingInputException(problem)
                JsonPrimitive((pct * 100).roundToLong() / 10000.0)
            }
        }
    }

    /** A switch's value as [parseInput] takes it. */
    fun parseBool(checked: Boolean): String = if (checked) "true" else "false"

    /** Whether two setting values are the same (numbers compared with a little slack for percentages). */
    private fun same(a: JsonElement?, b: JsonElement?): Boolean {
        val pa = a as? JsonPrimitive
        val pb = b as? JsonPrimitive
        if (pa != null && pb != null && !pa.isString && !pb.isString) {
            val da = pa.doubleOrNull
            val db = pb.doubleOrNull
            if (da != null && db != null) return abs(da - db) < 1e-9
        }
        return a == b
    }

    /**
     * The merge patch for `PATCH /api/rooms/{id} {settings}`: only the settings whose value differs from [current],
     * nested by name. Null when nothing changed; names that aren't settings are never sent.
     */
    fun buildPatch(current: JsonElement?, values: Map<String, JsonElement>): JsonObject? {
        var patch = JsonObject(emptyMap())
        var changed = false
        for (d in SETTINGS) {
            val v = values[d.key] ?: continue
            if (same(getPath(current, d.key), v)) continue
            patch = setPath(patch, d.key, v)
            changed = true
        }
        return if (changed) patch else null
    }

    /** The default as the form shows it ("off" / percentages for the threshold). */
    fun describeDefault(def: SettingDef): String {
        if (def.kind == SettingKind.BOOL) return if (def.default.booleanOrNull == true) "on" else "off"
        if (def.kind == SettingKind.THRESHOLD) return thresholdToPercent(def.default) + "%"
        if (def.kind == SettingKind.SELECT) def.options.firstOrNull { it.first == def.default.content }?.let { return it.second }
        if (def.kind == SettingKind.TEXT && def.default.content.isEmpty()) return "none"
        return def.default.content
    }

    /**
     * The form's text for a setting's [value] (the threshold as a percentage, a missing value as the default; switches
     * `"true"` / `"false"`).
     */
    fun inputText(def: SettingDef, value: JsonElement?): String {
        val p = value as? JsonPrimitive
        return when (def.kind) {
            SettingKind.BOOL -> parseBool(p?.booleanOrNull == true)
            SettingKind.THRESHOLD -> thresholdToPercent(value)
            SettingKind.INT -> p?.takeIf { !it.isString }?.doubleOrNull?.let { jsNumber(it) } ?: def.default.content
            SettingKind.SELECT -> p?.takeIf { it.isString }?.content ?: def.default.content
            SettingKind.TEXT -> p?.takeIf { it.isString }?.content ?: ""
        }
    }

    /** The room roles' names (members list). */
    val ROLE_TEXT: Map<String, String> = mapOf(
        RoomRole.OWNER to "Owner",
        RoomRole.MODERATOR to "Moderator",
        RoomRole.MEMBER to "Member",
        RoomRole.BANNED to "Banned",
    )

    fun roleText(role: String): String = ROLE_TEXT[role] ?: role

    /**
     * The roles a manager may give in the member list: the owner any role but owner (ownership is handed over
     * separately), moderators only member or banned.
     */
    fun assignableRoles(viewerRole: String?): List<String> = when (viewerRole) {
        RoomRole.OWNER -> listOf(RoomRole.MODERATOR, RoomRole.MEMBER, RoomRole.BANNED)
        RoomRole.MODERATOR -> listOf(RoomRole.MEMBER, RoomRole.BANNED)
        else -> emptyList()
    }

    /**
     * Whether the viewer may change this member's role or remove them: never their own row (except leaving, handled
     * apart) or the owner's; moderators only members and banned users.
     */
    fun canManageMember(viewerRole: String?, viewerId: String, memberId: String, memberRole: String): Boolean {
        if (memberId == viewerId || memberRole == RoomRole.OWNER) return false
        return when (viewerRole) {
            RoomRole.OWNER -> true
            RoomRole.MODERATOR -> memberRole == RoomRole.MEMBER || memberRole == RoomRole.BANNED
            else -> false
        }
    }
}
