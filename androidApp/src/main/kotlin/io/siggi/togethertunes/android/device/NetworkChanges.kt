package io.siggi.togethertunes.android.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler

/**
 * Network changes (PLAN.md A9 "Lifecycle"): Wi-Fi ↔ mobile data, another Wi-Fi, back online. Follows the default
 * network (`registerDefaultNetworkCallback`) and calls [onChange] on [handler]'s thread when it becomes another one,
 * so the room checks its socket (one bound to the network that's gone is replaced at once) and measures the clock
 * again. Needs `ACCESS_NETWORK_STATE`.
 */
class NetworkChanges(context: Context, handler: Handler, onChange: () -> Unit) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val tracker = DefaultNetworkTracker<Network>()
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (tracker.available(network)) onChange()
        }

        override fun onLost(network: Network) {
            tracker.lost(network)
        }
    }
    private var registered = false

    init {
        registered = try {
            connectivity?.registerDefaultNetworkCallback(callback, handler)
            connectivity != null
        } catch (_: RuntimeException) {
            false // too many callbacks, or no permission: the app still reconnects by itself, only later
        }
    }

    fun close() {
        if (!registered) return
        registered = false
        try {
            connectivity?.unregisterNetworkCallback(callback)
        } catch (_: RuntimeException) {
        }
    }
}

/**
 * When the default network counts as changed: another network becomes the default, or one does after there was none
 * (back online). The first one after registering (the callback reports the current default at once) and the same one
 * again (its capabilities changed) don't count.
 */
class DefaultNetworkTracker<N> {
    private var current: N? = null
    private var seen = false

    /** [network] is the default now; true when that's a change. */
    fun available(network: N): Boolean {
        val change = seen && network != current
        current = network
        seen = true
        return change
    }

    /** [network] is gone (no default until the next [available]). */
    fun lost(network: N) {
        if (network == current) current = null
        seen = true
    }
}
