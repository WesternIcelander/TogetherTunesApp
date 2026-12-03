package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.StoreBuild
import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.OutputRow
import io.siggi.togethertunes.shared.api.model.OutputView
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.ServerSwitches
import io.siggi.togethertunes.shared.frame.FrameRoom
import io.siggi.togethertunes.shared.frame.RoomOutputsApi
import io.siggi.togethertunes.shared.time.MonotonicClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

// The room view (ui.md "Room view (desktop)"; the web's `room.ts` view with the frame-drawn parts of `frame.ts`):
// the video area (the video, or a card like the stream's item card for audio items, with the title line under a
// video), the request parts (the owner's and moderators' quick output buttons, the Request Link box, the RTMP
// viewer URL), and, from the right panel's [PanelState], Now Playing / Requests / From Playlist, vote to skip, the
// people with Manage Room and Earlier. UI-free: every platform lays it out in one, two or three columns
// ([roomViewColumns]) and calls the actions here; the server enforces every rule.

/** The room view's video area: the video, or the card (cover, title, artist) where no video shows. */
data class RoomStage(
    /** The platform's picture shows; otherwise the card. */
    val video: Boolean,
    /** The card's cover (absolute; null: the placeholder). */
    val cardCoverUrl: String? = null,
    /** The card's missing-cover picture: the song's media type, music while nothing plays. */
    val cardCoverKind: CoverKind = CoverKind.MUSIC,
    /** The song's title, or the room's name while nothing plays. */
    val cardTitle: String = "",
    /** The artist, or "Nothing is playing". */
    val cardArtist: String = "",
    /** The title line under the video (only while a video shows; the card has it otherwise). */
    val titleLine: RoomTitleLine? = null,
    /**
     * The card shows **Move player here** ([FrameViewModel.moveSoundHere]): another window of the same account holds
     * the sound and the room has a ready current entry (also paused).
     */
    val moveHere: Boolean = false,
) {
    /** The Move player here button's label. */
    val moveHereLabel: String get() = FrameViewModel.MOVE_PLAYER_HERE
}

/** The title line under the video: the song (a link to its item) and the artist. */
data class RoomTitleLine(val itemId: String, val title: String, val artist: String)

/** The Request Link box (URL field + Request), for people who may request links in the room. */
data class RequestLinkState(
    /** "Request", or "Suggest" where requests only suggest (owner mode, not a moderator). */
    val buttonLabel: String,
    /** A link is being looked up: the button waits. */
    val busy: Boolean = false,
    /** The lookup's stage and seconds, what happened, or why it was refused. */
    val status: String? = null,
    /** [status] is a refusal. */
    val error: Boolean = false,
    /** Counts the links taken: when it goes up, the field empties. */
    val sent: Int = 0,
) {
    val heading: String get() = RoomViewModel.REQUEST_LINK
    val hint: String get() = AddFromLinkViewModel.HINT
    val placeholder: String get() = RoomViewModel.LINK_PLACEHOLDER
    val fieldLabel: String get() = RoomViewModel.LINK_TO_REQUEST
}

/** The room view's own parts (the queue, people and Earlier are the frame's [PanelState]). */
data class RoomViewState(
    /** The room's name ("On your own" in local alone mode). */
    val title: String,
    val stage: RoomStage,
    /** The Request Link box, or null where the user can't request links here. */
    val requestLink: RequestLinkState? = null,
    /** The owner's and moderators' quick output buttons. */
    val quickOutputs: List<QuickOutput> = emptyList(),
    /** "Copied." or why an output couldn't be turned on. */
    val outputsStatus: String? = null,
    val outputsError: Boolean = false,
    /** The RTMP viewer URL (everyone, while the RTMP output is on), with Copy. */
    val viewerUrl: String? = null,
    /** "Upload files" shows (under Request Link): the user may request files here (`you.canUpload`, not alone). */
    val uploadRequests: Boolean = false,
) {
    val uploadLabel: String get() = UploadsViewModel.UPLOAD_REQUESTS

    val viewerHeading: String get() = RoomViewModel.WATCH_ON_THE_STREAM
    val viewerHint: String get() = RoomViewModel.PASTE_INTO_PLAYER
}

