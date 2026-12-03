package io.siggi.togethertunes.desktop.mpv

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.ptr.PointerByReference

/**
 * JNA bindings for the part of libmpv's C API (`mpv/client.h`, `mpv/render.h`, client API 2.x) the desktop
 * player needs. Only plain types are used: structs are read and written by offset (see [MpvEvent] and
 * [MpvRenderParams]), so the bindings work the same on every 64-bit platform (macOS, Linux and Windows x64).
 *
 * Loaded by [LibMpvLocator]. Every handle argument is the `mpv_handle*` / `mpv_render_context*` as a [Pointer].
 */
@Suppress("FunctionName", "ktlint:standard:function-naming")
interface LibMpv : Library {
    // client.h
    fun mpv_client_api_version(): NativeLong
    fun mpv_error_string(error: Int): String?
    fun mpv_free(data: Pointer?)

    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_terminate_destroy(ctx: Pointer)

    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int

    /** [args] must be NULL-terminated, which [StringArray] is. */
    fun mpv_command(ctx: Pointer, args: StringArray): Int

    /**
     * Queues the command and returns at once; the result comes as [EVENT_COMMAND_REPLY] with [replyUserdata].
     * mpv copies [args] before returning. Asynchronous requests may be reordered with each other, so [Mpv.enqueue]
     * sends the next one only after the previous one's reply.
     */
    fun mpv_command_async(ctx: Pointer, replyUserdata: Long, args: StringArray): Int

    fun mpv_set_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int

    /** The result must be released with [mpv_free]. */
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?

    fun mpv_observe_property(ctx: Pointer, replyUserdata: Long, name: String, format: Int): Int
    fun mpv_unobserve_property(ctx: Pointer, registeredReplyUserdata: Long): Int

    /** Returns a pointer to an `mpv_event` owned by mpv, valid until the next call; never null. */
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_request_log_messages(ctx: Pointer, minLevel: String): Int

