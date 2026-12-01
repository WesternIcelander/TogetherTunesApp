package io.siggi.togethertunes.shared.viewmodel

/**
 * The player bar from the keyboard (desktop, the Mac and an iPad with a keyboard; PLAN.md A9 "Accessibility"). The
 * web has no playback keys of its own (its keys are Escape, the search drop's arrows and Enter, and a trim handle's
 * arrows, which the apps already have); these follow the desktop media players and the Mac's Controls menu:
 *
 * - Space: Play / Pause (only with the player bar's controls)
 * - Command (Ctrl on Windows and Linux) + → / ←: Next / Previous (only with the controls)
 * - Command / Ctrl + ↑ / ↓: Increase / Decrease Volume (by [STEP])
 * - Option / Alt + Command / Ctrl + ↓: Mute / Unmute
 *
 * A key typed into a text field belongs to the field: the platforms only ask for keys nobody else used.
 */
enum class PlaybackKey(val label: String) {
    PLAY_PAUSE(FrameViewModel.PLAY),
    NEXT(FrameViewModel.NEXT),
    PREVIOUS(FrameViewModel.PREVIOUS),
    VOLUME_UP(PlaybackKeys.VOLUME_UP),
    VOLUME_DOWN(PlaybackKeys.VOLUME_DOWN),
    MUTE(FrameViewModel.MUTE),
}

/** A key the playback keys look at. */
enum class KeyName { SPACE, LEFT, RIGHT, UP, DOWN }

object PlaybackKeys {
    /** The Mac's menu (and the iPad's) holding the keys. */
    const val MENU = "Controls"
    const val VOLUME_UP = "Increase Volume"
    const val VOLUME_DOWN = "Decrease Volume"

    /** One volume key press, on the 0..100 slider. */
    const val STEP = 10

    /**
     * The playback key for [key] pressed with these modifiers ([command] is ⌘ on Apple, Ctrl elsewhere; [alt] is ⌥ /
     * Alt), or null.
     */
    fun of(key: KeyName, command: Boolean, alt: Boolean, shift: Boolean): PlaybackKey? {
        if (shift) return null
        return when (key) {
            KeyName.SPACE -> if (!command && !alt) PlaybackKey.PLAY_PAUSE else null
            KeyName.RIGHT -> if (command && !alt) PlaybackKey.NEXT else null
            KeyName.LEFT -> if (command && !alt) PlaybackKey.PREVIOUS else null
            KeyName.UP -> if (command && !alt) PlaybackKey.VOLUME_UP else null
            KeyName.DOWN -> when {
                command && alt -> PlaybackKey.MUTE
                command -> PlaybackKey.VOLUME_DOWN
                else -> null
            }
        }
    }

    /** [key] does something with [player] (Play / Pause, Next and Previous need the controls and a room). */
    fun enabled(key: PlaybackKey, player: PlayerBarState): Boolean = when (key) {
        PlaybackKey.PLAY_PAUSE, PlaybackKey.NEXT, PlaybackKey.PREVIOUS -> player.hasRoom && player.controls == PlayerControls.CONTROLS
        PlaybackKey.VOLUME_UP -> player.volume < 100
        PlaybackKey.VOLUME_DOWN -> player.volume > 0
        PlaybackKey.MUTE -> true
    }

    /** The slider's value after [key] ([volume] for the other keys). */
    fun volumeAfter(key: PlaybackKey, volume: Int): Int = when (key) {
        PlaybackKey.VOLUME_UP -> (volume + STEP).coerceAtMost(100)
        PlaybackKey.VOLUME_DOWN -> (volume - STEP).coerceAtLeast(0)
        else -> volume
    }

    /** The menu item's label for [key] with [player] (Play or Pause, Mute or Unmute). */
    fun label(key: PlaybackKey, player: PlayerBarState): String = when (key) {
        PlaybackKey.PLAY_PAUSE -> player.playLabel
        PlaybackKey.MUTE -> player.muteLabel
        else -> key.label
    }
}
