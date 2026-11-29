package io.siggi.togethertunes.shared.auth

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The real login keychain on macOS, under a test service name. (On the iOS simulator a test binary that isn't an app
 * has no keychain, errSecNotAvailable; the Xcode test target `TogetherTunesTests-iOS` covers iOS, hosted in the app.)
 */
class KeychainTokenStoreTest {
    @Test
    fun contract() = runTest {
        val store = KeychainTokenStore("io.siggi.togethertunes.test-token")
        assertEquals(TokenStorageKind.SYSTEM, store.kind)
        checkTokenStoreContract(store)
        checkTokenStoreContract(CachingTokenStore(store))
    }
}
