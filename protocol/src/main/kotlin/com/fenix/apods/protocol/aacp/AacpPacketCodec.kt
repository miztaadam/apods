package com.fenix.apods.protocol.aacp

import com.fenix.apods.protocol.LittleEndian
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlCommand
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.MagicKeyType
import com.fenix.apods.protocol.model.PodComponent
import com.fenix.apods.protocol.model.PodSide
import com.fenix.apods.protocol.model.StemPressEvent
import com.fenix.apods.protocol.model.StemPressType
import com.fenix.apods.protocol.rtbuddy.RtBuddyCodec
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent

/** Structured events decoded from inbound AACP frames. */
sealed class AacpEvent {
    data class BatteryInfo(
        val readings: List<BatteryReading>,
        val primaryIsLeft: Boolean? = null
    ) : AacpEvent()
    data class ControlCommandReceived(val command: ControlCommand) : AacpEvent()
    data class EarDetection(val left: EarPlacement, val right: EarPlacement) : AacpEvent()
    data class BudRole(val primaryIsLeft: Boolean) : AacpEvent()
    data class ConversationAwareness(val speakingLevel: Int) : AacpEvent()
    data class DeviceInfo(val metadata: DeviceMetadata) : AacpEvent()

    data class MagicKeys(val irk: ByteArray?, val encKey: ByteArray?) : AacpEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MagicKeys) return false
            return irk.nullableContentEquals(other.irk) && encKey.nullableContentEquals(other.encKey)
        }

        override fun hashCode(): Int {
            var result = irk?.contentHashCode() ?: 0
            result = 31 * result + (encKey?.contentHashCode() ?: 0)
            return result
        }
    }

    data class StemPress(val event: StemPressEvent) : AacpEvent()
    data class CustomEqReceived(val eq: CustomEq) : AacpEvent()
    data class HeadphoneAccommodationReceived(val accommodation: HeadphoneAccommodation) : AacpEvent()

    data class SleepDetectionUpdate(val sleeping: Boolean, val raw: ByteArray) : AacpEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SleepDetectionUpdate) return false
            return sleeping == other.sleeping && raw.contentEquals(other.raw)
        }

        override fun hashCode(): Int {
            var result = sleeping.hashCode()
            result = 31 * result + raw.contentHashCode()
            return result
        }
    }

    data class RtBuddyReceived(val event: RtBuddyEvent) : AacpEvent()

    data class MicrophoneFrames(val frames: List<MicAccessUnit>) : AacpEvent()

    data class Unknown(val opcode: Byte, val raw: ByteArray) : AacpEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Unknown) return false
            return opcode == other.opcode && raw.contentEquals(other.raw)
        }

        override fun hashCode(): Int {
            var result = opcode.hashCode()
            result = 31 * result + raw.contentHashCode()
            return result
        }
    }
}

private fun ByteArray?.nullableContentEquals(other: ByteArray?): Boolean = when {
    this === other -> true
    this == null || other == null -> false
    else -> this.contentEquals(other)
}

/** Pure-Kotlin encoder and decoder for AACP frames. */
object AacpPacketCodec {

    private const val CONTROL_COMMAND_SIZE = 11
    private const val HEADPHONE_ACCOMMODATION_SIZE = 140
    private const val CUSTOM_EQ_STATE_ENABLED: Byte = 0x02
    private const val CUSTOM_EQ_STATE_DISABLED: Byte = 0x01
    private const val ACCOMMODATION_ENABLED: Byte = 0x01
    private const val ACCOMMODATION_DISABLED: Byte = 0x02

    /** Encodes the 16-byte AACP service-4 connect handshake (`0x03` primary or `0x02` fallback). */
    fun encodeHandshake(variant: Byte = 0x03): ByteArray = byteArrayOf(
        0x00, 0x00, 0x04, 0x00,
        0x01, 0x00, variant, 0x00,
        0x00, 0x00, 0x00, 0x00,
        0x00, 0x00, 0x00, 0x00
    )

