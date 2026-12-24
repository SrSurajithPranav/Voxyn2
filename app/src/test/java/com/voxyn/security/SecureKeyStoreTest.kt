package com.voxyn.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureKeyStoreTest {

    private class FakeBackingStore : EncryptedKeyBackingStore {
        val data = mutableMapOf<String, String>()
        override fun read(name: String): String? = data[name]
        override fun write(name: String, value: String) { data[name] = value }
        override fun remove(name: String) { data.remove(name) }
        override fun clearAll() { data.clear() }
    }

    private class ReversingCipher : KeyCipher {
        override fun encrypt(plaintext: String): String = "enc:${plaintext.reversed()}"
        override fun decrypt(ciphertext: String): String? =
            if (ciphertext.startsWith("enc:")) ciphertext.removePrefix("enc:").reversed() else null
    }

    @Test
    fun `saveKey encrypts value and getKey decrypts it`() {
        val backing = FakeBackingStore()
        val store = SecureKeyStore(backing, ReversingCipher())

        assertTrue(store.saveKey("Claude", "  sk-ant-12345  "))
        assertTrue(store.hasKey("claude"))
        assertEquals("sk-ant-12345", store.getKey("CLAUDE"))
        assertFalse(backing.data.values.any { it.contains("sk-ant-12345") })
    }

    @Test
    fun `saving blank key removes existing entry`() {
        val backing = FakeBackingStore()
        val store = SecureKeyStore(backing, ReversingCipher())

        store.saveKey(SecureKeyStore.PROVIDER_GROQ, "gsk-secret")
        assertTrue(store.hasKey(SecureKeyStore.PROVIDER_GROQ))

        store.saveKey(SecureKeyStore.PROVIDER_GROQ, "   ")
        assertFalse(store.hasKey(SecureKeyStore.PROVIDER_GROQ))
        assertNull(store.getKey(SecureKeyStore.PROVIDER_GROQ))
    }

    @Test
    fun `corrupted ciphertext returns null safely`() {
        val backing = FakeBackingStore()
        backing.write("api_key_claude", "not-valid-ciphertext")
        val store = SecureKeyStore(backing, ReversingCipher())

        assertNull(store.getKey(SecureKeyStore.PROVIDER_CLAUDE))
        assertFalse(store.hasKey(SecureKeyStore.PROVIDER_CLAUDE))
    }

    @Test
    fun `clearAll removes all stored keys`() {
        val backing = FakeBackingStore()
        val store = SecureKeyStore(backing, ReversingCipher())

        store.saveKey(SecureKeyStore.PROVIDER_CLAUDE, "k1")
        store.saveKey(SecureKeyStore.PROVIDER_GROQ, "k2")
        store.clearAll()

        assertNull(store.getKey(SecureKeyStore.PROVIDER_CLAUDE))
        assertNull(store.getKey(SecureKeyStore.PROVIDER_GROQ))
    }
}
