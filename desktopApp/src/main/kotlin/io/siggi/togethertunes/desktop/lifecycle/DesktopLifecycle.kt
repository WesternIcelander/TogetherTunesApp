package io.siggi.togethertunes.desktop.lifecycle

import io.siggi.togethertunes.shared.time.CoroutineScheduler
import io.siggi.togethertunes.shared.time.WakeDetector
import io.siggi.togethertunes.shared.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.NetworkInterface

/**
 * Sleep / wake and network changes on the Compose desktop app (Windows, Linux; PLAN.md A9 "Lifecycle"). The JVM has
 * no event for either, so:
 *
 * - **Wake:** the shared [WakeDetector] (a 5 s timer against the wall clock) calls [AppViewModel.onWake].
 * - **Network:** the computer's network interfaces are looked at every [NETWORK_POLL_MS]; when the ones that are up
 *   and their addresses change (Wi-Fi ↔ cable, another Wi-Fi, a VPN, back online), [AppViewModel.onNetworkChanged].
 *
 * Either makes the room check its socket (a dead one is replaced at once), measure the clock again and redo the sync.
 * Audio route changes are mpv's (`MpvPlatformPlayer`: `audio-device-list`). [scope] runs on the UI thread.
 */
class DesktopLifecycle private constructor(
    private val wake: WakeDetector,
    private val network: Job,
) {
    fun close() {
        wake.stop()
        network.cancel()
    }

    companion object {
        /** How often the network interfaces are looked at. */
        const val NETWORK_POLL_MS = 5_000L

        fun start(scope: CoroutineScope, app: AppViewModel): DesktopLifecycle {
            val wake = WakeDetector(CoroutineScheduler(scope), wallNow = { System.currentTimeMillis().toDouble() }) {
                app.onWake()
            }
            wake.start()
            val network = scope.launch {
                val watch = NetworkWatch()
                while (isActive) {
                    val now = withContext(Dispatchers.IO) { currentInterfaces() }
                    if (watch.changed(now)) app.onNetworkChanged()
                    delay(NETWORK_POLL_MS)
                }
            }
            return DesktopLifecycle(wake, network)
        }

        /** The interfaces that are up and not loopback, with their addresses; empty when they can't be read. */
        fun currentInterfaces(): List<NetInterface> = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .map { i -> NetInterface(i.name, i.inetAddresses.toList().mapNotNull { it.hostAddress }) }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/** One network interface as [NetworkWatch] compares them: its name and addresses. */
data class NetInterface(val name: String, val addresses: List<String>)

/**
 * Tells whether the network changed since the last look: the set of interfaces that are up and their addresses
 * (order doesn't matter). The first look only sets the starting point.
 */
class NetworkWatch {
    private var last: Set<Pair<String, Set<String>>>? = null

    fun changed(interfaces: List<NetInterface>): Boolean {
        val now = interfaces.map { it.name to it.addresses.toSet() }.toSet()
        val before = last
        last = now
        return before != null && before != now
    }
}
