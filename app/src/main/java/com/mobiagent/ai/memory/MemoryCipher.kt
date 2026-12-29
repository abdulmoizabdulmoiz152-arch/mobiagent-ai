package com.mobiagent.ai.memory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts memory content before it is written to Room. */
interface MemoryCipher {
    fun encrypt(plain: String): String
    fun decrypt(stored: String): String?
}

/**
 * AES/GCM encryption using a non-exportable Android Keystore key.
 * Stored format is Base64(12-byte IV || ciphertext+tag). A fresh IV is generated per record.
 */
class KeystoreMemoryCipher @JvmOverloads constructor(
    private val context: Context? = null,
    private val keyAlias: String = "mobiagent_memory_key_v1"
) : MemoryCipher {
    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    override fun encrypt(plain: String): String = AesGcmBox.encrypt(getOrCreateKey(), plain)

    override fun decrypt(stored: String): String? = try {
        AesGcmBox.decrypt(getOrCreateKey(), stored)
    } catch (e: Exception) {
        null
    }
}

/** Pure JVM-testable AES/GCM envelope shared with the Keystore-backed implementation. */
object AesGcmBox {
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun encrypt(key: SecretKey, plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "Unexpected GCM IV length" }
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(ct, 0, combined, iv.size, ct.size)
        return Base64.getEncoder().encodeToString(combined)
    }

    fun decrypt(key: SecretKey, stored: String): String? = try {
        val combined = Base64.getDecoder().decode(stored)
        if (combined.size <= IV_BYTES) {
            null
        } else {
            val iv = combined.copyOfRange(0, IV_BYTES)
            val ct = combined.copyOfRange(IV_BYTES, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        null
    }
}

/** Test/JVM implementation backed by a generated AES-256 key. */
class InMemoryAesCipher(key: SecretKey) : MemoryCipher {
    private val secretKey = key
    override fun encrypt(plain: String): String = AesGcmBox.encrypt(secretKey, plain)
    override fun decrypt(stored: String): String? = AesGcmBox.decrypt(secretKey, stored)
}
