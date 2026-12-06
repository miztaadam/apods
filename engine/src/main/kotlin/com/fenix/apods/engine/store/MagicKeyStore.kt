package com.fenix.apods.engine.store

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.KeyStore
import java.util.Base64
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val Context.apodsSecretDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "apods_encrypted_secrets"
)

interface SecretStorage {
    suspend fun putString(key: String, value: String)
    suspend fun getString(key: String): String?
    suspend fun remove(key: String)
    suspend fun getAllKeys(): Set<String>
}

interface SecretCipher {
    fun encrypt(plaintext: ByteArray): String
    fun decrypt(encoded: String): ByteArray?
}

internal class DataStoreSecretStorage(
    private val dataStore: DataStore<Preferences>
) : SecretStorage {

    override suspend fun putString(key: String, value: String) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs ->
            prefs[prefKey] = value
        }
    }

    override suspend fun getString(key: String): String? {
        val prefKey = stringPreferencesKey(key)
        return dataStore.data.first()[prefKey]
    }

    override suspend fun remove(key: String) {
        val prefKey = stringPreferencesKey(key)
        dataStore.edit { prefs ->
            prefs.remove(prefKey)
        }
    }

    override suspend fun getAllKeys(): Set<String> {
        return dataStore.data.first().asMap().keys.map { it.name }.toSet()
    }
}

internal class AndroidKeystoreAesGcmCipher(
    private val keyAlias: String = DEFAULT_KEY_ALIAS
) : SecretCipher {

    private val keyLock = Any()

    override fun encrypt(plaintext: ByteArray): String {
        val secretKey = getOrCreateKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val payload = ByteArray(2 + iv.size + ciphertext.size)
        payload[0] = FORMAT_VERSION
        payload[1] = iv.size.toByte()
        iv.copyInto(payload, destinationOffset = 2)
        ciphertext.copyInto(payload, destinationOffset = 2 + iv.size)
        return Base64.getEncoder().encodeToString(payload)
    }

    override fun decrypt(encoded: String): ByteArray? {
        return try {
            val payload = Base64.getDecoder().decode(encoded)
            if (payload.size < 3 || payload[0] != FORMAT_VERSION) return null
            val ivLen = payload[1].toInt() and 0xFF
            if (ivLen == 0 || 2 + ivLen >= payload.size) return null
            val iv = payload.copyOfRange(2, 2 + ivLen)
            val ciphertext = payload.copyOfRange(2 + ivLen, payload.size)
            val secretKey = getExistingKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(ciphertext)
        } catch (_: Throwable) {
            null
        }
    }

    private fun getExistingKey(): SecretKey? = synchronized(keyLock) {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        ks.getKey(keyAlias, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_SIZE_BITS)
            .build()
        keyGen.init(spec)
        keyGen.generateKey()
    }

    companion object {
        const val DEFAULT_KEY_ALIAS: String = "apods_secret_key_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_SIZE_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val FORMAT_VERSION: Byte = 0x01
    }
}

/**
 * Encrypted persistent store for AirPods BLE Identity Resolving Keys (`IRK`), encryption keys (`ENC_KEY`),
 * and module secrets (Gemini Live API key, Peer Handoff HMAC secret) backed by Android Keystore AES-256-GCM
 * and Preferences DataStore.
 */
class MagicKeyStore(
    private val storage: SecretStorage,
    private val cipher: SecretCipher
) {
    constructor(context: Context) : this(
        storage = DataStoreSecretStorage(context.applicationContext.apodsSecretDataStore),
        cipher = AndroidKeystoreAesGcmCipher()
    )

    private val mutex = Mutex()

    suspend fun saveMagicKeys(macAddress: String, irk: ByteArray?, encKey: ByteArray?) {
        val normMac = normalizeMac(macAddress)
        if (normMac.isEmpty()) return
        mutex.withLock {
            if (irk != null) {
                storage.putString(irkKey(normMac), cipher.encrypt(irk))
            }
            if (encKey != null) {
                storage.putString(encKey(normMac), cipher.encrypt(encKey))
            }
        }
    }

    suspend fun getIrk(macAddress: String): ByteArray? {
        val normMac = normalizeMac(macAddress)
        if (normMac.isEmpty()) return null
        return mutex.withLock {
            storage.getString(irkKey(normMac))?.let(cipher::decrypt)
        }
    }

    suspend fun getEncKey(macAddress: String): ByteArray? {
        val normMac = normalizeMac(macAddress)
        if (normMac.isEmpty()) return null
        return mutex.withLock {
            storage.getString(encKey(normMac))?.let(cipher::decrypt)
        }
    }

    suspend fun getAllKeys(): Map<String, Pair<ByteArray?, ByteArray?>> {
        return mutex.withLock {
            val macs = LinkedHashSet<String>()
            for (rawKey in storage.getAllKeys()) {
                when {
                    rawKey.startsWith(IRK_PREFIX) -> macs.add(rawKey.removePrefix(IRK_PREFIX))
                    rawKey.startsWith(ENC_PREFIX) -> macs.add(rawKey.removePrefix(ENC_PREFIX))
                }
            }
            val result = LinkedHashMap<String, Pair<ByteArray?, ByteArray?>>(macs.size)
            for (mac in macs) {
                val irk = storage.getString(irkKey(mac))?.let(cipher::decrypt)
                val enc = storage.getString(encKey(mac))?.let(cipher::decrypt)
                if (irk != null || enc != null) {
                    result[mac] = irk to enc
                }
            }
            result
        }
    }

    suspend fun putSecret(key: String, value: String) {
        mutex.withLock {
            storage.putString(secretKey(key), cipher.encrypt(value.toByteArray(Charsets.UTF_8)))
        }
    }

    suspend fun getSecret(key: String): String? {
        return mutex.withLock {
            storage.getString(secretKey(key))
                ?.let(cipher::decrypt)
                ?.toString(Charsets.UTF_8)
        }
    }

    suspend fun deleteSecret(key: String) {
        mutex.withLock {
            storage.remove(secretKey(key))
        }
    }

    private fun normalizeMac(mac: String): String = mac.trim().uppercase(Locale.US)

    private fun irkKey(normMac: String): String = "$IRK_PREFIX$normMac"
    private fun encKey(normMac: String): String = "$ENC_PREFIX$normMac"
    private fun secretKey(key: String): String = "$SECRET_PREFIX$key"

    private companion object {
        const val IRK_PREFIX = "magic_irk_"
        const val ENC_PREFIX = "magic_enc_"
        const val SECRET_PREFIX = "secret_"
    }
}
