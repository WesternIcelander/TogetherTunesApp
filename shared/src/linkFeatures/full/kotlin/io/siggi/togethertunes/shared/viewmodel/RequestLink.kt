package io.siggi.togethertunes.shared.viewmodel

import io.siggi.togethertunes.shared.api.model.RoomState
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
import kotlin.math.floor
import kotlin.math.max

// The room view's Request Link box (`queue.add {youtubeUrl}` with the lookup's stages and seconds), full builds only
// (PLAN.md A12). The store build's copy (src/linkFeatures/store/) has the same [RoomViewExtrasPart] without it.

const val REQUEST_LINK = LinkTexts.REQUEST_LINK
const val LINK_PLACEHOLDER = "https://"
const val LINK_TO_REQUEST = LinkTexts.LINK_TO_REQUEST
const val DOWNLOAD_NOTE = LinkTexts.DOWNLOAD_NOTE

/** What the page says before the lookup has named a stage (`LOOKUP_TEXT`). */
const val LOOKUP_TEXT = "Looking up the video…"

/**
 * The line shown while a link is looked up: the latest stage's text (or [LOOKUP_TEXT]) and the whole seconds
 * since it started, so it visibly moves when the lookup is quiet: "Reading the video page… 6 s" (`lookupText`).
 */
fun lookupText(stageText: String?, elapsedMs: Double): String {
    val s = max(0.0, floor(elapsedMs / 1000)).toLong()
    return (if (!stageText.isNullOrEmpty()) stageText else LOOKUP_TEXT) + " " + s + " s"
}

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
    val heading: String get() = REQUEST_LINK
    val hint: String get() = AddFromLinkViewModel.HINT
    val placeholder: String get() = LINK_PLACEHOLDER
    val fieldLabel: String get() = LINK_TO_REQUEST
}

/** What the room view shows of the link features. */
data class RoomViewExtras(
    /** The Request Link box, or null where the user can't request links here. */
    val requestLink: RequestLinkState? = null,
)

/** The room view's Request Link box and its request. */
class RoomViewExtrasPart internal constructor(
    private val host: RoomViewHost,
    private val scope: CoroutineScope,
    private val nowMs: () -> Double = MonotonicClock::nowMs,
    private val tickMs: Long = RoomViewModel.LOOKUP_TICK_MS,
) {
    private var linkBusy = false
    private var linkStatus: String? = null
    private var linkError = false
    private var linkSent = 0
    private var linkJob: Job? = null

    /** Another room is open here (or none). */
    internal fun reset() {
        linkJob?.cancel()
        linkJob = null
        linkBusy = false
        linkStatus = null
        linkError = false
    }

    /** The box for [st] (none alone, without the right to add links, or while restricted). */
    internal fun state(st: RoomState, alone: Boolean): RoomViewExtras {
        val you = st.room.you
        if (alone || !you.canYoutube || you.restriction != null) return RoomViewExtras()
        return RoomViewExtras(RequestLinkState(RoomViewModel.requestLabel(st), linkBusy, linkStatus, linkError, linkSent))
    }

    /** The Request Link box's Request: asks the room to add [link] (`queue.add {youtubeUrl}`). */
    fun requestLink(link: String) {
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
                linkStatus = RoomViewModel.addedMessage(ack["state"]?.jsonPrimitive?.content) + " " + DOWNLOAD_NOTE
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

    private fun message(e: Exception): String = (e as? io.siggi.togethertunes.shared.api.ApiException)?.message ?: e.message ?: FrameViewModel.ERROR
}

/** The Request Link box's Request. */
fun RoomViewModel.requestLink(link: String) = extras.requestLink(link)
