package io.siggi.togethertunes.shared.listen

import io.siggi.togethertunes.shared.api.ApiException
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.offline.MediaDownloads
import io.siggi.togethertunes.shared.offline.MediaRef
import io.siggi.togethertunes.shared.player.MediaSource
import io.siggi.togethertunes.shared.player.PlayerError
import io.siggi.togethertunes.shared.player.PlatformPlayerFactory
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.room.RoomMode
import io.siggi.togethertunes.shared.room.RoomModePrefs
import io.siggi.togethertunes.shared.room.RoomView
import io.siggi.togethertunes.shared.room.SoundHolder
import io.siggi.togethertunes.shared.room.effectiveMode
import io.siggi.togethertunes.shared.room.forcedRequestsOnly
import io.siggi.togethertunes.shared.room.loadsMedia
import io.siggi.togethertunes.shared.sync.AudioOnlyToggle
import io.siggi.togethertunes.shared.sync.ChosenSource
import io.siggi.togethertunes.shared.sync.ChosenSourceResolver
import io.siggi.togethertunes.shared.sync.ClockEstimate
import io.siggi.togethertunes.shared.sync.SyncEngine
import io.siggi.togethertunes.shared.sync.SyncMode
import io.siggi.togethertunes.shared.sync.audioOnlyToggle
import io.siggi.togethertunes.shared.sync.maxGainDbOf
import io.siggi.togethertunes.shared.time.Cancellable
import io.siggi.togethertunes.shared.time.CoroutineScheduler
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.Scheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// The app's counterpart of the web room page's playback wiring (room.ts: createPlayer, render,
// setMode, applyMode, setAudioOnly; listen.ts' ListenPlayer as the engine): one object that plays a
// joined room on the platform player.

/**
 * What the [ListenController] needs from the room connection ([io.siggi.togethertunes.shared.room.RoomClient]
 * implements it; tests use a fake).
 */
interface ListenRoom {
    /** The room state; null until the first after a join, and after a kick. */
    val state: StateFlow<RoomState?>

    /** Connected and joined. */
    val connected: StateFlow<Boolean>

    /** Where the person's sound plays (one window with sound per person). */
    val soundHolder: StateFlow<SoundHolder>

    /** The mode the socket is joined in. */
    val mode: StateFlow<RoomMode>

    /** The clock sync's estimate (offset and RTT), null until the first round. */
    val clockEstimate: StateFlow<ClockEstimate?>

    /** Now on the server clock, as clock sync estimates it (may be called from any thread). */
    fun serverNow(): Double

    /** Switches the socket's mode (`{type:"mode"}`); throws the server's error as an [ApiException]. */
    @Throws(ApiException::class, CancellationException::class)
    suspend fun setMode(mode: RoomMode)

    /** "Move player here": takes the sound for this window. */
    fun moveSoundHere()

    /**
     * The app came back (foreground, wake from sleep, another network): checks the socket (replacing a dead one,
     * reconnecting at once while waiting to) and measures the clock again.
     */
    fun checkConnection()
}

/** Where the video / audio-only choice is remembered (all rooms; the web's key, per browser there). */
const val AUDIO_ONLY_KEY = "togethertunes.audioOnly"

/** How often (ms) [ListenController.debug] is refreshed while the controller runs. */
const val LISTEN_DEBUG_MS = 250.0

