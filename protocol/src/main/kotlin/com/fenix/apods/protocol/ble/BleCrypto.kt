package com.fenix.apods.protocol.ble

import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

/** Cryptographic helpers for Apple Continuity BLE RPA verification and AES-128-ECB payload decryption. */
object BleCrypto {

    private const val AES_ALGORITHM = "AES"
    private const val AES_ECB_NO_PADDING = "AES/ECB/NoPadding"
    private const val KEY_SIZE = 16
    private const val MAC_BYTE_COUNT = 6

    /**
     * Verifies a Bluetooth Resolvable Private Address [mac] against a 16-byte [irk] using
     * Bluetooth Core Spec `ah(k, r)` (`e(irk, prand') mod 2^24`).
     */
    fun verifyRpa(mac: String, irk: ByteArray): Boolean {
        if (irk.size != KEY_SIZE) return false
        val macBytes = parseMacBytes(mac) ?: return false

        val rpa = macBytes.reversedArray()
        val prandPadded = ByteArray(KEY_SIZE)
        prandPadded[0] = rpa[3]
        prandPadded[1] = rpa[4]
        prandPadded[2] = rpa[5]

        val out = encryptAesEcbReversed(irk, prandPadded)
        return out[0] == rpa[0] && out[1] == rpa[1] && out[2] == rpa[2]
    }

    /** Decrypts a single 16-byte [block16] using AES-128-ECB/NoPadding and [key16]. */
    fun decryptAesEcbBlock(block16: ByteArray, key16: ByteArray): ByteArray {
        require(block16.size == KEY_SIZE) { "Expected 16-byte AES block, got ${block16.size}" }
        require(key16.size == KEY_SIZE) { "Expected 16-byte AES key, got ${key16.size}" }
        val cipher = Cipher.getInstance(AES_ECB_NO_PADDING)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key16, AES_ALGORITHM))
        return cipher.doFinal(block16)
    }

    private fun encryptAesEcbReversed(key: ByteArray, data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(AES_ECB_NO_PADDING)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key.reversedArray(), AES_ALGORITHM))
        return cipher.doFinal(data.reversedArray()).reversedArray()
    }

    private fun parseMacBytes(mac: String): ByteArray? {
        val separator = when {
            ':' in mac -> ':'
            '-' in mac -> '-'
            else -> return null
        }
        val parts = mac.split(separator)
        if (parts.size != MAC_BYTE_COUNT) return null
        val bytes = ByteArray(MAC_BYTE_COUNT)
        for (i in 0 until MAC_BYTE_COUNT) {
            val part = parts[i]
            if (part.length != 2) return null
            val parsed = part.toIntOrNull(16) ?: return null
            if (parsed !in 0..0xFF) return null
            bytes[i] = parsed.toByte()
        }
        return bytes
    }
}
