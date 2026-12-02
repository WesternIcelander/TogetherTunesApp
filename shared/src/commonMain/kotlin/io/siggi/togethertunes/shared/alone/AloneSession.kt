package io.siggi.togethertunes.shared.alone

import io.siggi.togethertunes.shared.api.model.Actor
import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.api.model.CurrentEntry
import io.siggi.togethertunes.shared.api.model.EntryStatus
import io.siggi.togethertunes.shared.api.model.PlaySource
import io.siggi.togethertunes.shared.api.model.QueueSection
import io.siggi.togethertunes.shared.api.model.ReportedPlay
import io.siggi.togethertunes.shared.api.model.RoomHistoryEntry
import io.siggi.togethertunes.shared.api.model.RoomInfo
import io.siggi.togethertunes.shared.api.model.RoomItem
import io.siggi.togethertunes.shared.api.model.RoomRole
import io.siggi.togethertunes.shared.api.model.RoomSettings
import io.siggi.togethertunes.shared.api.model.RoomState
import io.siggi.togethertunes.shared.api.model.RoomStateYou
import io.siggi.togethertunes.shared.api.model.ControlMode
import io.siggi.togethertunes.shared.api.model.Timeline
import io.siggi.togethertunes.shared.api.model.TimelineState
import io.siggi.togethertunes.shared.api.model.WaitingEntry
import io.siggi.togethertunes.shared.prefs.KeyValueStore
import io.siggi.togethertunes.shared.prefs.getOrNull
import io.siggi.togethertunes.shared.prefs.setQuietly
import io.siggi.togethertunes.shared.room.positionAt
import io.siggi.togethertunes.shared.time.MonotonicClock
import io.siggi.togethertunes.shared.time.wallClockMs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** The id of the local alone "room" in [AloneSession.state] (never a server room id). */
const val LOCAL_ALONE_ROOM_ID = "local-alone"

/** The name the local alone state shows (the server's alone room is called that too). */
const val LOCAL_ALONE_ROOM_NAME = "Alone"

/** What [AloneSession.add] did: the new entries' ids, and how many items were left out (they can't play). */
data class AloneAddResult(val entryIds: List<String>, val skipped: Int)

/**
 * Local alone mode (CLAUDE.md "Alone mode is local"; PLAN.md A2): the device's own player state, which
 * never uses the server's alone room or play session. It keeps the current entry and the local timeline
 * (playing or paused at a position), the queue's two sections (manually added, then autoplay's "From
 * Playlist"), a short history and the device's play history, and saves them in [store] after every
 * change, so they survive restarts.
 *
 * It follows the server's room rules for an alone room (`rooms.md`; the user is its owner):
 *
 * - **Adding** goes to the end of the manually added section and starts an idle player; Play now puts the
 *   song before the waiting manual entries and skips to it; Add All adds a playlist in order or shuffled.
 *   Items that can't play (failed, purged) are left out; ones still on their way wait and are passed over.
 * - **Play order:** the manual section first, then autoplay's. [next] ends the current entry as skipped
 *   and starts the next ready one at 0 (playing); at its end an entry is played and the next one follows
 *   ([ended]). [previous] more than 3 s in restarts the entry, otherwise the last played (or skipped)
 *   entry plays again from the start and the current one goes back to the front of the manual section;
 *   paused stays paused. [play] on an idle player starts the next entry.
 * - **Local autoplay** ([setAutoplayPlaylists], [setAutoplaySongs]): keeps `settings.autoplay.upcoming`
 *   entries in the autoplay section, drawn from the selected playlists' ready songs by [AutoplayPicker]
 *   (always shuffled, recently played songs weighted by `recentPct`). Like the server's engine: never a
 *   song already waiting; surplus entries go from the end; on a selection change the entries whose song
 *   isn't in the selected playlists any more go; entries moved into the section by hand are never
 *   removed; adding never starts an idle player.
 * - **Plays:** every start of an entry opens a play (a UUIDv7, the wall-clock start, `app` when
 *   [online], else `offline`); when the entry stops being current (it ended, was skipped, or the state
 *   was set aside for a room) the play is finished with the time it played and given to [onPlayFinished]
 *   (the [PlayReporter]) and the local play history. Restoring or forking doesn't count as a new play,
 *   like the server's copies.
 * - **Offline** (PLAN.md A10; [playableHere] false for songs without a local copy while the server can't be
 *   reached): such songs can't be added or played now, waiting entries without a copy are passed over (they stay,
 *   and play once the server is back), and autoplay picks only songs that can play here; its own picks that can't
 *   are replaced ([availabilityChanged]). The entry playing when the connection went plays on as far as its bytes
 *   are on the device; the playback skips it when they run out.
 *
 * The timeline runs on [now] (the session clock, ms; [MonotonicClock] by default). A restart resumes
 * paused at the position saved last ([checkpoint] keeps it current while playing). [state] shows all of
 * it as a [RoomState] (an `alone` room, owner rights) so the player bar, queue, Recents and Now Playing
 * work exactly as in a room.
 *
 * Not thread-safe: call it from one thread (the main thread); [state] can be read from anywhere.
 *
 * @param store where the state is saved (one per server and account)
 * @param user who the entries are added by (shown as `addedBy`)
 */
