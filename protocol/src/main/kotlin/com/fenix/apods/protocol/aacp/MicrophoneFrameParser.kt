package com.fenix.apods.protocol.aacp

import com.fenix.apods.protocol.LittleEndian

/** Single 64kHz mono AAC-ELD access unit extracted from an AACP `MICROPHONE_STREAM` (`0x58`) frame. */
data class MicAccessUnit(
    val timestamp: UInt,
    val aacEldBytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MicAccessUnit) return false
        return timestamp == other.timestamp && aacEldBytes.contentEquals(other.aacEldBytes)
    }

    override fun hashCode(): Int {
        var result = timestamp.hashCode()
        result = 31 * result + aacEldBytes.contentHashCode()
        return result
    }
}

/**
 * Pure-Kotlin encoder and parser for AACP `MICROPHONE_STREAM` (`0x58`) 64kHz AAC-ELD mic frames.
 */
object MicrophoneFrameParser {

    private const val MIN_AUDIO_PACKET_SIZE = 22
    private const val ACCESS_UNIT_HEADER_SIZE = 5

    /** Encodes the start-microphone-stream command (`04 00 04 00 58 00 ...`). */
    fun encodeStartStream(): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.MICROPHONE_STREAM, 0x00,
        0x00, 0x00, 0x09, 0x00,
        0x00, 0x01, 0x82.toByte(), 0x00, 0x00, 0x00, 0x04, 0x96.toByte(), 0x00
    )

    /** Encodes the stop-microphone-stream command (`04 00 04 00 58 00 00 00 02 00 03 01`). */
    fun encodeStopStream(): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.MICROPHONE_STREAM, 0x00,
        0x00, 0x00, 0x02, 0x00, 0x03, 0x01
    )

    /**
     * Parses zero or more [MicAccessUnit] records starting at byte offset 22 of an AACP
     * `MICROPHONE_STREAM` audio frame (`[ts: LE UInt32][len: UInt8][aacEldBytes]`).
     * Safely stops before any truncated tail without throwing.
     */
    fun parseFrames(aacpPacket: ByteArray): List<MicAccessUnit> {
        if (aacpPacket.size < MIN_AUDIO_PACKET_SIZE) return emptyList()
        if (!AacpOpcodes.isMessageHeader(aacpPacket, 0)) return emptyList()
        if (aacpPacket[4] != AacpOpcodes.MICROPHONE_STREAM || aacpPacket[5] != 0x00.toByte()) {
            return emptyList()
        }
        if (aacpPacket[6] != 0x01.toByte() || aacpPacket[7] != 0x00.toByte()) {
            return emptyList()
        }

        val units = ArrayList<MicAccessUnit>()
        var offset = MIN_AUDIO_PACKET_SIZE
        while (offset + ACCESS_UNIT_HEADER_SIZE <= aacpPacket.size) {
            val timestamp = LittleEndian.readUInt32(aacpPacket, offset)
            val len = aacpPacket[offset + 4].toInt() and 0xFF
            val dataStart = offset + ACCESS_UNIT_HEADER_SIZE
            val dataEnd = dataStart + len
            if (dataEnd > aacpPacket.size) break
            units.add(
                MicAccessUnit(
                    timestamp = timestamp,
                    aacEldBytes = aacpPacket.copyOfRange(dataStart, dataEnd)
                )
            )
            offset = dataEnd
        }
        return units
    }
}
