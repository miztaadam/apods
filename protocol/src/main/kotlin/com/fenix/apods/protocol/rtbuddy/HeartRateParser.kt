package com.fenix.apods.protocol.rtbuddy

/**
 * Parses `RTBuddy` `HEARTRATE` / `HEARTRATEv2` 18-byte sensor command payloads.
 *
 * Wire layout (`payload.size == 18`):
 * - Byte `1`: unsigned BPM value (`30..240` accepted)
 * - Byte `17`: validity/status flag (`0x00` = valid sample; any non-zero value is skipped)
 */
object HeartRateParser {

    private const val EXPECTED_PAYLOAD_SIZE = 18
    private const val BPM_OFFSET = 1
    private const val STATUS_OFFSET = 17
    private const val MIN_VALID_BPM = 30
    private const val MAX_VALID_BPM = 240

    /** Parses an 18-byte heart rate payload, returning `null` if malformed, invalid, or out of range. */
    fun parse(payload: ByteArray, nowElapsedMs: Long = 0L): RtBuddyEvent.HeartRateReading? {
        if (payload.size != EXPECTED_PAYLOAD_SIZE) return null
        if (payload[STATUS_OFFSET].toInt() != 0) return null
        val bpm = payload[BPM_OFFSET].toInt() and 0xFF
        if (bpm !in MIN_VALID_BPM..MAX_VALID_BPM) return null
        return RtBuddyEvent.HeartRateReading(bpm = bpm, receivedAtElapsedMs = nowElapsedMs)
    }
}
