package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.GuestSwitches
import kotlinx.serialization.json.JsonPrimitive

// The link features' room and server settings (PLAN.md A12, "Store builds with no trace of the link features"). The
// store build's copy (src/linkFeatures/store/) declares the same names without them.

/** The guests' link requests switch (the wire's name). */
const val GUESTS_LINKS = "guests.canYoutube" // not-ui

/** "Allow library requests"'s help. */
internal const val LIBRARY_REQUESTS_HELP =
    "Off: only you and moderators can search libraries and request items from them. Links still work; uploads need library requests, so they turn off too."

/** Manage Room's settings after the common guest switches. */
internal val EXTRA_GUEST_SETTINGS: List<SettingDef> = listOf(
    SettingDef(GUESTS_LINKS, LinkTexts.GUESTS_CAN_ADD_LINKS, SettingKind.BOOL, "guests", JsonPrimitive(false)),
)

/** The server's switch behind the guest setting [name] (without `guests.`), or null when the common rules know it. */
internal fun extraGuestSwitch(name: String, g: GuestSwitches): Boolean? = if (name == GUESTS_LINKS.removePrefix("guests.")) g.canYoutube else null

/** Whether Administration → Settings shows the server's setting [key]: every one. */
@Suppress("UNUSED_PARAMETER")
internal fun settingShown(key: String): Boolean = true
