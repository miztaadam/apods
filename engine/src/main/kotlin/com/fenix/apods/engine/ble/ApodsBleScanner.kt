package com.fenix.apods.engine.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.store.MagicKeyStore
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.protocol.ble.BleAdResult
import com.fenix.apods.protocol.ble.BleContinuityParser
import com.fenix.apods.protocol.ble.BleCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

enum class BleScanPriority {
    LOW_POWER,
    BALANCED,
    HIGH_ACCURACY
}

data class ParsedBleAd(
    val resolvedMac: String,
    val ad: BleAdResult,
    val smoothedRssiDbm: Int
)

internal interface BleScanDriver {
    fun hasScanPermission(): Boolean
    fun isScannerAvailable(): Boolean
    fun startScan(priority: BleScanPriority, callback: ScanCallback)
    fun stopScan(callback: ScanCallback)
}

internal class AndroidBleScanDriver(
    private val context: Context
) : BleScanDriver {

    override fun hasScanPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED

    override fun isScannerAvailable(): Boolean = obtainLeScanner() != null

    @SuppressLint("MissingPermission")
    override fun startScan(
        priority: BleScanPriority,
        callback: ScanCallback
    ) {
        if (!hasScanPermission()) return
        val scanner = obtainLeScanner() ?: return
        val filters = buildContinuityFilters(narrow = priority == BleScanPriority.HIGH_ACCURACY)
        val settings = ScanSettings.Builder()
            .setScanMode(mapScanMode(priority))
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
            .setNumOfMatches(ScanSettings.MATCH_NUM_MAX_ADVERTISEMENT)
            .setReportDelay(0L)
            .build()
        scanner.startScan(filters, settings, callback)
    }

    @SuppressLint("MissingPermission")
    override fun stopScan(callback: ScanCallback) {
        if (!hasScanPermission()) return
        val scanner = obtainLeScanner() ?: return
        scanner.stopScan(callback)
    }

    private fun obtainLeScanner(): BluetoothLeScanner? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter = manager?.adapter ?: return null
        if (!adapter.isEnabled) return null
        return adapter.bluetoothLeScanner
    }

    private fun buildContinuityFilters(narrow: Boolean): List<ScanFilter> {
        if (!narrow) {
            // Screen-off scans are filtered in the controller, and on the X10 a filter on the
            // manufacturer data bytes then passed nothing at all (0 adverts a minute with the case
            // open), so off-screen scans keep the plain Apple 0x004C filter.
            return listOf(
                ScanFilter.Builder()
                    .setManufacturerData(ApodsBleScanner.APPLE_MANUFACTURER_ID, ByteArray(0), ByteArray(0))
                    .build()
            )
        }
        // Full-duty (screen-on) scans match only Apple proximity-pairing adverts (Continuity type
        // 0x07 at the start of the manufacturer data), the form AirPods use for both the buds
        // (07 19 01 ...) and case (07 11 06 ...) adverts. The far more frequent iPhone, Mac and
        // Watch traffic (Nearby 0x10, Find My 0x12, Handoff 0x0C) is then dropped before it can
        // crowd the AirPods' own adverts out in a room with hundreds of Apple devices.
        val proximityPairingFilter = ScanFilter.Builder()
            .setManufacturerData(
                ApodsBleScanner.APPLE_MANUFACTURER_ID,
                byteArrayOf(ApodsBleScanner.PROXIMITY_PAIRING_TYPE),
                byteArrayOf(0xFF.toByte())
            )
            .build()
        return listOf(proximityPairingFilter)
    }

    private fun mapScanMode(priority: BleScanPriority): Int = when (priority) {
        BleScanPriority.LOW_POWER -> ScanSettings.SCAN_MODE_LOW_POWER
        BleScanPriority.BALANCED -> ScanSettings.SCAN_MODE_BALANCED
        BleScanPriority.HIGH_ACCURACY -> ScanSettings.SCAN_MODE_LOW_LATENCY
    }
}

