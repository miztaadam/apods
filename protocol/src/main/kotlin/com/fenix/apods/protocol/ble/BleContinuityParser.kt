package com.fenix.apods.protocol.ble

import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.PodComponent

/** Parsed state from an Apple Continuity (`0x004C`) BLE advertisement. */
data class BleAdResult(
    val batteries: List<BatteryReading>,
    val leftInEar: Boolean?,
    val rightInEar: Boolean?,
    val lidOpen: Boolean?,
    val primaryIsLeft: Boolean?,
    val modelId: Int?,
    val source: DataSource,
    val lidOpenCounter: Int? = null
)

/** Parser for Apple Continuity (`0x004C`) earbuds (`0x01`) and closed-case (`0x06`) BLE advertisements. */
object BleContinuityParser {

    private const val CONTINUITY_PROXIMITY_PAIRING: Byte = 0x07
    private const val SUBTYPE_BUDS: Byte = 0x01
    private const val SUBTYPE_CASE: Byte = 0x06
    private const val MIN_BUDS_PAYLOAD_LEN = 7
    private const val MIN_CASE_PAYLOAD_LEN = 17
    private const val ENCRYPTED_BUDS_CHUNK_SIZE = 27
    private const val SENTINEL_UNAVAILABLE = 0xFF

    /**
     * Parses an Apple Continuity `0x07` subtype `0x01` buds advertisement.
     *
     * When [encKey] is provided and the chunk is at least 27 bytes, decrypts the trailing 16 bytes
     * for exact 1% battery levels; otherwise falls back to unencrypted 10%-step nibble decoding.
     */
    fun parseBudsAd(
        manufacturerData: ByteArray,
        encKey: ByteArray?,
        nowElapsedMs: Long
    ): BleAdResult? {
        val chunk = findContinuityChunk(
            data = manufacturerData,
            kind = CONTINUITY_PROXIMITY_PAIRING,
            minPayloadLen = MIN_BUDS_PAYLOAD_LEN,
            subtype = SUBTYPE_BUDS
        ) ?: return null

        val modelId = ((chunk[3].toInt() and 0xFF) shl 8) or (chunk[4].toInt() and 0xFF)
        val status = chunk[5].toInt() and 0xFF
        val primaryIsLeft = (status and 0x20) == 0
        val primaryInEar = (status and 0x02) != 0
        val secondaryInEar = (status and 0x08) != 0
        val leftInEar = if (primaryIsLeft) primaryInEar else secondaryInEar
        val rightInEar = if (primaryIsLeft) secondaryInEar else primaryInEar
        val lidByte = chunk[8].toInt() and 0xFF
        val lidOpen = (lidByte and 0x08) == 0
        val lidOpenCounter = lidByte and 0x07

        val batteries = if (encKey != null && encKey.size == 16 && chunk.size >= ENCRYPTED_BUDS_CHUNK_SIZE) {
            parseEncryptedBudsBatteries(chunk, encKey, primaryIsLeft, nowElapsedMs)
        } else {
            parseUnencryptedBudsBatteries(chunk, primaryIsLeft, nowElapsedMs)
        }

        return BleAdResult(
            batteries = batteries,
            leftInEar = leftInEar,
            rightInEar = rightInEar,
            lidOpen = lidOpen,
            primaryIsLeft = primaryIsLeft,
            modelId = modelId,
            source = DataSource.BLE_BUDS,
            lidOpenCounter = lidOpenCounter
        )
    }

    /**
     * Parses an Apple Continuity `0x07` subtype `0x06` closed-case advertisement using [encKey].
     * Skips `0xFF` sentinel entries so disconnected/out-of-case buds never overwrite known levels.
     */
    fun parseCaseAd(
        manufacturerData: ByteArray,
        encKey: ByteArray,
        nowElapsedMs: Long
    ): BleAdResult? {
        if (encKey.size != 16) return null
        val chunk = findContinuityChunk(
            data = manufacturerData,
            kind = CONTINUITY_PROXIMITY_PAIRING,
            minPayloadLen = MIN_CASE_PAYLOAD_LEN,
            subtype = SUBTYPE_CASE
        ) ?: return null

        // chunk[0]=0x07, chunk[1]=length, chunk[2]=0x06, chunk[3..18]=16 encrypted bytes
        val encryptedBlock = chunk.copyOfRange(3, 19)
        val pt = BleCrypto.decryptAesEcbBlock(encryptedBlock, encKey)

        if (pt[1] != 0x20.toByte() || pt[15] != 0x00.toByte()) return null
        for (idx in 3..5) {
            val raw = pt[idx].toInt() and 0xFF
            if (raw != SENTINEL_UNAVAILABLE && (raw and 0x7F) > 100) return null
        }

        val batteries = buildList {
            decodeExactByte(PodComponent.CASE, pt[3], DataSource.BLE_CASE, nowElapsedMs)?.let(::add)
            decodeExactByte(PodComponent.LEFT, pt[4], DataSource.BLE_CASE, nowElapsedMs)?.let(::add)
            decodeExactByte(PodComponent.RIGHT, pt[5], DataSource.BLE_CASE, nowElapsedMs)?.let(::add)
        }

        // pt[2] uses the same lid byte layout as the unencrypted buds ad: bit 0x08 = closed,
        // low 3 bits = lid-open counter. AirPods Pro 3 send this ad with the lid open as well.
        val lidByte = pt[2].toInt() and 0xFF

        return BleAdResult(
            batteries = batteries,
            leftInEar = null,
            rightInEar = null,
            lidOpen = (lidByte and 0x08) == 0,
            primaryIsLeft = null,
            modelId = null,
            source = DataSource.BLE_CASE,
            lidOpenCounter = lidByte and 0x07
        )
    }

