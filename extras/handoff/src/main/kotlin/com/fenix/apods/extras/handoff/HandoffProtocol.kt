package com.fenix.apods.extras.handoff

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class HandoffMessageType {
    HEARTBEAT,
    GRAB_AIRPODS,
    RELEASED,
    REJECTED_IN_CALL,
    UNDO_HANDOFF
}

enum class GrabReason {
    MEDIA,
    INCOMING_CALL,
    ACTIVE_CALL,
    MANUAL
}

data class HandoffMessage(
    val type: HandoffMessageType,
    val senderDeviceId: String,
    val senderName: String,
    val airPodsMac: String,
    val reason: GrabReason = GrabReason.MEDIA,
    val timestampEpochMs: Long,
    val nonce: String,
    val holdsAudio: Boolean = false,
    val inVoiceCall: Boolean = false
)

/**
 * Thread-safe bounded nonce cache rejecting duplicate packet replays within [ttlMs].
 */
class ReplayNonceCache(
    private val maxSize: Int = 512,
    private val ttlMs: Long = 60_000L
) {
    private val lock = Any()
    private val effectiveMaxSize = maxSize.coerceAtLeast(1)
    private val seen = LinkedHashMap<String, Long>(effectiveMaxSize, 0.75f, false)

    fun checkAndRecord(nonce: String, nowEpochMs: Long): Boolean {
        if (nonce.isBlank()) return false
        synchronized(lock) {
            pruneExpiredLocked(nowEpochMs)
            if (seen.containsKey(nonce)) {
                return false
            }
            while (seen.size >= effectiveMaxSize) {
                val eldestKey = seen.entries.iterator().next().key
                seen.remove(eldestKey)
            }
            seen[nonce] = nowEpochMs
            return true
        }
    }

    fun clear() {
        synchronized(lock) {
            seen.clear()
        }
    }

    fun size(): Int = synchronized(lock) { seen.size }

    private fun pruneExpiredLocked(nowEpochMs: Long) {
        if (ttlMs < 0L) return
        val iter = seen.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val age = nowEpochMs - entry.value
            if (age > ttlMs) {
                iter.remove()
            }
        }
    }
}

/**
 * Canonical HMAC-SHA256 signer and constant-time verifier for peer handoff control packets.
 *
 * Wire format:
 * `v1|<type>|<b64u(senderDeviceId)>|<b64u(senderName)>|<b64u(airPodsMac)>|<reason>|<timestampEpochMs>|<b64u(nonce)>|<holdsAudio>|<inVoiceCall>|<b64u(hmacSha256)>`
 */
object HandoffSigner {
    private const val VERSION_V1 = "v1"
    private const val HMAC_ALGORITHM = "HmacSHA256"
    private const val SECRET_KEY_BYTES = 32
    private const val NONCE_BYTES = 16
    private const val HMAC_SHA256_BYTES = 32
    private const val PAYLOAD_FIELD_COUNT = 10
    private const val MAX_ENVELOPE_CHARS = 8192

    private val secureRandom = SecureRandom()
    private val b64UrlEncoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    private val b64UrlDecoder: Base64.Decoder = Base64.getUrlDecoder()

    fun generateSecretKey(): ByteArray {
        val bytes = ByteArray(SECRET_KEY_BYTES)
        secureRandom.nextBytes(bytes)
        return bytes
    }

    fun generateNonce(): String {
        val bytes = ByteArray(NONCE_BYTES)
        secureRandom.nextBytes(bytes)
        return b64UrlEncoder.encodeToString(bytes)
    }

    fun sign(message: HandoffMessage, secretKey: ByteArray): String {
        require(secretKey.isNotEmpty()) { "HMAC secret key must not be empty" }
        val payload = buildString {
            append(VERSION_V1).append('|')
            append(message.type.name).append('|')
            append(encodeUtf8Field(message.senderDeviceId)).append('|')
            append(encodeUtf8Field(message.senderName)).append('|')
            append(encodeUtf8Field(message.airPodsMac)).append('|')
            append(message.reason.name).append('|')
            append(message.timestampEpochMs).append('|')
            append(encodeUtf8Field(message.nonce)).append('|')
            append(message.holdsAudio).append('|')
            append(message.inVoiceCall)
        }
        val tag = computeHmac(payload.toByteArray(Charsets.UTF_8), secretKey)
        return "$payload|${b64UrlEncoder.encodeToString(tag)}"
    }

