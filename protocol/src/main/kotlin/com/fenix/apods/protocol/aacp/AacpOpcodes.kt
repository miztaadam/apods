package com.fenix.apods.protocol.aacp

/** Typed enumeration of AACP message opcodes (`raw[4]` under header `04 00 04 00`). */
enum class AacpOpcode(val wireByte: Byte) {
    CAPABILITIES(0x02),
    BATTERY_INFO(0x04),
    EAR_DETECTION(0x06),
    BUD_ROLE(0x08),
    CONTROL_COMMAND(0x09),
    REQUEST_NOTIFICATIONS(0x0F),
    BUDDY_COMMAND(0x17),
    STEM_PRESS(0x19),
    RENAME(0x1A),
    INFORMATION(0x1D),
    SET_COUNTRY_CODE(0x29),
    MAGIC_KEYS_REQUEST(0x30),
    MAGIC_KEYS_RESPONSE(0x31),
    CONVERSATION_AWARENESS(0x4B),
    SOURCE_FEATURE_CAPABILITIES(0x4D),
    HEADPHONE_ACCOMMODATION(0x53),
    SLEEP_DETECTION_UPDATE(0x57),
    MICROPHONE_STREAM(0x58),
    CUSTOM_EQ(0x63);

    companion object {
        fun fromWireByte(value: Byte): AacpOpcode? = entries.firstOrNull { it.wireByte == value }
    }
}

/** AACP transport constants, packet headers, and byte-level opcode constants. */
object AacpOpcodes {
    const val PSM_AACP: Int = 0x1001
    const val UUID_AACP: String = "74ec2172-0bad-4d01-8f77-997b2be0722a"
    const val HEADER_SIZE: Int = 4
    const val MIN_PACKET_SIZE: Int = 6

    const val CAPABILITIES: Byte = 0x02
    const val BATTERY_INFO: Byte = 0x04
    const val EAR_DETECTION: Byte = 0x06
    const val BUD_ROLE: Byte = 0x08
    const val CONTROL_COMMAND: Byte = 0x09
    const val REQUEST_NOTIFICATIONS: Byte = 0x0F
    const val BUDDY_COMMAND: Byte = 0x17
    const val STEM_PRESS: Byte = 0x19
    const val RENAME: Byte = 0x1A
    const val INFORMATION: Byte = 0x1D
    const val SET_COUNTRY_CODE: Byte = 0x29
    const val MAGIC_KEYS_REQUEST: Byte = 0x30
    const val MAGIC_KEYS_RESPONSE: Byte = 0x31
    const val CONVERSATION_AWARENESS: Byte = 0x4B
    const val SOURCE_FEATURE_CAPABILITIES: Byte = 0x4D
    const val HEADPHONE_ACCOMMODATION: Byte = 0x53
    const val SLEEP_DETECTION_UPDATE: Byte = 0x57
    const val MICROPHONE_STREAM: Byte = 0x58
    const val CUSTOM_EQ: Byte = 0x63

    fun messageHeader(): ByteArray = byteArrayOf(0x04, 0x00, 0x04, 0x00)

    fun connectHeader(): ByteArray = byteArrayOf(0x00, 0x00, 0x04, 0x00)

    fun isMessageHeader(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || offset + HEADER_SIZE > bytes.size) return false
        return bytes[offset] == 0x04.toByte() &&
            bytes[offset + 1] == 0x00.toByte() &&
            bytes[offset + 2] == 0x04.toByte() &&
            bytes[offset + 3] == 0x00.toByte()
    }

    fun isConnectHeader(bytes: ByteArray, offset: Int = 0): Boolean {
        if (offset < 0 || offset + HEADER_SIZE > bytes.size) return false
        return bytes[offset] == 0x00.toByte() &&
            bytes[offset + 1] == 0x00.toByte() &&
            bytes[offset + 2] == 0x04.toByte() &&
            bytes[offset + 3] == 0x00.toByte()
    }

    fun isAnyHeader(bytes: ByteArray, offset: Int = 0): Boolean =
        isMessageHeader(bytes, offset) || isConnectHeader(bytes, offset)
}