/**
 * Plays a joined room on the platform player: the room connection ([ListenRoom]: state, sound holder,
 * mode, clock sync), the [SyncEngine], source choice ([ChosenSourceResolver] over [media]) and the
 * players from [players], tied together like the web's room page.
 *
 * - **Room state** goes to the engine on every change (a kick's null stops playback).
 * - **Mode** (rooms.md#web-and-app-playback): the listener's choice ([switchMode], remembered per room
 *   in [prefs]) unless the room forces requests-only mode (`settings.requestsOnly`); the effective mode
 *   is sent to the socket ([ListenRoom.setMode]) whenever it changes. Media load only in listen mode
 *   while this window holds the person's sound ([loadsMedia]); [moveSoundHere] takes it.
 * - **Audio only** ([setAudioOnly]): remembered in [prefs] under [AUDIO_ONLY_KEY] for every room;
 *   [audioOnlyToggle] says how the player bar shows it (hidden in an audio-only room).
 * - **Volume and mute** ([setVolume], [setMuted]) are the listener's gain on top of the entry's.
 * - **Debug** ([debug]): offset, RTT, drift, rate, seek lead, source and the engine's details, every
 *   [LISTEN_DEBUG_MS], for a debug overlay ([ListenDebug.lines]).
 *
 * **Threading:** everything runs on [scope]'s dispatcher, which must be the players' thread (the main
 * thread on Apple and Android) and run one thing at a time; call every method from it. [scheduler] runs
 * the engine's timers there too. The controller doesn't own the room connection: [close] stops playback,
 * the caller closes the room.
 *
 * @param media turns the chosen file into what the player opens ([bearerMedia]: the absolute URL with
 *     the bearer header; [SignedMediaUrls.media] for players that can't send headers (AVPlayer); later
 *     local copies). It may return null for now (e.g. while signed URLs are fetched) and call
 *     [refreshSources] once it has one.
 * @param mediaFailed told when a player couldn't play what [media] gave ([SignedMediaUrls.failed]: a
 *     refused signed URL is fetched again)
 * @param canPlay whether the platform player can play a MIME type (an original's type)
 * @param maxGain the players' highest linear gain ([io.siggi.togethertunes.shared.player.PlatformPlayer.maxGain]);
 *     an original needing more plays `audio.m4a`
 * @param chosenMode the mode the listener chose when joining (the room may still force requests-only)
 * @param cache the account's playback cache (PLAN.md A10): the server's files play from a complete local copy or
 *     through the range cache (else [media]), and the next queue entries are pre-cached; null: [media] only
 */
