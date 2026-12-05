package com.fenix.apods.protocol.rtbuddy

import com.fenix.apods.protocol.LittleEndian
import com.fenix.apods.protocol.aacp.AacpOpcodes

/**
 * Parses `RTBuddy` 6-DOF IMU motion reports (`DEVMOTION6` / `ACTIVITY` / `CMA`).
 *
 * Wire layout (all fields signed 16-bit little-endian `Short`):
 * - **Full AACP motion report (`>= 55` bytes, `04 00 04 00 17 00` + descriptor + len + `SensorDataWX` header):**
 *   - `43..44`: `orientation1`
 *   - `45..46`: `orientation2`
 *   - `47..48`: `orientation3`
 *   - `51..52`: `horizAccel`
 *   - `53..54`: `vertAccel`
 * - **Inner `SensorCommand.payload` (`>= 32` bytes, shifted by the 23-byte AACP + `SensorDataWX` prefix):**
 *   - `20..21`: `orientation1` (`43 - 23`)
 *   - `22..23`: `orientation2` (`45 - 23`)
 *   - `24..25`: `orientation3` (`47 - 23`)
 *   - `28..29`: `horizAccel` (`51 - 23`)
 *   - `30..31`: `vertAccel` (`53 - 23`)
 */
object MotionReportParser {

    private const val FULL_HEADER_SHIFT = 23
    private const val FULL_PACKET_MIN_SIZE = 55
    private const val INNER_PAYLOAD_MIN_SIZE = FULL_PACKET_MIN_SIZE - FULL_HEADER_SHIFT // 32

    private const val FULL_ORIENTATION_1_OFFSET = 43
    private const val FULL_ORIENTATION_2_OFFSET = 45
    private const val FULL_ORIENTATION_3_OFFSET = 47
    private const val FULL_HORIZ_ACCEL_OFFSET = 51
    private const val FULL_VERT_ACCEL_OFFSET = 53

    /**
     * Parses either a full 55+ byte motion report (offsets `43/45/47/51/53`) or an unwrapped
     * inner `SensorCommand.payload` of `32..54` bytes (offsets `20/22/24/28/30`).
     * Returns `null` on short or truncated input without throwing.
     */
    fun parse(payload: ByteArray, nowElapsedMs: Long = 0L): RtBuddyEvent.MotionReading? {
        val startsWithAacpHeader = AacpOpcodes.isMessageHeader(payload, 0)
        if (startsWithAacpHeader) {
            if (payload.size < FULL_PACKET_MIN_SIZE) return null
            return extractReading(payload, baseShift = 0, nowElapsedMs = nowElapsedMs)
        }
        return when {
            payload.size >= FULL_PACKET_MIN_SIZE -> extractReading(payload, baseShift = 0, nowElapsedMs = nowElapsedMs)
            payload.size >= INNER_PAYLOAD_MIN_SIZE -> extractReading(
                payload,
                baseShift = -FULL_HEADER_SHIFT,
                nowElapsedMs = nowElapsedMs
            )
            else -> null
        }
    }

    /**
     * Parses an already-unwrapped `SensorCommand.payload` (including 58-byte `DEVMOTION6` inner
     * payloads) using inner offsets `20/22/24/28/30`. Returns `null` if shorter than 32 bytes.
     */
    fun parseInnerPayload(payload: ByteArray, nowElapsedMs: Long = 0L): RtBuddyEvent.MotionReading? {
        if (payload.size < INNER_PAYLOAD_MIN_SIZE) return null
        return extractReading(payload, baseShift = -FULL_HEADER_SHIFT, nowElapsedMs = nowElapsedMs)
    }

    private fun extractReading(
        bytes: ByteArray,
        baseShift: Int,
        nowElapsedMs: Long
    ): RtBuddyEvent.MotionReading = RtBuddyEvent.MotionReading(
        orientation1 = LittleEndian.readInt16(bytes, FULL_ORIENTATION_1_OFFSET + baseShift),
        orientation2 = LittleEndian.readInt16(bytes, FULL_ORIENTATION_2_OFFSET + baseShift),
        orientation3 = LittleEndian.readInt16(bytes, FULL_ORIENTATION_3_OFFSET + baseShift),
        horizAccel = LittleEndian.readInt16(bytes, FULL_HORIZ_ACCEL_OFFSET + baseShift),
        vertAccel = LittleEndian.readInt16(bytes, FULL_VERT_ACCEL_OFFSET + baseShift),
        receivedAtElapsedMs = nowElapsedMs
    )
}
