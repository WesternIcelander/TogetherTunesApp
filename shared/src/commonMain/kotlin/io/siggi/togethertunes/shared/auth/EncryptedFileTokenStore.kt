package io.siggi.togethertunes.shared.auth

import io.siggi.togethertunes.shared.api.model.ApiJson
import io.siggi.togethertunes.shared.servers.ServerListStorageException
import io.siggi.togethertunes.shared.servers.readTextFile
import io.siggi.togethertunes.shared.servers.writeTextFileAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64

/**
 * Encrypts and decrypts one token. [associatedData] names the entry (server and user), so a ciphertext
 * moved to another entry doesn't decrypt. [decrypt] returns `null` when the ciphertext doesn't decrypt
 * (wrong key, tampered, key lost); it throws [TokenStoreException] when the cipher itself can't work.
 */
internal interface TokenCipher {
    fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray
    fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray?
}

/**
 * Tokens in one JSON file at [path], each encrypted by [cipher]: the Android Keystore-backed store (key in the
 * Keystore) and the desktop fallback (key in a file next to it). An entry that no longer decrypts (e.g. the
 * Keystore key is gone) counts as no token and is dropped on the next write.
 */
internal class EncryptedFileTokenStore(
    private val path: String,
    private val cipher: TokenCipher,
    override val kind: TokenStorageKind,
) : TokenStore {
    private val mutex = Mutex()
    private var loaded: MutableMap<String, MutableMap<String, String>>? = null

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun get(serverId: String, userId: String): String? {
        checkTokenArguments(serverId, userId)
        return io {
            val sealed = tokens()[serverId]?.get(userId) ?: return@io null
            val bytes = try {
                Base64.decode(sealed)
            } catch (_: IllegalArgumentException) {
                return@io null
            }
            cipher.decrypt(bytes, associatedData(serverId, userId))?.decodeToString()
        }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun put(serverId: String, userId: String, token: String) {
        checkTokenArguments(serverId, userId, token)
        io {
            val sealed = Base64.encode(cipher.encrypt(token.encodeToByteArray(), associatedData(serverId, userId)))
            change { it.getOrPut(serverId) { mutableMapOf() }[userId] = sealed }
        }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun delete(serverId: String, userId: String) {
        checkTokenArguments(serverId, userId)
        io {
            if (tokens()[serverId]?.containsKey(userId) == true) {
                change { tokens ->
                    tokens[serverId]?.remove(userId)
                    if (tokens[serverId]?.isEmpty() == true) tokens.remove(serverId)
                }
            }
        }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun deleteServer(serverId: String) {
        checkTokenArguments(serverId, "-")
        io { if (tokens().containsKey(serverId)) change { it.remove(serverId) } }
    }

    /** Every entry that still decrypts (moving the tokens into the system store). */
    @Throws(TokenStoreException::class, CancellationException::class)
    suspend fun entries(): List<Triple<String, String, String>> = io {
        tokens().flatMap { (serverId, users) -> users.keys.map { serverId to it } }
    }.mapNotNull { (serverId, userId) -> get(serverId, userId)?.let { Triple(serverId, userId, it) } }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private fun tokens(): MutableMap<String, MutableMap<String, String>> {
        loaded?.let { return it }
        val text = try {
            readTextFile(path)
        } catch (e: ServerListStorageException) {
            throw TokenStoreException("Could not read the token file", e)
        }
        val stored = if (text == null) {
            StoredTokens()
        } else {
            try {
                ApiJson.decodeFromString(StoredTokens.serializer(), text)
            } catch (_: SerializationException) {
                StoredTokens()
            } catch (_: IllegalArgumentException) {
                StoredTokens()
            }
        }
        return stored.tokens.mapValuesTo(mutableMapOf()) { it.value.toMutableMap() }.also { loaded = it }
    }

    /** Applies [transform] to a copy, writes it, and only then keeps it. */
    private fun change(transform: (MutableMap<String, MutableMap<String, String>>) -> Unit) {
        val copy = tokens().mapValuesTo(mutableMapOf()) { it.value.toMutableMap() }
        transform(copy)
        try {
            writeTextFileAtomically(path, ApiJson.encodeToString(StoredTokens.serializer(), StoredTokens(tokens = copy)))
        } catch (e: ServerListStorageException) {
            throw TokenStoreException("Could not write the token file", e)
        }
        loaded = copy
    }

    @Serializable
    private data class StoredTokens(
        val version: Int = 1,
        /** serverId → userId → base64 of the cipher's output. */
        val tokens: Map<String, Map<String, String>> = emptyMap(),
    )

    companion object {
        /** The file name the stores use in their folder. */
        const val FILE_NAME = "tokens.json"

        fun associatedData(serverId: String, userId: String): ByteArray = "togethertunes-token\n$serverId\n$userId".encodeToByteArray()
    }
}