class ListenController(
    private val room: ListenRoom,
    players: PlatformPlayerFactory,
    media: (item: RoomItem, source: ChosenSource) -> MediaSource?,
    private val scope: CoroutineScope,
    private val prefs: KeyValueStore? = null,
    canPlay: (mimeType: String) -> Boolean = { true },
    maxGain: Double = 1.0,
    syncMode: SyncMode = SyncMode.RATE,
    private val scheduler: Scheduler = CoroutineScheduler(scope),
    now: () -> Double = MonotonicClock::nowMs,
    chosenMode: RoomMode = room.mode.value,
    mediaFailed: ((itemId: String, media: MediaSource, error: PlayerError) -> Unit)? = null,
    private val cache: PlaybackCache? = null,
) {
    private val resolver = ChosenSourceResolver(canPlay, maxGainDbOf(maxGain), cache?.media(media) ?: media).also {
        it.onFailed = { itemId, m, error ->
            cache?.failed(m)
            mediaFailed?.invoke(itemId, m, error)
            onMediaFailed?.invoke(itemId)
        }
    }

    /** Told when a player couldn't play an item's file (the room fork moves on to its next local entry). */
    var onMediaFailed: ((itemId: String) -> Unit)? = null

    /** Told when the cache answered a lookup: whether entries are on the device may be known now ([isLocal]). */
    var onLocalChanged: (() -> Unit)? = null

    /** The sync engine (for tests and the debug screen; the controller drives it). */
    val engine: SyncEngine = SyncEngine(
        players = players,
        sources = resolver,
        serverNow = room::serverNow,
        now = now,
        scheduler = scheduler,
        mode = syncMode,
    )

    private val modePrefs = prefs?.let { RoomModePrefs(it) }
    private var chosen = chosenMode
    private var forced = false
    private var roomState: RoomState? = null
    private var volume = 1.0
    private var mutedByUser = false
    private var started = false
    private var closed = false
    private val jobs = mutableListOf<Job>()
    private var debugTimer: Cancellable? = null
    private var lastError: String? = null

    private val mutableMode = MutableStateFlow(chosenMode)
    private val mutableForced = MutableStateFlow(false)
    private val mutableAudioOnly = MutableStateFlow(prefs?.getOrNull(AUDIO_ONLY_KEY) == "1")
    private val mutableToggle = MutableStateFlow(audioOnlyToggle(null, mutableAudioOnly.value, chosenMode == RoomMode.REMOTE))
    private val mutableDebug = MutableStateFlow(snapshot())
    private val mutableHeld = MutableStateFlow(false)

    /** The effective mode: listen, or requests-only (chosen, or forced by the room). */
    val mode: StateFlow<RoomMode> = mutableMode.asStateFlow()

    /** Whether the room forces requests-only mode (the mode toggle is hidden then). */
    val forcedRequestsOnly: StateFlow<Boolean> = mutableForced.asStateFlow()

    /** The listener's video / audio-only choice. */
    val audioOnly: StateFlow<Boolean> = mutableAudioOnly.asStateFlow()

    /** How the player bar shows the audio-only toggle (hidden in an audio-only room). */
    val audioOnlyToggle: StateFlow<AudioOnlyToggle> = mutableToggle.asStateFlow()

    /** The debug overlay's state, refreshed every [LISTEN_DEBUG_MS] while running. */
    val debug: StateFlow<ListenDebug> = mutableDebug.asStateFlow()

    /** [holdSound] holds this window silent (no media load) until the sound leaves it, the mode is switched or it moves here. */
    val soundHeld: StateFlow<Boolean> = mutableHeld.asStateFlow()

    init {
        engine.audioOnly = mutableAudioOnly.value
        engine.loadsMedia = false // until the first state and sound holder are applied
        cache?.onChange = {
            if (!closed) {
                engine.tick()
                onLocalChanged?.invoke()
            }
        }
    }

    /** Starts following the room. */
    fun start() {
        if (started || closed) return
        started = true
        engine.start()
        jobs += scope.launch { room.state.collect { onState(it) } }
        jobs += scope.launch {
            room.soundHolder.collect { h ->
                // The server took the sound from this window: the hold has done its work.
                if (h != SoundHolder.HERE) mutableHeld.value = false
                applyLoads()
            }
        }
        applyMode()
        scheduleDebug()
    }

    /** Stops playback for good: the players are released. The room connection stays open. */
    fun close() {
        if (closed) return
        closed = true
        for (j in jobs) j.cancel()
        jobs.clear()
        debugTimer?.cancel()
        debugTimer = null
        engine.release()
        cache?.close()
        mutableDebug.value = snapshot()
    }

    /**
     * The mode toggle ("Requests only (I'm listening elsewhere)" / "Listen here instead"): remembered
     * for this room and sent to the socket. Ignored while the room forces requests-only mode.
     */
    fun switchMode(mode: RoomMode) {
        if (closed || forced || mode == mutableMode.value) return
        mutableHeld.value = false
        chosen = mode
        roomState?.room?.id?.let { modePrefs?.setChosenMode(it, mode) }
        applyMode()
    }

    /** "Move player here": this window takes the person's sound (the current entry loads at once). */
    fun moveSoundHere() {
        if (closed) return
        mutableHeld.value = false
        room.moveSoundHere()
        applyLoads()
    }

    /**
     * The output went away while the server is asked to take the sound from this window (`sound.deactivate`, play on
     * several devices): no media load here from now, until the sound leaves this window ([SoundHolder] not
     * [SoundHolder.HERE]), the mode is switched ([switchMode]) or the sound is moved here ([moveSoundHere]). The room
     * isn't told anything.
     */
    fun holdSound() {
        if (closed || mutableHeld.value) return
        mutableHeld.value = true
        applyLoads()
    }

    /** The video / audio-only switch (crossfades while an entry plays), remembered for every room. */
    fun setAudioOnly(on: Boolean) {
        if (closed) return
        mutableAudioOnly.value = on
        prefs?.setQuietly(AUDIO_ONLY_KEY, if (on) "1" else "0")
        engine.audioOnly = on
        updateToggle()
        refreshCache()
    }

    /** The listener's volume (0..1, a linear gain on top of the entry's). */
    fun setVolume(gain: Double) {
        volume = if (gain.isFinite()) gain.coerceIn(0.0, 1.0) else 1.0
        applyGain()
    }

    /** The listener's mute (the players keep running in sync). */
    fun setMuted(muted: Boolean) {
        mutedByUser = muted
        applyGain()
    }

    /** [media] has something new (e.g. signed URLs arrived): the engine asks for its sources again now. */
    fun refreshSources() {
        if (!closed) engine.tick()
    }

    /**
     * The app came back (to the foreground, from sleep, onto another network): check the socket, measure the clock
     * again and look at the players now (the sync is redone from the timeline).
     */
    fun onForeground() {
        if (closed) return
        room.checkConnection()
        engine.tick()
    }

    /**
     * Whether [item] (the room's entry [entryId]) would play from a complete copy on the device, with the file the
     * player would choose now (the listener's audio-only choice): true, false, or null while the device is still
     * looked at (asked again after [onLocalChanged]). Without a cache nothing is local. A partly cached file isn't.
     */
    fun isLocal(entryId: String, item: RoomItem): Boolean? {
        if (closed) return false
        val c = cache ?: return false
        return when (val m = resolver.sourceFor(entryId, item, engine.choiceFor(item))?.media) {
            is MediaSource.File -> true
            is MediaSource.Cached -> c.isComplete(m.ref)
            is MediaSource.Url -> false
            null -> if (c.waiting(item.id)) null else false
        }
    }

    /** The debug state now (also published on [debug]). */
    fun debugNow(): ListenDebug = snapshot().also { mutableDebug.value = it }

    private fun onState(s: RoomState?) {
        if (closed) return
        roomState = s
        if (s != null) {
            val nowForced = forcedRequestsOnly(s.room.settings)
            if (nowForced != forced) {
                forced = nowForced
                mutableForced.value = nowForced
                applyMode()
            }
        }
        engine.update(s)
        updateToggle()
        refreshCache()
    }

    private fun applyMode() {
        val eff = effectiveMode(chosen, forced)
        mutableMode.value = eff
        if (room.mode.value != eff) {
            scope.launch {
                try {
                    room.setMode(eff)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not joined or refused: the mode applies to the next join; shown on the debug screen.
                    lastError = "mode: ${e.message ?: e::class.simpleName}"
                }
            }
        }
        applyLoads()
        updateToggle()
    }

    private fun applyLoads() {
        if (closed || !started) return
        engine.loadsMedia = loadsMedia(mutableMode.value, room.soundHolder.value) && !mutableHeld.value
        refreshCache()
    }

    /** The cache follows what plays here: nothing while no media load (requests-only, the sound elsewhere). */
    private fun refreshCache() {
        val c = cache ?: return
        if (closed || !started) return
        c.update(if (engine.loadsMedia) roomState else null) { entryId, item -> resolver.sourceFor(entryId, item, engine.choiceFor(item)) }
    }

    private fun applyGain() {
        if (closed) return
        engine.listenerGain = if (mutedByUser) 0.0 else volume
    }

    private fun updateToggle() {
        mutableToggle.value = audioOnlyToggle(roomState?.let { RoomView.of(it) }, mutableAudioOnly.value, mutableMode.value == RoomMode.REMOTE)
    }

    private fun scheduleDebug() {
        debugTimer = scheduler.schedule(LISTEN_DEBUG_MS) {
            debugTimer = null
            if (closed) return@schedule
            mutableDebug.value = snapshot()
            scheduleDebug()
        }
    }

    private fun snapshot(): ListenDebug {
        val e = engine.debug()
        val clock = room.clockEstimate.value
        return ListenDebug(
            connected = room.connected.value,
            mode = mutableMode.value,
            soundHolder = room.soundHolder.value,
            loadsMedia = engine.loadsMedia && !closed,
            offsetMs = clock?.offsetMs,
            rttMs = clock?.rttMs,
            driftMs = e.driftMs,
            rate = e.rate,
            seekLeadMs = e.player?.leadMs,
            outputLatencyMs = e.outputLatencyMs,
            source = e.source?.let { describeSource(it.media, it.original, it.gainDb) },
            lastError = lastError ?: e.lastError,
            engine = e,
            cache = cache?.status?.value.orEmpty(),
        )
    }
}

