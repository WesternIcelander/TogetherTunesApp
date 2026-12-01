package io.siggi.togethertunes.shared.library

import io.siggi.togethertunes.shared.api.model.PlaylistWithEntries
import io.siggi.togethertunes.shared.upload.platformSha256
import kotlinx.serialization.Serializable

// Playlist edits shown at once, checked against the order hash (the web's `playlistedit.ts`; server
// docs/api.md#playlist-order-hash). A playlist view (and Liked Songs) applies an add, a move or a remove to its rows
// straight away, then sends it with the hash its list should have afterwards (`expectHash`); the server answers
// whether its order matches (`match`), or sends its whole list. Changes go out one after another: each is checked
// against the list the server is known to have (`confirmed`) plus that change, so a later change can name an entry
// an earlier add made (its id comes back in the add's answer). Rows are keyed by `key`: the entry id once known, a
// local key for an add not yet answered. UI-free; the library list view model uses it.

private const val HEX = "0123456789abcdef"

/**
 * A playlist's order hash: SHA-256, lower-case hex, over its entries' item ids in playlist order joined with "\n"
 * (UTF-8; an empty playlist hashes ""). The server's `Playlists.orderHash` and the web's `orderHash` compute the same.
 */
fun orderHash(itemIds: List<String>): String {
    val digest = platformSha256(itemIds.joinToString("\n").encodeToByteArray())
    val out = StringBuilder(digest.size * 2)
    for (b in digest) {
        val v = b.toInt() and 0xff
        out.append(HEX[v shr 4]).append(HEX[v and 0x0f])
    }
    return out.toString()
}

/**
 * One row of the list: its [key], its [entryId] (once the server has it) and its [itemId], plus what the page shows
 * ([value]). Mutable like the web's rows: an add's answer fills in [entryId], the server's list keeps known [key]s.
 * Compared by identity.
 */
class EditEntry<T>(var key: String, var entryId: String?, val itemId: String, val value: T) {
    override fun toString(): String = "EditEntry($key, $entryId, $itemId)"
}

/** A change to the list, by row keys. */
sealed class EditOp<T> {
    /** [entries] (new rows, local keys) go before [before] (null: at the end). */
    data class Add<T>(val entries: List<EditEntry<T>>, val before: String?) : EditOp<T>()

    /** The rows [keys] (in that order) go before [before] (null: to the end). */
    data class Move<T>(val keys: List<String>, val before: String?) : EditOp<T>()

    /** The row [key] goes. */
    data class Remove<T>(val key: String) : EditOp<T>()
}

/** What is sent for the change at the head of the queue: the op with entry ids, and the hash. */
sealed class EditRequest<T> {
    abstract val expectHash: String
    abstract val op: EditOp<T>

    /** `POST …/entries {itemIds, beforeEntryId?, expectHash}`. */
    data class Add<T>(val itemIds: List<String>, val beforeEntryId: String?, override val expectHash: String, override val op: EditOp<T>) :
        EditRequest<T>()

    /** `POST …/entries/move {entryIds, beforeEntryId, expectHash}`. */
    data class Move<T>(val entryIds: List<String>, val beforeEntryId: String?, override val expectHash: String, override val op: EditOp<T>) :
        EditRequest<T>()

    /** `DELETE …/entries/{entryId}?expectHash=` (Liked Songs: `DELETE /api/me/likes/{itemId}?expectHash=`). */
    data class Remove<T>(val entryId: String, val itemId: String, override val expectHash: String, override val op: EditOp<T>) :
        EditRequest<T>()
}

/** The server's answer to a change sent with `expectHash`. */
@Serializable
data class OrderHashAnswer(
    val hash: String = "",
    val match: Boolean = false,
    /** An add's new entries, in the order of its items (a like: the entry). */
    val entryIds: List<String>? = null,
    /** The whole playlist, when [match] is false. */
    val playlist: PlaylistWithEntries? = null,
)

/**
 * Moves [moved] before [before] (null: to the end), as the server does: before one of the moved ones means before
 * the first one after it that isn't moved.
 */
fun reorder(order: List<String>, moved: List<String>, before: String?): List<String> {
    val movedSet = moved.toSet()
    var anchor: String? = null
    if (before != null) {
        var seen = false
        for (k in order) {
            if (k == before) seen = true
            if (seen && k !in movedSet) {
                anchor = k
                break
            }
        }
    }
    val out = mutableListOf<String>()
    for (k in order) {
        if (k == anchor) out += moved
        if (k !in movedSet) out += k
    }
    if (anchor == null) out += moved
    return out
}

/**
 * [list] after [op], or null when the op no longer applies (a row it names is gone, or, in a list that holds each
 * item once ([unique]), an added item is already there).
 */
fun <T> applyOp(list: List<EditEntry<T>>, op: EditOp<T>, unique: Boolean = false): List<EditEntry<T>>? {
    val keys = list.map { it.key }
    fun has(k: String) = k in keys
    return when (op) {
        is EditOp.Add -> {
            if (op.before != null && !has(op.before)) return null
            if (unique && op.entries.any { n -> list.any { it.itemId == n.itemId } }) return null
            val at = if (op.before == null) list.size else keys.indexOf(op.before)
            list.subList(0, at) + op.entries + list.subList(at, list.size)
        }
        is EditOp.Move -> {
            if (op.keys.isEmpty() || !op.keys.all(::has) || (op.before != null && !has(op.before))) return null
            val byKey = list.associateBy { it.key }
            reorder(keys, op.keys, op.before).map { byKey.getValue(it) }
        }
        is EditOp.Remove -> if (has(op.key)) list.filter { it.key != op.key } else null
    }
}

