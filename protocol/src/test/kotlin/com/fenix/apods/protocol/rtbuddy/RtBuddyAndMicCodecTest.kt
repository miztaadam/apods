package com.fenix.apods.protocol.rtbuddy

import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpFramer
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.aacp.MicAccessUnit
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.rtbuddy.proto.SensorCommand
import com.fenix.apods.protocol.rtbuddy.proto.SensorDataWX
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import com.fenix.apods.protocol.rtbuddy.proto.SensorTypeAck
import com.google.protobuf.ByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RtBuddyAndMicCodecTest {

    @Test
    fun testEncodeHeartRateStartAndStopIntervalMicrosLE() {
        assertEquals(0x00100000u, RtBuddyCodec.SENSOR_DATA_WX_DESCRIPTOR)

        val startPacket = RtBuddyCodec.encodeSetReportInterval(
            service = SensorServiceType.HEARTRATE_COMMAND,
            intervalMicros = 1_000_000L,
            seq = 1
        )
        assertTrue(startPacket.size > 12)
        assertArrayEquals(
            hex("04000400170000001000"),
            startPacket.copyOfRange(0, 10)
        )
        val startProtoLen = readUInt16Le(startPacket, 10)
        assertEquals(startPacket.size - 12, startProtoLen)

        val startProto = SensorDataWX.parseFrom(startPacket.copyOfRange(12, startPacket.size))
        assertEquals(1, startProto.seq)
        assertTrue(startProto.hasServiceSettings())
        assertEquals(SensorServiceType.HEARTRATE_COMMAND, startProto.serviceSettings.service)
        assertEquals(2, startProto.serviceSettings.setting)
        assertArrayEquals(
            byteArrayOf(0x01, 0x40, 0x42, 0x0F, 0x00),
            startProto.serviceSettings.configuration.toByteArray()
        )

        val stopPacket = RtBuddyCodec.encodeSetReportInterval(
            service = SensorServiceType.HEARTRATE_COMMAND,
            intervalMicros = 0L,
            seq = 2
        )
        assertArrayEquals(
            hex("04000400170000001000"),
            stopPacket.copyOfRange(0, 10)
        )
        val stopProto = SensorDataWX.parseFrom(stopPacket.copyOfRange(12, stopPacket.size))
        assertEquals(2, stopProto.seq)
        assertArrayEquals(
            byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00),
            stopProto.serviceSettings.configuration.toByteArray()
        )

        assertEquals(SensorServiceType.HEARTRATE_COMMAND, RtBuddyCodec.selectHeartRateService("9.0.0"))
        assertEquals(SensorServiceType.HEARTRATE_COMMAND, RtBuddyCodec.selectHeartRateService("10.1.0"))
        assertEquals(SensorServiceType.HEARTRATE, RtBuddyCodec.selectHeartRateService("8.4.0"))
        assertEquals(SensorServiceType.HEARTRATE, RtBuddyCodec.selectHeartRateService(""))

        assertEquals(SensorServiceType.DEVMOTION6, RtBuddyCodec.selectMotionService("9.0.0"))
        assertEquals(SensorServiceType.DEVMOTION6, RtBuddyCodec.selectMotionService("8.0.0"))
        assertEquals(SensorServiceType.ACTIVITY, RtBuddyCodec.selectMotionService("7.2.1"))
        assertEquals(SensorServiceType.DEVMOTION6, RtBuddyCodec.selectMotionService(""))
    }

    @Test
    fun testDecodeHeartRateV2ValidAndInvalidFlagSkipped() {
        val validPayload = ByteArray(18)
        validPayload[1] = 76.toByte()
        validPayload[17] = 0x00
        assertEquals(
            RtBuddyEvent.HeartRateReading(bpm = 76, receivedAtElapsedMs = 5_000L),
            HeartRateParser.parse(validPayload, nowElapsedMs = 5_000L)
        )

        // Unsigned BPM > 127 within 30..240
        val highValid = ByteArray(18).apply {
            this[1] = 200.toByte()
            this[17] = 0x00
        }
        assertEquals(
            RtBuddyEvent.HeartRateReading(bpm = 200, receivedAtElapsedMs = 6_000L),
            HeartRateParser.parse(highValid, nowElapsedMs = 6_000L)
        )

        // Non-zero status/invalid flag skipped
        val invalidFlag = validPayload.copyOf().apply { this[17] = 0x01 }
        assertNull(HeartRateParser.parse(invalidFlag, nowElapsedMs = 5_000L))

        val negativeByteFlag = validPayload.copyOf().apply { this[17] = 0xFF.toByte() }
        assertNull(HeartRateParser.parse(negativeByteFlag, nowElapsedMs = 5_000L))

        // Out-of-range BPM skipped
        val zeroBpm = ByteArray(18).apply {
            this[1] = 0
            this[17] = 0x00
        }
        assertNull(HeartRateParser.parse(zeroBpm, nowElapsedMs = 5_000L))

        val tooHighBpm = ByteArray(18).apply {
            this[1] = 241.toByte()
            this[17] = 0x00
        }
        assertNull(HeartRateParser.parse(tooHighBpm, nowElapsedMs = 5_000L))

        // Wrong payload size skipped
        assertNull(HeartRateParser.parse(ByteArray(17), nowElapsedMs = 5_000L))
        assertNull(HeartRateParser.parse(ByteArray(19), nowElapsedMs = 5_000L))

        // Invalid HEARTRATEv2 inside SensorDataWX returns Unknown (never emits invalid BPM)
        val wrappedInvalid = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(9)
                .setCommand(
                    SensorCommand.newBuilder()
                        .setService(SensorServiceType.HEARTRATEv2)
                        .setPayload(ByteString.copyFrom(invalidFlag))
                )
                .build()
        )
        assertTrue(RtBuddyCodec.decode(wrappedInvalid, nowElapsedMs = 5_000L) is RtBuddyEvent.Unknown)
    }

    @Test
    fun testDecodeMotionReportExtractsOrientationAndAccelAndRejectsShortPayload() {
        // 1) Full 55+ byte motion report (standard AACP offsets 43/45/47/51/53)
        val fullReport = ByteArray(56)
        fullReport[0] = 0x04
        fullReport[2] = 0x04
        fullReport[4] = 0x17
        writeInt16Le(fullReport, 43, (-1234).toShort())
        writeInt16Le(fullReport, 45, 16000.toShort())
        writeInt16Le(fullReport, 47, (-32000).toShort())
        writeInt16Le(fullReport, 51, 412.toShort())
        writeInt16Le(fullReport, 53, (-980).toShort())

        assertEquals(
            RtBuddyEvent.MotionReading(
                orientation1 = -1234,
                orientation2 = 16000,
                orientation3 = -32000,
                horizAccel = 412,
                vertAccel = -980,
                receivedAtElapsedMs = 9_999L
            ),
            MotionReportParser.parse(fullReport, nowElapsedMs = 9_999L)
        )

        // 2) Inner SensorCommand.payload (32..54 bytes, offsets 20/22/24/28/30 = full - 23)
        val innerPayload = ByteArray(36)
        innerPayload[0] = 0x01
        writeInt16Le(innerPayload, 20, 2500.toShort())
        writeInt16Le(innerPayload, 22, (-4100).toShort())
        writeInt16Le(innerPayload, 24, 8200.toShort())
        writeInt16Le(innerPayload, 28, (-150).toShort())
        writeInt16Le(innerPayload, 30, 330.toShort())

        assertEquals(
            RtBuddyEvent.MotionReading(
                orientation1 = 2500,
                orientation2 = -4100,
                orientation3 = 8200,
                horizAccel = -150,
                vertAccel = 330,
                receivedAtElapsedMs = 11_111L
            ),
            MotionReportParser.parse(innerPayload, nowElapsedMs = 11_111L)
        )

        // 3) Real 58-byte DEVMOTION6 inner payload inside SensorDataWX (offsets 20/22/24/28/30)
        val devMotion58 = ByteArray(58).apply {
            this[0] = 0x01
            writeInt16Le(this, 20, 100.toShort())
            writeInt16Le(this, 22, 200.toShort())
            writeInt16Le(this, 24, (-300).toShort())
            writeInt16Le(this, 28, 45.toShort())
            writeInt16Le(this, 30, (-65).toShort())
        }
        val wrappedMotion = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(7)
                .setCommand(
                    SensorCommand.newBuilder()
                        .setService(SensorServiceType.DEVMOTION6)
                        .setPayload(ByteString.copyFrom(devMotion58))
                )
                .build()
        )
        assertEquals(
            RtBuddyEvent.MotionReading(
                orientation1 = 100,
                orientation2 = 200,
                orientation3 = -300,
                horizAccel = 45,
                vertAccel = -65,
                receivedAtElapsedMs = 22_222L
            ),
            RtBuddyCodec.decode(wrappedMotion, nowElapsedMs = 22_222L)
        )

        // 4) Short / truncated payloads rejected safely
        assertNull(MotionReportParser.parse(ByteArray(0), nowElapsedMs = 0L))
        assertNull(MotionReportParser.parse(ByteArray(31), nowElapsedMs = 0L))
        val truncatedFullPacket = ByteArray(54).apply {
            this[0] = 0x04
            this[2] = 0x04
            this[4] = 0x17
        }
        assertNull(MotionReportParser.parse(truncatedFullPacket, nowElapsedMs = 0L))
    }

    @Test
    fun testParseMicrophoneStreamMultipleAccessUnitsAndHandlesTruncatedTail() {
        assertArrayEquals(
            hex("04000400580000000900000182000000049600"),
            MicrophoneFrameParser.encodeStartStream()
        )
        assertArrayEquals(
            hex("040004005800000002000301"),
            MicrophoneFrameParser.encodeStopStream()
        )

        val unit1Bytes = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte())
        val unit2Bytes = ByteArray(150) { (it and 0xFF).toByte() } // exercises unsigned len > 127
        val packet = buildMicAudioPacket(
            listOf(
                MicAccessUnit(0x12345678u, unit1Bytes),
                MicAccessUnit(0x90ABCDEFu, unit2Bytes)
            )
        )

        val parsed = MicrophoneFrameParser.parseFrames(packet)
        assertEquals(2, parsed.size)
        assertEquals(MicAccessUnit(0x12345678u, unit1Bytes), parsed[0])
        assertEquals(MicAccessUnit(0x90ABCDEFu, unit2Bytes), parsed[1])

        // Truncated 3rd access unit header/payload tail must be ignored without throwing
        val truncatedTail = packet + byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x0A, 0x01, 0x02)
        val parsedWithTruncatedTail = MicrophoneFrameParser.parseFrames(truncatedTail)
        assertEquals(parsed, parsedWithTruncatedTail)

        // Short packet, wrong opcode, or non-audio subheader returns empty list
        assertTrue(MicrophoneFrameParser.parseFrames(ByteArray(21)).isEmpty())
        assertTrue(MicrophoneFrameParser.parseFrames(packet.copyOf().apply { this[4] = 0x17 }).isEmpty())
        assertTrue(MicrophoneFrameParser.parseFrames(packet.copyOf().apply { this[6] = 0x00 }).isEmpty())
        assertTrue(MicrophoneFrameParser.parseFrames(packet.copyOf().apply { this[7] = 0x02 }).isEmpty())
    }

    @Test
    fun testAacpPacketCodecDispatchesBuddyCommandAndMicrophoneStream() {
        // 1) Start ACK
        val startAckPacket = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(3)
                .setStartAck(SensorTypeAck.newBuilder().setService(SensorServiceType.HEARTRATE_COMMAND))
                .build()
        )
        assertEquals(
            AacpEvent.RtBuddyReceived(RtBuddyEvent.Ack(SensorServiceType.HEARTRATE_COMMAND, isStartAck = true)),
            AacpPacketCodec.decode(startAckPacket, nowElapsedMs = 42L)
        )

        // 2) Command ACK
        val cmdAckPacket = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(4)
                .setCommandAck(SensorTypeAck.newBuilder().setService(SensorServiceType.DEVMOTION6))
                .build()
        )
        assertEquals(
            AacpEvent.RtBuddyReceived(RtBuddyEvent.Ack(SensorServiceType.DEVMOTION6, isStartAck = false)),
            AacpPacketCodec.decode(cmdAckPacket, nowElapsedMs = 43L)
        )

        // 3) HeartRate Reading via AacpPacketCodec.decode (including payload-without-AACP-header directly on RtBuddyCodec)
        val hrPayload = ByteArray(18).apply {
            this[1] = 72
            this[17] = 0
        }
        val hrPacket = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(5)
                .setCommand(
                    SensorCommand.newBuilder()
                        .setService(SensorServiceType.HEARTRATEv2)
                        .setPayload(ByteString.copyFrom(hrPayload))
                )
                .build()
        )
        assertEquals(
            AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(bpm = 72, receivedAtElapsedMs = 7_777L)),
            AacpPacketCodec.decode(hrPacket, nowElapsedMs = 7_777L)
        )
        assertEquals(
            RtBuddyEvent.HeartRateReading(bpm = 72, receivedAtElapsedMs = 7_777L),
            RtBuddyCodec.decode(hrPacket.copyOfRange(6, hrPacket.size), nowElapsedMs = 7_777L)
        )

        // 4) Truncated & corrupt BUDDY_COMMAND never throw
        val truncatedBuddy = hex("04000400170000001000FF000801")
        assertTrue(AacpPacketCodec.decode(truncatedBuddy) is AacpEvent.Unknown)
        assertTrue(RtBuddyCodec.decode(truncatedBuddy) is RtBuddyEvent.Unknown)

        val corruptProto = hex("040004001700000010000300FFFFFF")
        assertTrue(RtBuddyCodec.decode(corruptProto) is RtBuddyEvent.Unknown)

        val unknownServicePacket = wrapBuddyProto(
            SensorDataWX.newBuilder()
                .setSeq(11)
                .setCommand(
                    SensorCommand.newBuilder()
                        .setService(SensorServiceType.NEO)
                        .setPayload(ByteString.copyFrom(byteArrayOf(0x01, 0x02)))
                )
                .build()
        )
        assertTrue(RtBuddyCodec.decode(unknownServicePacket) is RtBuddyEvent.Unknown)

        // 5) MICROPHONE_STREAM dispatched through AacpFramer -> AacpPacketCodec.decode
        val unit1 = MicAccessUnit(1000u, byteArrayOf(0x10, 0x20, 0x30))
        val unit2 = MicAccessUnit(1020u, byteArrayOf(0x40, 0x50))
        val micPacket = buildMicAudioPacket(listOf(unit1, unit2))

        val framer = AacpFramer()
        val frames = framer.feed(hrPacket + micPacket)
        assertEquals(2, frames.size)
        assertEquals(
            AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(bpm = 72, receivedAtElapsedMs = 100L)),
            AacpPacketCodec.decode(frames[0], nowElapsedMs = 100L)
        )
        assertEquals(
            AacpEvent.MicrophoneFrames(listOf(unit1, unit2)),
            AacpPacketCodec.decode(frames[1], nowElapsedMs = 100L)
        )
    }

    private fun wrapBuddyProto(proto: SensorDataWX): ByteArray {
        val protoBytes = proto.toByteArray()
        val out = ByteArray(12 + protoBytes.size)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = 0x17
        // 0x00100000u in LE: 00 00 10 00
        out[6] = 0x00
        out[7] = 0x00
        out[8] = 0x10
        out[9] = 0x00
        out[10] = (protoBytes.size and 0xFF).toByte()
        out[11] = ((protoBytes.size ushr 8) and 0xFF).toByte()
        protoBytes.copyInto(out, destinationOffset = 12)
        return out
    }

    private fun buildMicAudioPacket(units: List<MicAccessUnit>): ByteArray {
        val unitsSize = units.sumOf { 5 + it.aacEldBytes.size }
        val totalSize = 22 + unitsSize
        val out = ByteArray(totalSize)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = 0x58
        out[6] = 0x01
        out[7] = 0x00
        // Bytes [8..9] hold length after byte 9 so AacpFramer splits MICROPHONE_STREAM cleanly.
        val bodyLen = totalSize - 10
        out[8] = (bodyLen and 0xFF).toByte()
        out[9] = ((bodyLen ushr 8) and 0xFF).toByte()

        var pos = 22
        for (unit in units) {
            val ts = unit.timestamp.toInt()
            out[pos] = (ts and 0xFF).toByte()
            out[pos + 1] = ((ts ushr 8) and 0xFF).toByte()
            out[pos + 2] = ((ts ushr 16) and 0xFF).toByte()
            out[pos + 3] = ((ts ushr 24) and 0xFF).toByte()
            out[pos + 4] = unit.aacEldBytes.size.toByte()
            unit.aacEldBytes.copyInto(out, destinationOffset = pos + 5)
            pos += 5 + unit.aacEldBytes.size
        }
        return out
    }

    private fun readUInt16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun writeInt16Le(dest: ByteArray, offset: Int, value: Short) {
        val bits = value.toInt()
        dest[offset] = (bits and 0xFF).toByte()
        dest[offset + 1] = ((bits ushr 8) and 0xFF).toByte()
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
