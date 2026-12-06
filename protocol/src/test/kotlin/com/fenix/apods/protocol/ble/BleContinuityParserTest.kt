package com.fenix.apods.protocol.ble

import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.PodComponent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleContinuityParserTest {

    private val testIrk = hex("9B7D390AA610103405ADC857A33402EC")
    private val testEncKey = hex("102132435465768798A9BACBDCEDFE0F")

    @Test
    fun testVerifyRpaKnownVector() {
        // Bluetooth Core Spec ah(IRK, prand=70:81:94) -> 0D:FB:AA
        assertTrue(BleCrypto.verifyRpa("70:81:94:0D:FB:AA", testIrk))
        assertTrue(BleCrypto.verifyRpa("70-81-94-0d-fb-aa", testIrk))

        // Negative checks: altered hash, altered prand, wrong IRK, malformed MAC
        assertFalse(BleCrypto.verifyRpa("70:81:94:0D:FB:AB", testIrk))
        assertFalse(BleCrypto.verifyRpa("71:81:94:0D:FB:AA", testIrk))
        assertFalse(BleCrypto.verifyRpa("70:81:94:0D:FB:AA", ByteArray(16)))
        assertFalse(BleCrypto.verifyRpa("not-a-mac", testIrk))
        assertFalse(BleCrypto.verifyRpa("70:81:94:0D:FB:AA", ByteArray(15)))
    }

    @Test
    fun testParseEncryptedBudsAdAndCaseAdWithFFSentinel() {
        // Buds CT1 plaintext: [01, D7 (87% charging), 5C (92% discharging), 40 (64% discharging), 0...]
        val budsCipher1 = hex("6313A88916A1A7BBC803B35A4A907C68")
        // status=0x0A -> bit 0x20=0 (primaryIsLeft=true), bit 0x02=1 (primary in ear), bit 0x08=1 (secondary in ear)
        // byte 8 = 0x01 -> bit 0x08=0 (lidOpen=true)
        val budsAd1 = byteArrayOf(
            0x07, 0x19, 0x01,
            0x27, 0x20, // modelId = 0x2720
            0x0A,       // status: primaryIsLeft=true, leftInEar=true, rightInEar=true
            0x89.toByte(), 0x46, // unencrypted nibbles (ignored when encKey decrypts)
            0x01,       // lidOpen=true
            0x00, 0x00
        ) + budsCipher1

        val res1 = BleContinuityParser.parseBudsAd(budsAd1, testEncKey, nowElapsedMs = 5000L)
        assertNotNull(res1)
        res1!!
        assertEquals(DataSource.BLE_BUDS, res1.source)
        assertEquals(0x2720, res1.modelId)
        assertEquals(true, res1.primaryIsLeft)
        assertEquals(true, res1.leftInEar)
        assertEquals(true, res1.rightInEar)
        assertEquals(true, res1.lidOpen)
        assertEquals(5000L, res1.batteries.first().timestampElapsedMs)

        val map1 = res1.batteries.associateBy { it.component }
        assertEquals(87, map1[PodComponent.LEFT]?.level)
        assertEquals(ChargeStatus.CHARGING, map1[PodComponent.LEFT]?.status)
        assertEquals(92, map1[PodComponent.RIGHT]?.level)
        assertEquals(ChargeStatus.DISCHARGING, map1[PodComponent.RIGHT]?.status)
        assertEquals(64, map1[PodComponent.CASE]?.level)
        assertEquals(ChargeStatus.DISCHARGING, map1[PodComponent.CASE]?.status)

        // Buds CT2 plaintext: [01, 2D (45% discharging), FF (sentinel), FF (sentinel), 0...]
        // Test right-is-primary (status bit 0x20 set: 0x22 -> primary=Right in ear, secondary=Left not in ear) and lid closed (byte 8 bit 0x08 = 1)
        val budsCipher2 = hex("505472D4A2CCD1C67353675701D407F2")
        val budsAd2 = byteArrayOf(
            0x07, 0x19, 0x01,
            0x27, 0x20,
            0x22, // primaryIsLeft=false, primaryInEar(Right)=true, secondaryInEar(Left)=false
            0x4F, 0x0F,
            0x08, // lidOpen=false
            0x00, 0x00
        ) + budsCipher2

        val res2 = BleContinuityParser.parseBudsAd(budsAd2, testEncKey, nowElapsedMs = 6000L)!!
        assertEquals(false, res2.primaryIsLeft)
        assertEquals(false, res2.leftInEar)
        assertEquals(true, res2.rightInEar)
        assertEquals(false, res2.lidOpen)
        assertEquals(1, res2.batteries.size)
        assertEquals(PodComponent.RIGHT, res2.batteries[0].component)
        assertEquals(45, res2.batteries[0].level)
        assertEquals(ChargeStatus.DISCHARGING, res2.batteries[0].status)

        // Closed-Case Ad with preceding TLV chunk and 0xFF sentinel for Left bud:
        // Plaintext: pt[1]=0x20, pt[3]=0xC1 (Case 65% charging), pt[4]=0xFF (Left sentinel!), pt[5]=0x53 (Right 83% discharging), pt[15]=0x00
        val caseCipher = hex("444202F9C22B80C0D0BDE2B826CB1C83")
        val caseAd = byteArrayOf(
            0x10, 0x02, 0xAA.toByte(), 0xBB.toByte(), // unrelated Continuity TLV chunk before 0x07
            0x07, 0x11, 0x06
        ) + caseCipher

        val caseRes = BleContinuityParser.parseCaseAd(caseAd, testEncKey, nowElapsedMs = 9000L)
        assertNotNull(caseRes)
        caseRes!!
        assertEquals(DataSource.BLE_CASE, caseRes.source)
        // pt[2] = 0x00 -> lid byte bit 0x08 clear -> open, counter 0 (layout confirmed on AirPods Pro 3).
        assertEquals(true, caseRes.lidOpen)
        assertEquals(0, caseRes.lidOpenCounter)
        assertEquals(2, caseRes.batteries.size)
        val caseMap = caseRes.batteries.associateBy { it.component }
        assertEquals(65, caseMap[PodComponent.CASE]?.level)
        assertEquals(ChargeStatus.CHARGING, caseMap[PodComponent.CASE]?.status)
        assertNull(caseMap[PodComponent.LEFT]) // 0xFF sentinel MUST NOT emit 127%!
        assertEquals(83, caseMap[PodComponent.RIGHT]?.level)
        assertEquals(ChargeStatus.DISCHARGING, caseMap[PodComponent.RIGHT]?.status)
    }

    @Test
    fun testParseUnencryptedBudsFallbackAndInvalidCaseAdRejected() {
        // Unencrypted fallback (encKey = null):
        // status=0x02 -> primaryIsLeft=true, leftInEar=true, rightInEar=false
        // byte 6 = 0xA7 -> primary(Left)=0xA (100%), secondary(Right)=0x7 (70%)
        // byte 7 = 0x5F -> charging flags 0x5 (primary=true, secondary=false, case=true), case nibble=0xF (null/absent)
        val unencryptedAd = byteArrayOf(
            0x07, 0x19, 0x01,
            0x14, 0x20,
            0x02,
            0xA7.toByte(),
            0x5F,
            0x00,
            0x00, 0x00
        ) + ByteArray(16)

        val res = BleContinuityParser.parseBudsAd(unencryptedAd, encKey = null, nowElapsedMs = 1000L)!!
        assertEquals(true, res.primaryIsLeft)
        assertEquals(true, res.leftInEar)
        assertEquals(false, res.rightInEar)
        assertEquals(true, res.lidOpen)
        val map = res.batteries.associateBy { it.component }
        assertEquals(2, map.size)
        assertEquals(100, map[PodComponent.LEFT]?.level)
        assertEquals(ChargeStatus.CHARGING, map[PodComponent.LEFT]?.status)
        assertEquals(70, map[PodComponent.RIGHT]?.level)
        assertEquals(ChargeStatus.DISCHARGING, map[PodComponent.RIGHT]?.status)
        assertNull(map[PodComponent.CASE])

        // Invalid Case ad (pt[1] != 0x20) must return null
        val badCaseCipher = hex("7644477BF12EDC898E2F4592DBE2A5AF")
        val badCaseAd = byteArrayOf(0x07, 0x11, 0x06) + badCaseCipher
        assertNull(BleContinuityParser.parseCaseAd(badCaseAd, testEncKey, nowElapsedMs = 2000L))

        // Direct AES-ECB block helper round-trip check
        val pt = hex("002000C1FF5300000000000000000000")
        val ct = hex("444202F9C22B80C0D0BDE2B826CB1C83")
        assertArrayEquals(pt, BleCrypto.decryptAesEcbBlock(ct, testEncKey))
    }

    @Test
    fun testParseCaseAdDecodesLidByteFromAirPodsPro3Plaintext() {
        // Decrypted 0x07/0x06 plaintexts captured from AirPods Pro 3 on the X10 (2026-12-06 07:22).
        // pt[2] is the lid byte: bit 0x08 = lid closed, low 3 bits = lid-open counter.
        val closed = encryptedCaseAd("2920085ECACB5B020000010067330000")
        val reopened = encryptedCaseAd("2920015ECACB5B020000010086330000")

        val closedRes = BleContinuityParser.parseCaseAd(closed, testEncKey, nowElapsedMs = 1000L)!!
        assertEquals(false, closedRes.lidOpen)
        assertEquals(0, closedRes.lidOpenCounter)
        val batteries = closedRes.batteries.associateBy { it.component }
        assertEquals(94, batteries[PodComponent.CASE]?.level)
        assertEquals(74, batteries[PodComponent.LEFT]?.level)
        assertEquals(ChargeStatus.CHARGING, batteries[PodComponent.LEFT]?.status)
        assertEquals(75, batteries[PodComponent.RIGHT]?.level)

        val openRes = BleContinuityParser.parseCaseAd(reopened, testEncKey, nowElapsedMs = 2000L)!!
        assertEquals(true, openRes.lidOpen)
        assertEquals(1, openRes.lidOpenCounter)
    }

    private fun encryptedCaseAd(plaintextHex: String): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(testEncKey, "AES"))
        return byteArrayOf(0x07, 0x11, 0x06) + cipher.doFinal(hex(plaintextHex))
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
