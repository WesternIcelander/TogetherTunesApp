package io.siggi.togethertunes.android.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import androidx.core.content.ContextCompat

/**
 * Audio focus, "becoming noisy" and route changes for all of the app's players at once (the players
 * themselves don't handle focus: two ExoPlayers that each asked for it would take it from each other during
 * a crossfade). The Android counterpart of `AVAudioSession`'s interruptions on Apple:
 *
 * - Focus is asked for when a player starts to play and given back a moment after none plays any more.
 * - **Losing focus** (a call, another app's music) or **becoming noisy** (headphones unplugged) is an
 *   interruption: [onInterrupt] pauses every player, and `play` does nothing while [interrupted]. A transient
 *   loss ends when the focus comes back; a lasting loss and becoming noisy end only with [resume] (the user
 *   asks to play again: the notification's play button, the app's own controls), so a room's sync engine
 *   doesn't start playing again over another app or out of the speaker.
 * - **Route changes** (Bluetooth headphones on or off) call [onRouteChange], so the sync engine looks again.
 *
 * Main thread only.
 */
class AudioInterruptions(
    context: Context,
    private val handler: Handler,
    private val onInterrupt: () -> Unit,
    private val onRouteChange: () -> Unit,
) {
    private val context = context.applicationContext
    private val audio = context.getSystemService(AudioManager::class.java)

    /** True from a focus loss or becoming noisy until the focus comes back (transient) or [resume]. */
    var interrupted = false
        private set

    /** Waits for the focus to come back (a transient loss), and doesn't give the focus request up meanwhile. */
    private var transientLoss = false

    /** The focus was asked for and not given up since (it may be lost for the moment). */
    private var requested = false
    private var released = false

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build(),
        )
        .setOnAudioFocusChangeListener({ change -> focusChanged(change) }, handler)
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) interrupt(lasting = true)
        }
    }
    private var noisyRegistered = false

    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = onRouteChange()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = onRouteChange()
    }

    private val giveUp = Runnable { abandon() }

    init {
        audio.registerAudioDeviceCallback(devices, handler)
    }

    /** A player is about to play: false while interrupted (it must not), else the focus is taken (or kept). */
    fun beforePlay(): Boolean {
        if (released || interrupted) return false
        handler.removeCallbacks(giveUp)
        if (!requested) {
            // Without delayed focus gain the answer is granted or failed (e.g. during a call): then it isn't
            // played now, and the next try asks again.
            if (audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            requested = true
        }
        if (!noisyRegistered) {
            ContextCompat.registerReceiver(
                context, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            noisyRegistered = true
        }
        return true
    }

    /** No player plays any more (checked by the caller): the focus is given up a second later unless one plays again. */
    fun nonePlaying() {
        if (released || transientLoss) return
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, GIVE_UP_DELAY_MS)
    }

    /** The user asks to play: an interruption is over. */
    fun resume() {
        interrupted = false
        transientLoss = false
    }

    fun release() {
        if (released) return
        abandon()
        audio.unregisterAudioDeviceCallback(devices)
        released = true
    }

    private fun focusChanged(change: Int) {
        if (released) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (transientLoss) {
                    transientLoss = false
                    interrupted = false
                    onRouteChange() // the sync engine starts the players again on its next look
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                transientLoss = true
                interrupt(lasting = false)
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                interrupt(lasting = true)
                abandon()
            }
            // AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: the system lowers the volume itself.
        }
    }

    private fun interrupt(lasting: Boolean) {
        interrupted = true
        if (lasting) transientLoss = false
        onInterrupt()
    }

    private fun abandon() {
        handler.removeCallbacks(giveUp)
        if (requested) audio.abandonAudioFocusRequest(focusRequest)
        requested = false
        if (noisyRegistered) {
            context.unregisterReceiver(noisy)
            noisyRegistered = false
        }
    }

    private companion object {
        const val GIVE_UP_DELAY_MS = 1000L
    }
}
