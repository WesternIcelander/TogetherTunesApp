package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.room.DeviceList

// Sound stops on this device when the headphones go away (PLAN.md A12, Siggi 2026-12-06): when the output the sound
// goes to disappears and the sound would move to the device's own speaker, the app stops sounding here. The platforms
// only report the signal ([AudioRouteChange]); what happens is decided here, once for every platform:
// - local alone mode: pause (local state, as every music app does);
// - a room with "Play on several devices at once" on and another device playing: this device stops playing
//   (`sound.deactivate` of this device), the others keep playing;
// - any other room: playback is switched off on this device (requests-only mode, as the user would switch it; not
//   a mute, which is easily missed and keeps streaming and syncing).
// The room itself is never paused, seeked or changed, and nothing starts the sound again by itself.

/** What a platform reports about where its sound goes (only [OUTPUT_GONE] does anything). */
enum class AudioRouteChange {
    /**
     * The output the sound went to disappeared and the sound would move to the device's own speaker: Android's
     * `ACTION_AUDIO_BECOMING_NOISY` (wired, USB or Bluetooth headphones, a car), iOS's route change with reason
     * `.oldDeviceUnavailable` (headphones unplugged, Bluetooth or AirPlay gone).
     */
    OUTPUT_GONE,

    /** Anything else: something connected, a move from one output to another, the system's own changes. */
    OTHER,
}

/** What the frame does when the output went away. */
sealed class OutputLossAction {
    /** Nothing sounds here (requests-only mode, the sound in another window, alone and paused), or not a disconnect. */
    data object None : OutputLossAction()

    /** Local alone mode: pause. */
    data object Pause : OutputLossAction()

    /** Several devices play: this one ([deviceId]) stops (`sound.deactivate`), the others go on. */
    data class Deactivate(val deviceId: String) : OutputLossAction()

    /** Playback off on this device: requests-only mode, as the user switches it. */
    data object StopHere : OutputLossAction()
}

/** What the decision looks at. */
data class OutputLossInput(
    /** The frame plays local alone mode (not a room). */
    val localAlone: Boolean,
    /** The room follows the server (not its read-only fork while the connection is lost). */
    val live: Boolean,
    /** This window loads media (listen mode, holding the person's sound). */
    val loadsMedia: Boolean,
    /** The timeline plays (local alone mode only: a paused one has nothing to pause). */
    val playing: Boolean,
    /** The person's devices as the room socket said (null: not known). */
    val devices: DeviceList?,
)

object OutputLossRules {
    /** The notice after a room's sound stopped on this device. */
    const val STOPPED_HERE = "Headphones disconnected: sound stopped on this device."

    /** The notice after local alone mode paused. */
    const val PAUSED = "Headphones disconnected: paused."

    /** What to do for [change] in the situation [input]. */
    fun action(change: AudioRouteChange, input: OutputLossInput): OutputLossAction {
        if (change != AudioRouteChange.OUTPUT_GONE) return OutputLossAction.None
        if (input.localAlone) return if (input.loadsMedia && input.playing) OutputLossAction.Pause else OutputLossAction.None
        if (!input.loadsMedia) return OutputLossAction.None
        val list = input.devices
        if (input.live && list != null && list.multiOutput) {
            val mine = list.items.firstOrNull { it.thisDevice && it.thisWindow && it.active }
            val others = list.items.any { it.active && !it.thisDevice }
            if (mine != null && others) return OutputLossAction.Deactivate(mine.deviceId)
        }
        return OutputLossAction.StopHere
    }

    /** The short notice that says what happened (null: none). */
    fun notice(action: OutputLossAction): String? = when (action) {
        OutputLossAction.None -> null
        OutputLossAction.Pause -> PAUSED
        is OutputLossAction.Deactivate, OutputLossAction.StopHere -> STOPPED_HERE
    }
}