/** The item ids of [list], in order (what the hash is over). */
fun itemOrder(list: List<EditEntry<*>>): List<String> = list.map { it.itemId }

/**
 * A playlist being edited: what the server is known to have ([confirmed]), the changes not yet answered ([pending],
 * the head one possibly sent), and what the page shows ([shown]: confirmed plus pending). [unique]: the list holds
 * each item at most once (Liked Songs).
 */
class PlaylistEdits<T>(entries: List<EditEntry<T>>, private val unique: Boolean = false) {
    private var confirmedList: List<EditEntry<T>> = entries.toList()
    private var shownList: List<EditEntry<T>> = entries.toList()
    private val queue = mutableListOf<EditOp<T>>()
    private var nextLocal = 0

    val shown: List<EditEntry<T>> get() = shownList

    val confirmed: List<EditEntry<T>> get() = confirmedList

    /** Changes not answered yet. */
    val pending: Int get() = queue.size

    /** A key for a row added here (no entry id yet). */
    fun localKey(): String = "local:" + ++nextLocal

    /**
     * Shows [op] and queues it. False (nothing changes) when it doesn't apply to the list shown, or changes nothing
     * (a move to where the rows already are).
     */
    fun apply(op: EditOp<T>): Boolean {
        val next = applyOp(shownList, op, unique) ?: return false
        if (op is EditOp.Move && next.indices.all { next[it] === shownList[it] }) return false
        shownList = next
        queue += op
        return true
    }

    /**
     * The request for the change at the head of the queue (null: none), against what the server is known to have. A
     * head change that no longer applies there is dropped (the next one is tried).
     */
    fun next(): EditRequest<T>? {
        while (true) {
            val op = queue.firstOrNull() ?: return null
            val after = applyOp(confirmedList, op, unique)
            fun id(k: String): String? = confirmedList.firstOrNull { it.key == k }?.entryId
            val beforeKey = when (op) {
                is EditOp.Add -> op.before
                is EditOp.Move -> op.before
                is EditOp.Remove -> null
            }
            val before = beforeKey?.let { id(it) }
            if (after == null || (beforeKey != null && before == null)) {
                dropHead()
                continue
            }
            val expectHash = orderHash(itemOrder(after))
            when (op) {
                is EditOp.Add -> return EditRequest.Add(op.entries.map { it.itemId }, before, expectHash, op)
                is EditOp.Move -> {
                    val entryIds = op.keys.map { id(it) }
                    if (entryIds.any { it == null }) {
                        dropHead()
                        continue
                    }
                    return EditRequest.Move(entryIds.map { it!! }, before, expectHash, op)
                }
                is EditOp.Remove -> {
                    val entry = confirmedList.firstOrNull { it.key == op.key }
                    val entryId = entry?.entryId
                    if (entryId == null) {
                        dropHead()
                        continue
                    }
                    return EditRequest.Remove(entryId, entry.itemId, expectHash, op)
                }
            }
        }
    }

    /**
     * The server matched the head change: it is part of [confirmed] now (an add's rows get their entry ids,
     * [entryIds] in the order of its items).
     */
    fun matched(entryIds: List<String>? = null) {
        val op = queue.removeFirstOrNull() ?: return
        if (op is EditOp.Add && entryIds != null) {
            op.entries.forEachIndexed { i, e -> entryIds.getOrNull(i)?.let { e.entryId = it } }
        }
        confirmedList = applyOp(confirmedList, op, unique) ?: confirmedList
    }

    /**
     * The server's list differs (`match: false`, its whole list in [entries]): it becomes [confirmed], and the
     * changes still queued are shown on top of it where they still apply (the others are dropped). The head change
     * was applied by the server and is gone from the queue.
     */
    fun replaced(entries: List<EditEntry<T>>) {
        queue.removeFirstOrNull()
        // Rows already known keep their keys (a later change may name one by its local key).
        val keys = HashMap<String, String>()
        for (e in confirmedList + shownList) e.entryId?.let { keys[it] = e.key }
        for (e in entries) e.entryId?.let { id -> keys[id]?.let { e.key = it } }
        confirmedList = entries.toList()
        replay()
    }

    /** The change was refused: everything queued is dropped (the page loads the list again). */
    fun failed() {
        queue.clear()
        shownList = confirmedList.toList()
    }

    private fun dropHead() {
        queue.removeAt(0)
        replay()
    }

    /** [shown] again from [confirmed] and the queue, dropping queued changes that no longer apply. */
    private fun replay() {
        var list = confirmedList.toList()
        var i = 0
        while (i < queue.size) {
            val next = applyOp(list, queue[i], unique)
            if (next == null) {
                queue.removeAt(i)
            } else {
                list = next
                i++
            }
        }
        shownList = list
    }
}
