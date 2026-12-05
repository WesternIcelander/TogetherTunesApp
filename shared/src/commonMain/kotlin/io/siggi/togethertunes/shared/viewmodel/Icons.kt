package io.siggi.togethertunes.shared.viewmodel

// Siggi's icons and missing-cover pictures (port of ../web/src/icons.ts). The graphics themselves are
// copied from the web by tools/sync-graphics.sh: Compose draws `ic_<file>` / `cover_<file>_<light|dark>`
// from its resources, SwiftUI the asset catalog's `ic_<file>` / `cover_<file>`. Every icon is a
// single-colour template drawn in the theme's colour; a missing cover has a light and a dark picture.

/** Every icon there is a file for (`../web/static/img/icons/<file>.svg`), in the web's order. */
enum class IconName(val file: String) {
    PLAY("play"),
    PAUSE("pause"),
    STOP("stop"),
    PREV("prev"),
    NEXT("next"),
    HEART_EMPTY("heart_empty"),
    HEART_FULL("heart_full"),
    SPEAKER("speaker"),
    SPEAKER_MUTE("speaker_mute"),
    UPVOTE("upvote"),
    DELETE("delete"),
    SKIP("skip"),
    MORE("more"),
    EDIT("edit"),
    AUTOPLAY_ON("autoplayon"),
    AUTOPLAY_OFF("autoplayoff"),
    LIBRARY("library"),
    NOW_PLAYING("nowplaying"),
    ROOM("room"),
    SEARCH("search"),

    /** The devices button (play on several devices). */
    DEVICE_SELECTOR("device-selector"),
    ;

    /** The asset's name in both UI stacks (`ic_play`; a dash becomes `_`: `ic_device_selector`). */
    val asset: String get() = "ic_" + file.replace('-', '_')

    /**
     * Drawn [PLAY_ICON_SCALE] times the size of the icons beside it: play, pause and stop are a shape
     * about 100 of 256 tall inside a circle, while the other icons fill the 256.
     */
    val circled: Boolean get() = this == PLAY || this == PAUSE || this == STOP
}

/** How much larger play / pause / stop is drawn than its neighbours (the web's `calc(2.56 * …)`). */
const val PLAY_ICON_SCALE: Float = 2.56f

/** The heart for a liked (or not liked) song. */
fun heartIcon(liked: Boolean): IconName = if (liked) IconName.HEART_FULL else IconName.HEART_EMPTY

/** The play button's icon: pause while playing, else play. */
fun playIcon(playing: Boolean): IconName = if (playing) IconName.PAUSE else IconName.PLAY

/** The mute button's icon: the crossed-out speaker while muted. */
fun speakerIcon(muted: Boolean): IconName = if (muted) IconName.SPEAKER_MUTE else IconName.SPEAKER

/** The autoplay dot: filled when the playlist is used for autoplay, a ring when it can be. */
fun autoplayIcon(on: Boolean): IconName = if (on) IconName.AUTOPLAY_ON else IconName.AUTOPLAY_OFF

/** The bottom tabs' icons; null for Account, which keeps the platform's symbol (Siggi has no icon for it). */
fun tabIcon(tab: MobileTab): IconName? = when (tab) {
    MobileTab.LIBRARY -> IconName.LIBRARY
    MobileTab.NOW -> IconName.NOW_PLAYING
    MobileTab.ROOM -> IconName.ROOM
    MobileTab.SEARCH -> IconName.SEARCH
    MobileTab.ACCOUNT -> null
}

/** The missing-cover pictures there are (`../web/static/img/cover/<file>-<light|dark>.png`). */
enum class CoverKind(val file: String) {
    MUSIC("music"),
    MUSIC_VIDEO("musicvideo"),
    VIDEO("video"),
    ;

    /** The asset catalog's image set (`cover_music`, with its Any and Dark appearances). */
    val asset: String get() = "cover_$file"

    /** The Compose resource for the light or the dark scheme (`cover_music_dark`). */
    fun asset(dark: Boolean): String = "cover_${file}_" + if (dark) "dark" else "light"
}

/**
 * The missing-cover picture for a media type: songs (`audio`) → music, music videos → musicvideo,
 * shows, videos and movies → video; anything else (uncategorized), or no media type (playlists and the
 * like) → music.
 */
fun coverKind(mediaType: String?): CoverKind = when (mediaType) {
    "music_video" -> CoverKind.MUSIC_VIDEO
    "show", "movie", "video" -> CoverKind.VIDEO
    else -> CoverKind.MUSIC
}
