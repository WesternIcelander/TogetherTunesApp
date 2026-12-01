package io.siggi.togethertunes.shared.offline

import app.cash.sqldelight.db.SqlDriver
import io.siggi.togethertunes.shared.upload.platformSha256

/**
 * Opens the platform's SQLite file at an absolute path with the offline schema
 * ([io.siggi.togethertunes.shared.offline.db.OfflineDb.Schema]), creating it or running its migrations as needed.
 * The apps pass their platform's: `JdbcOfflineDriverFactory` (desktop), `AndroidOfflineDriverFactory` (Android),
 * `NativeOfflineDriverFactory` (Apple).
 */
fun interface OfflineDriverFactory {
    fun open(path: String): SqlDriver
}

/**
 * The offline databases (PLAN.md A10), **one per server and account**, as files in [dir] (the app's own data folder,
 * not backed up: Android's `noBackupFilesDir`, Application Support on Apple, the user's data folder on desktop).
 * A file's name comes from the server id and the user id, so another account on the same server starts empty.
 */
class OfflineDatabases(private val dir: String, private val drivers: OfflineDriverFactory) {
    /** The database file of [userId] on [serverId]. */
    fun path(serverId: String, userId: String): String = dir.trimEnd('/', '\\') + "/" + fileName(serverId, userId)

    /** Opens (or makes) the database of [userId] on [serverId]. Blocking: call it off the main thread. */
    fun open(serverId: String, userId: String): OfflineStore {
        createDirectories(dir)
        return OfflineStore(drivers.open(path(serverId, userId)))
    }

    /**
     * Deletes the database of [userId] on [serverId] with SQLite's side files (signing out, removing the server).
     * Its [OfflineStore] must be closed first.
     */
    fun delete(serverId: String, userId: String) {
        val path = path(serverId, userId)
        for (suffix in SIDE_FILES) deleteFile(path + suffix)
    }

    companion object {
        private val SIDE_FILES = listOf("", "-journal", "-wal", "-shm")

        /** `offline-<accountKey>.db`: safe on every file system. */
        fun fileName(serverId: String, userId: String): String = "offline-" + accountKey(serverId, userId) + ".db"

        /**
         * The account's name in file names (its database, its media folders): the first 16 bytes of
         * SHA-256(serverId \n userId) in hex.
         */
        fun accountKey(serverId: String, userId: String): String {
            val hash = platformSha256((serverId + "\n" + userId).encodeToByteArray())
            val hex = StringBuilder()
            for (i in 0 until 16) {
                val b = hash[i].toInt() and 0xff
                hex.append(HEX[b shr 4]).append(HEX[b and 0xf])
            }
            return hex.toString()
        }

        private const val HEX = "0123456789abcdef"
    }
}

/** Makes the folder [path] and its parents when missing. */
internal expect fun createDirectories(path: String)

/** Deletes the file at [path] when there is one. */
internal expect fun deleteFile(path: String)