    private fun parseEncryptedBudsBatteries(
        chunk: ByteArray,
        encKey: ByteArray,
        primaryIsLeft: Boolean,
        nowElapsedMs: Long
    ): List<BatteryReading> {
        val block = chunk.copyOfRange(chunk.size - 16, chunk.size)
        val dec = BleCrypto.decryptAesEcbBlock(block, encKey)
        val leftIndex = if (primaryIsLeft) 1 else 2
        val rightIndex = if (primaryIsLeft) 2 else 1

        return buildList {
            decodeExactByte(PodComponent.LEFT, dec[leftIndex], DataSource.BLE_BUDS, nowElapsedMs)?.let(::add)
            decodeExactByte(PodComponent.RIGHT, dec[rightIndex], DataSource.BLE_BUDS, nowElapsedMs)?.let(::add)
            decodeExactByte(PodComponent.CASE, dec[3], DataSource.BLE_BUDS, nowElapsedMs)?.let(::add)
        }
    }

    private fun parseUnencryptedBudsBatteries(
        chunk: ByteArray,
        primaryIsLeft: Boolean,
        nowElapsedMs: Long
    ): List<BatteryReading> {
        val primaryNibble = (chunk[6].toInt() ushr 4) and 0x0F
        val secondaryNibble = chunk[6].toInt() and 0x0F
        val caseNibble = chunk[7].toInt() and 0x0F
        val primaryCharging = (chunk[7].toInt() and 0x10) != 0
        val secondaryCharging = (chunk[7].toInt() and 0x20) != 0
        val caseCharging = (chunk[7].toInt() and 0x40) != 0

        val leftNibble = if (primaryIsLeft) primaryNibble else secondaryNibble
        val rightNibble = if (primaryIsLeft) secondaryNibble else primaryNibble
        val leftCharging = if (primaryIsLeft) primaryCharging else secondaryCharging
        val rightCharging = if (primaryIsLeft) secondaryCharging else primaryCharging

        return buildList {
            decodeNibble(PodComponent.LEFT, leftNibble, leftCharging, nowElapsedMs)?.let(::add)
            decodeNibble(PodComponent.RIGHT, rightNibble, rightCharging, nowElapsedMs)?.let(::add)
            decodeNibble(PodComponent.CASE, caseNibble, caseCharging, nowElapsedMs)?.let(::add)
        }
    }

    private fun decodeExactByte(
        component: PodComponent,
        rawByte: Byte,
        source: DataSource,
        nowElapsedMs: Long
    ): BatteryReading? {
        val u = rawByte.toInt() and 0xFF
        if (u == SENTINEL_UNAVAILABLE) return null
        val level = u and 0x7F
        if (level > 100) return null
        val charging = (u and 0x80) != 0
        return BatteryReading(
            component = component,
            level = level,
            status = if (charging) ChargeStatus.CHARGING else ChargeStatus.DISCHARGING,
            source = source,
            timestampElapsedMs = nowElapsedMs
        )
    }

    private fun decodeNibble(
        component: PodComponent,
        nibble: Int,
        charging: Boolean,
        nowElapsedMs: Long
    ): BatteryReading? {
        val level = when (nibble) {
            in 0..9 -> nibble * 10
            in 0xA..0xE -> 100
            else -> return null
        }
        return BatteryReading(
            component = component,
            level = level,
            status = if (charging) ChargeStatus.CHARGING else ChargeStatus.DISCHARGING,
            source = DataSource.BLE_BUDS,
            timestampElapsedMs = nowElapsedMs
        )
    }

    private fun findContinuityChunk(
        data: ByteArray,
        kind: Byte,
        minPayloadLen: Int,
        subtype: Byte
    ): ByteArray? {
        var offset = 0
        while (offset + 2 <= data.size) {
            val type = data[offset]
            val length = data[offset + 1].toInt() and 0xFF
            val payloadStart = offset + 2
            val payloadEnd = payloadStart + length
            if (payloadEnd > data.size) break
            if (type == kind && length >= minPayloadLen && data[payloadStart] == subtype) {
                return data.copyOfRange(offset, payloadEnd)
            }
            offset = payloadEnd
        }
        return null
    }
}