/**
 * The usual `media` of a [ListenController]: the chosen file's URL made absolute on [baseUrl], with
 * `Authorization: Bearer` from [token] (read on every source; null: none). A URL on another origin gets
 * no header (the token only goes to its own server).
 */
fun bearerMedia(baseUrl: String, token: () -> String?): (RoomItem, ChosenSource) -> MediaSource? = { _, chosen ->
    val url = absoluteMediaUrl(baseUrl, chosen.url)
    val t = token()
    val own = sameOrigin(url, baseUrl)
    MediaSource.Url(url, if (t != null && own) mapOf("Authorization" to "Bearer $t") else emptyMap(), hasVideo = chosen.video)
}

/**
 * Play while downloading (PLAN.md A10): the chosen file as a [MediaSource.Cached] read through [downloads] (the
 * account's download manager, read on every source; null while there is none) when it is one of the server's
 * versioned media files (`/media/{id}/v/{N}/<file>` on [baseUrl]'s origin); null otherwise, so the caller falls
 * back to streaming (the bearer header or signed URLs).
 */
fun cachedMedia(baseUrl: String, downloads: () -> MediaDownloads?): (RoomItem, ChosenSource) -> MediaSource? = { _, chosen ->
    val d = downloads()
    val ref = if (d != null) mediaRefOf(baseUrl, absoluteMediaUrl(baseUrl, chosen.url)) else null
    if (d != null && ref != null) MediaSource.Cached(ref, d, hasVideo = chosen.video) else null
}

