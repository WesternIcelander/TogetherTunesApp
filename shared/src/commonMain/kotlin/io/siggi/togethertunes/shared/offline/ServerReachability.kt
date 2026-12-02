package io.siggi.togethertunes.shared.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether one server can be reached (PLAN.md A10 "Offline detection"): the app is **offline** when the server can't be
 * reached (a request fails to connect, the room socket can't connect or drops), and **online** again on the first
 * success (any answer of the server, the room socket joined). The device having no network at all ([deviceNetwork])
 * counts as offline too, without waiting for a request to fail.
 *
 * [offline] changes at once (the room fork starts at once, since playback just continues); the banner waits a few
 * seconds on top ([io.siggi.togethertunes.shared.viewmodel.FrameViewModel]), so short blips don't flicker it.
 *
 * Thread-safe: the API client, the room socket and the network monitor report from their own threads.
 */
class ServerReachability {
    private val mutableOffline = MutableStateFlow(false)

    /** The server can't be reached now. */
    val offline: StateFlow<Boolean> = mutableOffline.asStateFlow()

    @kotlin.concurrent.Volatile
    private var unreachable = false

    @kotlin.concurrent.Volatile
    private var noNetwork = false

    /** The device has a network (as last told by [deviceNetwork]): trying the server again makes sense. */
    val deviceOnline: Boolean get() = !noNetwork

    /** The server answered (a request, the room socket joined). */
    fun reached() {
        unreachable = false
        update()
    }

    /** A request couldn't reach the server, or the room socket couldn't connect or dropped. */
    fun failed() {
        unreachable = true
        update()
    }

    /** The device's network: none at all ([online] false) counts as offline at once. */
    fun deviceNetwork(online: Boolean) {
        noNetwork = !online
        update()
    }

    private fun update() {
        mutableOffline.value = unreachable || noNetwork
    }
}
