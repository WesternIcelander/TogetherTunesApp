package io.siggi.togethertunes.shared.frame

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.IngestStatus
import io.siggi.togethertunes.shared.api.model.Me
import io.siggi.togethertunes.shared.api.model.Playlist
import io.siggi.togethertunes.shared.api.model.Room
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.auth.TokenStore
import io.siggi.togethertunes.shared.alone.AloneCopy
import io.siggi.togethertunes.shared.alone.UuidV7Generator
import io.siggi.togethertunes.shared.api.NetworkException
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.listen.ForkingRoom
import io.siggi.togethertunes.shared.listen.ListenController
import io.siggi.togethertunes.shared.room.ForkPlay
import io.siggi.togethertunes.shared.room.RoomLink
import io.siggi.togethertunes.shared.listen.SignedMediaUrls
import io.siggi.togethertunes.shared.listen.bearerMedia
import io.siggi.togethertunes.shared.listen.PlaybackCache
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.room.RoomClient
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.loadsMedia
import io.siggi.togethertunes.shared.session.AccountSession
import io.siggi.togethertunes.shared.session.SessionState
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.viewmodel.DebugPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile

/**
 * A room played here: the room socket ([RoomClient], joined with this install's [windowId]) and a
 * [ListenController] on the platform's players ([DebugPlayback]: the factory, the players' thread, signed
 * URLs for players that can't send headers). Server files are read through the account's range cache ([downloads])
 * when there is one. The controller runs on the players' thread; the flows are
 * mirrored for the frame on [scope] (the main thread).
 *
 * While the connection is lost the room plays its read-only fork ([ForkingRoom], PLAN.md A10): [state] is the fork's,
 * [link] says so, and every action is refused ("You're offline."); the songs the fork plays to their end go to
 * [onOfflinePlay] (`source: "offline"`).
 */
