package com.fenix.apods.engine.ble

import android.bluetooth.le.ScanCallback
import com.fenix.apods.engine.store.MagicKeyStore
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.store.SecretCipher
import com.fenix.apods.engine.store.SecretStorage
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.PodComponent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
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

    @Test
    fun testStopScanDuringStartScanStopsPlatformScannerAndLeavesScanInactive() = runTest {
        val clock = FakeClock(elapsedMs = 5_000L)
        val storage = object : SecretStorage {
            private val map = ConcurrentHashMap<String, String>()
            override suspend fun putString(key: String, value: String) { map[key] = value }
            override suspend fun getString(key: String): String? = map[key]
            override suspend fun remove(key: String) { map.remove(key) }
            override suspend fun getAllKeys(): Set<String> = map.keys.toSet()
        }
        val cipher = object : SecretCipher {
            override fun encrypt(plaintext: ByteArray): String = plaintext.decodeToString()
            override fun decrypt(encoded: String): ByteArray = encoded.toByteArray()
        }
        val keyStore = MagicKeyStore(storage, cipher)

        lateinit var scanner: ApodsBleScanner
        var startCount = 0
        var stopCount = 0
        var platformScanning = false

        val driver = object : BleScanDriver {
            override fun hasScanPermission(): Boolean = true
            override fun isScannerAvailable(): Boolean = true
            override fun startScan(
                priority: BleScanPriority,
                callback: ScanCallback
            ) {
                startCount++
                platformScanning = true
                // Simulate stopScan() racing right while platform startScan() executes!
                scanner.stopScan()
            }

            override fun stopScan(callback: ScanCallback) {
                stopCount++
                platformScanning = false
            }
        }

        scanner = ApodsBleScanner(
            scope = this,
            keyStore = keyStore,
            clock = clock,
            onAdParsed = {},
            onStalenessTick = {},
            scanDriver = driver
        )

        scanner.startScan(BleScanPriority.LOW_POWER)
        runCurrent()

        assertEquals(1, startCount)
        assertEquals(1, stopCount)
        assertFalse(platformScanning)
        assertFalse(scanner.isScanActiveForTest())
    }

    @Test
    fun testDuplicateStartScanBeforeKeysLoadDoesNotDoubleStartPlatformScanner() = runTest {
        val clock = FakeClock(elapsedMs = 5_000L)
        val storage = object : SecretStorage {
            private val map = ConcurrentHashMap<String, String>()
            override suspend fun putString(key: String, value: String) { map[key] = value }
            override suspend fun getString(key: String): String? = map[key]
            override suspend fun remove(key: String) { map.remove(key) }
            override suspend fun getAllKeys(): Set<String> = map.keys.toSet()
        }
        val cipher = object : SecretCipher {
            override fun encrypt(plaintext: ByteArray): String = plaintext.decodeToString()
            override fun decrypt(encoded: String): ByteArray = encoded.toByteArray()
        }
        val keyStore = MagicKeyStore(storage, cipher)

        var startCount = 0
        var stopCount = 0
        val driver = object : BleScanDriver {
            override fun hasScanPermission(): Boolean = true
            override fun isScannerAvailable(): Boolean = true
            override fun startScan(priority: BleScanPriority, callback: ScanCallback) {
                startCount++
            }
            override fun stopScan(callback: ScanCallback) {
                stopCount++
            }
        }

        val scanner = ApodsBleScanner(
            scope = this,
            keyStore = keyStore,
            clock = clock,
            onAdParsed = {},
            onStalenessTick = {},
            scanDriver = driver
        )

        // Two rapid startScan() calls with same priority before coroutines run -> only 1 platform start!
        scanner.startScan(BleScanPriority.LOW_POWER)
        scanner.startScan(BleScanPriority.LOW_POWER)
        runCurrent()
        assertEquals(1, startCount)
        assertEquals(0, stopCount)

        // Changing priority to HIGH_ACCURACY restarts cleanly.
        scanner.setPriority(BleScanPriority.HIGH_ACCURACY)
        runCurrent()
        assertEquals(2, startCount)
        assertEquals(1, stopCount)

        scanner.stopScan()
        runCurrent()
    }

    @Test
    fun testColdStartCloseRangeOpenCaseRpaBootstrapsUntilIrkIsSaved() {
        val clock = FakeClock(elapsedMs = 5_000L)
        val processor = BleContinuityProcessor(clock)
        processor.targetMacHint = bondedMac

        // Unencrypted open-case AirPods buds ad (lidByte = 0x02 -> bit 3 = 0 -> lidOpen = true, counter = 2).
        val openCaseAd = byteArrayOf(
            0x07, 0x09, 0x01,
            0x27, 0x20,
            0x00,
            0x89.toByte(), 0x46,
            0x02,
            0x00, 0x00
        )
        val closedCaseAd = openCaseAd.copyOf().apply { this[8] = 0x0A }

        // Far away (-75 dBm) or closed case -> ignored during cold start.
        assertNull(processor.processAdvertisement("71:22:33:44:55:66", openCaseAd, rawRssi = -75))
        assertNull(processor.processAdvertisement("71:22:33:44:55:66", closedCaseAd, rawRssi = -45))

        // Close range (-50 dBm) open case before any IRK is saved -> bootstraps to targetMacHint!
        val bootstrapped = processor.processAdvertisement("71:22:33:44:55:66", openCaseAd, rawRssi = -50)
        assertNotNull(bootstrapped)
        assertEquals(bondedMac, bootstrapped!!.resolvedMac)
        assertEquals(true, bootstrapped.ad.lidOpen)
        assertEquals(2, bootstrapped.ad.lidOpenCounter)

        // Once IRK is saved, unknown RPA is strictly rejected even at -40 dBm.
        processor.updateKeys(mapOf(bondedMac to (testIrk to testEncKey)))
        assertNull(processor.processAdvertisement("71:22:33:44:55:66", openCaseAd, rawRssi = -40))
    }

    @Test
    fun testEncryptedCaseAdFromUnresolvableAddressIsIdentifiedByEncKey() {
        // 2026-12-06 X10: AirPods Pro 3 advertise only 0x07/0x06 encrypted ads from a static-random
        // address (C0:18:...) that no IRK resolves, so every lid-open ad was rejected.
        val clock = FakeClock(elapsedMs = 5_000L)
        val processor = BleContinuityProcessor(clock)
        processor.updateKeys(mapOf(bondedMac to (testIrk to testEncKey)))
        val address = "C0:18:23:0C:8B:A1"

        val lidOpenAd = encryptedCaseAd("2920015ECACB5B020000010086330000", testEncKey)
        val parsed = processor.processAdvertisement(address, lidOpenAd, rawRssi = -45)
        assertNotNull(parsed)
        assertEquals(bondedMac, parsed!!.resolvedMac)
        assertEquals(true, parsed.ad.lidOpen)
        assertEquals(1, parsed.ad.lidOpenCounter)

        // Someone else's AirPods: the ad does not decrypt to a valid block with our ENC_KEY.
        val strangerKey = hex("00112233445566778899AABBCCDDEEFF")
        val strangerAd = encryptedCaseAd("2920015ECACB5B020000010086330000", strangerKey)
        assertNull(processor.processAdvertisement(address, strangerAd, rawRssi = -45))
    }

    private fun encryptedCaseAd(plaintextHex: String, key: ByteArray): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"))
        return byteArrayOf(0x07, 0x11, 0x06) + cipher.doFinal(hex(plaintextHex))
    }

    private fun hex(s: String): ByteArray {
        val clean = s.replace(" ", "")
        return ByteArray(clean.length / 2) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
        }
    }
}
