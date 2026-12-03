package io.siggi.togethertunes.shared.auth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi

/**
 * A token store that is still being opened ([DesktopTokenStore.open], which may wait seconds for the system's
 * credential store): the desktop app's window shows at once (signing in shows as loading), and every call waits
 * for the store [opening] gives.
 */
class DeferredTokenStore(val opening: Deferred<OpenedTokenStore>) : TokenStore {
    /** [TokenStorageKind.SYSTEM] until the store is open (no notice before it's known), then the opened store's. */
    @OptIn(ExperimentalCoroutinesApi::class)
    override val kind: TokenStorageKind
        get() = if (opening.isCompleted && !opening.isCancelled) {
            runCatching { opening.getCompleted().store.kind }.getOrDefault(TokenStorageKind.SYSTEM)
        } else {
            TokenStorageKind.SYSTEM
        }

    private suspend fun store(): TokenStore = opening.await().store

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun get(serverId: String, userId: String): String? = store().get(serverId, userId)

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun put(serverId: String, userId: String, token: String) = store().put(serverId, userId, token)

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun delete(serverId: String, userId: String) = store().delete(serverId, userId)

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun deleteServer(serverId: String) = store().deleteServer(serverId)
}
