package io.siggi.togethertunes.shared.auth

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/**
 * Windows Credential Manager (advapi32 `CredWriteW` / `CredReadW` / `CredDeleteW` / `CredEnumerateW`, JNA):
 * generic credentials named `<service>/<serverId>/<userId>`, persisted for the user on this machine
 * (`CRED_PERSIST_LOCAL_MACHINE`, so they don't roam to other machines).
 */
internal class WindowsCredentialTokenStore(private val service: String) : SystemTokenStore() {
    override fun read(serverId: String, userId: String): String? {
        val out = PointerByReference()
        if (!Advapi.lib.CredReadW(WString(target(serverId, userId)), CRED_TYPE_GENERIC, 0, out)) {
            val error = Native.getLastError()
            if (error == ERROR_NOT_FOUND) return null
            throw failure("read", error)
        }
        val pointer = out.value ?: return null
        try {
            val credential = Credential(pointer)
            val size = credential.CredentialBlobSize
            if (size == 0 || credential.CredentialBlob == null) return null
            return credential.CredentialBlob!!.getByteArray(0, size).decodeToString()
        } finally {
            Advapi.lib.CredFree(pointer)
        }
    }

    override fun write(serverId: String, userId: String, token: String) {
        val bytes = token.encodeToByteArray()
        val blob = Memory(bytes.size.toLong()).apply { write(0, bytes, 0, bytes.size) }
        val credential = Credential().apply {
            Type = CRED_TYPE_GENERIC
            TargetName = WString(target(serverId, userId))
            Comment = WString(COMMENT)
            CredentialBlobSize = bytes.size
            CredentialBlob = blob
            Persist = CRED_PERSIST_LOCAL_MACHINE
            UserName = WString(userId)
        }
        try {
            if (!Advapi.lib.CredWriteW(credential, 0)) throw failure("store", Native.getLastError())
        } finally {
            blob.clear()
        }
    }

    override fun remove(serverId: String, userId: String) = deleteTarget(target(serverId, userId))

    override fun removeServer(serverId: String) {
        val count = IntByReference()
        val list = PointerByReference()
        if (!Advapi.lib.CredEnumerateW(WString("$service/$serverId/*"), 0, count, list)) {
            val error = Native.getLastError()
            if (error == ERROR_NOT_FOUND) return
            throw failure("list", error)
        }
        val array = list.value ?: return
        val targets = try {
            array.getPointerArray(0, count.value).map { Credential(it).TargetName.toString() }
        } finally {
            Advapi.lib.CredFree(array)
        }
        targets.forEach(::deleteTarget)
    }

    private fun deleteTarget(target: String) {
        if (!Advapi.lib.CredDeleteW(WString(target), CRED_TYPE_GENERIC, 0)) {
            val error = Native.getLastError()
            if (error != ERROR_NOT_FOUND) throw failure("delete", error)
        }
    }

    private fun target(serverId: String, userId: String) = "$service/$serverId/$userId"

    private fun failure(action: String, error: Int) =
        TokenStoreException("Credential Manager could not $action the token (error $error)")

    /** `CREDENTIALW` (wincred.h). */
    @Suppress("PropertyName")
    @Structure.FieldOrder(
        "Flags", "Type", "TargetName", "Comment", "LastWrittenLow", "LastWrittenHigh", "CredentialBlobSize",
        "CredentialBlob", "Persist", "AttributeCount", "Attributes", "TargetAlias", "UserName",
    )
    class Credential() : Structure() {
        @JvmField var Flags: Int = 0
        @JvmField var Type: Int = 0
        @JvmField var TargetName: WString? = null
        @JvmField var Comment: WString? = null
        @JvmField var LastWrittenLow: Int = 0
        @JvmField var LastWrittenHigh: Int = 0
        @JvmField var CredentialBlobSize: Int = 0
        @JvmField var CredentialBlob: Pointer? = null
        @JvmField var Persist: Int = 0
        @JvmField var AttributeCount: Int = 0
        @JvmField var Attributes: Pointer? = null
        @JvmField var TargetAlias: WString? = null
        @JvmField var UserName: WString? = null

        constructor(pointer: Pointer) : this() {
            useMemory(pointer)
            read()
        }
    }

    @Suppress("FunctionName")
    private interface AdvapiLib : Library {
        fun CredReadW(targetName: WString, type: Int, flags: Int, credential: PointerByReference): Boolean

        fun CredWriteW(credential: Credential, flags: Int): Boolean

        fun CredDeleteW(targetName: WString, type: Int, flags: Int): Boolean

        fun CredEnumerateW(filter: WString?, flags: Int, count: IntByReference, credentials: PointerByReference): Boolean

        fun CredFree(buffer: Pointer)
    }

    private object Advapi {
        // JNA keeps each call's last-error value for Native.getLastError().
        val lib: AdvapiLib by lazy { Native.load("Advapi32", AdvapiLib::class.java) }
    }

    private companion object {
        const val CRED_TYPE_GENERIC = 1
        const val CRED_PERSIST_LOCAL_MACHINE = 2
        const val ERROR_NOT_FOUND = 1168
        const val COMMENT = "TogetherTunes sign-in"
    }
}
