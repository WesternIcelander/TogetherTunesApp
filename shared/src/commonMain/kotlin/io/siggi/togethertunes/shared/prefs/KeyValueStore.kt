package io.siggi.togethertunes.shared.prefs

/**
 * A small string store for per-device preferences (the web's `localStorage` / `sessionStorage`): the
 * mode remembered per room, the requests-only nudge, the window ids. The platforms back it with their
 * own storage (UserDefaults, DataStore, a file); [MemoryKeyValueStore] keeps it in memory.
 *
 * Callers treat a failing store like an empty one (reads and writes may throw; see [getOrNull] and
 * [setQuietly]).
 */
interface KeyValueStore {
    fun get(key: String): String?

    /** Stores [value] under [key]; null removes it. */
    fun set(key: String, value: String?)

    /**
     * Removes every key that starts with [prefix], except those that start with one of [except] (an account's part
     * of the prefs when it signs out, or every account no longer in the server list). Stores that can't list their
     * keys throw.
     */
    fun removeAll(prefix: String, except: Collection<String> = emptyList()) {
        throw UnsupportedOperationException("removeAll isn't supported by $this") // not-ui
    }
}

/** A [KeyValueStore] in memory (tests, and where nothing needs to survive a restart). */
class MemoryKeyValueStore(initial: Map<String, String> = emptyMap()) : KeyValueStore {
    private val values = initial.toMutableMap()

    override fun get(key: String): String? = values[key]

    override fun set(key: String, value: String?) {
        if (value == null) values.remove(key) else values[key] = value
    }

    override fun removeAll(prefix: String, except: Collection<String>) {
        values.keys.removeAll { k -> k.startsWith(prefix) && except.none { k.startsWith(it) } }
    }

    /** The keys stored (for tests). */
    val keys: Set<String> get() = values.keys.toSet()

    override fun toString(): String = "MemoryKeyValueStore(${values.keys})"
}

/** [KeyValueStore.get], with a store that fails read as empty (the web's blocked storage). */
fun KeyValueStore.getOrNull(key: String): String? = try {
    get(key)
} catch (e: Exception) {
    null
}

/** [KeyValueStore.set], ignoring a store that fails (the value is then kept only in memory, if at all). */
fun KeyValueStore.setQuietly(key: String, value: String?) {
    try {
        set(key, value)
    } catch (e: Exception) {
        // storage blocked: harmless
    }
}
