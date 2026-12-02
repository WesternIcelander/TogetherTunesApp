package io.siggi.togethertunes.shared.presence

import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The per-device Discord status setting: never set (asks once Discord is seen), on, or off. */
enum class PresenceSetting(val wire: String?) {
    UNSET(null),
    ON("on"), // not-ui
    OFF("off"), // not-ui
    ;

    companion object {
        fun fromWire(v: String?): PresenceSetting = entries.firstOrNull { it.wire != null && it.wire == v } ?: UNSET
    }
}

/**
 * The Discord status (PLAN.md A9): keeps Discord's local IPC connected while the setting is on or never set (trying
 * every [retryMs] while Discord isn't there, reconnecting after it restarts), asks once ([prompt]) the first time
 * Discord is seen while the setting is never set, and sends what [show] was given while the setting is on, at most
 * one update every [minIntervalMs] with the latest one winning. A cleared status (null) is sent as `activity: null`;
 * switching off clears it and disconnects. Discord drops the status itself when the connection closes (the app quits).
 *
 * The status itself comes from [PresenceRules.activity] (the frame's [io.siggi.togethertunes.shared.viewmodel.FrameViewModel.presence]).
 */
class PresenceController(
    private val applicationId: String,
    private val transport: PresenceTransport,
    private val store: KeyValueStore,
    private val scope: CoroutineScope,
    /** This process's ID (Discord ties the status to it). */
    private val pid: Long,
    private val nowMs: () -> Long = { MonotonicClock.nowMs().toLong() },
    private val retryMs: Long = RETRY_MS,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
    /** Where errors are reported (never with anything secret; the status has none). */
    private val log: (String) -> Unit = {},
) {
    private val mutableSetting = MutableStateFlow(PresenceSetting.fromWire(store.getOrNull(SETTING_KEY)))
    private val mutablePrompt = MutableStateFlow(false)
    private val mutableConnected = MutableStateFlow(false)
    private val desired = MutableStateFlow<PresenceActivity?>(null)

    /** Bumped on every change the connection loop must look at. */
    private val version = MutableStateFlow(0L)
    private var job: Job? = null
    private var connection: PresenceConnection? = null
    private var nonce = 0L
    private var closed = false

    /**
     * Discord refused a status with a party (the room's listener count): it is left out from then on, until the app
     * restarts (a status without the count is better than none).
     */
    var partyRefused = false
        private set

    /** The setting (shown in Settings on desktop). */
    val setting: StateFlow<PresenceSetting> = mutableSetting.asStateFlow()

    /** The first-time question is to be shown ("Show what's playing on Discord?"). */
    val prompt: StateFlow<Boolean> = mutablePrompt.asStateFlow()

    /** Discord is connected (the handshake was accepted). */
    val connected: StateFlow<Boolean> = mutableConnected.asStateFlow()

    /** The status sent last (null: none or cleared); for tests and diagnostics. */
    var lastSent: PresenceActivity? = null
        private set

    /** Starts looking for Discord (no-op when started or closed). */
    fun start() {
        if (job != null || closed) return
        job = scope.launch { run() }
    }

    /** What's playing now (null: nothing; the status is cleared). Cheap: only a change is sent. */
    fun show(activity: PresenceActivity?) {
        if (activity == desired.value || (activity != null && activity.sameAs(desired.value))) return
        desired.value = activity
        bump()
    }

    /** The Settings switch. */
    fun setEnabled(on: Boolean) = set(if (on) PresenceSetting.ON else PresenceSetting.OFF)

    /** The first-time question's answer: "Show" (true), or "Don't show" / closed (false). */
    fun answerPrompt(show: Boolean) = set(if (show) PresenceSetting.ON else PresenceSetting.OFF)

    private fun set(s: PresenceSetting) {
        mutablePrompt.value = false
        if (mutableSetting.value == s) return
        mutableSetting.value = s
        store.setQuietly(SETTING_KEY, s.wire)
        bump()
    }

    /** Stops: closes the connection (Discord clears the status with it). */
    fun close() {
        if (closed) return
        closed = true
        job?.cancel()
        job = null
        connection?.close()
        connection = null
        mutableConnected.value = false
        mutablePrompt.value = false
    }

    private fun bump() {
        version.value = version.value + 1
    }

    /** Waits up to [ms] for a change; true when there was one. */
    private suspend fun waitForChange(seen: Long, ms: Long): Boolean =
        withTimeoutOrNull(ms) { version.first { it != seen } } != null

    private suspend fun run() {
        while (true) {
            if (mutableSetting.value == PresenceSetting.OFF) {
                mutableSetting.first { it != PresenceSetting.OFF }
                continue
            }
            val conn = connect()
            if (conn == null) {
                // Try again in a while, or as soon as the setting changes (switched off: stop trying).
                val seen = version.value
                waitForChange(seen, retryMs)
                continue
            }
            connection = conn
            mutableConnected.value = true
            if (mutableSetting.value == PresenceSetting.UNSET) mutablePrompt.value = true
            try {
                runConnected(conn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("Discord status: disconnected (${e.message})") // not-ui
            } finally {
                conn.close()
                if (connection === conn) connection = null
                mutableConnected.value = false
                lastSent = null
            }
        }
    }

    /** The first socket that accepts the handshake, or null when Discord isn't running. */
    private suspend fun connect(): PresenceConnection? {
        for (slot in 0 until DiscordIpc.SLOTS) {
            val conn = try {
                transport.open(slot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: continue
            try {
                DiscordIpc.write(conn, DiscordIpc.handshake(applicationId))
                while (true) {
                    val frame = DiscordIpc.read(conn)
                    when (frame.op) {
                        DiscordIpc.OP_FRAME -> {
                            val p = DiscordIpc.payload(frame)
                            if (DiscordIpc.field(p, "evt") == "READY") return conn // not-ui
                            if (DiscordIpc.field(p, "evt") == "ERROR") throw DiscordIpcClosed(frame.json) // not-ui
                        }
                        DiscordIpc.OP_PING -> DiscordIpc.write(conn, IpcFrame(DiscordIpc.OP_PONG, frame.json))
                        DiscordIpc.OP_CLOSE -> throw DiscordIpcClosed(frame.json)
                    }
                }
            } catch (e: CancellationException) {
                conn.close()
                throw e
            } catch (e: Exception) {
                log("Discord status: socket $slot refused the handshake (${e.message})") // not-ui
                conn.close()
            }
        }
        return null
    }

    /** Sends the status while connected; returns after switching off (cleared), throws when Discord goes away. */
    private suspend fun runConnected(conn: PresenceConnection) {
        var sentAny = false
        var sent: PresenceActivity? = null
        var sentAt = Long.MIN_VALUE / 2
        while (true) {
            val seen = version.value
            val s = mutableSetting.value
            if (s == PresenceSetting.OFF) {
                if (sent != null) send(conn, null)
                return
            }
            val target = (if (s == PresenceSetting.ON) desired.value else null)?.let { if (partyRefused) it.copy(party = null) else it }
            val due = if (!sentAny) target != null else if (target == null) sent != null else !target.sameAs(sent)
            if (due) {
                val wait = sentAt + minIntervalMs - nowMs()
                if (wait > 0) {
                    // Throttled: the latest status wins once the interval is over.
                    waitForChange(seen, wait)
                    continue
                }
                var shown = target
                if (!send(conn, target) && target?.party != null) {
                    // Refused with the party: the same status again without it, and no party until a restart.
                    partyRefused = true
                    log("Discord status: refused with the listener count, sent without it from now on") // not-ui
                    shown = target.copy(party = null)
                    send(conn, shown)
                }
                sentAny = true
                sent = shown
                sentAt = nowMs()
                continue
            }
            if (!waitForChange(seen, retryMs) && !conn.alive()) throw DiscordIpcClosed("Discord went away") // not-ui
        }
    }

    /** Sends one `SET_ACTIVITY` and reads its reply; false when Discord answered with an error. */
    private suspend fun send(conn: PresenceConnection, activity: PresenceActivity?): Boolean = withContext(NonCancellable) {
        val n = (++nonce).toString()
        DiscordIpc.write(conn, DiscordIpc.setActivity(pid, activity?.toJson(), n))
        lastSent = activity
        // The reply carries the nonce; a ping on the way is answered.
        var accepted: Boolean? = null
        while (accepted == null) {
            val frame = DiscordIpc.read(conn)
            when (frame.op) {
                DiscordIpc.OP_FRAME -> {
                    val p = DiscordIpc.payload(frame)
                    if (DiscordIpc.field(p, "nonce") == n) {
                        accepted = DiscordIpc.field(p, "evt") != "ERROR" // not-ui
                        if (!accepted) log("Discord status: refused (${frame.json})") // not-ui
                    }
                }
                DiscordIpc.OP_PING -> DiscordIpc.write(conn, IpcFrame(DiscordIpc.OP_PONG, frame.json))
                DiscordIpc.OP_CLOSE -> throw DiscordIpcClosed(frame.json)
            }
        }
        accepted
    }

    companion object {
        /** The device setting's key (in the device's own preferences, never per account). */
        const val SETTING_KEY = "discord.status" // not-ui

        /** How often to look for Discord while it isn't there, and to check the connection while idle. */
        const val RETRY_MS = 15_000L

        /** Discord's rate: at most one update every 4 s. */
        const val MIN_INTERVAL_MS = 4_000L
    }
}
