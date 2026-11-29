package io.siggi.togethertunes.shared.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed token storage: each token is encrypted with AES-256-GCM under a key that lives in
 * the Android Keystore (hardware-backed where the device has it, never leaves it), and the ciphertexts are
 * kept in `noBackupFilesDir/tokens.json` (not part of backups: the key can't be restored with them).
 */
object AndroidTokenStore {
    /** The Keystore alias of the token key. */
    internal const val KEY_ALIAS = "io.siggi.togethertunes.tokens"

    /** The app's token store (wrap it in [CachingTokenStore] once per app). */
    fun create(context: Context): TokenStore = create(File(context.noBackupFilesDir, EncryptedFileTokenStore.FILE_NAME), KEY_ALIAS)

    internal fun create(file: File, keyAlias: String): TokenStore =
        EncryptedFileTokenStore(file.absolutePath, AndroidKeystoreCipher(keyAlias), TokenStorageKind.SYSTEM)
}

/** AES-256-GCM with a non-exportable Android Keystore key; output = 12-byte IV followed by the ciphertext and tag. */
internal class AndroidKeystoreCipher(private val alias: String) : TokenCipher {
    private val keyStore: KeyStore by lazy {
        try {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }
        } catch (e: Exception) {
            throw TokenStoreException("Android Keystore unavailable", e)
        }
    }

    override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = guard {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        cipher.updateAAD(associatedData)
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "Unexpected IV length" }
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

    /** Deletes the key (tests). */
    fun deleteKey() = guard { keyStore.deleteEntry(alias) }

    private fun key(create: Boolean): SecretKey? {
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    private inline fun <T> guard(block: () -> T): T = try {
        block()
    } catch (e: TokenStoreException) {
        throw e
    } catch (e: GeneralSecurityException) {
        throw TokenStoreException("Android Keystore error: ${e.javaClass.simpleName}", e)
    } catch (e: java.security.ProviderException) {
        throw TokenStoreException("Android Keystore error: ${e.javaClass.simpleName}", e)
    } catch (e: IllegalStateException) {
        throw TokenStoreException("Android Keystore error: ${e.javaClass.simpleName}", e)
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
    }
}