/**
 * Pure, unit-testable BLE Continuity advertisement processor:
 * resolves Resolvable Private Addresses via [BleCrypto.verifyRpa], decrypts `0x01`/`0x06` payloads
 * using cached `ENC_KEY`s, and applies an exponential moving average (`alpha = 0.3f`) to RSSI.
 */
class BleContinuityProcessor(
    private val clock: MonotonicClock
) {
    private data class RssiEmaState(
        val ema: Float,
        val lastSeenElapsedMs: Long
    )

    private val lock = Any()
    private val keyCache = LinkedHashMap<String, Pair<ByteArray?, ByteArray?>>()
    private val rssiStates = ConcurrentHashMap<String, RssiEmaState>()

    @Volatile
    var targetMacHint: String? = null

    fun updateKeys(keysByMac: Map<String, Pair<ByteArray?, ByteArray?>>) {
        synchronized(lock) {
            keyCache.clear()
            for ((mac, pair) in keysByMac) {
                keyCache[mac.trim().uppercase(Locale.US)] = pair
            }
        }
    }

    fun processAdvertisement(
        deviceAddress: String,
        manufacturerData: ByteArray,
        rawRssi: Int
    ): ParsedBleAd? {
        val nowMs = clock.elapsedRealtimeMs()
        val normalizedAddr = deviceAddress.trim().uppercase(Locale.US)
        val snapshotKeys = synchronized(lock) { keyCache.toMap() }

        var matchedMac: String? = null
        var matchedEncKey: ByteArray? = null

        for ((pairedMac, pair) in snapshotKeys) {
            val irk = pair.first
            val addressMatches = normalizedAddr == pairedMac ||
                (irk != null && BleCrypto.verifyRpa(normalizedAddr, irk))
            if (addressMatches) {
                matchedMac = pairedMac
                matchedEncKey = pair.second
                break
            }
        }

        if (matchedMac == null) {
            // AirPods Pro 3 advertise the encrypted 0x07/0x06 ad from a static-random address no
            // IRK resolves. A block that decrypts and validates under a bonded ENC_KEY identifies
            // the AirPods just as well.
            for ((pairedMac, pair) in snapshotKeys) {
                val encKey = pair.second ?: continue
                val caseAd = BleContinuityParser.parseCaseAd(manufacturerData, encKey, nowMs) ?: continue
                return ParsedBleAd(
                    resolvedMac = pairedMac,
                    ad = caseAd,
                    smoothedRssiDbm = smoothRssi(pairedMac, rawRssi, nowMs)
                )
            }

            val hint = targetMacHint?.trim()?.uppercase(Locale.US)
            if (snapshotKeys.isEmpty() && hint != null) {
                if (normalizedAddr == hint) {
                    matchedMac = hint
                    matchedEncKey = null
                } else if (rawRssi >= COLD_START_PROXIMITY_RSSI_DBM) {
                    // Before the very first AACP session saves the 16-byte IRK, AirPods advertise
                    // using a rotating RPA. Allow close-range open-case AirPods buds ads to bootstrap
                    // the first auto-connect; strict IRK verification takes over once keys are saved.
                    val candidate = BleContinuityParser.parseBudsAd(manufacturerData, null, nowMs)
                    if (candidate != null && candidate.lidOpen == true) {
                        val smoothedRssi = smoothRssi(hint, rawRssi, nowMs)
                        return ParsedBleAd(
                            resolvedMac = hint,
                            ad = candidate,
                            smoothedRssiDbm = smoothedRssi
                        )
                    }
                    return null
                } else {
                    return null
                }
            } else {
                return null
            }
        }

        val parsedAd = (matchedEncKey?.let { enc ->
            BleContinuityParser.parseCaseAd(manufacturerData, enc, nowMs)
        }) ?: BleContinuityParser.parseBudsAd(manufacturerData, matchedEncKey, nowMs)
            ?: return null

        val smoothedRssi = smoothRssi(matchedMac, rawRssi, nowMs)
        return ParsedBleAd(
            resolvedMac = matchedMac,
            ad = parsedAd,
            smoothedRssiDbm = smoothedRssi
        )
    }

    fun clearRssiState() {
        rssiStates.clear()
    }

    private fun smoothRssi(mac: String, rawRssi: Int, nowMs: Long): Int {
        val next = rssiStates.compute(mac) { _, prev ->
            val ema = if (prev == null || (nowMs - prev.lastSeenElapsedMs) > RSSI_RESET_GAP_MS) {
                rawRssi.toFloat()
            } else {
                (RSSI_EMA_ALPHA * rawRssi) + ((1f - RSSI_EMA_ALPHA) * prev.ema)
            }
            RssiEmaState(ema = ema, lastSeenElapsedMs = nowMs)
        }!!
        return next.ema.roundToInt()
    }

    companion object {
        const val RSSI_EMA_ALPHA: Float = 0.3f
        private const val RSSI_RESET_GAP_MS: Long = 15_000L
        private const val COLD_START_PROXIMITY_RSSI_DBM: Int = -62
    }
}

