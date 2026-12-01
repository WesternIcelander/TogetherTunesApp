package io.siggi.togethertunes.shared.offline

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The default network on Android (PLAN.md A10 "Shared download manager"), from `ConnectivityManager`'s default
 * network callback: online while there is one with internet, metered unless it has `NOT_METERED` (or, Android 11+,
 * `TEMPORARILY_NOT_METERED`). Needs `ACCESS_NETWORK_STATE`. Without the callback (no permission, too many) it
 * counts as online and asks `isActiveNetworkMetered` once.
 */
class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val mutable = MutableStateFlow(initial())
    override val state: StateFlow<NetworkState> = mutable.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            mutable.value = stateOf(caps)
        }

        override fun onLost(network: Network) {
            mutable.value = NetworkState(online = false, metered = mutable.value.metered)
        }
    }

    private var registered = try {
        connectivity?.registerDefaultNetworkCallback(callback)
        connectivity != null
    } catch (_: RuntimeException) {
        false
    }

    private fun initial(): NetworkState = try {
        val cm = connectivity ?: return NetworkState()
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        if (caps == null) NetworkState(online = false, metered = cm.isActiveNetworkMetered) else stateOf(caps)
    } catch (_: RuntimeException) {
        NetworkState()
    }

    private fun stateOf(caps: NetworkCapabilities): NetworkState {
        val unmetered = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_TEMPORARILY_NOT_METERED))
        return NetworkState(online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET), metered = !unmetered)
    }

    override fun close() {
        if (!registered) return
        registered = false
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (_: RuntimeException) {
        }
    }
}