    /** Encodes `SOURCE_FEATURE_CAPABILITIES` (`0x4D`, `D7 00 ...`) required for Adaptive/CA features. */
    fun encodeSourceFeatureCapabilities(): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.SOURCE_FEATURE_CAPABILITIES, 0x00,
        0xD7.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )

    /** Encodes `REQUEST_NOTIFICATIONS` (`0x0F`, `FF FF FF FF`). */
    fun encodeRequestNotifications(): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.REQUEST_NOTIFICATIONS, 0x00,
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
    )

    /** Encodes `SET_COUNTRY_CODE` (`0x29`). */
    fun encodeCountryCode(): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.SET_COUNTRY_CODE, 0x00,
        0x00,
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()
    )

    /** Encodes `MAGIC_KEYS_REQUEST` (`0x30`) for IRK (`0x01`) + ENC_KEY (`0x04`) (`mask = 0x05`). */
    fun encodeMagicKeysRequest(mask: Byte = 0x05): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.MAGIC_KEYS_REQUEST, 0x00,
        mask, 0x00
    )

    /** Encodes an 11-byte `CONTROL_COMMAND` (`0x09`) packet with up to 4 zero-padded payload bytes. */
    fun encodeControlCommand(id: ControlId, value: ByteArray): ByteArray {
        val out = ByteArray(CONTROL_COMMAND_SIZE)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = AacpOpcodes.CONTROL_COMMAND
        out[6] = id.wireByte
        val copyLen = minOf(value.size, 4)
        value.copyInto(out, destinationOffset = 7, startIndex = 0, endIndex = copyLen)
        return out
    }

    fun encodeControlCommand(id: ControlId, value: Byte): ByteArray =
        encodeControlCommand(id, byteArrayOf(value))

    fun encodeControlCommand(id: ControlId, enabled: Boolean): ByteArray =
        encodeControlCommand(id, if (enabled) 0x01.toByte() else 0x02.toByte())

    fun encodeControlCommand(id: ControlId, value: Int): ByteArray = encodeControlCommand(
        id,
        byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 24) and 0xFF).toByte()
        )
    )

    fun encodeControlCommand(id: ControlId, mode: ListeningMode): ByteArray =
        encodeControlCommand(id, mode.wireByte)

    /** Encodes `RENAME` (`0x1A`) with UTF-8 AirPods device name. */
    fun encodeRename(name: String): ByteArray {
        val utf8 = name.toByteArray(Charsets.UTF_8)
        val out = ByteArray(9 + utf8.size)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = AacpOpcodes.RENAME
        out[6] = 0x01
        out[7] = (utf8.size and 0xFF).toByte()
        out[8] = ((utf8.size ushr 8) and 0xFF).toByte()
        utf8.copyInto(out, destinationOffset = 9)
        return out
    }

    /** Encodes 3-band `CUSTOM_EQ` (`0x63`) packet with state `0x02`/`0x01` and bands clamped to `0..100`. */
    fun encodeCustomEq(eq: CustomEq): ByteArray = byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        AacpOpcodes.CUSTOM_EQ, 0x00,
        if (eq.enabled) CUSTOM_EQ_STATE_ENABLED else CUSTOM_EQ_STATE_DISABLED,
        eq.low.coerceIn(0, 100).toByte(),
        eq.mid.coerceIn(0, 100).toByte(),
        eq.high.coerceIn(0, 100).toByte()
    )

    /** Encodes 140-byte `HEADPHONE_ACCOMMODATION` (`0x53`) duplicating 8 IEEE754 LE floats 4 times. */
    fun encodeHeadphoneAccommodation(acc: HeadphoneAccommodation): ByteArray {
        val out = ByteArray(HEADPHONE_ACCOMMODATION_SIZE)
        out[0] = 0x04
        out[2] = 0x04
        out[4] = AacpOpcodes.HEADPHONE_ACCOMMODATION
        out[6] = 0x84.toByte()
        out[7] = 0x00
        out[8] = 0x02
        out[9] = 0x02
        out[10] = if (acc.phoneEnabled) ACCOMMODATION_ENABLED else ACCOMMODATION_DISABLED
        out[11] = if (acc.mediaEnabled) ACCOMMODATION_ENABLED else ACCOMMODATION_DISABLED

        var offset = 12
        repeat(4) {
            for (band in acc.eq) {
                val safeBand = if (band.isFinite()) band else 0f
                LittleEndian.writeInt32(out, offset, safeBand.toRawBits())
                offset += 4
            }
        }
        return out
    }

    /** Encodes `RAW_GESTURES_CONFIG` (`0x39`) stem-press event subscription bitmask. */
    fun encodeRawGesturesConfig(
        single: Boolean,
        double: Boolean,
        triple: Boolean,
        long: Boolean
    ): ByteArray {
        var mask = 0
        if (single) mask = mask or 0x01
        if (double) mask = mask or 0x02
        if (triple) mask = mask or 0x04
        if (long) mask = mask or 0x08
        return encodeControlCommand(ControlId.RAW_GESTURES_CONFIG, mask.toByte())
    }

    /**
     * Decodes a complete framed AACP packet into a typed [AacpEvent].
     * Never throws on malformed or unrecognized frames, returning [AacpEvent.Unknown] instead.
     */
    fun decode(
        raw: ByteArray,
        primaryIsLeft: Boolean = true,
        nowElapsedMs: Long = 0L
    ): AacpEvent {
        if (raw.size < AacpOpcodes.MIN_PACKET_SIZE) {
            return AacpEvent.Unknown(raw.getOrElse(4) { 0 }, raw.copyOf())
        }
        if (!AacpOpcodes.isMessageHeader(raw, 0)) {
            return AacpEvent.Unknown(raw[4], raw.copyOf())
        }

        val opcode = raw[4]
        return when (opcode) {
            AacpOpcodes.BATTERY_INFO -> decodeBatteryInfo(raw, opcode, nowElapsedMs)
            AacpOpcodes.CONTROL_COMMAND -> decodeControlCommand(raw, opcode)
            AacpOpcodes.EAR_DETECTION -> decodeEarDetection(raw, opcode, primaryIsLeft)
            AacpOpcodes.BUD_ROLE -> decodeBudRole(raw, opcode)
            AacpOpcodes.CONVERSATION_AWARENESS -> decodeConversationAwareness(raw, opcode)
            AacpOpcodes.INFORMATION -> decodeInformation(raw, opcode)
            AacpOpcodes.MAGIC_KEYS_RESPONSE -> decodeMagicKeys(raw, opcode)
            AacpOpcodes.STEM_PRESS -> decodeStemPress(raw, opcode)
            AacpOpcodes.CUSTOM_EQ -> decodeCustomEq(raw, opcode)
            AacpOpcodes.HEADPHONE_ACCOMMODATION -> decodeHeadphoneAccommodation(raw, opcode)
            AacpOpcodes.SLEEP_DETECTION_UPDATE -> decodeSleepDetectionUpdate(raw, opcode)
            AacpOpcodes.BUDDY_COMMAND -> decodeBuddyCommand(raw, opcode, nowElapsedMs)
            AacpOpcodes.MICROPHONE_STREAM -> AacpEvent.MicrophoneFrames(MicrophoneFrameParser.parseFrames(raw))
            else -> AacpEvent.Unknown(opcode, raw.copyOf())
        }
    }

    private fun decodeBatteryInfo(raw: ByteArray, opcode: Byte, nowElapsedMs: Long): AacpEvent {
        if (raw.size < 7) return AacpEvent.Unknown(opcode, raw.copyOf())
        val count = raw[6].toInt() and 0xFF
        if (raw.size < 7 + count * 5) return AacpEvent.Unknown(opcode, raw.copyOf())

        val readings = ArrayList<BatteryReading>(count)
        var detectedPrimaryIsLeft: Boolean? = null
        for (i in 0 until count) {
            val base = 7 + i * 5
            val rawComp = raw[base]
            if (detectedPrimaryIsLeft == null) {
                when (rawComp) {
                    0x04.toByte() -> detectedPrimaryIsLeft = true
                    0x02.toByte() -> detectedPrimaryIsLeft = false
                }
            }
            val component = when (rawComp) {
                0x04.toByte() -> PodComponent.LEFT
                0x02.toByte() -> PodComponent.RIGHT
                0x08.toByte() -> PodComponent.CASE
                0x01.toByte() -> PodComponent.LEFT
                else -> null
            } ?: continue

            val level = raw[base + 2].toInt() and 0xFF
            if (level > 100) continue
            val status = ChargeStatus.fromWireByte(raw[base + 3])
            readings.add(
                BatteryReading(
                    component = component,
                    level = level,
                    status = status,
                    source = DataSource.AACP,
                    timestampElapsedMs = nowElapsedMs
                )
            )
        }
        return AacpEvent.BatteryInfo(readings = readings, primaryIsLeft = detectedPrimaryIsLeft)
    }

    private fun decodeControlCommand(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 8) return AacpEvent.Unknown(opcode, raw.copyOf())
        val id = ControlId.fromWireByte(raw[6]) ?: return AacpEvent.Unknown(opcode, raw.copyOf())
        return AacpEvent.ControlCommandReceived(ControlCommand(id, raw.copyOfRange(7, raw.size)))
    }

    private fun decodeEarDetection(raw: ByteArray, opcode: Byte, primaryIsLeft: Boolean): AacpEvent {
        if (raw.size < 8) return AacpEvent.Unknown(opcode, raw.copyOf())
        val primary = EarPlacement.fromWireByte(raw[6]) ?: return AacpEvent.Unknown(opcode, raw.copyOf())
        val secondary = EarPlacement.fromWireByte(raw[7]) ?: return AacpEvent.Unknown(opcode, raw.copyOf())
        return if (primaryIsLeft) {
            AacpEvent.EarDetection(left = primary, right = secondary)
        } else {
            AacpEvent.EarDetection(left = secondary, right = primary)
        }
    }

    private fun decodeBudRole(raw: ByteArray, opcode: Byte): AacpEvent {
        // AirPods Pro 3 sends 10-byte 0x08 status frames (04 00 04 00 08 00 01 00 01 [00|01])
        // during primary-bud handoff where raw[6] is always 0x01 (not PodSide). Only decode the
        // 8-byte BudRole form (01 02 / 02 01); BATTERY_INFO (0x04) entry order is authoritative.
        if (raw.size != 8 || raw[7] == 0x00.toByte()) return AacpEvent.Unknown(opcode, raw.copyOf())
        return when (val side = PodSide.fromWireByte(raw[6])) {
            PodSide.LEFT -> AacpEvent.BudRole(primaryIsLeft = true)
            PodSide.RIGHT -> AacpEvent.BudRole(primaryIsLeft = false)
            null -> AacpEvent.Unknown(opcode, raw.copyOf())
        }
    }

    private fun decodeConversationAwareness(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 10) return AacpEvent.Unknown(opcode, raw.copyOf())
        return AacpEvent.ConversationAwareness(speakingLevel = raw[9].toInt() and 0xFF)
    }

    private fun decodeInformation(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 8) return AacpEvent.Unknown(opcode, raw.copyOf())
        val fields = ArrayList<String>(11)
        var start = informationStringsOffset(raw)
        for (i in start until raw.size) {
            if (raw[i] == 0x00.toByte()) {
                fields.add(String(raw, start, i - start, Charsets.UTF_8))
                start = i + 1
            }
        }
        if (start < raw.size) {
            fields.add(String(raw, start, raw.size - start, Charsets.UTF_8))
        }
        return AacpEvent.DeviceInfo(
            DeviceMetadata(
                name = fields.getOrElse(0) { "" },
                modelNumber = fields.getOrElse(1) { "" },
                manufacturer = fields.getOrElse(2) { "" },
                serialNumber = fields.getOrElse(3) { "" },
                firmwareVersion1 = fields.getOrElse(4) { "" },
                firmwareVersion2 = fields.getOrElse(5) { "" },
                hardwareRevision = fields.getOrElse(6) { "" },
                updaterId = fields.getOrElse(7) { "" },
                leftSerialNumber = fields.getOrElse(8) { "" },
                rightSerialNumber = fields.getOrElse(9) { "" },
                version3 = fields.getOrElse(10) { "" }
            )
        )
    }

    private fun decodeMagicKeys(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 7) return AacpEvent.Unknown(opcode, raw.copyOf())
        val count = raw[6].toInt() and 0xFF
        var pos = 7
        var irk: ByteArray? = null
        var encKey: ByteArray? = null

        repeat(count) {
            if (pos + 4 > raw.size) return AacpEvent.Unknown(opcode, raw.copyOf())
            val keyType = MagicKeyType.fromWireByte(raw[pos])
            val keyLen = LittleEndian.readUInt16(raw, pos + 2)
            if (pos + 4 + keyLen > raw.size) return AacpEvent.Unknown(opcode, raw.copyOf())
            val keyBytes = raw.copyOfRange(pos + 4, pos + 4 + keyLen)
            when (keyType) {
                MagicKeyType.IRK -> irk = keyBytes
                MagicKeyType.ENC_KEY -> encKey = keyBytes
                null -> Unit
            }
            pos += 4 + keyLen
        }
        return AacpEvent.MagicKeys(irk = irk, encKey = encKey)
    }

    /**
     * AirPods Pro 3 send `04 00 04 00 1D 00 | 02 | len16 LE | 04 00 | strings…`, where len16 counts
     * every byte from offset 9. Strings then start at offset 11; anything else keeps the legacy
     * offset 8. The length may exceed what is present if a split frame was flushed early.
     */
    fun informationStringsOffset(raw: ByteArray): Int {
        if (raw.size >= 11 &&
            raw[6] == 0x02.toByte() &&
            raw[9] == 0x04.toByte() &&
            raw[10] == 0x00.toByte()
        ) {
            val len = (raw[7].toInt() and 0xFF) or ((raw[8].toInt() and 0xFF) shl 8)
            if (len >= raw.size - 9) return 11
        }
        return 8
    }

    private fun decodeStemPress(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 8) return AacpEvent.Unknown(opcode, raw.copyOf())
        val pressType = StemPressType.fromWireByte(raw[6]) ?: return AacpEvent.Unknown(opcode, raw.copyOf())
        val bud = PodSide.fromWireByte(raw[7]) ?: return AacpEvent.Unknown(opcode, raw.copyOf())
        return AacpEvent.StemPress(StemPressEvent(pressType, bud))
    }

    private fun decodeCustomEq(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 10) return AacpEvent.Unknown(opcode, raw.copyOf())
        val state = raw[6]
        if (state != CUSTOM_EQ_STATE_ENABLED && state != CUSTOM_EQ_STATE_DISABLED) {
            return AacpEvent.Unknown(opcode, raw.copyOf())
        }
        return AacpEvent.CustomEqReceived(
            CustomEq(
                enabled = state == CUSTOM_EQ_STATE_ENABLED,
                low = (raw[7].toInt() and 0xFF).coerceIn(0, 100),
                mid = (raw[8].toInt() and 0xFF).coerceIn(0, 100),
                high = (raw[9].toInt() and 0xFF).coerceIn(0, 100)
            )
        )
    }

    private fun decodeHeadphoneAccommodation(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < HEADPHONE_ACCOMMODATION_SIZE) return AacpEvent.Unknown(opcode, raw.copyOf())
        if (raw[6] != 0x84.toByte() || raw[7] != 0x00.toByte()) {
            return AacpEvent.Unknown(opcode, raw.copyOf())
        }
        val phoneEnabled = raw[10] == ACCOMMODATION_ENABLED
        val mediaEnabled = raw[11] == ACCOMMODATION_ENABLED
        val eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { idx ->
            val value = Float.fromBits(LittleEndian.readInt32(raw, 12 + idx * 4))
            if (!value.isFinite()) return AacpEvent.Unknown(opcode, raw.copyOf())
            value
        }
        return AacpEvent.HeadphoneAccommodationReceived(
            HeadphoneAccommodation(eq = eq, mediaEnabled = mediaEnabled, phoneEnabled = phoneEnabled)
        )
    }

    private fun decodeSleepDetectionUpdate(raw: ByteArray, opcode: Byte): AacpEvent {
        if (raw.size < 7) return AacpEvent.Unknown(opcode, raw.copyOf())
        return AacpEvent.SleepDetectionUpdate(
            sleeping = raw[6] == 0x01.toByte(),
            raw = raw.copyOf()
        )
    }

    private fun decodeBuddyCommand(raw: ByteArray, opcode: Byte, nowElapsedMs: Long): AacpEvent {
        if (raw.size < 12) return AacpEvent.Unknown(opcode, raw.copyOf())
        val payloadLen = LittleEndian.readUInt16(raw, 10)
        if (raw.size < 12 + payloadLen) return AacpEvent.Unknown(opcode, raw.copyOf())
        return AacpEvent.RtBuddyReceived(RtBuddyCodec.decode(raw, nowElapsedMs))
    }
}