/**
 * Adaptive Apple Continuity (`0x004C`) BLE scanner guarding all `BluetoothLeScanner` calls with
 * runtime `BLUETOOTH_SCAN` checks and handling Android scan-throttle failures via exponential backoff.
 */
class ApodsBleScanner internal constructor(
    private val scope: CoroutineScope,
    private val keyStore: MagicKeyStore,
    private val clock: MonotonicClock,
    private val onAdParsed: (ParsedBleAd) -> Unit,
    private val onStalenessTick: () -> Unit,
    private val scanDriver: BleScanDriver,
    private val onTrace: (String) -> Unit = {}
) {
    constructor(
        context: Context,
        scope: CoroutineScope,
        keyStore: MagicKeyStore,
        clock: MonotonicClock,
        onAdParsed: (ParsedBleAd) -> Unit,
        onStalenessTick: () -> Unit,
        onTrace: (String) -> Unit = {}
    ) : this(
        scope = scope,
        keyStore = keyStore,
        clock = clock,
        onAdParsed = onAdParsed,
        onStalenessTick = onStalenessTick,
        scanDriver = AndroidBleScanDriver(context),
        onTrace = onTrace
    )

    private val processor = BleContinuityProcessor(clock)
    private val lock = Any()
    private val platformLock = Any()

    private var scanDesired: Boolean = false
    private var scanActive: Boolean = false
    private var priority: BleScanPriority = BleScanPriority.BALANCED
    private var activePriority: BleScanPriority? = null
    private var retryJob: Job? = null
    private var tickJob: Job? = null
    private var retryIndex: Int = 0
    private val recentStartTimestamps = ArrayDeque<Long>()

    // Advert counts since the last stats line, to show whether the AirPods' adverts get through
    // when many other Apple devices are around. Guarded by [lock].
    private var appleAdvertsSinceStats: Int = 0
    private var airPodsAdvertsSinceStats: Int = 0
    private var lastAirPodsAdvertElapsedMs: Long? = null
    private var ticksSinceStats: Int = 0
    private val addressTracker = AdvertAddressTracker()

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            for (result in results) {
                handleScanResult(result)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            onTrace("BLE scan failed: error $errorCode")
            synchronized(lock) {
                scanActive = false
                activePriority = null
            }
            if (errorCode == SCAN_FAILED_ALREADY_STARTED) {
                synchronized(lock) {
                    if (scanDesired) {
                        scanActive = true
                        activePriority = priority
                    }
                }
                return
            }
            scheduleRetryBackoff()
        }
    }

    fun setTargetMacHint(mac: String?) {
        processor.targetMacHint = mac
    }

    suspend fun refreshKeys() {
        processor.updateKeys(keyStore.getAllKeys())
    }

    fun startScan(priority: BleScanPriority = this.priority) {
        val shouldRestart: Boolean
        synchronized(lock) {
            val priorityChanged = this.priority != priority
            this.priority = priority
            scanDesired = true
            ensureTickLoopRunningLocked()
            shouldRestart = !scanActive || priorityChanged
        }
        if (shouldRestart) {
            scope.launch {
                refreshKeys()
                startScanInternal()
            }
        }
    }

    fun setPriority(priority: BleScanPriority) {
        val shouldRestart: Boolean
        synchronized(lock) {
            if (this.priority == priority) return
            this.priority = priority
            shouldRestart = scanDesired
        }
        if (shouldRestart) {
            startScanInternal()
        }
    }

    fun stopScan() {
        synchronized(lock) {
            scanDesired = false
            retryJob?.cancel()
            retryJob = null
            tickJob?.cancel()
            tickJob = null
            retryIndex = 0
        }
        synchronized(platformLock) {
            val shouldStop = synchronized(lock) {
                if (!scanDesired && scanActive) {
                    scanActive = false
                    activePriority = null
                    true
                } else {
                    false
                }
            }
            if (shouldStop) {
                stopPlatformScannerCall()
            }
        }
    }

    fun hasScanPermission(): Boolean = scanDriver.hasScanPermission()

    internal fun isScanActiveForTest(): Boolean = synchronized(lock) { scanActive }

    private fun handleScanResult(result: ScanResult) {
        val mfgData = result.scanRecord?.getManufacturerSpecificData(APPLE_MANUFACTURER_ID) ?: return
        val address = result.device?.address ?: return
        synchronized(lock) {
            appleAdvertsSinceStats++
        }
        val parsed = processor.processAdvertisement(
            deviceAddress = address,
            manufacturerData = mfgData,
            rawRssi = result.rssi
        )
        logRawAdvert(address, result.rssi, mfgData, ours = parsed != null)
        if (parsed == null) return
        val nowMs = clock.elapsedRealtimeMs()
        synchronized(lock) {
            retryIndex = 0
            airPodsAdvertsSinceStats++
            lastAirPodsAdvertElapsedMs = nowMs
        }
        addressTracker.onOurAdvert(address.uppercase(Locale.US), nowMs)?.let(onTrace)
        onAdParsed(parsed)
    }

    /**
     * Raw advert recorder for field debugging, off unless switched on with
     * `adb shell setprop log.tag.ApodsRaw DEBUG`. Logs every AirPods-type (0x07) advert, every
     * advert we recognised, and every Apple advert close enough to be in arm's reach, so a capture
     * shows what the AirPods actually send where lid-open isn't seen.
     */
    private fun logRawAdvert(address: String, rssi: Int, mfgData: ByteArray, ours: Boolean) {
        if (!Log.isLoggable(RAW_ADVERT_TAG, Log.DEBUG)) return
        val type = mfgData.firstOrNull()?.toInt()?.and(0xFF) ?: -1
        val proximityPairing = type == (PROXIMITY_PAIRING_TYPE.toInt() and 0xFF)
        if (!ours && !proximityPairing && rssi < RAW_ADVERT_NEAR_RSSI_DBM) return
        val kind = AdvertAddressTracker.kindOf(address.uppercase(Locale.US))
        val hex = mfgData.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        Log.d(RAW_ADVERT_TAG, "$address $kind rssi=$rssi ours=$ours type=0x%02X len=${mfgData.size} $hex".format(type))
    }

    private fun startScanInternal() {
        if (!scanDriver.hasScanPermission() || !scanDriver.isScannerAvailable()) return

        synchronized(platformLock) {
            val currentPriority: BleScanPriority
            synchronized(lock) {
                if (!scanDesired) return
                currentPriority = priority
                if (scanActive && activePriority == currentPriority) return
                val nowMs = clock.elapsedRealtimeMs()
                while (recentStartTimestamps.isNotEmpty() &&
                    (nowMs - recentStartTimestamps.first()) > THROTTLE_WINDOW_MS
                ) {
                    recentStartTimestamps.removeFirst()
                }
                if (recentStartTimestamps.size >= MAX_STARTS_PER_WINDOW) {
                    onTrace("BLE scan restart held back: $MAX_STARTS_PER_WINDOW starts in ${THROTTLE_WINDOW_MS / 1000} s")
                    scheduleRetryBackoffLocked()
                    return
                }
                if (scanActive) {
                    stopPlatformScannerCall()
                    scanActive = false
                    activePriority = null
                }
                recentStartTimestamps.addLast(nowMs)
            }

            try {
                scanDriver.startScan(currentPriority, scanCallback)
                onTrace("BLE scan started ($currentPriority)")
                val stoppedDuringStart = synchronized(lock) {
                    if (!scanDesired) {
                        scanActive = false
                        activePriority = null
                        true
                    } else {
                        scanActive = true
                        activePriority = currentPriority
                        false
                    }
                }
                if (stoppedDuringStart) {
                    stopPlatformScannerCall()
                }
            } catch (_: SecurityException) {
                onTrace("BLE scan not started: no scan permission")
                synchronized(lock) {
                    scanActive = false
                    activePriority = null
                }
            } catch (e: IllegalStateException) {
                onTrace("BLE scan not started: ${e.message}")
                synchronized(lock) {
                    scanActive = false
                    activePriority = null
                }
                scheduleRetryBackoff()
            }
        }
    }

    private fun stopPlatformScannerCall() {
        if (!scanDriver.hasScanPermission()) return
        try {
            scanDriver.stopScan(scanCallback)
        } catch (_: SecurityException) {
            // Permission revoked dynamically while stopping.
        } catch (_: IllegalStateException) {
            // Bluetooth adapter already turned off.
        }
    }

    private fun scheduleRetryBackoff() {
        synchronized(lock) {
            scheduleRetryBackoffLocked()
        }
    }

    private fun scheduleRetryBackoffLocked() {
        if (!scanDesired) return
        retryJob?.cancel()
        val delayMs = RETRY_BACKOFF_MS[retryIndex.coerceAtMost(RETRY_BACKOFF_MS.lastIndex)]
        if (retryIndex < RETRY_BACKOFF_MS.lastIndex) retryIndex++
        retryJob = scope.launch {
            delay(delayMs)
            startScanInternal()
        }
    }

    private fun ensureTickLoopRunningLocked() {
        if (tickJob?.isActive == true) return
        tickJob = scope.launch {
            while (isActive) {
                delay(STALENESS_TICK_INTERVAL_MS)
                onStalenessTick()
                takeScanStatsLine()?.let(onTrace)
            }
        }
    }

    /** Every [STATS_INTERVAL_TICKS] ticks, a line on how many adverts arrived and how many were ours. */
    private fun takeScanStatsLine(): String? = synchronized(lock) {
        ticksSinceStats++
        if (ticksSinceStats < STATS_INTERVAL_TICKS) return@synchronized null
        ticksSinceStats = 0
        val apple = appleAdvertsSinceStats
        val ours = airPodsAdvertsSinceStats
        appleAdvertsSinceStats = 0
        airPodsAdvertsSinceStats = 0
        val lastOurs = lastAirPodsAdvertElapsedMs?.let { "${(clock.elapsedRealtimeMs() - it) / 1000} s ago" } ?: "never"
        val seconds = STATS_INTERVAL_TICKS * STALENESS_TICK_INTERVAL_MS / 1000
        val addresses = addressTracker.summary(clock.elapsedRealtimeMs())?.let { " [address: $it]" } ?: ""
        "BLE in last $seconds s: $apple Apple adverts passed the filter, $ours from your AirPods (last $lastOurs) " +
            "[scan=${if (scanActive) activePriority else "off"}]$addresses"
    }

    companion object {
        const val APPLE_MANUFACTURER_ID: Int = 0x004C
        const val PROXIMITY_PAIRING_TYPE: Byte = 0x07
        private const val RAW_ADVERT_TAG = "ApodsRaw"
        private const val RAW_ADVERT_NEAR_RSSI_DBM = -60
        private const val STATS_INTERVAL_TICKS: Int = 60
        private const val THROTTLE_WINDOW_MS: Long = 30_000L
        private const val MAX_STARTS_PER_WINDOW: Int = 4
        private const val STALENESS_TICK_INTERVAL_MS: Long = 1_000L
        private val RETRY_BACKOFF_MS: List<Long> = listOf(2_000L, 5_000L, 10_000L, 30_000L)
    }
}
