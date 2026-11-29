package io.siggi.togethertunes.shared.auth

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The desktop fallback's cipher: AES-256-GCM with a random key kept in [keyFile] (owner-only permissions where
 * the file system has them). Output = 12-byte IV followed by ciphertext and tag. This keeps tokens out of plain
 * sight but not from someone who can read the user's files, which is why the fallback is reported to the user.
 */
internal class FileKeyCipher(private val keyFile: File) : TokenCipher {
    private var key: SecretKeySpec? = null
    private val random = SecureRandom()

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = guard {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(associatedData)
        iv + cipher.doFinal(plaintext)
    }

    override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray? = guard {
        if (ciphertext.size <= IV_BYTES) return@guard null
        val key = key(create = false) ?: return@guard null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, ciphertext, 0, IV_BYTES))
        cipher.updateAAD(associatedData)
        try {
            cipher.doFinal(ciphertext, IV_BYTES, ciphertext.size - IV_BYTES)
        } catch (_: AEADBadTagException) {
            null
        }
    }

    @Synchronized
    private fun key(create: Boolean): SecretKeySpec? {
        key?.let { return it }
        val path = keyFile.toPath()
        val bytes = if (Files.exists(path)) {
            Files.readAllBytes(path).takeIf { it.size == KEY_BYTES } ?: throw TokenStoreException("The token key file is damaged")
        } else {
            if (!create) return null
            val fresh = ByteArray(KEY_BYTES).also(random::nextBytes)
            path.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val posix = Files.getFileAttributeView(path.toAbsolutePath().parent, java.nio.file.attribute.PosixFileAttributeView::class.java) != null
            if (posix) {
                Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else {
                Files.createFile(path)
            }
            Files.write(path, fresh, StandardOpenOption.TRUNCATE_EXISTING)
            fresh
        }
        return SecretKeySpec(bytes, "AES").also { key = it }
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw TokenStoreException("Could not use the token key file", e)
    } catch (e: GeneralSecurityException) {
        throw TokenStoreException("Token encryption failed: ${e.javaClass.simpleName}", e)
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
