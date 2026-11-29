package io.siggi.togethertunes.shared.servers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * Keeps the server list in a file at [path] (UTF-8 JSON), in the app's own data folder (the apps pass
 * it: Android's `filesDir`, Application Support on Apple, the user's data folder on desktop). Writes
 * replace the file atomically, so a crash never leaves half a list. The parent folder is created on
 * the first write.
 */
class FileServerListStorage(private val path: String) : ServerListStorage {
    @Throws(ServerListStorageException::class, CancellationException::class)
    override suspend fun read(): String? = withContext(Dispatchers.IO) { readTextFile(path) }

    @Throws(ServerListStorageException::class, CancellationException::class)
    override suspend fun write(text: String) = withContext(Dispatchers.IO) { writeTextFileAtomically(path, text) }
}

/** The text of the file at [path], or `null` when there is none. Throws [ServerListStorageException]. */
internal expect fun readTextFile(path: String): String?

/** Writes [text] to [path] through a temporary file and a rename, creating the parent folder. Throws [ServerListStorageException]. */
internal expect fun writeTextFileAtomically(path: String, text: String)