/** What the room view needs from the frame. */
interface RoomViewHost {
    /** The room open here. */
    val room: FrameRoom?

    /** The absolute URL of a server path (covers). */
    fun absoluteUrl(path: String): String

    /** Something shown changed: draw again. */
    fun changed()

    /** The frame can upload files (requests in the room). */
    val canUploadRequests: Boolean get() = false

    /** Uploads [files] as requests in the room open here. */
    fun uploadRequests(files: List<io.siggi.togethertunes.shared.upload.UploadSource>) = Unit
}

/** How many columns the room view has at [viewWidth] (dp / pt, the view's own width, the sidebar not counted). */
fun roomViewColumns(viewWidth: Float): Int = when {
    viewWidth >= RoomViewModel.THREE_COLUMNS_MIN_WIDTH -> 3
    viewWidth >= RoomViewModel.TWO_COLUMNS_MIN_WIDTH -> 2
    else -> 1
}

/**
 * Whether the video area stays in place while the rest scrolls (the wide layout on tall windows, [windowHeight] in
 * dp / pt); shorter windows scroll the room view as one page.
 */
fun roomViewVideoFixed(windowHeight: Float): Boolean = windowHeight >= RoomViewModel.FIXED_VIDEO_MIN_HEIGHT

/** The video's (or card's) greatest height: 60 % of the window beside the list (three columns), 38 % above it. */
fun roomViewVideoMaxHeight(windowHeight: Float, columns: Int): Float = windowHeight * (if (columns >= 3) 0.6f else 0.38f)

/**
 * The room view's parts for the room open here ([build]) and their actions: [requestLink] (`queue.add {youtubeUrl}`
 * with the lookup's stages and seconds), the quick output buttons ([quickOutput], [copied]; the owner's and
 * moderators' outputs from [api], loaded again when the room's active outputs, slug or visibility change). Runs on
 * [scope] (the main thread); [tickMs] moves the lookup's seconds (0: only with its stages).
 */