    fun verify(
        envelope: String,
        secretKey: ByteArray,
        nowEpochMs: Long,
        seenNonces: ReplayNonceCache,
        maxClockSkewMs: Long = 30_000L
    ): HandoffMessage? {
        if (secretKey.isEmpty() || maxClockSkewMs < 0L) return null
        if (envelope.isBlank() || envelope.length > MAX_ENVELOPE_CHARS) return null

        val lastPipe = envelope.lastIndexOf('|')
        if (lastPipe <= 0 || lastPipe >= envelope.lastIndex) return null

        val payload = envelope.substring(0, lastPipe)
        val tagEncoded = envelope.substring(lastPipe + 1)

        val providedMac = try {
            b64UrlDecoder.decode(tagEncoded)
        } catch (_: Throwable) {
            return null
        }
        if (providedMac.size != HMAC_SHA256_BYTES) return null

        val expectedMac = try {
            computeHmac(payload.toByteArray(Charsets.UTF_8), secretKey)
        } catch (_: Throwable) {
            return null
        }
        if (!MessageDigest.isEqual(expectedMac, providedMac)) {
            return null
        }

        val parts = payload.split('|')
        if (parts.size != PAYLOAD_FIELD_COUNT || parts[0] != VERSION_V1) return null

        val type = runCatching { HandoffMessageType.valueOf(parts[1]) }.getOrNull() ?: return null
        val senderDeviceId = decodeUtf8Field(parts[2]) ?: return null
        val senderName = decodeUtf8Field(parts[3]) ?: return null
        val airPodsMac = decodeUtf8Field(parts[4]) ?: return null
        val reason = runCatching { GrabReason.valueOf(parts[5]) }.getOrNull() ?: return null
        val timestampEpochMs = parts[6].toLongOrNull() ?: return null
        val nonce = decodeUtf8Field(parts[7]) ?: return null
        val holdsAudio = parseStrictBoolean(parts[8]) ?: return null
        val inVoiceCall = parseStrictBoolean(parts[9]) ?: return null

        if (senderDeviceId.isBlank() || nonce.isBlank()) return null

        val withinSkew = if (nowEpochMs >= timestampEpochMs) {
            (nowEpochMs - timestampEpochMs) in 0L..maxClockSkewMs
        } else {
            (timestampEpochMs - nowEpochMs) in 0L..maxClockSkewMs
        }
        if (!withinSkew) return null

        if (!seenNonces.checkAndRecord(nonce, nowEpochMs)) return null

        return HandoffMessage(
            type = type,
            senderDeviceId = senderDeviceId,
            senderName = senderName,
            airPodsMac = airPodsMac,
            reason = reason,
            timestampEpochMs = timestampEpochMs,
            nonce = nonce,
            holdsAudio = holdsAudio,
            inVoiceCall = inVoiceCall
        )
    }

    /**
     * Unauthenticated key-lookup hint ONLY; callers MUST still pass [verify] before trusting fields.
     */
    fun peekSenderDeviceId(envelope: String): String? {
        if (envelope.isBlank() || envelope.length > MAX_ENVELOPE_CHARS) return null
        val parts = envelope.split('|', limit = 5)
        if (parts.size < 4 || parts[0] != VERSION_V1) return null
        return decodeUtf8Field(parts[2])?.takeIf { it.isNotBlank() }
    }

    private fun computeHmac(payloadBytes: ByteArray, secretKey: ByteArray): ByteArray {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(secretKey, HMAC_ALGORITHM))
        return mac.doFinal(payloadBytes)
    }

    private fun encodeUtf8Field(value: String): String =
        b64UrlEncoder.encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decodeUtf8Field(encoded: String): String? = try {
        String(b64UrlDecoder.decode(encoded), Charsets.UTF_8)
    } catch (_: Throwable) {
        null
    }

    private fun parseStrictBoolean(raw: String): Boolean? = when (raw) {
        "true" -> true
        "false" -> false
        else -> null
    }
}
