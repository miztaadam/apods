package com.fenix.apods.engine.ble

import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.PodComponent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BleContinuityProcessorTest {

    private class FakeClock(var elapsedMs: Long = 1_000L) : MonotonicClock {
        override fun elapsedRealtimeMs(): Long = elapsedMs
    }

    private val testIrk = hex("9B7D390AA610103405ADC857A33402EC")
    private val testEncKey = hex("102132435465768798A9BACBDCEDFE0F")
    private val verifiedRpa = "70:81:94:0D:FB:AA"
    private val bondedMac = "AA:BB:CC:DD:EE:FF"

    @Test
    fun testRpaResolutionDecryptionAndEmaRssiSmoothing() {
        val clock = FakeClock(elapsedMs = 2_000L)
        val processor = BleContinuityProcessor(clock)
        processor.updateKeys(mapOf(bondedMac to (testIrk to testEncKey)))

        val budsCipher = hex("6313A88916A1A7BBC803B35A4A907C68")
        val budsAd = byteArrayOf(
            0x07, 0x19, 0x01,
            0x27, 0x20,
            0x0A,
            0x89.toByte(), 0x46,
            0x01,
            0x00, 0x00
        ) + budsCipher

        // Stranger RPA must be ignored.
        assertNull(processor.processAdvertisement("70:81:94:0D:FB:AB", budsAd, rawRssi = -40))

        // Verified RPA resolves to bondedMac, decrypts 1% batteries, and initializes EMA RSSI.
        val first = processor.processAdvertisement(verifiedRpa, budsAd, rawRssi = -50)
        assertNotNull(first)
        first!!
        assertEquals(bondedMac, first.resolvedMac)
        assertEquals(-50, first.smoothedRssiDbm)
        assertEquals(DataSource.BLE_BUDS, first.ad.source)
        val left = first.ad.batteries.first { it.component == PodComponent.LEFT }
        assertEquals(87, left.level)

        // Second packet with -70 dBm -> EMA = 0.3 * (-70) + 0.7 * (-50) = -21 - 35 = -56 dBm.
        clock.elapsedMs = 3_000L
        val second = processor.processAdvertisement(verifiedRpa, budsAd, rawRssi = -70)!!
        assertEquals(-56, second.smoothedRssiDbm)

        // Closed-case 0x06 ad after > 15s resets EMA cleanly and skips 0xFF left sentinel.
        clock.elapsedMs = 20_000L
        val caseAd = byteArrayOf(0x07, 0x11, 0x06) + hex("444202F9C22B80C0D0BDE2B826CB1C83")
        val third = processor.processAdvertisement(verifiedRpa, caseAd, rawRssi = -42)!!
        assertEquals(DataSource.BLE_CASE, third.ad.source)
        assertEquals(-42, third.smoothedRssiDbm)
        assertNull(third.ad.batteries.firstOrNull { it.component == PodComponent.LEFT })
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
