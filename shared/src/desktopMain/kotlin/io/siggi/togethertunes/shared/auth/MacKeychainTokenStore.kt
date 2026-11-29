package io.siggi.togethertunes.shared.auth

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference

/**
 * The macOS Keychain through Security.framework's `SecItem` calls (JNA): generic passwords with the service
 * `<service>/<serverId>` and the user id as the account, in the user's login keychain.
 */
internal class MacKeychainTokenStore(private val service: String) : SystemTokenStore() {
    override fun read(serverId: String, userId: String): String? = Cf.scope {
        val query = dict(
            Sec.kSecClass to Sec.kSecClassGenericPassword,
            Sec.kSecAttrService to string("$service/$serverId"),
            Sec.kSecAttrAccount to string(userId),
            Sec.kSecReturnData to Cf.kCFBooleanTrue,
            Sec.kSecMatchLimit to Sec.kSecMatchLimitOne,
        )
        val result = PointerByReference()
        when (val status = Sec.lib.SecItemCopyMatching(query, result)) {
            ERR_SEC_SUCCESS -> {
                val data = result.value ?: return@scope null
                try {
                    val length = Cf.lib.CFDataGetLength(data)
                    Cf.lib.CFDataGetBytePtr(data).getByteArray(0, length.toInt()).decodeToString()
                } finally {
                    Cf.lib.CFRelease(data)
                }
            }
            ERR_SEC_ITEM_NOT_FOUND -> null
            else -> throw failure("read", status)
        }
    }

    override fun write(serverId: String, userId: String, token: String) = Cf.scope {
        val match = arrayOf(
            Sec.kSecClass to Sec.kSecClassGenericPassword,
            Sec.kSecAttrService to string("$service/$serverId"),
            Sec.kSecAttrAccount to string(userId),
        )
        val data = data(token.encodeToByteArray())
        val status = Sec.lib.SecItemUpdate(dict(*match), dict(Sec.kSecValueData to data))
        if (status == ERR_SEC_ITEM_NOT_FOUND) {
            val add = Sec.lib.SecItemAdd(dict(*match, Sec.kSecAttrLabel to string(LABEL), Sec.kSecValueData to data), null)
            if (add != ERR_SEC_SUCCESS) throw failure("store", add)
        } else if (status != ERR_SEC_SUCCESS) {
            throw failure("store", status)
        }
    }

    override fun remove(serverId: String, userId: String) = deleteAll(
        Sec.kSecAttrService to "$service/$serverId",
        Sec.kSecAttrAccount to userId,
    )

    override fun removeServer(serverId: String) = deleteAll(Sec.kSecAttrService to "$service/$serverId")

    /** `SecItemDelete` on the file-based keychain may delete one match per call, so repeat until none is left. */
    private fun deleteAll(vararg attributes: Pair<Pointer, String>) = Cf.scope {
        val query = dict(Sec.kSecClass to Sec.kSecClassGenericPassword, *attributes.map { it.first to string(it.second) }.toTypedArray())
        repeat(MAX_DELETES) {
            when (val status = Sec.lib.SecItemDelete(query)) {
                ERR_SEC_SUCCESS -> Unit
                ERR_SEC_ITEM_NOT_FOUND -> return@scope
                else -> throw failure("delete", status)
            }
        }
    }

    private fun failure(action: String, status: Int) = TokenStoreException("Keychain could not $action the token (OSStatus $status)")

    private companion object {
        const val ERR_SEC_SUCCESS = 0
        const val ERR_SEC_ITEM_NOT_FOUND = -25300
        const val MAX_DELETES = 1000
        const val LABEL = "TogetherTunes"
    }
}

/** The CoreFoundation calls the keychain needs, and a scope that releases the objects it created. */
internal object Cf {
    @Suppress("FunctionName")
    interface Lib : Library {
        fun CFStringCreateWithBytes(alloc: Pointer?, bytes: ByteArray, numBytes: Long, encoding: Int, isExternalRepresentation: Boolean): Pointer?
        fun CFDataCreate(alloc: Pointer?, bytes: ByteArray, length: Long): Pointer?
        fun CFDataGetLength(data: Pointer): Long
        fun CFDataGetBytePtr(data: Pointer): Pointer
        fun CFDictionaryCreate(alloc: Pointer?, keys: Array<Pointer>, values: Array<Pointer>, numValues: Long, keyCallBacks: Pointer, valueCallBacks: Pointer): Pointer?
        fun CFRelease(cf: Pointer)
    }

    val lib: Lib by lazy { Native.load("CoreFoundation", Lib::class.java) }
    private val native: NativeLibrary by lazy { NativeLibrary.getInstance("CoreFoundation") }
    val kCFBooleanTrue: Pointer by lazy { native.getGlobalVariableAddress("kCFBooleanTrue").getPointer(0) }
    private val keyCallBacks: Pointer by lazy { native.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks") }
    private val valueCallBacks: Pointer by lazy { native.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks") }
    private const val UTF8 = 0x08000100

    class Scope {
        private val owned = ArrayList<Pointer>()

        fun string(value: String): Pointer {
            val bytes = value.encodeToByteArray()
            return own(lib.CFStringCreateWithBytes(null, bytes, bytes.size.toLong(), UTF8, false))
        }

        fun data(value: ByteArray): Pointer = own(lib.CFDataCreate(null, value, value.size.toLong()))

        fun dict(vararg entries: Pair<Pointer, Pointer>): Pointer = own(
            lib.CFDictionaryCreate(
                null,
                entries.map { it.first }.toTypedArray(),
                entries.map { it.second }.toTypedArray(),
                entries.size.toLong(),
                keyCallBacks,
                valueCallBacks,
            ),
        )

        private fun own(pointer: Pointer?): Pointer {
            pointer ?: throw TokenStoreException("CoreFoundation could not allocate an object")
            owned += pointer
            return pointer
        }

        fun release() = owned.asReversed().forEach(lib::CFRelease)
    }

    inline fun <T> scope(block: Scope.() -> T): T {
        val scope = Scope()
        try {
            return scope.block()
        } finally {
            scope.release()
        }
    }
}

/** Security.framework's `SecItem` calls and the constants they use. */
@Suppress("ObjectPropertyName")
internal object Sec {
    @Suppress("FunctionName")
    interface Lib : Library {
        fun SecItemAdd(attributes: Pointer, result: PointerByReference?): Int
        fun SecItemCopyMatching(query: Pointer, result: PointerByReference): Int
        fun SecItemUpdate(query: Pointer, attributesToUpdate: Pointer): Int
        fun SecItemDelete(query: Pointer): Int
    }

    val lib: Lib by lazy { Native.load("Security", Lib::class.java) }
    private val native: NativeLibrary by lazy { NativeLibrary.getInstance("Security") }
    private fun constant(name: String): Pointer = native.getGlobalVariableAddress(name).getPointer(0)

    val kSecClass by lazy { constant("kSecClass") }
    val kSecClassGenericPassword by lazy { constant("kSecClassGenericPassword") }
    val kSecAttrService by lazy { constant("kSecAttrService") }
    val kSecAttrAccount by lazy { constant("kSecAttrAccount") }
    val kSecAttrLabel by lazy { constant("kSecAttrLabel") }
    val kSecValueData by lazy { constant("kSecValueData") }
    val kSecReturnData by lazy { constant("kSecReturnData") }
    val kSecMatchLimit by lazy { constant("kSecMatchLimit") }
    val kSecMatchLimitOne by lazy { constant("kSecMatchLimitOne") }
}
