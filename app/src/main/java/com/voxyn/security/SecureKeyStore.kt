package com.voxyn.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.voxyn.utils.VoxynLogger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encryption contract used by [SecureKeyStore] so storage logic stays unit-testable
 * on the JVM without requiring Android Keystore hardware.
 */
interface KeyCipher {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}

/**
 * Backing storage contract for encrypted key blobs.
 */
interface EncryptedKeyBackingStore {
    fun read(name: String): String?
    fun write(name: String, value: String)
    fun remove(name: String)
    fun clearAll()
}

/**
 * Hardware-backed AES-256-GCM cipher using Android Keystore.
 * Ciphertext format: Base64(IV):Base64(ciphertext+tag).
 */
class AndroidKeystoreCipher(
    private val alias: String = DEFAULT_KEY_ALIAS
) : KeyCipher {

    override fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
        val dataB64 = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        return "$ivB64:$dataB64"
    }

    override fun decrypt(ciphertext: String): String? = runCatching {
        val parts = ciphertext.split(":", limit = 2)
        if (parts.size != 2) return@runCatching null
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val encrypted = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }.onFailure {
        VoxynLogger.e("Failed to decrypt stored key: ${it.message}", tag = TAG)
    }.getOrNull()

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val TAG = "KEY_STORE"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val DEFAULT_KEY_ALIAS = "voxyn_api_keys_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_TAG_BITS = 128
    }
}

private class SharedPrefsKeyBackingStore(
    private val prefs: SharedPreferences
) : EncryptedKeyBackingStore {
    override fun read(name: String): String? = prefs.getString(name, null)
    override fun write(name: String, value: String) {
        prefs.edit().putString(name, value).apply()
    }
    override fun remove(name: String) {
        prefs.edit().remove(name).apply()
    }
    override fun clearAll() {
        prefs.edit().clear().apply()
    }
}

/**
 * Stores user-supplied API keys (BYOK) encrypted at rest via Android Keystore.
 * Zero plaintext keys are logged or persisted to disk.
 */
class SecureKeyStore(
    private val backingStore: EncryptedKeyBackingStore,
    private val cipher: KeyCipher
) {

    constructor(context: Context) : this(
        backingStore = SharedPrefsKeyBackingStore(
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        ),
        cipher = AndroidKeystoreCipher()
    )

    fun saveKey(providerId: String, apiKey: String): Boolean {
        val id = providerId.trim().lowercase()
        val trimmed = apiKey.trim()
        if (id.isEmpty()) return false
        if (trimmed.isEmpty()) {
            removeKey(id)
            return true
        }
        return runCatching {
            val encrypted = cipher.encrypt(trimmed)
            backingStore.write(storageKey(id), encrypted)
            VoxynLogger.i("Stored encrypted API key for provider '$id'", TAG)
            true
        }.onFailure {
            VoxynLogger.e("Could not store API key for '$id': ${it.message}", tag = TAG)
        }.getOrDefault(false)
    }

    fun getKey(providerId: String): String? {
        val id = providerId.trim().lowercase()
        if (id.isEmpty()) return null
        val blob = backingStore.read(storageKey(id)) ?: return null
        return cipher.decrypt(blob)?.takeIf { it.isNotBlank() }
    }

    fun hasKey(providerId: String): Boolean = getKey(providerId) != null

    fun removeKey(providerId: String) {
        val id = providerId.trim().lowercase()
        if (id.isEmpty()) return
        backingStore.remove(storageKey(id))
        VoxynLogger.i("Removed API key for provider '$id'", TAG)
    }

    fun clearAll() {
        backingStore.clearAll()
        VoxynLogger.i("Cleared all stored API keys", TAG)
    }

    private fun storageKey(providerId: String): String = "api_key_$providerId"

    companion object {
        private const val TAG = "KEY_STORE"
        private const val PREFS_NAME = "voxyn_secure_keys"
        const val PROVIDER_CLAUDE = "claude"
        const val PROVIDER_GROQ = "groq"
        const val PROVIDER_OPENAI = "openai"
        const val PROVIDER_OPENROUTER = "openrouter"
        const val PROVIDER_GEMINI = "gemini"
    }
}
