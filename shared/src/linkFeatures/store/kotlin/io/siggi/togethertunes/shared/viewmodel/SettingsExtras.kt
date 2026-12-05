package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.GuestSwitches

// The store build's copy of src/linkFeatures/full/'s SettingsExtras.kt (PLAN.md A12): the same names, for the settings
// this build knows.

/** "Allow library requests"'s help. */
internal const val LIBRARY_REQUESTS_HELP =
    "Off: only you and moderators can search libraries and request items from them. Uploads need library requests, so they turn off too."

internal val EXTRA_GUEST_SETTINGS: List<SettingDef> = emptyList()

@Suppress("UNUSED_PARAMETER")
internal fun extraGuestSwitch(name: String, g: GuestSwitches): Boolean? = null

/** The server settings this build shows: those of the groups it knows ([KNOWN_GUEST_SETTINGS] of the guests' only). */
internal fun settingShown(key: String): Boolean {
    val group = key.substringBefore('.')
    if (group == "guests") return key.removePrefix("guests.") in KNOWN_GUEST_SETTINGS
    return group in KNOWN_SETTING_GROUPS
}

private val KNOWN_SETTING_GROUPS = setOf(
    "auth", "registration", "retention", "storage", "output", "outputs", "overlay", "autoplay", "cards", "fonts", "ingest",
    "media", "metadataLookup", "rooms",
)

private val KNOWN_GUEST_SETTINGS = setOf(
    "enabled", "allowCustomNames", "identifyBy", "nameBlocklist", "uploadQuota", "canVote", "canRequestLibrary", "canUpload",
)
