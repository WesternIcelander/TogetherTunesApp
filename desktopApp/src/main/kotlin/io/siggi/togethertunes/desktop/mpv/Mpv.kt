package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * One libmpv event as [Mpv.addEventInfoListener] gets it: [id] (`LibMpv.EVENT_*`), [error], and for start/end file
 * events the playlist entry they belong to ([playlistEntryId]; end file also [endReason]).
 */
data class MpvEventInfo(
    val id: Int,
    val error: Int = 0,
    val playlistEntryId: Long = 0,
    val endReason: Int = -1,
)

/** A libmpv call returned an error code (`mpv_error`, negative). */
class MpvException(val code: Int, message: String) : RuntimeException(message)

/**
 * One mpv instance (`mpv_handle`): options before [initialize], then commands, properties and observed properties.
 * Events are read by one daemon thread ([startEventLoop]) and handed to the listeners on that thread, so listeners
 * must be quick and must not block.
 *
 * Use [MpvSoftwareRenderer] to get the video frames; set `vo=libmpv` before [initialize] for that.
 */
class Mpv(private val lib: LibMpv = LibMpvLocator.load().lib) : AutoCloseable {
    private val handle: Pointer = MpvLocale.create(lib) ?: throw MpvException(-1, MpvLocale.createFailedMessage())
    internal val rawHandle: Pointer get() = handle
    internal val library: LibMpv get() = lib

    @Volatile private var destroyed = false
    private var eventThread: Thread? = null
    private val nextObserveId = AtomicLong(1)
    private val observers = ConcurrentHashMap<Long, (Any?) -> Unit>()
    private val eventListeners = java.util.concurrent.CopyOnWriteArrayList<(Int, Int) -> Unit>()
    private val infoListeners = java.util.concurrent.CopyOnWriteArrayList<(MpvEventInfo) -> Unit>()
    private val logListeners = java.util.concurrent.CopyOnWriteArrayList<(prefix: String, level: String, text: String) -> Unit>()

    // enqueue(): one asynchronous command in flight at a time, so they run in order.
    private val queueLock = Any()
    private val queued = ArrayDeque<Pair<Array<out String>, ((Int) -> Unit)?>>()
    private var inFlightId = 0L
    private var inFlightReply: ((Int) -> Unit)? = null
    private val nextReplyId = AtomicLong(1)

    private fun check(result: Int, what: String): Int {
        if (result < 0) throw MpvException(result, "$what: ${lib.mpv_error_string(result)} ($result)")
        return result
    }

    fun setOption(name: String, value: String) {
        check(lib.mpv_set_option_string(handle, name, value), "set option $name")
    }

    fun initialize() {
        check(lib.mpv_initialize(handle), "mpv_initialize")
    }

    /** Runs an input command, e.g. `command("loadfile", path)`. */
    fun command(vararg args: String) {
        check(lib.mpv_command(handle, StringArray(args, "UTF-8")), "command ${args.firstOrNull()}")
    }

    /**
     * Runs an input command asynchronously, after every command enqueued before it (libmpv may reorder asynchronous
     * requests, so the next one is sent only once the previous one has replied). Returns at once and never blocks on
     * the playback core. [onReply] gets the result (0 or an `mpv_error`) on the event thread, at the reply's place in
     * the event stream: every event after it happened after the command ran. Nothing happens once [close]d.
     */
    fun enqueue(vararg args: String, onReply: ((Int) -> Unit)? = null) {
        synchronized(queueLock) {
            if (destroyed) return
            queued.addLast(args to onReply)
            if (inFlightId == 0L) sendNextLocked()
        }
    }

    private fun sendNextLocked() {
        while (!destroyed) {
            val (args, reply) = queued.removeFirstOrNull() ?: return
            val id = nextReplyId.getAndIncrement()
            val result = lib.mpv_command_async(handle, id, StringArray(args, "UTF-8"))
            if (result >= 0) {
                inFlightId = id
                inFlightReply = reply
                return
            }
            // Refused before queueing (bad arguments): no reply event will come.
            reply?.invoke(result)
        }
    }

    private fun commandReplied(id: Long, error: Int) {
        val reply: ((Int) -> Unit)?
        synchronized(queueLock) {
            if (id != inFlightId) return
            reply = inFlightReply
            inFlightId = 0L
            inFlightReply = null
        }
        reply?.invoke(error)
        synchronized(queueLock) { if (inFlightId == 0L) sendNextLocked() }
    }

    /** Asks for log messages of [minLevel] and above (`"warn"`, `"info"`, …) for [addLogListener]; `"no"` stops them. */
    fun requestLogMessages(minLevel: String) {
        check(lib.mpv_request_log_messages(handle, minLevel), "request log messages")
    }

    fun setProperty(name: String, value: String) {
        check(lib.mpv_set_property_string(handle, name, value), "set $name")
    }

    fun setProperty(name: String, value: Double) {
        val m = Memory(8).apply { setDouble(0, value) }
        check(lib.mpv_set_property(handle, name, LibMpv.FORMAT_DOUBLE, m), "set $name")
    }

    fun setProperty(name: String, value: Boolean) {
        val m = Memory(4).apply { setInt(0, if (value) 1 else 0) }
        check(lib.mpv_set_property(handle, name, LibMpv.FORMAT_FLAG, m), "set $name")
    }

    fun setProperty(name: String, value: Long) {
        val m = Memory(8).apply { setLong(0, value) }
        check(lib.mpv_set_property(handle, name, LibMpv.FORMAT_INT64, m), "set $name")
    }