class RoomViewModel(
    private val api: RoomOutputsApi?,
    private val scope: CoroutineScope,
    private val host: RoomViewHost,
    private val nowMs: () -> Double = MonotonicClock::nowMs,
    private val tickMs: Long = LOOKUP_TICK_MS,
) {
    // The Request Link box.
    private var linkBusy = false
    private var linkStatus: String? = null
    private var linkError = false
    private var linkSent = 0
    private var linkJob: Job? = null

    // The outputs (owner and moderators).
    private var rightsKey: String? = null
    private var rows: List<OutputRow>? = null
    private var switches: ServerSwitches? = null
    private var loadedKey: String? = null
    private var loading = false
    private var outputsJob: Job? = null
    private var outputsStatus: String? = null
    private var outputsError = false

    /** Another room is open here (or none): everything starts over. */
    fun roomChanged() {
        linkJob?.cancel()
        outputsJob?.cancel()
        linkJob = null
        outputsJob = null
        linkBusy = false
        linkStatus = null
        linkError = false
        rightsKey = null
        rows = null
        switches = null
        loadedKey = null
        loading = false
        outputsStatus = null
        outputsError = false
    }

    /**
     * The room view of [r] (state [st], null until it arrives); [video] whether its picture shows, [moveHere] whether
     * the card offers Move player here.
     */
    fun build(r: FrameRoom, st: RoomState?, video: Boolean, moveHere: Boolean = false): RoomViewState {
        val alone = st?.room?.alone == true
        val title = if (alone) FrameViewModel.ON_YOUR_OWN else st?.room?.name ?: r.ref
        val c = st?.current
        val stage = RoomStage(
            video = video,
            cardCoverUrl = c?.item?.coverUrl?.let { host.absoluteUrl(it) },
            cardCoverKind = coverKind(c?.item?.mediaType),
            cardTitle = c?.item?.title?.ifEmpty { FrameViewModel.UNKNOWN_ITEM } ?: title,
            cardArtist = if (c != null) c.item.artist.orEmpty() else NOTHING_IS_PLAYING,
            titleLine = if (video && c != null) RoomTitleLine(c.item.id, c.item.title.ifEmpty { FrameViewModel.UNKNOWN_ITEM }, c.item.artist.orEmpty()) else null,
            moveHere = moveHere && !video,
        )
        if (st == null) return RoomViewState(title, stage)
        val you = st.room.you
        val requestLink = if (!alone && !StoreBuild.enabled && you.canYoutube && you.restriction == null) {
            RequestLinkState(requestLabel(st), linkBusy, linkStatus, linkError, linkSent)
        } else {
            null
        }
        val owner = you.role == RoomRole.OWNER
        val moderator = you.canModerate && !alone
        val rs = rows
        val quick = if (moderator && rs != null) {
            quickOutputs(rs, { k -> switches?.outputs?.enabled(k) != false }, owner, rtmpPlaybackUrl(RTMP_ON, st.room.settings))
        } else {
            emptyList()
        }
        return RoomViewState(
            title = title,
            stage = stage,
            requestLink = requestLink,
            quickOutputs = quick,
            outputsStatus = outputsStatus.takeIf { moderator },
            outputsError = outputsError,
            viewerUrl = if (alone) null else rtmpPlaybackUrl(st.outputs, st.room.settings),
            uploadRequests = !alone && you.canUpload && you.restriction == null && host.canUploadRequests,
        )
    }

    /**
     * After the frame drew [st] of [r]: the owner's and moderators' outputs load (again) when the room, the rights,
     * the active outputs, the slug or the visibility changed.
     */
    fun afterDraw(r: FrameRoom, st: RoomState?) {
        if (st == null || api == null) return
        val you = st.room.you
        val moderator = you.canModerate && !st.room.alone
        val rights = st.room.id + "|" + you.role + "|" + moderator
        if (rights != rightsKey) {
            rightsKey = rights
            outputsJob?.cancel()
            loading = false
            rows = null
            switches = null
            loadedKey = null
            outputsStatus = null
            outputsError = false
        }
        if (!moderator) return
        val key = outputsKey(st)
        if (key == loadedKey || loading) return
        reload(r, st.room.id, key)
    }

    /** "Upload files": uploads the picked [files] as requests in the room (the frame's uploads box shows them). */
    fun uploadFiles(files: List<io.siggi.togethertunes.shared.upload.UploadSource>) {
        val st = host.room?.state?.value ?: return
        val you = st.room.you
        if (st.room.alone || !you.canUpload || you.restriction != null || files.isEmpty()) return
        host.uploadRequests(files)
    }

    /** The Request Link box's Request: asks the room to add [link] (`queue.add {youtubeUrl}`). */
    fun requestLink(link: String) {
        if (StoreBuild.enabled) return
        val r = host.room ?: return
        val url = link.trim()
        if (url.isEmpty() || linkBusy) return
        linkJob?.cancel()
        linkBusy = true
        linkError = false
        val started = nowMs()
        var stage: String? = null
        linkStatus = lookupText(null, 0.0)
        host.changed()
        linkJob = scope.launch {
            val ticker = if (tickMs > 0) {
                launch {
                    while (isActive) {
                        delay(tickMs)
                        linkStatus = lookupText(stage, nowMs() - started)
                        host.changed()
                    }
                }
            } else {
                null
            }
            try {
                val msg = buildJsonObject {
                    put("type", "queue.add")
                    put("youtubeUrl", url) // not-ui
                }
                val ack = r.request(msg) { _, text ->
                    // The stages arrive on the socket's thread: shown on the main thread.
                    scope.launch {
                        if (!linkBusy || host.room !== r) return@launch
                        stage = text
                        linkStatus = lookupText(stage, nowMs() - started)
                        host.changed()
                    }
                }
                ticker?.cancel()
                if (host.room !== r) return@launch
                linkStatus = addedMessage(ack["state"]?.jsonPrimitive?.content) + " " + DOWNLOAD_NOTE
                linkError = false
                linkSent++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ticker?.cancel()
                if (host.room !== r) return@launch
                linkStatus = message(e)
                linkError = true
            } finally {
                ticker?.cancel()
            }
            linkBusy = false
            host.changed()
        }
    }

    /** A quick output button: Turn on switches the output on (or makes it); Copy link is the platform's ([copied]). */
    fun quickOutput(q: QuickOutput) {
        if (q.action != QuickOutputAction.TURN_ON) return
        val a = api ?: return
        val r = host.room ?: return
        val st = r.state.value ?: return
        val roomId = st.room.id
        outputsStatus = null
        outputsError = false
        host.changed()
        scope.launch {
            try {
                val id = q.rowId
                if (id == null) a.createOutput(roomId, q.kind) else a.setOutputEnabled(roomId, id, true)
                if (host.room !== r) return@launch
                // Load the outputs again (their URLs come with the new one).
                loadedKey = null
                r.state.value?.let { reload(r, roomId, outputsKey(it)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (host.room !== r) return@launch
                outputsStatus = message(e)
                outputsError = true
                host.changed()
            }
        }
    }

    /** A link was copied (by the platform's clipboard). */
    fun copied() {
        outputsStatus = COPIED
        outputsError = false
        host.changed()
    }

    // ---- Internals ----

    private fun reload(r: FrameRoom, roomId: String, key: String) {
        val a = api ?: return
        outputsJob?.cancel()
        loading = true
        outputsJob = scope.launch {
            try {
                val list = a.outputs(roomId)
                val sw = a.serverSwitches(roomId)
                if (host.room !== r) return@launch
                rows = list
                switches = sw
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (host.room !== r) return@launch
                outputsStatus = message(e)
                outputsError = true
            }
            // Not tried again on every state; actions and changes load again.
            loadedKey = key
            loading = false
            host.changed()
        }
    }

    private fun outputsKey(st: RoomState): String = activeKey(st.outputs) + "|" + urlKey(st.room.slug, st.room.visibility)

    private fun message(e: Exception): String = (e as? ApiException)?.message ?: e.message ?: FrameViewModel.ERROR

    companion object {
        /** How often the lookup's seconds move (ms), as the web's ticker. */
        const val LOOKUP_TICK_MS = 1000L

        /** From this width (dp / pt) the view has three columns (the web's 28 + 20 + 16 rem and the gaps). */
        const val THREE_COLUMNS_MIN_WIDTH = 1072f

        /** From this width two columns (the web's 60 rem window less its sidebar); one column below. */
        const val TWO_COLUMNS_MIN_WIDTH = 720f

        /** From this window height the video area stays in place (ui.md, 2026-11-28: 900 px). */
        const val FIXED_VIDEO_MIN_HEIGHT = 900f

        /** Asks [rtmpPlaybackUrl] for the setting alone (as if the RTMP output were on). */
        private val RTMP_ON = listOf(OutputView("rtmp"))

        const val REQUEST_LINK = LinkTexts.REQUEST_LINK
        const val REQUEST = "Request"
        const val SUGGEST = "Suggest"
        const val LINK_PLACEHOLDER = "https://"
        const val LINK_TO_REQUEST = LinkTexts.LINK_TO_REQUEST
        const val NOTHING_IS_PLAYING = "Nothing is playing"
        const val ADDED = "Added to the queue."
        const val SUGGESTED = "Sent as a suggestion."
        const val DOWNLOAD_NOTE = LinkTexts.DOWNLOAD_NOTE
        const val WATCH_ON_THE_STREAM = "Watch on the stream"
        const val PASTE_INTO_PLAYER = "Paste this URL into your video player."
        const val STREAM_URL = "Stream URL"
        const val COPY = "Copy"
        const val COPIED = "Copied."

        /** The Request button's label: Suggest where a request only suggests (owner mode, not a moderator). */
        fun requestLabel(st: RoomState): String =
            if (st.room.controlMode == "owner" && !st.room.you.canModerate) SUGGEST else REQUEST

        /** What a taken link became (`addedMessage`): the ack's `state` `suggested`, else queued. */
        fun addedMessage(state: String?): String = if (state == "suggested") SUGGESTED else ADDED
    }
}
