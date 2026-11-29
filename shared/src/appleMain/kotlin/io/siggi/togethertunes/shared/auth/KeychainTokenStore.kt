package io.siggi.togethertunes.shared.auth

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrLabel
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData
import kotlin.experimental.ExperimentalNativeApi

/**
 * The Keychain on iOS, iPadOS and macOS: generic passwords with the service `<service>/<serverId>` and the user
 * id as the account.
 *
 * - **iOS:** the app's data protection keychain, readable after the first unlock (background playback and
 *   reconnects run while the device is locked) and never migrated to another device
 *   (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`).
 * - **macOS:** the user's login keychain. The data protection keychain needs a provisioning profile
 *   (`keychain-access-groups`), which the ad-hoc signed builds don't have yet; switch when the app is signed
 *   for release (A11).
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainTokenStore internal constructor(private val service: String) : TokenStore {
    constructor() : this(SERVICE)

    override val kind: TokenStorageKind get() = TokenStorageKind.SYSTEM

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun get(serverId: String, userId: String): String? {
        checkTokenArguments(serverId, userId)
        return withContext(Dispatchers.IO) { read(serverId, userId) }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun put(serverId: String, userId: String, token: String) {
        checkTokenArguments(serverId, userId, token)
        withContext(Dispatchers.IO) { write(serverId, userId, token) }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun delete(serverId: String, userId: String) {
        checkTokenArguments(serverId, userId)
        withContext(Dispatchers.IO) { deleteAll(serverId, userId) }
    }

    @Throws(TokenStoreException::class, CancellationException::class)
    override suspend fun deleteServer(serverId: String) {
        checkTokenArguments(serverId, "-")
        withContext(Dispatchers.IO) { deleteAll(serverId, null) }
    }

    private fun read(serverId: String, userId: String): String? = cf {
        val query = dict(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to string("$service/$serverId"),
            kSecAttrAccount to string(userId),
            kSecReturnData to kCFBooleanTrue,
            kSecMatchLimit to kSecMatchLimitOne,
        )
        memScoped {
            val result = alloc<CFTypeRefVar>()
            when (val status = SecItemCopyMatching(query, result.ptr)) {
                errSecSuccess -> {
                    val data: CFDataRef = result.value?.reinterpret() ?: return@memScoped null
                    try {
                        val length = CFDataGetLength(data).toInt()
                        if (length == 0) "" else CFDataGetBytePtr(data)!!.reinterpret<kotlinx.cinterop.ByteVar>().readBytes(length).decodeToString()
                    } finally {
                        CFRelease(data)
                    }
                }
                errSecItemNotFound -> null
                else -> throw failure("read", status)
            }
        }
    }

    private fun write(serverId: String, userId: String, token: String) = cf {
        val match = arrayOf<Pair<CFStringRef?, CFTypeRef?>>(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to string("$service/$serverId"),
            kSecAttrAccount to string(userId),
        )
        val data = data(token.encodeToByteArray())
        val status = SecItemUpdate(dict(*match), dict(kSecValueData to data))
        if (status == errSecItemNotFound) {
            val attributes = buildList {
                addAll(match)
                add(kSecAttrLabel to string(LABEL))
                add(kSecValueData to data)
                if (isIos) add(kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            }
            val added = SecItemAdd(dict(*attributes.toTypedArray()), null)
            if (added != errSecSuccess) throw failure("store", added)
        } else if (status != errSecSuccess) {
            throw failure("store", status)
        }
    }

    /** The macOS file-based keychain may delete one match per `SecItemDelete`, so repeat until none is left. */
    private fun deleteAll(serverId: String, userId: String?) = cf {
        val query = dict(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to string("$service/$serverId"),
            *(if (userId != null) arrayOf<Pair<CFStringRef?, CFTypeRef?>>(kSecAttrAccount to string(userId)) else emptyArray()),
        )
        for (attempt in 0 until MAX_DELETES) {
            val status = SecItemDelete(query)
            if (status == errSecItemNotFound) break
            if (status != errSecSuccess) throw failure("delete", status)
        }
    }

    private fun failure(action: String, status: Int) = TokenStoreException("Keychain could not $action the token (OSStatus $status)")

    /** Creates CoreFoundation objects and releases them when [block] ends. */
    private class CfScope {
        private val owned = ArrayList<CFTypeRef>()

        fun string(value: String): CFStringRef = own(CFStringCreateWithCString(null, value, kCFStringEncodingUTF8))

        fun data(value: ByteArray): CFDataRef = own(
            value.asUByteArray().usePinned { CFDataCreate(null, if (value.isEmpty()) null else it.addressOf(0), value.size.convert()) },
        )

        fun dict(vararg entries: Pair<CFStringRef?, CFTypeRef?>): CFMutableDictionaryRef {
            val dict = own(CFDictionaryCreateMutable(null, entries.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr))
            for ((key, value) in entries) CFDictionaryAddValue(dict, key, value)
            return dict
        }

        private fun <T : CPointer<*>> own(pointer: T?): T {
            pointer ?: throw TokenStoreException("CoreFoundation could not allocate an object")
            owned += pointer
            return pointer
        }

        fun release() = owned.asReversed().forEach { CFRelease(it) }
    }

    private inline fun <T> cf(block: CfScope.() -> T): T {
        val scope = CfScope()
        try {
            return scope.block()
        } finally {
            scope.release()
        }
    }

    private companion object {
        const val SERVICE = "io.siggi.togethertunes.token"
        const val LABEL = "TogetherTunes"
        const val MAX_DELETES = 1000

        @OptIn(ExperimentalNativeApi::class)
        val isIos: Boolean = Platform.osFamily == OsFamily.IOS
    }
}