    // render.h
    fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: Pointer): Int
    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: RenderUpdateCallback?, callbackCtx: Pointer?)
    fun mpv_render_context_update(ctx: Pointer): Long
    fun mpv_render_context_render(ctx: Pointer, params: Pointer): Int
    fun mpv_render_context_report_swap(ctx: Pointer)
    fun mpv_render_context_free(ctx: Pointer)

    // stream_cb.h (client API 1.106+, for `cancel_fn`)

    /**
     * Registers a read-only stream protocol ([protocol]`://…`): opening such a URI calls [openFn], which fills the
     * `mpv_stream_cb_info` it is given. [openFn] must stay referenced as long as the instance lives.
     */
    fun mpv_stream_cb_add_ro(ctx: Pointer, protocol: String, userData: Pointer?, openFn: StreamOpenFn): Int

    /**
     * `mpv_stream_cb_open_ro_fn`: `int (*)(void *user_data, char *uri, mpv_stream_cb_info *info)`; 0, or an error
     * ([ERROR_LOADING_FAILED]). `info` is `{ void *cookie; read_fn; seek_fn; size_fn; close_fn; cancel_fn; }`.
     */
    fun interface StreamOpenFn : Callback {
        fun invoke(userData: Pointer?, uri: Pointer?, info: Pointer): Int
    }

    /** `int64_t (*)(void *cookie, char *buf, uint64_t nbytes)`: like a blocking `read(2)`; 0 at the end, -1 on errors. */
    fun interface StreamReadFn : Callback {
        fun invoke(cookie: Pointer?, buf: Pointer, nbytes: Long): Long
    }

    /** `int64_t (*)(void *cookie, int64_t offset)`: the new offset, or an error. */
    fun interface StreamSeekFn : Callback {
        fun invoke(cookie: Pointer?, offset: Long): Long
    }

    /** `int64_t (*)(void *cookie)`: the size in bytes, or [ERROR_UNSUPPORTED]. */
    fun interface StreamSizeFn : Callback {
        fun invoke(cookie: Pointer?): Long
    }

    /** `void (*)(void *cookie)`: close, and cancel (from another thread; must not block). */
    fun interface StreamVoidFn : Callback {
        fun invoke(cookie: Pointer?)
    }

    /** `mpv_render_update_fn`. Called on an mpv thread; must not call into the render API itself. */
    fun interface RenderUpdateCallback : Callback {
        fun invoke(callbackCtx: Pointer?)
    }

    companion object {
        // mpv_format
        const val FORMAT_NONE = 0
        const val FORMAT_STRING = 1
        const val FORMAT_FLAG = 3
        const val FORMAT_INT64 = 4
        const val FORMAT_DOUBLE = 5

        // mpv_event_id
        const val EVENT_NONE = 0
        const val EVENT_SHUTDOWN = 1
        const val EVENT_LOG_MESSAGE = 2
        const val EVENT_SET_PROPERTY_REPLY = 4
        const val EVENT_COMMAND_REPLY = 5
        const val EVENT_START_FILE = 6
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
        const val EVENT_IDLE = 11
        const val EVENT_VIDEO_RECONFIG = 17
        const val EVENT_AUDIO_RECONFIG = 18
        const val EVENT_SEEK = 20
        const val EVENT_PLAYBACK_RESTART = 21
        const val EVENT_PROPERTY_CHANGE = 22

        // mpv_end_file_reason
        const val END_FILE_REASON_EOF = 0
        const val END_FILE_REASON_STOP = 2
        const val END_FILE_REASON_QUIT = 3
        const val END_FILE_REASON_ERROR = 4
        const val END_FILE_REASON_REDIRECT = 5

        // mpv_error (the ones the player tells apart)
        const val ERROR_LOADING_FAILED = -13
        const val ERROR_AO_INIT_FAILED = -14
        const val ERROR_GENERIC = -20
        const val ERROR_UNSUPPORTED = -18
        const val ERROR_NOTHING_TO_PLAY = -16
        const val ERROR_UNKNOWN_FORMAT = -17

        // mpv_render_param_type
        const val RENDER_PARAM_INVALID = 0
        const val RENDER_PARAM_API_TYPE = 1
        const val RENDER_PARAM_ADVANCED_CONTROL = 10
        const val RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 12
        const val RENDER_PARAM_SW_SIZE = 17
        const val RENDER_PARAM_SW_FORMAT = 18
        const val RENDER_PARAM_SW_STRIDE = 19
        const val RENDER_PARAM_SW_POINTER = 20

        // mpv_render_update_flag
        const val RENDER_UPDATE_FRAME = 1L

        const val RENDER_API_TYPE_SW = "sw"

        /** Client API major version these bindings are written against (libmpv.so.2 / libmpv.2.dylib / libmpv-2.dll). */
        const val API_MAJOR = 2
    }
}

/** An `mpv_event`, read by offset: `{ int event_id; int error; uint64_t reply_userdata; void *data; }`. */
internal class MpvEvent(p: Pointer) {
    val id: Int = p.getInt(0)
    val error: Int = p.getInt(4)
    val replyUserdata: Long = p.getLong(8)
    val data: Pointer? = p.getPointer(16)
}

/** An `mpv_event_property`: `{ const char *name; mpv_format format; void *data; }`. */
internal class MpvEventProperty(p: Pointer) {
    val name: String = p.getPointer(0).getString(0, "UTF-8")
    val format: Int = p.getInt(8)
    val data: Pointer? = p.getPointer(16)
}

/** An `mpv_event_end_file`: `{ mpv_end_file_reason reason; int error; int64_t playlist_entry_id; ... }`. */
internal class MpvEventEndFile(p: Pointer) {
    val reason: Int = p.getInt(0)
    val error: Int = p.getInt(4)
    val playlistEntryId: Long = p.getLong(8)
}

/** An `mpv_event_start_file`: `{ int64_t playlist_entry_id; }`. */
internal class MpvEventStartFile(p: Pointer) {
    val playlistEntryId: Long = p.getLong(0)
}

/** An `mpv_event_log_message`: `{ const char *prefix; const char *level; const char *text; mpv_log_level log_level; }`. */
internal class MpvEventLogMessage(p: Pointer) {
    val prefix: String = p.getPointer(0)?.getString(0, "UTF-8") ?: ""
    val level: String = p.getPointer(8)?.getString(0, "UTF-8") ?: ""
    val text: String = p.getPointer(16)?.getString(0, "UTF-8") ?: ""
}
