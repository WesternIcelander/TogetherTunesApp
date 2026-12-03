package io.siggi.togethertunes.shared.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What [DesktopTokenStore.open] chose. */
class OpenedTokenStore(
    val store: TokenStore,
    /**
     * Why the system's credential store isn't used (only for logs and support: no token in it), or `null`
     * when it is. The app shows its own notice whenever [TokenStore.kind] is [TokenStorageKind.ENCRYPTED_FILE].
     */
    val systemStoreProblem: String?,
)

/**
 * The desktop app's token store: the OS credential store through JNA (macOS Keychain, Windows Credential
 * Manager, libsecret on Linux and other systems), or an encrypted file in [dataDir] when that store can't be
 * used (no Secret Service running, a library missing). The fallback is reported to the user by the app
 * ([TokenStorageKind.ENCRYPTED_FILE]).
 */
object DesktopTokenStore {
    /** The fallback's files in the data folder. */
    const val FILE_NAME = EncryptedFileTokenStore.FILE_NAME
    const val KEY_FILE_NAME = "tokens.key"

    /**
     * Opens the store (call once; off the UI thread is not required: it switches itself, and the app doesn't wait for
     * it: [DeferredTokenStore]). When the system store works and the fallback file holds tokens from an earlier run,
     * they move into the system store and the fallback files are deleted.
     *
     * The system store must first answer a lookup within [answerTimeoutMs]: a Secret Service that D-Bus can start but
     * that never answers made libsecret wait its 25 s D-Bus timeout (seen on Ubuntu 26.04). That lookup (of an entry
     * that doesn't exist) never asks the user anything; the probe after it may (unlocking the keyring), so it gets the
     * longer [probeTimeoutMs]. Either running out falls back to the encrypted file.
     */
    @Throws(CancellationException::class)
    suspend fun open(dataDir: String): OpenedTokenStore = open(dataDir, ANSWER_TIMEOUT_MS)

    /** [open] with the timeouts and the system store given (tests). */
    internal suspend fun open(
        dataDir: String,
        answerTimeoutMs: Long,
        probeTimeoutMs: Long = PROBE_TIMEOUT_MS,
        system: () -> SystemTokenStore = { systemStore() },
    ): OpenedTokenStore = withContext(Dispatchers.IO) {
        val problem: String
        try {
            val store = within(answerTimeoutMs, "answer") { system().also { it.ping() } }
            within(probeTimeoutMs, "keep a test entry") { store.probe() }
            moveFallbackInto(store, File(dataDir))
            return@withContext OpenedTokenStore(CachingTokenStore(store), null)
        } catch (e: TokenStoreException) {
            problem = e.message ?: e.javaClass.simpleName
        } catch (e: LinkageError) {
            problem = "Credential store library unavailable (${e.javaClass.simpleName})"
        }
        OpenedTokenStore(CachingTokenStore(fallback(File(dataDir))), problem)
    }

    /**
     * Runs the blocking [block] on a thread of its own and waits for it at most [timeoutMs] (a native call can't be
     * interrupted: one that never returns is left behind on its daemon thread).
     */
    private fun <T> within(timeoutMs: Long, what: String, block: () -> T): T {
        val future = CompletableFuture<T>()
        Thread({
            try {
                future.complete(block())
            } catch (e: Throwable) {
                future.completeExceptionally(e)
            }
        }, "tt-token-store").apply { isDaemon = true }.start()
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw TokenStoreException("The credential store didn't $what within ${timeoutMs / 1000.0} s")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** How long the system store has to answer its first lookup. */
    const val ANSWER_TIMEOUT_MS = 3_000L

    /** How long the probe may take (it may wait for the user to unlock the keyring). */
    const val PROBE_TIMEOUT_MS = 120_000L

    /** The OS store for this system (not probed). */
    internal fun systemStore(service: String = SERVICE): SystemTokenStore {
        val os = System.getProperty("os.name").orEmpty().lowercase(Locale.ROOT)
        return when {
            os.startsWith("mac") || os.startsWith("darwin") -> MacKeychainTokenStore(service)
            os.startsWith("windows") -> WindowsCredentialTokenStore(service)
            else -> LibsecretTokenStore(service)
        }
    }

    internal fun fallback(dataDir: File): EncryptedFileTokenStore = EncryptedFileTokenStore(
        File(dataDir, FILE_NAME).absolutePath,
        FileKeyCipher(File(dataDir, KEY_FILE_NAME)),
        TokenStorageKind.ENCRYPTED_FILE,
    )

    /**
     * Puts every token of the fallback file into [system], overwriting what it holds for that account, then deletes the
     * fallback's files. The file's tokens are the newer ones: they were only written there because the system store
     * couldn't be used at the time (so a sign-in since then, or a renewed token, never reached it).
     */
    internal suspend fun moveFallbackInto(system: TokenStore, dataDir: File) {
        val file = File(dataDir, FILE_NAME)
        if (!file.exists()) return
        val fallback = fallback(dataDir)
        for ((serverId, userId, token) in fallback.entries()) {
            system.put(serverId, userId, token)
        }
        file.delete()
        File(dataDir, KEY_FILE_NAME).delete()
    }

    /** The service / schema name the entries are filed under in the OS store. */
    internal const val SERVICE = "io.siggi.togethertunes.token"
}

/**
 * A token store in the OS credential store. Its calls block (JNA), so the suspend functions move to
 * [Dispatchers.IO]. Entries are named `<service>/<serverId>` with the user id as the account.
 */
internal abstract class SystemTokenStore : TokenStore {
    override val kind: TokenStorageKind get() = TokenStorageKind.SYSTEM

    protected abstract fun read(serverId: String, userId: String): String?
    protected abstract fun write(serverId: String, userId: String, token: String)
    protected abstract fun remove(serverId: String, userId: String)
    protected abstract fun removeServer(serverId: String)

    /**
     * Fails with [TokenStoreException] (or a [LinkageError]) when the store can't be used. It writes, reads and
     * deletes an entry: a Secret Service can answer lookups but have no collection to store into.
     */
    /**
     * Looks up an entry that doesn't exist: the store answers (or fails) without asking the user anything (unlocking a
     * keyring is only asked for when an entry would be read or written).
     */
    open fun ping() {
        read(PROBE_SERVER, PING_USER)
    }

    open fun probe() {
        write(PROBE_SERVER, PROBE_USER, PROBE_VALUE)
        try {
            if (read(PROBE_SERVER, PROBE_USER) != PROBE_VALUE) throw TokenStoreException("The credential store didn't keep a test entry")
        } finally {
            remove(PROBE_SERVER, PROBE_USER)
        }
    }

    override suspend fun get(serverId: String, userId: String): String? {
        checkTokenArguments(serverId, userId)
        return io { read(serverId, userId) }
    }

    override suspend fun put(serverId: String, userId: String, token: String) {
        checkTokenArguments(serverId, userId, token)
        io { write(serverId, userId, token) }
    }

    override suspend fun delete(serverId: String, userId: String) {
        checkTokenArguments(serverId, userId)
        io { remove(serverId, userId) }
    }

    override suspend fun deleteServer(serverId: String) {
        checkTokenArguments(serverId, "-")
        io { removeServer(serverId) }
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: LinkageError) {
            throw TokenStoreException("Credential store library unavailable (${e.javaClass.simpleName})", e)
        }
    }

    private companion object {
        const val PROBE_SERVER = "probe"
        const val PROBE_USER = "probe"
        const val PROBE_VALUE = "probe"
        const val PING_USER = "ping"
    }
}