class AloneSession(
    private val store: KeyValueStore,
    private val user: Actor? = null,
    val settings: RoomSettings = RoomSettings(),
    private val now: () -> Double = MonotonicClock::nowMs,
    private val wallNow: () -> Long = { wallClockMs().toLong() },
    private val random: Random = Random.Default,
    private val ids: UuidV7Generator = UuidV7Generator(wallNow),
    private val online: () -> Boolean = { true },
    private val onPlayFinished: (ReportedPlay) -> Unit = {},
    /**
     * Whether an item can play on this device now (PLAN.md A10 "Alone mode offline"): always while the server can be
     * reached; while it can't, only with a complete local copy
     * ([io.siggi.togethertunes.shared.offline.Availability.playable]). Asked on every decision; call
     * [availabilityChanged] when the answer may have changed.
     */
    private val playableHere: (RoomItem) -> Boolean = { true },
) {
    private var current: AloneEntry? = null
    private var timeline: Timeline = IDLE_TIMELINE
    private val manual = ArrayList<AloneEntry>()
    private val autoplay = ArrayList<AloneEntry>()
    private val history = ArrayList<AloneHistoryEntry>()
    private var play: OpenPlay? = null

    /** When the open play's playing time was last counted (session clock), while the timeline plays. */
    private var playCountedAt: Double? = null

    /** Item ids of the entries that started, latest first (the ages for autoplay's weights). */
    private val recent = ArrayList<String>()
    private val plays = ArrayList<LocalPlay>()
    private var selections: Set<String> = emptySet()
    private val pool = HashMap<String, List<RoomItem>>()
    private var version = 0L

    private val mutableState: MutableStateFlow<RoomState>
    private val mutableSelections: MutableStateFlow<Set<String>>
    private val mutablePlays: MutableStateFlow<List<LocalPlay>>

    /** The local state as a room state (`room.alone`, timeline on the session clock). */
    val state: StateFlow<RoomState>

    /** The playlists picked for local autoplay (the sidebar's dots while alone). */
    val autoplayPlaylists: StateFlow<Set<String>>

    /** The device's own play history, latest first (at most [MAX_LOCAL_PLAYS]). */
    val localPlays: StateFlow<List<LocalPlay>>

    /** Called after every change (on the caller's thread), e.g. to let the player look again. */
    var onChange: (() -> Unit)? = null

    init {
        restore()
        mutableState = MutableStateFlow(buildState())
        state = mutableState.asStateFlow()
        mutableSelections = MutableStateFlow(selections)
        autoplayPlaylists = mutableSelections.asStateFlow()
        mutablePlays = MutableStateFlow(plays.toList())
        localPlays = mutablePlays.asStateFlow()
    }

    // ---- Reading ---------------------------------------------------------------------------------

    /** The current entry. */
    val currentEntry: AloneEntry? get() = current

    /** The local timeline. */
    val currentTimeline: Timeline get() = timeline

    /** Where the timeline is now (ms in the current entry; 0 while idle). */
    fun positionMs(): Double = clampToCurrent(positionAt(timeline, now()))

    /** The waiting entries in play order. */
    val waiting: List<AloneEntry> get() = manual + autoplay

    /** What [AloneCopy] this state is now (for New Room). */
    fun copy(): AloneCopy = AloneCopy(
        current = current?.item,
        positionMs = positionMs().toLong(),
        playing = current != null && timeline.state == TimelineState.PLAYING,
        queue = manual.map { it.item },
    )

    // ---- Adding -------------------------------------------------------------------------------------

    /**
     * Adds [items] to the end of the manually added section, in order ([shuffle]: shuffled, Fisher–Yates;
     * Add All Shuffled), and starts an idle player. Items that can't play are left out ([queueable]).
     */
    fun add(items: List<RoomItem>, via: String = AloneVia.LIBRARY, shuffle: Boolean = false): AloneAddResult {
        val ok = items.filter { queueable(it) && playableHere(it) }
        val list = if (shuffle) ok.shuffled(random) else ok
        val stamp = wallNow()
        val added = list.map { AloneEntry(ids.next(), it, QueueSection.MANUAL, stamp, via) }
        manual += added
        if (added.isNotEmpty()) startIfIdle()
        changed()
        return AloneAddResult(added.map { it.entryId }, items.size - ok.size)
    }

    /** Add All of a playlist's songs ([shuffle]: Shuffled, else In Order). */
    fun addAll(items: List<RoomItem>, shuffle: Boolean): AloneAddResult = add(items, AloneVia.PLAYLIST, shuffle)

    /**
     * Play now (double-tap with "Play immediately", or the menu): the song goes before the waiting manual
     * entries and plays at once from the start; the current entry ends as skipped. False when it can't play.
     */
    fun playNow(item: RoomItem): Boolean {
        if (!queueable(item) || !playableHere(item)) return false
        val entry = AloneEntry(ids.next(), item, QueueSection.MANUAL, wallNow(), AloneVia.LIBRARY)
        manual.add(0, entry)
        if (current != null) advance(AloneEnded.SKIPPED, playing = true) else startIfIdle()
        changed()
        return true
    }

    // ---- Editing the queue ---------------------------------------------------------------------------

    /** Removes a waiting entry (autoplay fills its section again). False when there's no such entry. */
    fun remove(entryId: String): Boolean {
        val removed = manual.removeAll { it.entryId == entryId } or autoplay.removeAll { it.entryId == entryId }
        if (removed) changed()
        return removed
    }

    /**
     * Moves waiting entries (`queue.move`): [entryIds] in that order before [beforeEntryId], or to the end
     * of [section] (null: the first entry's section). The target section is [beforeEntryId]'s, so entries
     * move between the sections; one moved out of the autoplay section becomes a manual entry, one moved
     * into it stays there (autoplay never removes it). When [beforeEntryId] is one of the moved entries,
     * they go before the next entry after it that stays. False when an entry or the place isn't there.
     */
    fun move(entryIds: List<String>, beforeEntryId: String?, section: String? = null): Boolean {
        if (entryIds.isEmpty() || entryIds.toSet().size != entryIds.size) return false
        val all = waiting
        val moving = entryIds.map { id -> all.firstOrNull { it.entryId == id } ?: return false }
        val movingIds = entryIds.toSet()
        var before: AloneEntry? = null
        val targetSection: String
        if (beforeEntryId != null) {
            val idx = all.indexOfFirst { it.entryId == beforeEntryId }
            if (idx < 0) return false
            val target = all[idx]
            if (section != null && section != target.section) return false
            targetSection = target.section
            // the next entry from beforeEntryId on that stays (within its section)
            before = all.drop(idx).firstOrNull { it.entryId !in movingIds && it.section == targetSection }
        } else {
            targetSection = section ?: moving.first().section
        }
        manual.removeAll { it.entryId in movingIds }
        autoplay.removeAll { it.entryId in movingIds }
        val list = if (targetSection == QueueSection.AUTOPLAY) autoplay else manual
        val moved = moving.map { e ->
            if (e.section == targetSection) e else e.copy(section = targetSection, via = if (targetSection == QueueSection.MANUAL) AloneVia.LIBRARY else e.via)
        }
        val at = if (before == null) list.size else list.indexOfFirst { it.entryId == before.entryId }.let { if (it < 0) list.size else it }
        list.addAll(at, moved)
        changed()
        return true
    }

    /** ↑ on an autoplay entry (`queue.request`): it becomes a manual entry at the end of that section. */
    fun request(entryId: String): Boolean {
        val i = autoplay.indexOfFirst { it.entryId == entryId }
        if (i < 0) return false
        val e = autoplay.removeAt(i)
        manual += e.copy(section = QueueSection.MANUAL, via = AloneVia.LIBRARY)
        changed()
        return true
    }

    // ---- Playback -------------------------------------------------------------------------------------

    /** Resumes a paused timeline; an idle player starts the next entry. */
    fun play() {
        val cur = current
        when {
            cur == null || timeline.state == TimelineState.IDLE -> startIfIdle()
            timeline.state == TimelineState.PLAYING -> return
            else -> setTimeline(Timeline(TimelineState.PLAYING, cur.entryId, now().toLong(), clampToCurrent(timeline.anchorPositionMs.toDouble()).toLong()))
        }
        changed()
    }

    /** Pauses a playing timeline at its position. */
    fun pause() {
        val cur = current ?: return
        if (timeline.state != TimelineState.PLAYING) return
        setTimeline(Timeline(TimelineState.PAUSED, cur.entryId, now().toLong(), positionMs().toLong()))
        changed()
    }

    /** Moves to [positionMs] in the current entry (clamped to it), in the same state. */
    fun seek(positionMs: Double) {
        val cur = current ?: return
        if (timeline.state == TimelineState.IDLE) return
        setTimeline(Timeline(timeline.state, cur.entryId, now().toLong(), clampToCurrent(positionMs).toLong()))
        changed()
    }

    /** Skips the current entry: it ends as skipped and the next ready one starts at 0, playing. */
    fun next() {
        if (current == null) return
        advance(AloneEnded.SKIPPED, playing = true)
        changed()
    }

    /** See the class comment. */
    fun previous() {
        val cur = current
        val paused = timeline.state == TimelineState.PAUSED
        if (cur != null && positionMs() > PREVIOUS_RESTART_MS) {
            seek(0.0)
            return
        }
        val last = history.firstOrNull()
        if (last == null || !playable(last.entry.item) || !playableHere(last.entry.item)) {
            // nothing (playable) to go back to: the current entry restarts
            if (cur != null) seek(0.0)
            return
        }
        val prev = history.removeAt(0).entry
        if (cur != null) {
            finishPlay()
            manual.add(0, cur.copy(section = QueueSection.MANUAL, via = if (cur.autoplayAdded) AloneVia.LIBRARY else cur.via))
        }
        begin(prev, playing = !paused)
        changed()
    }

    /**
     * The player reached the end of [entryId]: if it's still the current entry it ends as played and the
     * next ready one follows (or the player goes idle).
     */
    fun ended(entryId: String) {
        if (current?.entryId != entryId) return
        advance(AloneEnded.PLAYED, playing = true)
        changed()
    }

    /** [entryId] can't be played (its file failed to load): skipped, like a failed item in a room. */
    fun failed(entryId: String) {
        if (current?.entryId != entryId) return
        advance(AloneEnded.SKIPPED, playing = timeline.state != TimelineState.PAUSED)
        changed()
    }

    /**
     * Holds the timeline to where the player is (the player buffers, or its clock runs a little off): the
     * timeline of [entryId] is re-anchored at [positionMs] now, in the same state. Nothing else changes.
     */
    fun hold(entryId: String, positionMs: Double) {
        val cur = current ?: return
        if (cur.entryId != entryId || timeline.state == TimelineState.IDLE) return
        setTimeline(Timeline(timeline.state, cur.entryId, now().toLong(), clampToCurrent(positionMs).toLong()))
        // the player asked for it: no onChange back to it
        publish(save = false, notify = false)
    }

    /** Saves the position now (every few seconds while playing, and when the app goes to the background). */
    fun checkpoint() {
        countPlay()
        save()
    }

    // ---- Autoplay -------------------------------------------------------------------------------------

    /** Picks the playlists local autoplay draws from (the sidebar's dots; any number, none too). */
    fun setAutoplayPlaylists(playlistIds: Set<String>) {
        if (playlistIds == selections) return
        selections = playlistIds.toSet()
        pool.keys.retainAll(selections)
        store.setQuietly(KEY_AUTOPLAY, ApiJson.encodeToString(SetSerializer(String.serializer()), selections))
        mutableSelections.value = selections
        changed(refresh = true)
    }

    /** Toggles one playlist for autoplay (Ctrl/Cmd-click, "Use for autoplay" / "Stop using for autoplay"). */
    fun toggleAutoplayPlaylist(playlistId: String) =
        setAutoplayPlaylists(if (playlistId in selections) selections - playlistId else selections + playlistId)

    /** "Use only this one for autoplay" (double-click). */
    fun onlyAutoplayPlaylist(playlistId: String) = setAutoplayPlaylists(setOf(playlistId))

    /**
     * The songs of a selected playlist (loaded by the caller: `GET /api/playlists/{id}`, `GET /api/me/likes`,
     * or the offline database). Songs of a playlist that isn't selected are ignored. A change refreshes
     * the autoplay section.
     */
    fun setAutoplaySongs(playlistId: String, items: List<RoomItem>) {
        if (playlistId !in selections) return
        if (pool[playlistId] == items) return
        pool[playlistId] = items.toList()
        changed(refresh = true)
    }

    /**
     * What can play here changed (the server became unreachable or reachable again, a download completed, the index
     * was read again): autoplay's picks that can't play here now are replaced by ones that can. Waiting entries the
     * user added stay (passed over while they can't play).
     */
    fun availabilityChanged() {
        changed(refresh = true)
    }

    // ---- Rooms (RoomSwitcher) ------------------------------------------------------------------------

    /**
     * Joining a room: the state is set aside (paused where it is and saved; the open play ends).
     * Returns whether it was playing, which [restore] brings back.
     */
    fun setAside(): Boolean {
        val wasPlaying = current != null && timeline.state == TimelineState.PLAYING
        val cur = current
        if (cur != null && wasPlaying) {
            setTimeline(Timeline(TimelineState.PAUSED, cur.entryId, now().toLong(), positionMs().toLong()))
        }
        finishPlay()
        changed()
        return wasPlaying
    }

    /** Back from a room with **restore**: the saved state again, playing if [resumePlaying]. */
    fun resume(resumePlaying: Boolean) {
        if (resumePlaying && current != null && timeline.state == TimelineState.PAUSED) play() else changed()
    }

    /**
     * Replaces what plays with [copy] (a **fork** of a room, or empty after New Room moved it into a room):
     * the current entry and every waiting one go (not into the history), then the copy's current item plays
     * (or is paused) at its position, without counting as a new play, and its queue follows. Items that
     * can't play are left out; a current item that isn't ready goes to the front of the queue instead and,
     * when the copy was playing, the next ready one starts.
     */
    fun load(copy: AloneCopy) {
        finishPlay()
        current = null
        manual.clear()
        autoplay.clear()
        setTimeline(IDLE_TIMELINE)
        val stamp = wallNow()
        val queueItems = copy.queue.toMutableList()
        val c = copy.current
        if (c != null) {
            if (playable(c)) {
                val entry = AloneEntry(ids.next(), c, QueueSection.MANUAL, stamp, AloneVia.ROOM, startedAt = stamp)
                current = entry
                val pos = clamp(copy.positionMs.toDouble(), c.durationMs).toLong()
                setTimeline(Timeline(if (copy.playing) TimelineState.PLAYING else TimelineState.PAUSED, entry.entryId, now().toLong(), pos))
            } else if (queueable(c)) {
                queueItems.add(0, c)
            }
        }
        manual += queueItems.filter(::queueable).map { AloneEntry(ids.next(), it, QueueSection.MANUAL, stamp, AloneVia.ROOM) }
        if (current == null && copy.playing) startIfIdle()
        changed(refresh = true)
    }

    // ---- Internals -----------------------------------------------------------------------------------

    private fun startIfIdle() {
        if (current != null && timeline.state != TimelineState.IDLE) return
        if (nextEligible() == null) return
        advance(AloneEnded.PLAYED, playing = true)
    }

    /** The first waiting entry that can play now, or null (not-ready entries and, offline, ones not on the device are passed over). */
    private fun nextEligible(): AloneEntry? = waiting.firstOrNull { playable(it.item) && playableHere(it.item) }

    /** Ends the current entry as [endedAs] and starts the next eligible one at 0, or goes idle. */
    private fun advance(endedAs: String, playing: Boolean) {
        val ended = current
        if (ended != null) {
            finishPlay()
            history.add(0, AloneHistoryEntry(ended, endedAs))
            while (history.size > HISTORY_SIZE) history.removeAt(history.size - 1)
        }
        current = null
        val next = nextEligible()
        if (next == null) {
            setTimeline(IDLE_TIMELINE)
            return
        }
        manual.removeAll { it.entryId == next.entryId }
        autoplay.removeAll { it.entryId == next.entryId }
        begin(next, playing)
    }

    /** [entry] starts from 0 as the current entry: a new play, and an age of 0 for autoplay. */
    private fun begin(entry: AloneEntry, playing: Boolean) {
        val stamp = wallNow()
        val started = entry.copy(startedAt = stamp)
        current = started
        recent.add(0, started.item.id)
        while (recent.size > MAX_RECENT) recent.removeAt(recent.size - 1)
        store.setQuietly(KEY_RECENT, ApiJson.encodeToString(ListSerializer(String.serializer()), recent))
        play = OpenPlay(ids.next(), started.item.id, stamp, if (online()) PlaySource.APP else PlaySource.OFFLINE)
        playCountedAt = null
        setTimeline(Timeline(if (playing) TimelineState.PLAYING else TimelineState.PAUSED, started.entryId, now().toLong(), 0))
    }

    /** Sets the timeline, counting the open play's playing time up to now. */
    private fun setTimeline(t: Timeline) {
        countPlay()
        timeline = t
        playCountedAt = if (t.state == TimelineState.PLAYING && play != null) now() else null
    }

    private fun countPlay() {
        val p = play ?: return
        val since = playCountedAt ?: return
        val t = now()
        val add = max(0.0, t - since).toLong()
        if (add > 0) play = p.copy(playedMs = p.playedMs + add)
        playCountedAt = t
    }

    /** Ends the open play: reported and kept in the local play history. */
    private fun finishPlay() {
        countPlay()
        val p = play ?: return
        play = null
        playCountedAt = null
        val item = current?.takeIf { it.item.id == p.itemId }?.item ?: RoomItem(p.itemId)
        plays.add(0, LocalPlay(p.id, p.playedAt, p.playedMs, item, p.source))
        while (plays.size > MAX_LOCAL_PLAYS) plays.removeAt(plays.size - 1)
        store.setQuietly(KEY_PLAYS, ApiJson.encodeToString(ListSerializer(LocalPlay.serializer()), plays))
        mutablePlays.value = plays.toList()
        onPlayFinished(ReportedPlay(p.id, p.itemId, p.playedAt, p.playedMs, p.source))
    }

    /**
     * Keeps the autoplay section filled (the server's `Autoplay.run` for one person; see the class
     * comment). [refresh]: the selections or their songs changed.
     */
    private fun maintainAutoplay(refresh: Boolean) {
        val upcoming = settings.autoplay.upcoming.coerceAtLeast(0)
        val songs = LinkedHashMap<String, RoomItem>()
        for (id in selections.sorted()) for (item in pool[id].orEmpty()) {
            if (playable(item) && playableHere(item) && item.id !in songs) songs[item.id] = item
        }
        // A pick that can't play here (offline, no local copy) goes like one whose playlist was deselected.
        if (refresh) autoplay.removeAll { it.autoplayAdded && (it.item.id !in songs || !playableHere(it.item)) }
        // surplus entries go from the end, passing over the ones moved in by hand
        var i = autoplay.size - 1
        while (autoplay.size > upcoming && i >= 0) {
            if (autoplay[i].autoplayAdded) autoplay.removeAt(i)
            i--
        }
        val need = upcoming - autoplay.size
        if (need <= 0 || songs.isEmpty()) return
        val waitingIds = waiting.map { it.item.id }.toSet()
        val recentPct = settings.autoplay.recentPct
        val historyNeeded = min(MAX_RECENT.toDouble(), ceil(AutoplayPicker.rampLength(recentPct, songs.size)) + 1).toInt()
        val ages = HashMap<String, Int>()
        for (k in 0 until min(historyNeeded, recent.size)) if (recent[k] !in ages) ages[recent[k]] = k
        val me = user?.id ?: ""
        val picks = AutoplayPicker.pick(
            AutoplayPicker.Pool(listOf(AutoplayPicker.Person(me, songs.keys))),
            ages, waitingIds, need, turns = false, recentPct = recentPct, lastTurnUserId = null, random = random,
        )
        val stamp = wallNow()
        for (p in picks) autoplay += AloneEntry(ids.next(), songs.getValue(p.itemId), QueueSection.AUTOPLAY, stamp, AloneVia.AUTOPLAY)
    }

    private fun changed(refresh: Boolean = false) {
        maintainAutoplay(refresh)
        publish(save = true)
    }

    private fun publish(save: Boolean, notify: Boolean = true) {
        if (save) save()
        mutableState.value = buildState()
        if (notify) onChange?.invoke()
    }

    private fun buildState(): RoomState {
        version++
        val you = RoomStateYou(
            role = RoomRole.OWNER, identified = true, canRequest = true, canRequestLibrary = true,
            canSkip = true, canModerate = true,
        )
        return RoomState(
            version = version,
            room = RoomInfo(
                id = LOCAL_ALONE_ROOM_ID, name = LOCAL_ALONE_ROOM_NAME, visibility = "private",
                controlMode = ControlMode.OWNER, ownerId = user?.id ?: "", settings = settings, alone = true, you = you,
            ),
            timeline = timeline,
            current = current?.let { e ->
                CurrentEntry(e.entryId, statusOf(e.item), e.item, user, e.addedAt, e.section)
            },
            queue = waiting.map { e -> WaitingEntry(e.entryId, statusOf(e.item), e.item, user, e.addedAt, e.section) },
            history = history.map { h ->
                RoomHistoryEntry(h.entry.entryId, h.state, h.entry.item, user, h.entry.via, h.entry.startedAt)
            },
        )
    }

    private fun statusOf(item: RoomItem): String = when (item.status) {
        null, "ready" -> EntryStatus.READY
        "failed" -> EntryStatus.FAILED
        "purged" -> EntryStatus.PURGED
        else -> EntryStatus.PROCESSING
    }

    private fun clampToCurrent(positionMs: Double): Double = clamp(positionMs, current?.item?.durationMs)

    private fun clamp(positionMs: Double, durationMs: Long?): Double {
        val p = max(0.0, positionMs)
        return if (durationMs != null && durationMs >= 0) min(p, durationMs.toDouble()) else p
    }

    private fun save() {
        countPlay()
        val snap = AloneSnapshot(current, timeline, manual.toList(), autoplay.toList(), history.toList(), play, now())
        store.setQuietly(KEY_STATE, ApiJson.encodeToString(AloneSnapshot.serializer(), snap))
    }

    /** Reads the saved state: paused at the position it had when it was saved. A broken save reads as empty. */
    private fun restore() {
        decode(KEY_AUTOPLAY) { ApiJson.decodeFromString(SetSerializer(String.serializer()), it) }?.let { selections = it }
        decode(KEY_RECENT) { ApiJson.decodeFromString(ListSerializer(String.serializer()), it) }?.let { recent += it.take(MAX_RECENT) }
        decode(KEY_PLAYS) { ApiJson.decodeFromString(ListSerializer(LocalPlay.serializer()), it) }?.let { plays += it.take(MAX_LOCAL_PLAYS) }
        val snap = decode(KEY_STATE) { ApiJson.decodeFromString(AloneSnapshot.serializer(), it) } ?: return
        manual += snap.manual.filter { it.section == QueueSection.MANUAL }
        autoplay += snap.autoplay.filter { it.section == QueueSection.AUTOPLAY }
        history += snap.history.take(HISTORY_SIZE)
        val cur = snap.current
        if (cur != null && snap.timeline.state != TimelineState.IDLE && snap.timeline.entryId == cur.entryId) {
            current = cur
            val pos = clamp(positionAt(snap.timeline, snap.savedAt), cur.item.durationMs)
            timeline = Timeline(TimelineState.PAUSED, cur.entryId, now().toLong(), pos.toLong())
            play = snap.play?.takeIf { it.itemId == cur.item.id }
        }
    }

    private fun <T> decode(key: String, parse: (String) -> T): T? {
        val text = store.getOrNull(key) ?: return null
        return try {
            parse(text)
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        /** `previous` more than this far into the entry restarts it (the server's `PREVIOUS_RESTART_MS`). */
        const val PREVIOUS_RESTART_MS = 3000.0

        /** The short history the state shows (the room state's last 20). */
        const val HISTORY_SIZE = 20

        /** Starts kept for autoplay's weights (a ramp of 50 % of a 10 000-song pool). */
        const val MAX_RECENT = 5000

        /** The local play history's length. */
        const val MAX_LOCAL_PLAYS = 500

        const val KEY_STATE = "alone.state"
        const val KEY_RECENT = "alone.recent"
        const val KEY_PLAYS = "alone.plays"
        const val KEY_AUTOPLAY = "alone.autoplay"
    }
}
