package com.fenix.apods.protocol.rtbuddy

import com.fenix.apods.protocol.LittleEndian
import com.fenix.apods.protocol.aacp.AacpOpcodes
import com.fenix.apods.protocol.rtbuddy.proto.SensorDataWX
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceSetting
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import com.google.protobuf.ByteString
import com.google.protobuf.InvalidProtocolBufferException

/** Typed events decoded from AACP `BUDDY_COMMAND` (`0x17`) / `RTBuddy` `SensorDataWX` frames. */
sealed interface RtBuddyEvent {

    data class HeartRateReading(
        val bpm: Int,
        val receivedAtElapsedMs: Long
    ) : RtBuddyEvent

    data class MotionReading(
        val orientation1: Short,
        val orientation2: Short,
        val orientation3: Short,
        val horizAccel: Short,
        val vertAccel: Short,
        val receivedAtElapsedMs: Long
    ) : RtBuddyEvent

    data class Ack(
        val service: SensorServiceType,
        val isStartAck: Boolean
    ) : RtBuddyEvent

    data class Unknown(
        val descriptor: UInt,
        val rawPayload: ByteArray
    ) : RtBuddyEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Unknown) return false
            return descriptor == other.descriptor && rawPayload.contentEquals(other.rawPayload)
        }

        override fun hashCode(): Int {
            var result = descriptor.hashCode()
            result = 31 * result + rawPayload.contentHashCode()
            return result
        }
    }
}

/**
 * Pure-Kotlin encoder and decoder for AACP `BUDDY_COMMAND` (`0x17`) `RTBuddy` `SensorDataWX` frames.
 *
 * Frame layout:
 * `04 00 04 00 17 00` (6-byte AACP header) + `00 00 10 00` (4-byte LE descriptor `0x00100000u`)
 * + `uint16LE(protoBytes.size)` (2 bytes) + `SensorDataWX` protobuf bytes.
 */
object RtBuddyCodec {

    /** Little-endian descriptor (`00 00 10 00`) identifying `SensorDataWX` payloads inside `0x17`. */
    val SENSOR_DATA_WX_DESCRIPTOR: UInt = 0x00100000u

    private const val AACP_HEADER_SIZE = 6
    private const val RTBUDDY_SUBHEADER_SIZE = 6
    private const val REPORT_INTERVAL_SETTING = 2
    private const val REPORT_INTERVAL_CONFIG_FLAG: Byte = 0x01
    private val MAJOR_VERSION_REGEX = Regex("\\d+")

    /**
     * Encodes a `SensorDataWX` `service_settings` packet to configure a sensor reporting interval
     * (e.g., `1_000_000L` us to start 1 Hz heart-rate updates, `0L` to stop).
     */
    fun encodeSetReportInterval(
        service: SensorServiceType,
        intervalMicros: Long,
        seq: Int = 1
    ): ByteArray {
        val config = byteArrayOf(
            REPORT_INTERVAL_CONFIG_FLAG,
            (intervalMicros and 0xFFL).toByte(),
            ((intervalMicros ushr 8) and 0xFFL).toByte(),
            ((intervalMicros ushr 16) and 0xFFL).toByte(),
            ((intervalMicros ushr 24) and 0xFFL).toByte()
        )
        val setting = SensorServiceSetting.newBuilder()
            .setService(service)
            .setSetting(REPORT_INTERVAL_SETTING)
            .setConfiguration(ByteString.copyFrom(config))
            .build()
        val protoBytes = SensorDataWX.newBuilder()
            .setSeq(seq)
            .setServiceSettings(setting)
            .build()
            .toByteArray()

        val out = ByteArray(AACP_HEADER_SIZE + RTBUDDY_SUBHEADER_SIZE + protoBytes.size)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = AacpOpcodes.BUDDY_COMMAND
        LittleEndian.writeUInt32(out, 6, SENSOR_DATA_WX_DESCRIPTOR)
        out[10] = (protoBytes.size and 0xFF).toByte()
        out[11] = ((protoBytes.size ushr 8) and 0xFF).toByte()
        protoBytes.copyInto(out, destinationOffset = AACP_HEADER_SIZE + RTBUDDY_SUBHEADER_SIZE)
        return out
    }

