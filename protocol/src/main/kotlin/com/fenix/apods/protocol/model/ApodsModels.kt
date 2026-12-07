package com.fenix.apods.protocol.model

/** Individual hardware component capable of reporting battery telemetry. */
enum class PodComponent {
    LEFT,
    RIGHT,
    CASE
}

/** Physical earbud side as encoded in AACP messages. */
enum class PodSide(val wireByte: Byte) {
    LEFT(0x01),
    RIGHT(0x02);

    companion object {
        fun fromWireByte(value: Byte): PodSide? = entries.firstOrNull { it.wireByte == value }
    }
}

/** Charging state reported over AACP or BLE Continuity advertisements. */
enum class ChargeStatus(val wireByte: Byte) {
    UNKNOWN(0x00),
    CHARGING(0x01),
    DISCHARGING(0x02),
    DISCONNECTED(0x04),

    /**
     * On the charger but held below full by Dynamic End of Charge ([ControlId.DYNAMIC_END_OF_CHARGE]).
     * AirPods Pro 3 report it at 80%, and switch to [CHARGING] as soon as the hold is turned off.
     */
    HELD(0x05);

    companion object {
        fun fromWireByte(value: Byte): ChargeStatus =
            entries.firstOrNull { it.wireByte == value } ?: UNKNOWN
    }
}

/** Origin of a decoded battery or state reading. */
enum class DataSource {
    AACP,
    BLE_BUDS,
    BLE_CASE
}

/** Single battery reading stamped with monotonic elapsed-realtime milliseconds. */
data class BatteryReading(
    val component: PodComponent,
    val level: Int,
    val status: ChargeStatus,
    val source: DataSource,
    val timestampElapsedMs: Long
)

/** AirPods active listening mode values on the wire (`ControlId.LISTENING_MODE`). */
enum class ListeningMode(val wireByte: Byte) {
    OFF(0x01),
    ANC(0x02),
    TRANSPARENCY(0x03),
    ADAPTIVE(0x04);

    companion object {
        fun fromWireByte(value: Byte): ListeningMode? = entries.firstOrNull { it.wireByte == value }
    }
}

/** Physical placement of an individual earbud reported by `EAR_DETECTION`. */
enum class EarPlacement(val wireByte: Byte) {
    IN_EAR(0x00),
    OUT_OF_EAR(0x01),
    IN_CASE(0x02);

    companion object {
        private const val WIRE_DISCONNECTED: Byte = 0x03

        fun fromWireByte(value: Byte): EarPlacement? = when (value) {
            IN_EAR.wireByte -> IN_EAR
            OUT_OF_EAR.wireByte -> OUT_OF_EAR
            IN_CASE.wireByte, WIRE_DISCONNECTED -> IN_CASE
            else -> null
        }
    }
}

/** Stem press gesture types emitted by `STEM_PRESS` (`0x19`). */
enum class StemPressType(val wireByte: Byte) {
    SINGLE(0x05),
    DOUBLE(0x06),
    TRIPLE(0x07),
    LONG(0x08);

    companion object {
        fun fromWireByte(value: Byte): StemPressType? = entries.firstOrNull { it.wireByte == value }
    }
}

/** Decoded stem press event with gesture type and originating earbud side. */
data class StemPressEvent(
    val type: StemPressType,
    val bud: PodSide
)

/** On-chip 3-band custom EQ settings (`CUSTOM_EQ` `0x63`). */
data class CustomEq(
    val enabled: Boolean,
    val low: Int,
    val mid: Int,
    val high: Int
)

/**
 * 8-band Headphone Accommodation EQ (`HEADPHONE_ACCOMMODATION` `0x53`).
 * Wire payload duplicates 8 little-endian IEEE754 floats 4 times (128 bytes) after
 * `84 00 02 02 [phone] [media]` for a total 140-byte AACP packet.
 */
data class HeadphoneAccommodation(
    val eq: FloatArray,
    val mediaEnabled: Boolean,
    val phoneEnabled: Boolean
) {
    init {
        require(eq.size == BAND_COUNT) { "HeadphoneAccommodation requires $BAND_COUNT bands, got ${eq.size}" }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HeadphoneAccommodation) return false
        return eq.contentEquals(other.eq) &&
            mediaEnabled == other.mediaEnabled &&
            phoneEnabled == other.phoneEnabled
    }

    override fun hashCode(): Int {
        var result = eq.contentHashCode()
        result = 31 * result + mediaEnabled.hashCode()
        result = 31 * result + phoneEnabled.hashCode()
        return result
    }

    companion object {
        const val BAND_COUNT: Int = 8
    }
}

/** Hardware metadata strings decoded from AACP `INFORMATION` (`0x1D`). */
data class DeviceMetadata(
    val name: String,
    val modelNumber: String,
    val manufacturer: String,
    val serialNumber: String,
    val firmwareVersion1: String,
    val firmwareVersion2: String,
    val hardwareRevision: String,
    val updaterId: String,
    val leftSerialNumber: String,
    val rightSerialNumber: String,
    val version3: String
)

/** Key types returned in `MAGIC_KEYS_RESPONSE` (`0x31`). */
enum class MagicKeyType(val wireByte: Byte) {
    IRK(0x01),
    ENC_KEY(0x04);

    companion object {
        fun fromWireByte(value: Byte): MagicKeyType? = entries.firstOrNull { it.wireByte == value }
    }
}

/** Control identifiers for AACP `CONTROL_COMMAND` (`0x09`) packets. */
enum class ControlId(val wireByte: Byte) {
    MIC_MODE(0x01),
    OWNS_CONNECTION(0x06),
    EAR_DETECTION_CONFIG(0x0A),
    LISTENING_MODE(0x0D),
    DOUBLE_CLICK_INTERVAL(0x17),
    CLICK_HOLD_INTERVAL(0x18),
    LISTENING_MODE_CONFIGS(0x1A),
    ONE_BUD_ANC_MODE(0x1B),
    CHIME_VOLUME(0x1F),
    SMART_ROUTING_MODE(0x20),
    VOLUME_SWIPE_INTERVAL(0x23),
    CALL_MANAGEMENT_CONFIG(0x24),
    VOLUME_SWIPE_MODE(0x25),
    ADAPTIVE_VOLUME_CONFIG(0x26),
    CONVERSATION_DETECT_CONFIG(0x28),
    AUTO_ANC_STRENGTH(0x2E),
    HRM_STATE(0x30),
    IN_CASE_TONE_CONFIG(0x31),
    ALLOW_OFF_OPTION(0x34),
    SLEEP_DETECTION_CONFIG(0x35),
    PPE_TOGGLE_CONFIG(0x37),
    PPE_CAP_LEVEL_CONFIG(0x38),
    RAW_GESTURES_CONFIG(0x39),
    DYNAMIC_END_OF_CHARGE(0x3B),
    IN_CASE_TONE_VOLUME(0x40);

    companion object {
        fun fromWireByte(value: Byte): ControlId? = entries.firstOrNull { it.wireByte == value }
    }
}

/** AACP control command identifier paired with its raw 4-byte wire payload. */
data class ControlCommand(
    val id: ControlId,
    val value: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ControlCommand) return false
        return id == other.id && value.contentEquals(other.value)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + value.contentHashCode()
        return result
    }
}
