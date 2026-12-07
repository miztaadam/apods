package com.fenix.apods.protocol.aacp

import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import com.fenix.apods.protocol.model.PodSide
import com.fenix.apods.protocol.model.StemPressEvent
import com.fenix.apods.protocol.model.StemPressType
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AacpFramerAndCodecTest {

    @Test
    fun testFramerSplitsCoalescedPacketsAndReassemblesFragmentedPacket() {
        val framer = AacpFramer()
        val packet1 = AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.ANC)
        val packet2 = AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, ListeningMode.TRANSPARENCY)
        val packet3 = hex("04000400040003020164020104016301010801110201")

        // Feed 2 coalesced frames + first half of packet3 in chunk 1
        val splitPoint = 9
        val chunk1 = packet1 + packet2 + packet3.copyOfRange(0, splitPoint)
        val firstBatch = framer.feed(chunk1)

        assertEquals(2, firstBatch.size)
        assertArrayEquals(packet1, firstBatch[0])
        assertArrayEquals(packet2, firstBatch[1])

        // Feed remaining bytes of packet3 in chunk 2
        val chunk2 = packet3.copyOfRange(splitPoint, packet3.size)
        val secondBatch = framer.feed(chunk2)

        assertEquals(1, secondBatch.size)
        assertArrayEquals(packet3, secondBatch[0])
    }

    @Test
    fun testFramerHandlesConnectHeaderByteByByteAndVariableLengthFlush() {
        val framer = AacpFramer()
        val connectPacket = AacpPacketCodec.encodeHandshake(0x03)
        val infoPacket = buildInformationPacket(
            name = "Alex's Pro 3",
            modelNumber = "A3063",
            manufacturer = "Apple Inc.",
            serialNumber = "SERIAL123",
            fw1 = "9A100",
            fw2 = "9A100",
            hwRev = "1.0.0",
            updaterId = "174.1.0",
            leftSerial = "LEFT123",
            rightSerial = "RIGHT123",
            version3 = "9.0.0"
        )
        val stemPacket = hex("0400040019000501")

        // Feed connect + info coalesced with stemPacket, 3 bytes at a time
        val stream = byteArrayOf(0xFF.toByte(), 0xEE.toByte()) + connectPacket + infoPacket + stemPacket
        val collected = mutableListOf<ByteArray>()
        var offset = 0
        while (offset < stream.size) {
            val end = minOf(offset + 3, stream.size)
            collected += framer.feed(stream.copyOfRange(offset, end))
            offset = end
        }
        collected += framer.flushPending()

        assertEquals(3, collected.size)
        assertArrayEquals(connectPacket, collected[0])
        assertArrayEquals(infoPacket, collected[1])
        assertArrayEquals(stemPacket, collected[2])

        // Also test flushing a lone variable-length INFORMATION packet with no trailing frame
        framer.reset()
        assertFalse(framer.hasPendingBytes())
        assertTrue(framer.feed(infoPacket).isEmpty())
        assertTrue(framer.hasPendingBytes())
        val flushed = framer.flushPending()
        assertFalse(framer.hasPendingBytes())
        assertEquals(1, flushed.size)
        assertArrayEquals(infoPacket, flushed[0])
    }

    @Test
    fun testFramerRecoversFromCorruptLengthAndCapsBufferWithoutThrowing() {
        val framer = AacpFramer()
        // Corrupt BATTERY_INFO with count = 0xFF (would exceed cap or misalign) followed by valid EAR_DETECTION
        val corrupt = hex("040004000400FF")
        val valid = hex("0400040006000001")

        // Feed huge noise chunk exceeding 64KB, then valid packet
        val noise = ByteArray(70_000) { 0x55 }
        assertTrue(framer.feed(noise).isEmpty())
        val outAfterNoise = framer.feed(valid)
        assertEquals(1, outAfterNoise.size)
        assertArrayEquals(valid, outAfterNoise[0])

        // Corrupt self-describing length followed by valid packet when buffer grows
        framer.reset()
        val hugeBuddy = hex("04000400170001000000FFFF") // payload len 65535 -> exceeds 64KB cap
        framer.feed(hugeBuddy)
        val recovered = framer.feed(valid)
        assertEquals(1, recovered.size)
        assertArrayEquals(valid, recovered[0])

        // Partial fixed packet must NOT be emitted prematurely by flushPending()
        framer.reset()
        assertTrue(framer.feed(corrupt.copyOfRange(0, 6)).isEmpty())
        assertTrue(framer.flushPending().isEmpty())
    }

    @Test
    fun testEncodeAndDecodeListeningModeControlCommand() {
        for (mode in ListeningMode.entries) {
            val encoded = AacpPacketCodec.encodeControlCommand(ControlId.LISTENING_MODE, mode)
            assertEquals(11, encoded.size)
            assertArrayEquals(
                byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x0D, mode.wireByte, 0x00, 0x00, 0x00),
                encoded
            )

            val decoded = AacpPacketCodec.decode(encoded)
            assertTrue(decoded is AacpEvent.ControlCommandReceived)
            val cmd = (decoded as AacpEvent.ControlCommandReceived).command
            assertEquals(ControlId.LISTENING_MODE, cmd.id)
            assertEquals(mode.wireByte, cmd.value[0])
        }
    }

    @Test
    fun testEncodeHandshakeAndSessionSetupPackets() {
        assertArrayEquals(
            hex("00000400010003000000000000000000"),
            AacpPacketCodec.encodeHandshake(0x03)
        )
        assertArrayEquals(
            hex("00000400010002000000000000000000"),
            AacpPacketCodec.encodeHandshake(0x02)
        )
        assertArrayEquals(
            hex("040004004D00D700000000000000"),
            AacpPacketCodec.encodeSourceFeatureCapabilities()
        )
        assertArrayEquals(
            hex("040004000F00FFFFFFFF"),
            AacpPacketCodec.encodeRequestNotifications()
        )
        assertArrayEquals(
            hex("04000400290000FFFFFFFFFFFFFF"),
            AacpPacketCodec.encodeCountryCode()
        )
        assertArrayEquals(
            hex("0400040030000500"),
            AacpPacketCodec.encodeMagicKeysRequest(0x05)
        )
        assertArrayEquals(
            hex("040004000900390F000000"),
            AacpPacketCodec.encodeRawGesturesConfig(single = true, double = true, triple = true, long = true)
        )
        assertArrayEquals(
            hex("0400040009003905000000"),
            AacpPacketCodec.encodeRawGesturesConfig(single = true, double = false, triple = true, long = false)
        )
        assertArrayEquals(
            hex("0400040009003401000000"),
            AacpPacketCodec.encodeControlCommand(ControlId.ALLOW_OFF_OPTION, true)
        )
        assertArrayEquals(
            hex("0400040009003402000000"),
            AacpPacketCodec.encodeControlCommand(ControlId.ALLOW_OFF_OPTION, false)
        )
        assertArrayEquals(
            hex("0400040009002E4B000000"),
            AacpPacketCodec.encodeControlCommand(ControlId.AUTO_ANC_STRENGTH, 75)
        )
        assertArrayEquals(
            hex("040004001A0001050041706F6473"),
            AacpPacketCodec.encodeRename("Apods")
        )
    }

    @Test
    fun testDecodeBatteryInfoPacket() {
        // Spec example: 04000400 0400 03 | 02 01 64 02 01 (RIGHT 100 DISCHARGING) | 04 01 63 01 01 (LEFT 99 CHARGING) | 08 01 11 02 01 (CASE 17 DISCHARGING)
        val packet = hex("04000400040003020164020104016301010801110201")
        val event = AacpPacketCodec.decode(packet, nowElapsedMs = 12_345L) as AacpEvent.BatteryInfo

        assertEquals(3, event.readings.size)
        val byComp = event.readings.associateBy { it.component }
        assertEquals(100, byComp[PodComponent.RIGHT]?.level)
        assertEquals(ChargeStatus.DISCHARGING, byComp[PodComponent.RIGHT]?.status)
        assertEquals(DataSource.AACP, byComp[PodComponent.RIGHT]?.source)
        assertEquals(12_345L, byComp[PodComponent.RIGHT]?.timestampElapsedMs)

        assertEquals(99, byComp[PodComponent.LEFT]?.level)
        assertEquals(ChargeStatus.CHARGING, byComp[PodComponent.LEFT]?.status)

        assertEquals(17, byComp[PodComponent.CASE]?.level)
        assertEquals(ChargeStatus.DISCHARGING, byComp[PodComponent.CASE]?.status)
    }

    @Test
    fun testDecodeBatteryInfoHeldByDynamicEndOfCharge() {
        // Captured from AirPods Pro 3 in the case with Dynamic End of Charge (0x3B) on: both buds
        // sit at 80% with status 0x05. Switching 0x3B off flipped the same buds to 0x01 at once.
        val packet = hex("04000400040003020150050104015005010801480201")
        val event = AacpPacketCodec.decode(packet) as AacpEvent.BatteryInfo
        val byComp = event.readings.associateBy { it.component }

        assertEquals(80, byComp[PodComponent.RIGHT]?.level)
        assertEquals(ChargeStatus.HELD, byComp[PodComponent.RIGHT]?.status)
        assertEquals(80, byComp[PodComponent.LEFT]?.level)
        assertEquals(ChargeStatus.HELD, byComp[PodComponent.LEFT]?.status)
        assertEquals(72, byComp[PodComponent.CASE]?.level)
        assertEquals(ChargeStatus.DISCHARGING, byComp[PodComponent.CASE]?.status)
    }

    @Test
    fun testDecodeEarDetectionSwapsPrimaryLeftRight() {
        // primary = IN_EAR (0x00), secondary = OUT_OF_EAR (0x01)
        val packet = hex("0400040006000001")

        val leftPrimary = AacpPacketCodec.decode(packet, primaryIsLeft = true) as AacpEvent.EarDetection
        assertEquals(EarPlacement.IN_EAR, leftPrimary.left)
        assertEquals(EarPlacement.OUT_OF_EAR, leftPrimary.right)

        val rightPrimary = AacpPacketCodec.decode(packet, primaryIsLeft = false) as AacpEvent.EarDetection
        assertEquals(EarPlacement.OUT_OF_EAR, rightPrimary.left)
        assertEquals(EarPlacement.IN_EAR, rightPrimary.right)

        val inCasePacket = hex("0400040006000200")
        val inCase = AacpPacketCodec.decode(inCasePacket, primaryIsLeft = true) as AacpEvent.EarDetection
        assertEquals(EarPlacement.IN_CASE, inCase.left)
        assertEquals(EarPlacement.IN_EAR, inCase.right)
    }

    @Test
    fun testDecodeInformationStrings() {
        val packet = buildInformationPacket(
            name = "Alex's Pro 3",
            modelNumber = "A3063",
            manufacturer = "Apple Inc.",
            serialNumber = "H0N123456789",
            fw1 = "9A123",
            fw2 = "9A123",
            hwRev = "1.0.0",
            updaterId = "174.1.0",
            leftSerial = "L987654",
            rightSerial = "R987654",
            version3 = "9.1.0"
        )
        val event = AacpPacketCodec.decode(packet) as AacpEvent.DeviceInfo
        assertEquals(
            DeviceMetadata(
                name = "Alex's Pro 3",
                modelNumber = "A3063",
                manufacturer = "Apple Inc.",
                serialNumber = "H0N123456789",
                firmwareVersion1 = "9A123",
                firmwareVersion2 = "9A123",
                hardwareRevision = "1.0.0",
                updaterId = "174.1.0",
                leftSerialNumber = "L987654",
                rightSerialNumber = "R987654",
                version3 = "9.1.0"
            ),
            event.metadata
        )
    }

    @Test
    fun testEncodeDecodeCustomEqAndHeadphoneAccommodation() {
        val eq = CustomEq(enabled = true, low = 80, mid = 55, high = 30)
        val eqBytes = AacpPacketCodec.encodeCustomEq(eq)
        assertEquals(10, eqBytes.size)
        assertEquals(0x02.toByte(), eqBytes[6])
        assertEquals(80.toByte(), eqBytes[7])
        assertEquals(55.toByte(), eqBytes[8])
        assertEquals(30.toByte(), eqBytes[9])

        val decodedEq = AacpPacketCodec.decode(eqBytes) as AacpEvent.CustomEqReceived
        assertEquals(eq, decodedEq.eq)

        val disabledEq = CustomEq(enabled = false, low = 0, mid = 50, high = 100)
        val disabledBytes = AacpPacketCodec.encodeCustomEq(disabledEq)
        assertEquals(0x01.toByte(), disabledBytes[6])
        assertEquals(disabledEq, (AacpPacketCodec.decode(disabledBytes) as AacpEvent.CustomEqReceived).eq)

        val bands = floatArrayOf(1.5f, 2.0f, 3.25f, -1.0f, 0.0f, 4.5f, 6.0f, 7.5f)
        val acc = HeadphoneAccommodation(eq = bands, mediaEnabled = true, phoneEnabled = false)
        val accBytes = AacpPacketCodec.encodeHeadphoneAccommodation(acc)
        assertEquals(140, accBytes.size)
        assertEquals(0x84.toByte(), accBytes[6])
        assertEquals(0x00.toByte(), accBytes[7])
        assertEquals(0x02.toByte(), accBytes[8])
        assertEquals(0x02.toByte(), accBytes[9])
        assertEquals(0x02.toByte(), accBytes[10]) // phone disabled = 0x02
        assertEquals(0x01.toByte(), accBytes[11]) // media enabled = 0x01

        val decodedAcc = AacpPacketCodec.decode(accBytes) as AacpEvent.HeadphoneAccommodationReceived
        assertEquals(acc, decodedAcc.accommodation)
    }

    @Test
    fun testDecodeCustomEqClampsOutOfRangeAndAccommodationRejectsNonFiniteFloats() {
        val outOfRangeEq = hex("0400040063000296FF2A") // low=150, mid=255, high=42
        val decodedEq = AacpPacketCodec.decode(outOfRangeEq) as AacpEvent.CustomEqReceived
        assertEquals(CustomEq(enabled = true, low = 100, mid = 100, high = 42), decodedEq.eq)

        val validAcc = HeadphoneAccommodation(
            eq = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f),
            mediaEnabled = true,
            phoneEnabled = true
        )
        val corruptedAccBytes = AacpPacketCodec.encodeHeadphoneAccommodation(validAcc)
        val nanBits = Float.NaN.toRawBits()
        corruptedAccBytes[12] = (nanBits and 0xFF).toByte()
        corruptedAccBytes[13] = ((nanBits ushr 8) and 0xFF).toByte()
        corruptedAccBytes[14] = ((nanBits ushr 16) and 0xFF).toByte()
        corruptedAccBytes[15] = ((nanBits ushr 24) and 0xFF).toByte()
        assertTrue(AacpPacketCodec.decode(corruptedAccBytes) is AacpEvent.Unknown)

        val sanitizedBytes = AacpPacketCodec.encodeHeadphoneAccommodation(
            HeadphoneAccommodation(
                eq = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, 1.5f, 0f, 0f, 0f, 0f, 0f),
                mediaEnabled = true,
                phoneEnabled = false
            )
        )
        val sanitizedDecoded = AacpPacketCodec.decode(sanitizedBytes) as AacpEvent.HeadphoneAccommodationReceived
        assertEquals(0f, sanitizedDecoded.accommodation.eq[0], 0f)
        assertEquals(0f, sanitizedDecoded.accommodation.eq[1], 0f)
        assertEquals(1.5f, sanitizedDecoded.accommodation.eq[2], 0f)
    }

    @Test
    fun testDecodeStemPress() {
        val cases = listOf(
            hex("0400040019000501") to StemPressEvent(StemPressType.SINGLE, PodSide.LEFT),
            hex("0400040019000602") to StemPressEvent(StemPressType.DOUBLE, PodSide.RIGHT),
            hex("0400040019000701") to StemPressEvent(StemPressType.TRIPLE, PodSide.LEFT),
            hex("0400040019000802") to StemPressEvent(StemPressType.LONG, PodSide.RIGHT)
        )
        for ((packet, expected) in cases) {
            val event = AacpPacketCodec.decode(packet) as AacpEvent.StemPress
            assertEquals(expected, event.event)
        }
    }

    @Test
    fun testDecodeConversationAwareness() {
        val packet = hex("040004004B0002000109")
        val event = AacpPacketCodec.decode(packet) as AacpEvent.ConversationAwareness
        assertEquals(9, event.speakingLevel)
    }

    @Test
    fun testDecodeMagicKeysResponse() {
        val irk = ByteArray(16) { (it + 1).toByte() }
        val encKey = ByteArray(16) { (0xA0 + it).toByte() }
        val packet = byteArrayOf(
            0x04, 0x00, 0x04, 0x00, 0x31, 0x00,
            0x02, // count = 2
            0x01, 0x00, 0x10, 0x00 // IRK, len = 16
        ) + irk + byteArrayOf(
            0x04, 0x00, 0x10, 0x00 // ENC_KEY, len = 16
        ) + encKey

        val framer = AacpFramer()
        val frames = framer.feed(packet)
        assertEquals(1, frames.size)
        assertEquals(47, frames[0].size)

        val event = AacpPacketCodec.decode(frames[0]) as AacpEvent.MagicKeys
        assertNotNull(event.irk)
        assertNotNull(event.encKey)
        assertArrayEquals(irk, event.irk)
        assertArrayEquals(encKey, event.encKey)
    }

    @Test
    fun testDecodeBudRoleSleepBuddyAndMicEvents() {
        assertEquals(
            AacpEvent.BudRole(primaryIsLeft = true),
            AacpPacketCodec.decode(hex("0400040008000102"))
        )
        assertEquals(
            AacpEvent.BudRole(primaryIsLeft = false),
            AacpPacketCodec.decode(hex("0400040008000201"))
        )

        val sleepEvent = AacpPacketCodec.decode(hex("04000400570001")) as AacpEvent.SleepDetectionUpdate
        assertTrue(sleepEvent.sleeping)

        val buddyPayload = byteArrayOf(0x0A, 0x0B, 0x0C, 0x0D)
        val buddyPacket = hex("040004001700010000000400") + buddyPayload
        val buddyEvent = AacpPacketCodec.decode(buddyPacket) as AacpEvent.RtBuddyReceived
        assertEquals(RtBuddyEvent.Unknown(descriptor = 1u, rawPayload = buddyPayload), buddyEvent.event)

        val micPacket = hex("04000400580000000300AABBCC")
        val micEvent = AacpPacketCodec.decode(micPacket) as AacpEvent.MicrophoneFrames
        assertTrue(micEvent.frames.isEmpty())
    }

    @Test
    fun testFramerDoesNotMisreadZeroTailBeforeMessageHeaderAsConnectPacket() {
        val framer = AacpFramer()
        // Exact live AirPods Pro 3 pattern captured on CPH2913:
        // variable packet ending in 00 00 followed immediately by 04 00 04 00 09 00 3B ...
        // and 04 00 04 00 06 00 00 00 (EAR_DETECTION both in ear).
        val varPacketWithZeroTail = hex("040004002B0001550056F1FB02000000")
        val controlPacket = hex("0400040009003B01000000")
        val earPacket = hex("0400040006000000")

        val frames = framer.feed(varPacketWithZeroTail + controlPacket + earPacket)
        assertEquals(3, frames.size)
        assertArrayEquals(varPacketWithZeroTail, frames[0])
        assertArrayEquals(controlPacket, frames[1])
        assertArrayEquals(earPacket, frames[2])

        val earEvent = AacpPacketCodec.decode(frames[2]) as AacpEvent.EarDetection
        assertEquals(EarPlacement.IN_EAR, earEvent.left)
        assertEquals(EarPlacement.IN_EAR, earEvent.right)

        // Real 16-byte connect packet (00 00 04 00 01 00 ...) split at byte 4 still frames cleanly.
        val connectPacket = hex("00000400010003000000000000000000")
        assertTrue(framer.feed(connectPacket.copyOfRange(0, 4)).isEmpty())
        val connectFrames = framer.feed(connectPacket.copyOfRange(4, connectPacket.size))
        assertEquals(1, connectFrames.size)
        assertArrayEquals(connectPacket, connectFrames[0])
    }

    @Test
    fun testDecodeInformationFromAirPodsPro3WireLayout() {
        // Structure of a real AirPods Pro 3 (A3064) 0x1D packet captured on the X10, 2026-12-06:
        // 04 00 04 00 1D 00 | 02 | len16 LE (bytes from offset 9) | 04 00 | NUL-terminated strings,
        // then a 32-byte binary blob and two trailing strings. Name and serials are placeholders.
        val strings = listOf(
            "Test’s Pro 3", "A3064", "Apple Inc.", "XX0000000A",
            "91.3431046004000000.29", "91.3431046004000000.29", "1.0.0",
            "com.apple.accessory.updater.app.71", "XXXXX00000X0000XXA", "XXXXX00000X0000XXB", "9503472"
        )
        val nul = byteArrayOf(0x00)
        val stringBytes = strings.fold(ByteArray(0)) { acc, s -> acc + s.toByteArray(Charsets.UTF_8) + nul }
        val blob = ByteArray(32) { (0xA1 + it).toByte() }
        val trailer = "1234567890".toByteArray() + nul + "1234567890".toByteArray() + nul
        val afterLength = byteArrayOf(0x04, 0x00) + stringBytes + blob + trailer
        val len = afterLength.size // length field counts every byte from offset 9
        val packet = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x1D, 0x00, 0x02, (len and 0xFF).toByte(), (len shr 8).toByte()) +
            afterLength

        val event = AacpPacketCodec.decode(packet) as AacpEvent.DeviceInfo
        assertEquals(
            DeviceMetadata(
                name = "Test’s Pro 3",
                modelNumber = "A3064",
                manufacturer = "Apple Inc.",
                serialNumber = "XX0000000A",
                firmwareVersion1 = "91.3431046004000000.29",
                firmwareVersion2 = "91.3431046004000000.29",
                hardwareRevision = "1.0.0",
                updaterId = "com.apple.accessory.updater.app.71",
                leftSerialNumber = "XXXXX00000X0000XXA",
                rightSerialNumber = "XXXXX00000X0000XXB",
                version3 = "9503472"
            ),
            event.metadata
        )
    }

    private fun buildInformationPacket(
        name: String,
        modelNumber: String,
        manufacturer: String,
        serialNumber: String,
        fw1: String,
        fw2: String,
        hwRev: String,
        updaterId: String,
        leftSerial: String,
        rightSerial: String,
        version3: String
    ): ByteArray {
        val header = byteArrayOf(0x04, 0x00, 0x04, 0x00, 0x1D, 0x00, 0x01, 0x00)
        val strings = listOf(
            name, modelNumber, manufacturer, serialNumber,
            fw1, fw2, hwRev, updaterId, leftSerial, rightSerial, version3
        )
        val body = strings.fold(ByteArray(0)) { acc, s ->
            acc + s.toByteArray(Charsets.UTF_8) + byteArrayOf(0x00)
        }
        return header + body
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
