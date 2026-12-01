package io.siggi.togethertunes.shared.offline

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The device's network as the downloads see it (PLAN.md A10 "Shared download manager"): [online] when there is a
 * network at all, [metered] when it costs (mobile data, a hotspot, Low Data Mode), where offline playlists only
 * download with "Download on mobile data" on.
 */
data class NetworkState(val online: Boolean = true, val metered: Boolean = false)

/**
 * Follows the device's network ([state]), per platform: Android's `ConnectivityManager` (`AndroidNetworkMonitor`),
 * Apple's `NWPathMonitor` (`AppleNetworkMonitor`); on Windows and Linux the JDK has no such API, so the desktop app
 * counts as online and unmetered ([FixedNetworkMonitor]; a request that fails still waits and is retried).
 */
interface NetworkMonitor {
    val state: StateFlow<NetworkState>

    /** Stops following the network. */
    fun close() {}
}

/** A network that is always [initial] (desktop), or set by hand ([set]; tests). */
class FixedNetworkMonitor(initial: NetworkState = NetworkState()) : NetworkMonitor {
    private val mutable = MutableStateFlow(initial)
    override val state: StateFlow<NetworkState> = mutable.asStateFlow()

    /** The network is now [value]. */
    fun set(value: NetworkState) {
        mutable.value = value
    }
}
