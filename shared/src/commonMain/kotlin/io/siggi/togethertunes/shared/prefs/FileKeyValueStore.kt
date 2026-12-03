package io.siggi.togethertunes.shared.prefs

import io.siggi.togethertunes.shared.offline.MediaFileSystem
import io.siggi.togethertunes.shared.offline.platformMediaFileSystem
import io.siggi.togethertunes.shared.servers.readTextFile
import io.siggi.togethertunes.shared.servers.writeTextFileAtomically

/**
 * A [KeyValueStore] in files: one file per key in [dir] (the app's prefs folder; an account's keys start with
 * `account.<server>.<user>.`, so signing out can delete them with [removeAll]), written atomically, so a crash never
 * leaves half a value. Reads and writes are synchronous file I/O on the caller's thread; the values are small (the
 * local alone state, the plays waiting to be reported). A failing file system throws, which callers treat as an
 * empty store ([getOrNull], [setQuietly]). Keys are stored with every character other than letters, digits, `.`,
 * `-` and `_` replaced by `_`.
 */
class FileKeyValueStore(private val dir: String) : KeyValueStore {
    private val files: MediaFileSystem by lazy { platformMediaFileSystem() }

    override fun get(key: String): String? {
        val text = readTextFile(path(key)) ?: return null
        return if (text.startsWith(PRESENT)) text.substring(PRESENT.length) else null
    }

    override fun set(key: String, value: String?) {
        if (value == null) {
            files.delete(path(key))
        } else {
            writeTextFileAtomically(path(key), PRESENT + value)
        }
    }

    override fun removeAll(prefix: String, except: Collection<String>) {
        val start = safe(prefix)
        val kept = except.map(::safe)
        val folder = dir.trimEnd('/')
        for (name in files.list(folder)) {
            // The key files, and the temporary files of a write that never finished.
            if (!name.startsWith(start) || kept.any { name.startsWith(it) }) continue
            files.delete("$folder/$name")
        }
    }

    private fun path(key: String): String = dir.trimEnd('/') + "/" + safe(key) + SUFFIX

    private fun safe(key: String): String =
        key.map { c -> if (c.isLetterOrDigit() || c == '.' || c == '-' || c == '_') c else '_' }.joinToString("")

    override fun toString(): String = "FileKeyValueStore($dir)"

    private companion object {
        const val PRESENT = "="
        const val SUFFIX = ".kv"
    }
}