    /** Selects `HEARTRATE_COMMAND` (84) for firmware `version3` major >= 9, else `HEARTRATE` (19). */
    fun selectHeartRateService(version3: String): SensorServiceType =
        if (parseMajorVersion(version3) >= 9) {
            SensorServiceType.HEARTRATE_COMMAND
        } else {
            SensorServiceType.HEARTRATE
        }

    /** Selects `DEVMOTION6` (16) for firmware `version3` major >= 8, else `ACTIVITY` (14). */
    fun selectMotionService(version3: String): SensorServiceType =
        if (parseMajorVersion(version3) >= 8) {
            SensorServiceType.DEVMOTION6
        } else {
            SensorServiceType.ACTIVITY
        }

    /**
     * Decodes a complete `04 00 04 00 17 00 ...` AACP frame or stripped `[desc4][len2][proto]`
     * payload into an [RtBuddyEvent]. Never throws on truncated or invalid protobuf bytes.
     */
    fun decode(aacpPacketOrPayload: ByteArray, nowElapsedMs: Long = 0L): RtBuddyEvent {
        val offset = if (hasBuddyAacpHeader(aacpPacketOrPayload)) AACP_HEADER_SIZE else 0
        if (aacpPacketOrPayload.size - offset < 4) {
            return RtBuddyEvent.Unknown(0u, aacpPacketOrPayload.copyOf())
        }
        val descriptor = LittleEndian.readUInt32(aacpPacketOrPayload, offset)
        if (aacpPacketOrPayload.size - offset < RTBUDDY_SUBHEADER_SIZE) {
            return RtBuddyEvent.Unknown(
                descriptor,
                aacpPacketOrPayload.copyOfRange(offset + 4, aacpPacketOrPayload.size)
            )
        }

        val payloadLen = LittleEndian.readUInt16(aacpPacketOrPayload, offset + 4)
        val payloadStart = offset + RTBUDDY_SUBHEADER_SIZE
        val payloadEnd = payloadStart + payloadLen
        if (payloadEnd > aacpPacketOrPayload.size) {
            return RtBuddyEvent.Unknown(
                descriptor,
                aacpPacketOrPayload.copyOfRange(payloadStart, aacpPacketOrPayload.size)
            )
        }

        val body = aacpPacketOrPayload.copyOfRange(payloadStart, payloadEnd)
        if (descriptor != SENSOR_DATA_WX_DESCRIPTOR) {
            return RtBuddyEvent.Unknown(descriptor, body)
        }

        val message = try {
            SensorDataWX.parseFrom(body)
        } catch (_: InvalidProtocolBufferException) {
            return RtBuddyEvent.Unknown(descriptor, body)
        }

        return when {
            message.hasCommand() -> decodeSensorCommand(message, descriptor, body, nowElapsedMs)
            message.hasStartAck() -> RtBuddyEvent.Ack(message.startAck.service, isStartAck = true)
            message.hasCommandAck() -> RtBuddyEvent.Ack(message.commandAck.service, isStartAck = false)
            else -> RtBuddyEvent.Unknown(descriptor, body)
        }
    }

    private fun decodeSensorCommand(
        message: SensorDataWX,
        descriptor: UInt,
        rawProto: ByteArray,
        nowElapsedMs: Long
    ): RtBuddyEvent {
        val command = message.command
        val payload = command.payload.toByteArray()
        return when (command.service) {
            SensorServiceType.HEARTRATE,
            SensorServiceType.HEARTRATEv2 ->
                HeartRateParser.parse(payload, nowElapsedMs) ?: RtBuddyEvent.Unknown(descriptor, rawProto)

            SensorServiceType.DEVMOTION6,
            SensorServiceType.ACTIVITY,
            SensorServiceType.CMA ->
                MotionReportParser.parseInnerPayload(payload, nowElapsedMs)
                    ?: RtBuddyEvent.Unknown(descriptor, rawProto)

            else -> RtBuddyEvent.Unknown(descriptor, rawProto)
        }
    }

    private fun hasBuddyAacpHeader(bytes: ByteArray): Boolean =
        bytes.size >= AACP_HEADER_SIZE &&
            AacpOpcodes.isMessageHeader(bytes, 0) &&
            bytes[4] == AacpOpcodes.BUDDY_COMMAND &&
            bytes[5] == 0x00.toByte()

    private fun parseMajorVersion(version3: String): Int {
        val normalized = version3.ifBlank { "8" }
        return MAJOR_VERSION_REGEX.find(normalized)?.value?.toIntOrNull() ?: 8
    }
}
