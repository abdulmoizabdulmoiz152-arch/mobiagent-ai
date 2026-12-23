package com.mobiagent.ai.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Keystore-backed AES/GCM encryption for API keys at rest.
 * Note: client-side keys can still be extracted on a compromised device;
 * this protects at-rest storage only.
 */
class SecretStore(private val context: Context) {
    private val keyAlias = "mobiagent_secret_key"
    private val prefsName = "mobiagent_secrets"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(keyAlias, null)?.let { return it as SecretKey }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = iv + ct
        return android.util.Base64.encodeToString(combined, android.util.Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String? = try {
        val combined = android.util.Base64.decode(stored, android.util.Base64.NO_WRAP)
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

    fun load(keyName: String): String? {
        val stored = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).getString(keyName, null)
        return stored?.let { decrypt(it) }
    }

    fun delete(keyName: String) {
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().remove(keyName).apply()
    }
}