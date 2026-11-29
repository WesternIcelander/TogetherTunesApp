package io.siggi.togethertunes.shared.prefs

import io.siggi.togethertunes.shared.servers.readTextFile
import io.siggi.togethertunes.shared.servers.writeTextFileAtomically

/**
 * A [KeyValueStore] in files: one file per key in [dir] (the app's own data folder for one server and
 * account, so signing out can delete it with the account's data), written atomically, so a crash never
 * leaves half a value. Reads and writes are synchronous file I/O on the caller's thread; the values are
 * small (the local alone state, the plays waiting to be reported). A failing file system throws, which
 * callers treat as an empty store ([getOrNull], [setQuietly]).
 */
class FileKeyValueStore(private val dir: String) : KeyValueStore {
    override fun get(key: String): String? {
        val text = readTextFile(path(key)) ?: return null
        return if (text.startsWith(PRESENT)) text.substring(PRESENT.length) else null
    }

    override fun set(key: String, value: String?) {
        // A removed key keeps an empty marker file (there's no portable delete here yet).
        writeTextFileAtomically(path(key), if (value == null) ABSENT else PRESENT + value)
    }

    private fun path(key: String): String {
        val safe = key.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') c else '_' }.joinToString("")
        return dir.trimEnd('/') + "/" + safe + ".kv"
    }

    override fun toString(): String = "FileKeyValueStore($dir)"

    private companion object {
        const val PRESENT = "="
        const val ABSENT = "-"
    }
}
