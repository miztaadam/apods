package com.fenix.apods.engine.store

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class MagicKeyStoreTest {

    private class InMemorySecretStorage : SecretStorage {
        private val map = ConcurrentHashMap<String, String>()

        override suspend fun putString(key: String, value: String) {
            map[key] = value
        }

        override suspend fun getString(key: String): String? = map[key]

        override suspend fun remove(key: String) {
            map.remove(key)
        }

        override suspend fun getAllKeys(): Set<String> = map.keys.toSet()
    }

    private class JvmAesGcmCipher : SecretCipher {
        private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun encrypt(plaintext: ByteArray): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext)
            return Base64.getEncoder().encodeToString(byteArrayOf(iv.size.toByte()) + iv + ct)
        }

        override fun decrypt(encoded: String): ByteArray? = runCatching {
            val raw = Base64.getDecoder().decode(encoded)
            val ivLen = raw[0].toInt() and 0xFF
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val ct = raw.copyOfRange(1 + ivLen, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            cipher.doFinal(ct)
        }.getOrNull()
    }

    @Test
    fun testSaveMagicKeysAndSecretsRoundTripEncrypted() = runTest {
        val storage = InMemorySecretStorage()
        val store = MagicKeyStore(storage = storage, cipher = JvmAesGcmCipher())

        val irk = ByteArray(16) { (it + 1).toByte() }
        val encKey = ByteArray(16) { (0xA0 + it).toByte() }
        store.saveMagicKeys("aa:bb:cc:dd:ee:ff", irk, encKey)

        assertArrayEquals(irk, store.getIrk("AA:BB:CC:DD:EE:FF"))
        assertArrayEquals(encKey, store.getEncKey("aa:bb:cc:dd:ee:ff"))

        val all = store.getAllKeys()
        assertEquals(1, all.size)
        val pair = all["AA:BB:CC:DD:EE:FF"]!!
        assertArrayEquals(irk, pair.first)
        assertArrayEquals(encKey, pair.second)

        store.putSecret("gemini_api_key", "AIzaTestSecretKey123")
        store.putSecret("handoff_hmac_secret", "deadbeefcafebabe")
        assertEquals("AIzaTestSecretKey123", store.getSecret("gemini_api_key"))
        assertEquals("deadbeefcafebabe", store.getSecret("handoff_hmac_secret"))

        store.deleteSecret("gemini_api_key")
        assertNull(store.getSecret("gemini_api_key"))
        assertEquals(1, store.getAllKeys().size)
    }
}
