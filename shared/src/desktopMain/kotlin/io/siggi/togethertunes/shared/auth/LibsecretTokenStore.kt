package io.siggi.togethertunes.shared.auth

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference

/**
 * libsecret (the Secret Service: GNOME Keyring, KWallet's Secret Service, KeePassXC …) through JNA, on Linux and
 * other Unix desktops. Passwords of the schema `<service>` with the string attributes `server` and `user`, in the
 * default collection. Needs `libsecret-1.so.0` and a running Secret Service on the session bus; without them
 * [probe] fails and the desktop app falls back to the encrypted file.
 */
internal class LibsecretTokenStore(service: String) : SystemTokenStore() {
    private val schema = Schema(service, listOf(ATTR_SERVER, ATTR_USER))

    override fun read(serverId: String, userId: String): String? {
        val error = PointerByReference()
        val result = Secret.lib.secret_password_lookup_sync(schema.memory, null, error, ATTR_SERVER, serverId, ATTR_USER, userId, null)
        checkError(error, "read")
        result ?: return null
        try {
            return result.getString(0, "UTF-8")
        } finally {
            Secret.lib.secret_password_free(result)
        }
    }

    override fun write(serverId: String, userId: String, token: String) {
        val error = PointerByReference()
        val ok = Secret.lib.secret_password_store_sync(
            schema.memory, null, LABEL, token, null, error, ATTR_SERVER, serverId, ATTR_USER, userId, null,
        )
        checkError(error, "store")
        if (!ok) throw TokenStoreException("libsecret could not store the token")
    }

    // `secret_password_clear_sync` removes every unlocked item that matches the attributes.
    override fun remove(serverId: String, userId: String) {
        val error = PointerByReference()
        Secret.lib.secret_password_clear_sync(schema.memory, null, error, ATTR_SERVER, serverId, ATTR_USER, userId, null)
        checkError(error, "delete")
    }

    override fun removeServer(serverId: String) {
        val error = PointerByReference()
        Secret.lib.secret_password_clear_sync(schema.memory, null, error, ATTR_SERVER, serverId, null)
        checkError(error, "delete")
    }

    /** Throws when the call set a `GError` (`{ GQuark domain; gint code; gchar *message; }`), freeing it. */
    private fun checkError(error: PointerByReference, action: String) {
        val gError = error.value ?: return
        val code = gError.getInt(4)
        val message = gError.getPointer(8)?.getString(0, "UTF-8").orEmpty()
        Secret.glib.g_error_free(gError)
        throw TokenStoreException("libsecret could not $action the token (error $code: $message)")
    }

    /**
     * A `SecretSchema` in native memory: `name`, `flags`, 32 × `{ name, type }` attributes, then reserved fields
     * (592 bytes on 64-bit). The attribute names stay referenced from here, so their memory lives as long.
     */
    private class Schema(name: String, attributes: List<String>) {
        private val strings = (listOf(name) + attributes).map { text ->
            val bytes = text.encodeToByteArray()
            Memory(bytes.size + 1L).apply { clear(); write(0, bytes, 0, bytes.size) }
        }
        val memory = Memory(SCHEMA_BYTES).apply {
            clear()
            setPointer(0, strings[0])
            setInt(8, SECRET_SCHEMA_NONE)
            attributes.indices.forEach { i ->
                setPointer(16 + 16L * i, strings[i + 1])
                setInt(24 + 16L * i, SECRET_SCHEMA_ATTRIBUTE_STRING)
            }
        }
    }

    /** The variadic attribute lists (`name, value, …, NULL`) go through JNA's varargs support. */
    @Suppress("FunctionName")
    private interface SecretLib : Library {
        fun secret_password_lookup_sync(schema: Pointer, cancellable: Pointer?, error: PointerByReference, vararg attributes: Any?): Pointer?

        fun secret_password_store_sync(
            schema: Pointer,
            collection: String?,
            label: String,
            password: String,
            cancellable: Pointer?,
            error: PointerByReference,
            vararg attributes: Any?,
        ): Boolean

        fun secret_password_clear_sync(schema: Pointer, cancellable: Pointer?, error: PointerByReference, vararg attributes: Any?): Boolean

        fun secret_password_free(password: Pointer)
    }

    @Suppress("FunctionName")
    private interface GlibLib : Library {
        fun g_error_free(error: Pointer)
    }

    private object Secret {
        private val options = mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")
        val lib: SecretLib by lazy { Native.load("secret-1", SecretLib::class.java, options) }
        val glib: GlibLib by lazy { Native.load("glib-2.0", GlibLib::class.java, options) }
    }

    private companion object {
        const val ATTR_SERVER = "server"
        const val ATTR_USER = "user"
        const val LABEL = "TogetherTunes sign-in"
        const val SCHEMA_BYTES = 592L
        const val SECRET_SCHEMA_NONE = 0
        const val SECRET_SCHEMA_ATTRIBUTE_STRING = 0
    }
}