/** [cachedMedia] first, else [fallback]. */
fun cachedOr(
    baseUrl: String,
    downloads: () -> MediaDownloads?,
    fallback: (RoomItem, ChosenSource) -> MediaSource?,
): (RoomItem, ChosenSource) -> MediaSource? {
    val cached = cachedMedia(baseUrl, downloads)
    return { item, chosen -> cached(item, chosen) ?: fallback(item, chosen) }
}

/**
 * The file an absolute [url] names when it is a versioned media file on [baseUrl]'s origin
 * (`<base path>/media/{id}/v/{N}/<file>`, no query), else null.
 */
fun mediaRefOf(baseUrl: String, url: String): MediaRef? {
    if (!sameOrigin(url, baseUrl)) return null
    if (url.contains('?') || url.contains('#')) return null
    val scheme = url.indexOf("://")
    val pathStart = url.indexOf('/', scheme + 3)
    if (pathStart < 0) return null
    val path = url.substring(pathStart)
    val baseScheme = baseUrl.indexOf("://")
    val basePathStart = baseUrl.indexOf('/', baseScheme + 3)
    val basePath = (if (basePathStart < 0) "" else baseUrl.substring(basePathStart).substringBefore('?').substringBefore('#')).trimEnd('/')
    val prefix = "$basePath/media/"
    if (!path.startsWith(prefix)) return null
    val parts = path.substring(prefix.length).split('/')
    if (parts.size != 4 || parts[1] != "v") return null
    val version = parts[2].toIntOrNull() ?: return null
    if (parts[2] != version.toString()) return null
    return try {
        MediaRef(parts[0], version, parts[3])
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** [url] (as the room state gives it, usually relative to the server) made absolute on [baseUrl]. */
fun absoluteMediaUrl(baseUrl: String, url: String): String {
    if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) return url
    return baseUrl.trimEnd('/') + (if (url.startsWith("/")) url else "/$url")
}

internal fun originOf(url: String): String? {
    val scheme = url.indexOf("://")
    if (scheme < 0) return null
    val end = url.indexOfAny(charArrayOf('/', '?', '#'), scheme + 3).let { if (it < 0) url.length else it }
    return url.substring(0, end).lowercase()
}

private fun sameOrigin(url: String, baseUrl: String): Boolean {
    val a = originOf(url)
    return a != null && a == originOf(baseUrl)
}

/** A short, secret-free name for what plays: the file's name, "(original)" and its gain. */
internal fun describeSource(media: MediaSource, original: Boolean, gainDb: Double): String {
    val path = when (media) {
        is MediaSource.Url -> media.url.substringBefore('#').substringBefore('?')
        is MediaSource.File -> media.path
        is MediaSource.Cached -> media.fileName
    }
    val name = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
    val kind = if (media is MediaSource.File) " (local)" else ""
    val orig = if (original) " (original" + (if (gainDb != 0.0) ", " + formatFixed(gainDb, 1, signed = true) + " dB" else "") + ")" else ""
    return name + kind + orig
}
