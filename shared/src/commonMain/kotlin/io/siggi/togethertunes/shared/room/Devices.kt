package io.siggi.togethertunes.shared.room

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Play on several devices (ui.md#alone-and-in-rooms "Play on several devices"; apps.md "Rooms in the app"), ported
// from the web's DOM-free devices.ts: the devices list's rows, their names, subtitles and check / dash, and what a tap
// on a row or on the switch at the top sends. The room socket's `devices` message (api.md#websocket) fills it. The
// web's "Play on a speaker or TV…" (`playbackTarget`) is the platforms' own picker here (AirPlay, the system output
// switcher), so it isn't ported.

/** This install as a device of the person, sent with every `join` that has a window id. */
data class DeviceIdentity(
    /** Random, made once per install (same syntax as the window id: 8–64 of `A-Z a-z 0-9 _ -`). */
    val id: String,
    /** `ios`, `android` or `desktop`. */
    val kind: String,
    /** The OS's name for the device ("Siggi's iPhone"); null: none known (the list then says the kind's default). */
    val name: String?,
)

/** One device of the person, as the receiving window sees it (the `devices` message's item). */
data class DeviceItem(
    val deviceId: String,
    /** `web`, `ios`, `android` or `desktop`. */
    val kind: String = "web",
    /** The name the user gave it, else the app's own; null: the client's default. */
    val name: String? = null,
    /** One of its windows plays. */
    val active: Boolean = false,
    /** It is this window's device. */
    val thisDevice: Boolean = false,
    /** This window is the device's active window. */
    val thisWindow: Boolean = false,
    /** The room it is in, when that isn't this window's room. */
    val room: String? = null,
    /** It is in the person's alone room, and this window isn't. */
    val alone: Boolean = false,
)

/** The `devices` message. */
data class DeviceList(val multiOutput: Boolean, val items: List<DeviceItem>)

/** What a row shows on its right. */
enum class DeviceMark { CHECK, DASH, NONE }

/** Whether a row counts as checked: true, false, or mixed (the dash). */
enum class DeviceChecked { TRUE, FALSE, MIXED }

/** One row of the list. */
data class DeviceRow(
    val deviceId: String,
    val name: String,
    /** Under the name: "This device" for this one, the room another device is in (when it differs); "" for none. */
    val subtitle: String,
    val mark: DeviceMark,
    val checked: DeviceChecked,
    /** Tapping it does nothing (it already plays and can't be turned off from here). */
    val inert: Boolean,
    /** The row's whole text for screen readers. */
    val label: String,
)

/** What tapping a device's row does. */
sealed class DeviceAction {
    /** This device's row while this window doesn't play: take the sound here, as "Move player here" does (`sound.claim`). */
    data object MoveHere : DeviceAction()

    data class Activate(val deviceId: String) : DeviceAction()

    data class Deactivate(val deviceId: String) : DeviceAction()

    /** Nothing: it already plays (option off), or it is the last one playing. */
    data object None : DeviceAction()
}

/** The devices list's texts and rules (the web's devices.ts). */
object Devices {
    const val WEB_DEVICE_NAME = "Web Browser"
    const val THIS_DEVICE_TEXT = "This device"
    const val MULTI_OUTPUT_TEXT = "Play on several devices at once"
    const val PLAYBACK_TARGET_TEXT = "Play on a speaker or TV…"
    const val DEVICES_TITLE = "Play on a device"
    const val ON_ITS_OWN = "On its own"

    /** The default names of the apps' kinds (the app sends the OS's name, so these show rarely). */
    private val KIND_NAMES = mapOf("ios" to "iPhone or iPad", "android" to "Android device", "desktop" to "Desktop app")

    private fun str(e: Any?): String? = (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    private fun isTrue(e: Any?): Boolean = (e as? JsonPrimitive)?.let { !it.isString && it.booleanOrNull == true } == true

    /** The `devices` message, checked (anything malformed is skipped); null when it isn't one. */
    fun parse(msg: JsonObject): DeviceList? {
        val raw = msg["items"] as? JsonArray ?: return null
        val items = raw.mapNotNull { r ->
            val o = r as? JsonObject ?: return@mapNotNull null
            val id = str(o["deviceId"]) ?: return@mapNotNull null
            DeviceItem(
                deviceId = id,
                kind = str(o["kind"]) ?: "web", // not-ui
                name = str(o["name"]),
                active = isTrue(o["active"]),
                thisDevice = isTrue(o["thisDevice"]),
                thisWindow = isTrue(o["thisWindow"]),
                room = str(o["room"]),
                alone = isTrue(o["alone"]),
            )
        }
        return DeviceList(isTrue(msg["multiOutput"]), items)
    }

    /** A device's name in the list: the given one, else "Web Browser" (web) or the app kind's. */
    fun name(kind: String, name: String?): String = name ?: KIND_NAMES[kind] ?: WEB_DEVICE_NAME

    /** Where another device is: its room's name, or "On its own" in the person's alone room. */
    private fun where(d: DeviceItem): String = if (d.alone) ON_ITS_OWN else d.room ?: ""

    /** The list's rows, in the server's order (the order the devices appeared). */
    fun rows(list: DeviceList): List<DeviceRow> = list.items.map { d ->
        val mark = when {
            !d.active -> DeviceMark.NONE
            d.thisDevice && !d.thisWindow -> DeviceMark.DASH
            else -> DeviceMark.CHECK
        }
        val where = where(d)
        val subtitle = if (d.thisDevice) (if (where.isNotEmpty()) "$THIS_DEVICE_TEXT · $where" else THIS_DEVICE_TEXT) else where
        val name = name(d.kind, d.name)
        val state = when (mark) {
            DeviceMark.CHECK -> "plays"
            DeviceMark.DASH -> "plays in another window"
            DeviceMark.NONE -> "doesn't play"
        }
        DeviceRow(
            deviceId = d.deviceId,
            name = name,
            subtitle = subtitle,
            mark = mark,
            checked = when (mark) {
                DeviceMark.CHECK -> DeviceChecked.TRUE
                DeviceMark.DASH -> DeviceChecked.MIXED
                DeviceMark.NONE -> DeviceChecked.FALSE
            },
            inert = click(list, d.deviceId) == DeviceAction.None,
            label = name + (if (subtitle.isNotEmpty()) " ($subtitle)" else "") + ": " + state,
        )
    }

    /**
     * A tap on a device's row. Option off: a device that doesn't play plays instead (`sound.activate`); one that plays
     * stays. Option on: toggles it (`sound.activate` / `sound.deactivate`); the last one playing can't be turned off.
     * This device's row moves the sound to this window whenever this window doesn't play (the dash, or the device not
     * playing).
     */
    fun click(list: DeviceList, deviceId: String): DeviceAction {
        val d = list.items.firstOrNull { it.deviceId == deviceId } ?: return DeviceAction.None
        val playing = list.items.count { it.active }
        if (d.active && list.multiOutput && playing > 1 && !(d.thisDevice && !d.thisWindow)) return DeviceAction.Deactivate(deviceId)
        if (d.thisDevice && !d.thisWindow) return DeviceAction.MoveHere
        if (d.active) return DeviceAction.None
        return DeviceAction.Activate(deviceId)
    }

    /** The room socket message for a row's action (null for [DeviceAction.MoveHere] and [DeviceAction.None]). */
    fun message(a: DeviceAction): JsonObject? = when (a) {
        is DeviceAction.Activate -> buildJsonObject { put("type", "sound.activate"); put("deviceId", a.deviceId) }
        is DeviceAction.Deactivate -> buildJsonObject { put("type", "sound.deactivate"); put("deviceId", a.deviceId) }
        else -> null
    }

    /** The switch at the top ("Play on several devices at once"). */
    fun multiMessage(enabled: Boolean): JsonObject = buildJsonObject { put("type", "sound.multi"); put("enabled", enabled) }

    /** This window plays (its device is active through this window). */
    fun thisWindowPlays(list: DeviceList?): Boolean = list != null && list.items.any { it.thisDevice && it.thisWindow && it.active }

    /** This device's name as the list shows it (Settings → This device fills its field with it; "" = default). */
    fun thisDeviceName(list: DeviceList?): String = list?.items?.firstOrNull { it.thisDevice }?.name ?: ""

    /**
     * The name typed in Settings → This device, for `PUT /api/me/devices/{deviceId}`: trimmed, whitespace collapsed;
     * null resets it (the OS's name again). The server checks the rest (length, characters).
     */
    fun nameBody(typed: String): String? = typed.replace(Regex("\\s+"), " ").trim().ifEmpty { null }

    /** A device id as the server takes it (the window id's syntax). */
    fun validId(id: String): Boolean = Regex("^[A-Za-z0-9_-]{8,64}$").matches(id)
}