class ListenFrameRoom(
    private val session: AccountSession,
    private val tokens: TokenStore,
    override val ref: String,
    windowId: String,
    private val playback: DebugPlayback,
    private val scope: CoroutineScope,
    /** The account's download manager, read on every source (PLAN.md A10 "Play while downloading"); null: none. */
    private val downloads: () -> MediaDownloads? = { null },
    /** A song the fork played while the connection was lost, to report later; null: not reported. */
    private val onOfflinePlay: ((ReportedPlay) -> Unit)? = null,
    /** This install as one of the person's devices (play on several devices); null: the join names no device. */
    device: io.siggi.togethertunes.shared.room.DeviceIdentity? = null,
) : FrameRoom {
    private val client: RoomClient = session.roomClient(ref, windowId = windowId, device = device)
    private val playerScope: CoroutineScope = playback.dispatcher?.let { CoroutineScope(SupervisorJob() + it) } ?: scope
    /** The room socket, or its read-only fork while the connection is lost (on the players' thread). */
    private val forking = ForkingRoom(client, playerScope)
    private val playIds = UuidV7Generator()
    /** The frame-side mirrors of the room and the controller (cancelled by [close], from any thread). */
    private val mirror = SupervisorJob()
    private val mirrorScope = CoroutineScope(scope.coroutineContext + mirror)
    private var controller: ListenController? = null
    private var signed: SignedMediaUrls? = null
    @Volatile
    private var closed = false

    @Volatile
    private var mediaToken: String? = null

    private val mutableStopped = MutableStateFlow<String?>(null)
    private val mutableMode = MutableStateFlow(RoomMode.LISTEN)
    private val mutableForced = MutableStateFlow(false)
    private val mutableAudioOnly = MutableStateFlow(false)
    private val mutableToggle = MutableStateFlow(AudioOnlyToggle(shown = true, enabled = false, checked = false))
    private val mutableLoads = MutableStateFlow(false)

    override val state: StateFlow<RoomState?> get() = forking.state
    override val link: StateFlow<RoomLink> get() = forking.link
    override val actor: StateFlow<Actor?> get() = client.actor
    override val ingest: StateFlow<Map<String, IngestStatus>> get() = client.ingest
    override val soundHolder: StateFlow<SoundHolder> get() = client.soundHolder
    override val holderMuted: StateFlow<Boolean?> get() = client.holderMuted
    override val remoteMutes: kotlinx.coroutines.flow.Flow<Boolean> get() = client.remoteMutes
    override val devices: StateFlow<io.siggi.togethertunes.shared.room.DeviceList?> get() = client.devices

    override fun focusWindow() = client.focusWindow()
    override val stopped: StateFlow<String?> = mutableStopped.asStateFlow()
    override val mode: StateFlow<RoomMode> = mutableMode.asStateFlow()
    override val forcedRequestsOnly: StateFlow<Boolean> = mutableForced.asStateFlow()
    override val audioOnly: StateFlow<Boolean> = mutableAudioOnly.asStateFlow()
    override val audioOnlyToggle: StateFlow<AudioOnlyToggle> = mutableToggle.asStateFlow()
    override val loadsMedia: StateFlow<Boolean> = mutableLoads.asStateFlow()

    /** Reads the token, starts the controller on the players' thread and connects. */
    fun start() {
        mirrorScope.launch {
            mediaToken = readToken()
            if (closed) return@launch
            onPlayerThread {
                forking.start()
                startController()
            }
            client.connect()
        }
        mirrorScope.launch { client.kicked.collect { k -> if (k != null) mutableStopped.value = k.reason } }
        mirrorScope.launch {
            session.state.collect { st ->
                mediaToken = if (st is SessionState.SignedIn) readToken() else null
            }
        }
    }

    private fun startController() {
        if (closed) return
        val s = if (playback.signedUrls) session.signedMedia(playerScope) else null
        val c = ListenController(
            room = forking,
            players = playback.players,
            media = s?.let { it::media } ?: bearerMedia(session.baseUrl) { mediaToken },
            scope = playerScope,
            prefs = playback.prefs,
            canPlay = playback.canPlay,
            maxGain = playback.maxGain,
            mediaFailed = s?.let { it::failed },
            // A local copy, else read through the app's range cache when the account has one (the next entries
            // pre-cached), else streamed (signed URLs or the bearer header).
            cache = PlaybackCache(session.baseUrl, downloads, playerScope),
        )
        s?.onChange = c::refreshSources
        forking.local = c::isLocal
        c.onLocalChanged = forking::localChanged
        c.onMediaFailed = forking::failed
        forking.onPlayed = { p -> if (c.engine.loadsMedia) reportPlay(p) }
        signed = s
        controller = c
        c.start()
        mirrorScope.launch { c.mode.collect { mutableMode.value = it } }
        mirrorScope.launch { c.forcedRequestsOnly.collect { mutableForced.value = it } }
        mirrorScope.launch { c.audioOnly.collect { mutableAudioOnly.value = it } }
        mirrorScope.launch { c.audioOnlyToggle.collect { mutableToggle.value = it } }
        // What the controller gives its engine (`applyLoads`), at once rather than with the debug state's refresh.
        mirrorScope.launch { combine(c.mode, client.soundHolder, c.soundHeld) { m, h, held -> loadsMedia(m, h) && !held }.collect { mutableLoads.value = it } }
    }

    override fun serverNow(): Double = client.serverNow()

    override fun forkCopy(): AloneCopy? = if (forking.link.value == RoomLink.LIVE) null else forking.forkCopy()

    private fun reportPlay(p: ForkPlay) {
        val report = onOfflinePlay ?: return
        report(ReportedPlay(playIds.next(), p.itemId, p.startedAtServerMs, p.playedMs, PlaySource.OFFLINE))
    }

    /** Refuses actions while the fork plays (the room can't be changed offline). */
    private fun checkLive() {
        if (forking.link.value != RoomLink.LIVE) throw NetworkException(OFFLINE_ACTION)
    }

    override suspend fun send(msg: JsonObject): Boolean = try {
        checkLive()
        client.send(msg)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    override suspend fun request(msg: JsonObject): JsonObject {
        checkLive()
        return client.request(msg)
    }

    override suspend fun request(msg: JsonObject, progress: ((stage: String, text: String) -> Unit)?): JsonObject {
        checkLive()
        return client.request(msg, progress?.let { p -> io.siggi.togethertunes.shared.room.RequestProgress { stage, text -> p(stage, text) } })
    }

    override fun setAudioOnly(on: Boolean) = onPlayerThread { controller?.setAudioOnly(on) }

    override fun setRequestsOnly(on: Boolean) = onPlayerThread { controller?.switchMode(if (on) RoomMode.REMOTE else RoomMode.LISTEN) }

    override fun setVolume(gain: Double, muted: Boolean) = onPlayerThread {
        controller?.setVolume(gain)
        controller?.setMuted(muted)
    }

    override fun reportMuted(muted: Boolean) {
        if (!closed) client.reportMuted(muted)
    }

    override fun onForeground() = onPlayerThread { controller?.onForeground() }

    override fun diagnostics(): List<String> = controller?.debug?.value?.lines().orEmpty()

    override fun moveSoundHere() = onPlayerThread {
        if (closed) return@onPlayerThread
        val c = controller
        if (c != null) c.moveSoundHere() else client.moveSoundHere()
    }

    override fun holdSound() = onPlayerThread { if (!closed) controller?.holdSound() }

    override fun close() {
        if (closed) return
        closed = true
        mirror.cancel()
        onPlayerThread {
            forking.close()
            controller?.close()
            signed?.clear()
            client.close()
            if (playerScope !== scope) playerScope.cancel()
        }
    }

    private fun onPlayerThread(block: () -> Unit) {
        if (playerScope === scope) block() else playerScope.launch { block() }
    }

    private suspend fun readToken(): String? = try {
        tokens.get(session.serverId, session.userId)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** The [FrameApi] over a signed-in account's [AccountSession]. */
class SessionFrameApi(
    private val session: AccountSession,
    private val tokens: TokenStore,
    /** Pictures load with signed URLs (no headers) on this platform. */
    private val signedUrls: Boolean = false,
) : FrameApi {
    override suspend fun me(): Me = session.refreshMe()

    override suspend fun playlists(): List<Playlist> =
        session.api.page(PLAYLISTS_PATH, Playlist.serializer(), limit = PLAYLISTS_LIMIT).items

    override suspend fun uncategorizedCount(): Int =
        session.api.request(HttpMethod.Get, UNCATEGORIZED_PATH, Total.serializer()).total

    override suspend fun rooms(): List<Room> = session.api.page(ROOMS_PATH, Room.serializer(), limit = ROOMS_LIMIT).items

    override suspend fun liked(itemId: String): Boolean = session.api.request(HttpMethod.Get, likePath(itemId), Liked.serializer()).liked

    override suspend fun setLiked(itemId: String, liked: Boolean) {
        if (liked) session.api.send(HttpMethod.Put, likePath(itemId), JsonObject(emptyMap())) else session.api.delete(likePath(itemId))
    }

    override fun absoluteUrl(path: String): String = session.api.absoluteUrl(path)

    override suspend fun imageHeaders(): Map<String, String> {
        if (signedUrls) return emptyMap()
        val token = try {
            tokens.get(session.serverId, session.userId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return emptyMap()
        return mapOf("Authorization" to "Bearer $token")
    }

    @Serializable
    private data class Total(val total: Int = 0)

    @Serializable
    private data class Liked(val liked: Boolean = false)

    companion object {
        const val PLAYLISTS_PATH = "/api/playlists"
        const val PLAYLISTS_LIMIT = 200
        const val UNCATEGORIZED_PATH = "/api/library/uncategorized?limit=1"
        const val ROOMS_PATH = "/api/rooms"
        const val ROOMS_LIMIT = 200

        fun likePath(itemId: String): String = "/api/me/likes/" + itemId.encodeURLPathPart()
    }
}
