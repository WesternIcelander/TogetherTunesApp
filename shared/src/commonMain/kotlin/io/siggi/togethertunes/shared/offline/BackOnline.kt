package io.siggi.togethertunes.shared.offline

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Back online (PLAN.md A10): when the server of [reachability] can be reached again after it couldn't, [cameBack] runs
 * once: the account's queued plays are reported (`POST /api/me/plays` through its
 * [io.siggi.togethertunes.shared.alone.PlayReporter], in batches of 500, resent safely by their ids) and the offline
 * database is synced again ([OfflineSync]). Nothing is asked. A room the user left while offline ("Switch to alone
 * mode") was already forgotten then ([io.siggi.togethertunes.shared.alone.RoomSwitcher.leaveWith]), so it isn't
 * rejoined; a room still being forked rejoins through its own socket.
 *
 * **Retrying:** while offline with the device's network up (the server down, or a network that doesn't reach it),
 * [probe] (one cheap request through the account's API client, which tells [reachability]) runs after each of
 * [retryDelaysMs] in turn, then every last delay, so local alone mode notices the server coming back even when no
 * room socket or sync is trying. Without a network on the device nothing is tried (a network change syncs anyway).
 *
 * Failures of [probe] and [cameBack] are swallowed (the next one tries again); [cameBack] isn't cancelled when the
 * connection goes again while it runs (what it sent stays sent; the rest waits for the next time).
 */
class BackOnline(
    private val reachability: ServerReachability,
    private val scope: CoroutineScope,
    private val probe: suspend () -> Unit,
    private val cameBack: suspend () -> Unit,
    private val retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
) {
    private var job: Job? = null

    /** Starts watching (again); the current state counts as the start, so being online now runs nothing. */
    fun start() {
        job?.cancel()
        job = scope.launch {
            val watching = this
            var wasOffline = reachability.offline.value
            reachability.offline.collectLatest { offline ->
                if (!offline) {
                    if (wasOffline) {
                        wasOffline = false
                        watching.launch { quietly { cameBack() } }
                    }
                    return@collectLatest
                }
                wasOffline = true
                var attempt = 0
                while (true) {
                    delay(retryDelaysMs[minOf(attempt, retryDelaysMs.lastIndex)])
                    attempt++
                    if (reachability.deviceOnline) quietly { probe() }
                }
            }
        }
    }

    /** Stops watching (the frame closes); a [cameBack] running is cancelled. */
    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Tried again at the next chance.
        }
    }

    companion object {
        /** How long to wait before each try while offline (the last repeats). */
        val RETRY_DELAYS_MS: List<Long> = listOf(5_000, 10_000, 20_000, 30_000, 60_000)
    }
}
