package com.orbynx.orbynx_android.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Stores small secrets in files, encrypted with an AES-256-GCM key that lives
 * in Android Keystore and cannot be exported.
 *
 *     file = format (1 byte) || IV (12 bytes) || ciphertext and tag
 *
 * The secret's name is authenticated too, so files cannot be swapped.
 *
 * @param directory use `noBackupFilesDir`: the files must stay on this phone.
 */
class KeystoreStorage(private val directory: File, private val keyAlias: String = "com.orbynx.storage") {

    /** The stored secret, or `null` if none was ever saved. */
    fun load(name: String): ByteArray? {
        val file = File(directory, name)
        if (!file.exists()) return null
        try {
            val data = AtomicFile(file).readFully()
            if (data.size <= HEADER_LENGTH || data[0] != FORMAT) throw SecurityError.Unreadable()
            val key = existingKey() ?: throw SecurityError.Unreadable()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, data, 1, IV_LENGTH))
            cipher.updateAAD(name.toByteArray())
            return cipher.doFinal(data, HEADER_LENGTH, data.size - HEADER_LENGTH)
        } catch (e: GeneralSecurityException) {
            throw SecurityError.Unreadable(e)
        } catch (e: IOException) {
            throw SecurityError.Unreadable(e)
        }
    }

    /** Saves a new secret. Never overwrites one. */
    fun create(name: String, secret: ByteArray) {
        val file = File(directory, name)
        if (file.exists()) throw SecurityError.AlreadyExists()
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // Keystore picks a fresh random IV for every encryption.
            cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: createKey())
            check(cipher.iv.size == IV_LENGTH)
            cipher.updateAAD(name.toByteArray())
            val data = byteArrayOf(FORMAT) + cipher.iv + cipher.doFinal(secret)

            val atomicFile = AtomicFile(file)
            val stream = atomicFile.startWrite()
            try {
                stream.write(data)
                atomicFile.finishWrite(stream)
            } catch (e: IOException) {
                atomicFile.failWrite(stream)
                throw e
            }
        } catch (e: GeneralSecurityException) {
            throw SecurityError.Failed(e)
        } catch (e: IOException) {
            throw SecurityError.Failed(e)
        }
    }

    private fun existingKey(): SecretKey? =
        KeyStore.getInstance(PROVIDER).apply { load(null) }.getKey(keyAlias, null) as SecretKey?

    private fun createKey(): SecretKey {
        val spec = KeyGenParameterSpec
            .Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply { init(spec) }
            .generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT: Byte = 1
        const val IV_LENGTH = 12
        const val HEADER_LENGTH = 1 + IV_LENGTH
        const val TAG_BITS = 128
    }
}
