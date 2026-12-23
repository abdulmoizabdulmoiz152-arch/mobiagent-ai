package com.mobiagent.ai.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Wrapper that prevents accidental logging of secret material. */
class SecretString(private val value: String) {
    fun reveal(): String = value
    fun isBlank(): Boolean = value.isBlank()
    override fun toString(): String = "SecretString(••••${value.takeLast(2)})"
    override fun equals(other: Any?): Boolean = other is SecretString && other.value == value
    override fun hashCode(): Int = value.hashCode()
}

/**
 * Keystore-backed AES/GCM encryption for API keys at rest.
 * Keys live in app-private SharedPreferences as ciphertext only.
 * Note: client-side BYOK keys can still be extracted on a compromised device while in use;
 * Keystore protects at-rest storage only, never logs, never source constants.
 */
class SecretStore(private val context: Context) {
    private val keyAlias = "mobiagent_secret_key_v1"
    private val prefsName = "mobiagent_secrets"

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

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv + ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String? = try {
        val combined = Base64.decode(stored, Base64.NO_WRAP)
        val iv = combined.copyOfRange(0, 12)
        val ct = combined.copyOfRange(12, combined.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        String(cipher.doFinal(ct), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }

    fun save(keyName: String, plain: String) {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().putString(keyName, encrypt(plain)).apply()
    }

    fun load(keyName: String): SecretString? {
        val stored = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getString(keyName, null) ?: return null
        return decrypt(stored)?.let { SecretString(it) }
    }

    fun has(keyName: String): Boolean = load(keyName) != null

    fun delete(keyName: String) {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().remove(keyName).apply()
    }

    fun deleteAll() {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
