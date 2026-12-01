package io.siggi.togethertunes.shared.offline

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_constrained
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_get_main_queue

/**
 * The network on iOS, iPadOS and macOS (PLAN.md A10 "Shared download manager"), from `NWPathMonitor`: online while
 * the path is satisfied, metered when it is expensive (mobile data, a phone's hotspot) or constrained (Low Data Mode).
 * Updates come on the main queue.
 */
@OptIn(ExperimentalForeignApi::class)
class AppleNetworkMonitor : NetworkMonitor {
    private val mutable = MutableStateFlow(NetworkState())
    override val state: StateFlow<NetworkState> = mutable.asStateFlow()

    private val monitor = nw_path_monitor_create()

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            mutable.value = NetworkState(
                online = nw_path_get_status(path) == nw_path_status_satisfied,
                metered = nw_path_is_expensive(path) || nw_path_is_constrained(path),
            )
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
    }

    override fun close() {
        nw_path_monitor_cancel(monitor)
    }
}