    /** The property as a string, or null when it isn't available (e.g. `duration` before a file is loaded). */
    fun getString(name: String): String? {
        val p = lib.mpv_get_property_string(handle, name) ?: return null
        try {
            return p.getString(0, "UTF-8")
        } finally {
            lib.mpv_free(p)
        }
    }

    fun getDouble(name: String): Double? {
        val m = Memory(8)
        return if (lib.mpv_get_property(handle, name, LibMpv.FORMAT_DOUBLE, m) < 0) null else m.getDouble(0)
    }

    fun getLong(name: String): Long? {
        val m = Memory(8)
        return if (lib.mpv_get_property(handle, name, LibMpv.FORMAT_INT64, m) < 0) null else m.getLong(0)
    }

    fun getFlag(name: String): Boolean? {
        val m = Memory(4)
        return if (lib.mpv_get_property(handle, name, LibMpv.FORMAT_FLAG, m) < 0) null else m.getInt(0) != 0
    }

    /**
     * Observes [name] in [format] (`LibMpv.FORMAT_DOUBLE`, `FORMAT_FLAG`, `FORMAT_INT64`, `FORMAT_STRING`).
     * [onChange] gets a Double, Boolean, Long or String, or null when the property is unavailable, on the event thread.
     * Returns an id for [unobserve].
     */
    fun observe(name: String, format: Int, onChange: (Any?) -> Unit): Long {
        val id = nextObserveId.getAndIncrement()
        observers[id] = onChange
        check(lib.mpv_observe_property(handle, id, name, format), "observe $name")
        return id
    }

    fun unobserve(id: Long) {
        observers.remove(id)
        lib.mpv_unobserve_property(handle, id)
    }

    /** [listener] gets `(eventId, error)` for every event other than property changes and log messages. */
    fun addEventListener(listener: (eventId: Int, error: Int) -> Unit) {
        eventListeners += listener
    }

    /**
     * [listener] gets every event other than property changes, log messages and command replies, with the start/end
     * file details, on the event thread (in the order mpv sent them, interleaved with [enqueue]'s replies).
     */
    fun addEventInfoListener(listener: (MpvEventInfo) -> Unit) {
        infoListeners += listener
    }

    /** [listener] gets the log messages asked for with [requestLogMessages], on the event thread. */
    fun addLogListener(listener: (prefix: String, level: String, text: String) -> Unit) {
        logListeners += listener
    }

    /** Starts the thread that waits for events. Call once, after [initialize]. */
    fun startEventLoop() {
        check(eventThread == null) { "event loop already started" }
        eventThread = Thread({ eventLoop() }, "mpv-events").apply {
            isDaemon = true
            start()
        }
    }

    private fun eventLoop() {
        while (!destroyed) {
            val event = MpvEvent(lib.mpv_wait_event(handle, -1.0))
            when (event.id) {
                LibMpv.EVENT_NONE -> {}
                LibMpv.EVENT_SHUTDOWN -> {
                    eventListeners.forEach { it(event.id, event.error) }
                    infoListeners.forEach { it(MpvEventInfo(event.id, event.error)) }
                    return
                }
                LibMpv.EVENT_COMMAND_REPLY -> commandReplied(event.replyUserdata, event.error)
                LibMpv.EVENT_SET_PROPERTY_REPLY -> {}
                LibMpv.EVENT_LOG_MESSAGE -> {
                    val msg = MpvEventLogMessage(event.data ?: continue)
                    logListeners.forEach { it(msg.prefix, msg.level, msg.text) }
                }
                LibMpv.EVENT_PROPERTY_CHANGE -> {
                    val prop = MpvEventProperty(event.data ?: continue)
                    val value: Any? = prop.data?.let { d ->
                        when (prop.format) {
                            LibMpv.FORMAT_DOUBLE -> d.getDouble(0)
                            LibMpv.FORMAT_FLAG -> d.getInt(0) != 0
                            LibMpv.FORMAT_INT64 -> d.getLong(0)
                            LibMpv.FORMAT_STRING -> d.getPointer(0)?.getString(0, "UTF-8")
                            else -> null
                        }
                    }
                    observers[event.replyUserdata]?.invoke(value)
                }
                LibMpv.EVENT_START_FILE -> {
                    val startFile = event.data?.let { MpvEventStartFile(it) }
                    eventListeners.forEach { it(event.id, event.error) }
                    val info = MpvEventInfo(event.id, event.error, playlistEntryId = startFile?.playlistEntryId ?: 0)
                    infoListeners.forEach { it(info) }
                }
                LibMpv.EVENT_END_FILE -> {
                    val endFile = event.data?.let { MpvEventEndFile(it) }
                    eventListeners.forEach { it(event.id, endFile?.error ?: event.error) }
                    val info = MpvEventInfo(
                        event.id, endFile?.error ?: event.error,
                        playlistEntryId = endFile?.playlistEntryId ?: 0, endReason = endFile?.reason ?: -1,
                    )
                    infoListeners.forEach { it(info) }
                }
                else -> {
                    eventListeners.forEach { it(event.id, event.error) }
                    infoListeners.forEach { it(MpvEventInfo(event.id, event.error)) }
                }
            }
        }
    }

    /**
     * Destroys the instance. A render context made from it must be closed first ([MpvSoftwareRenderer.close]),
     * as libmpv requires.
     */
    override fun close() {
        synchronized(queueLock) {
            if (destroyed) return
            destroyed = true
            queued.clear()
        }
        // mpv_terminate_destroy makes mpv_wait_event return MPV_EVENT_SHUTDOWN; the loop then ends.
        lib.mpv_wakeup(handle)
        eventThread?.join(1000)
        lib.mpv_terminate_destroy(handle)
    }
}
