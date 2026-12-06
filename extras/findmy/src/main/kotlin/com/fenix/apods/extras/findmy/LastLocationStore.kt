package com.fenix.apods.extras.findmy

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.fenix.apods.engine.transport.ConnectionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

data class DropLocation(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampEpochMs: Long,
    val deviceName: String
)

data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val timestampEpochMs: Long
)

interface LocationProviderBridge {
    fun hasLocationPermission(): Boolean
    suspend fun fetchCurrentOrLastLocation(): LocationFix?
}

interface DropLocationPersistence {
    fun load(): DropLocation?
    fun save(location: DropLocation)
    fun clear()
}

class SharedPreferencesDropLocationPersistence(
    context: Context
) : DropLocationPersistence {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): DropLocation? {
        val lat = prefs.getString(KEY_LATITUDE, null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString(KEY_LONGITUDE, null)?.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            return null
        }
        val accuracy = prefs.getFloat(KEY_ACCURACY, 0f).takeIf { it.isFinite() && it >= 0f } ?: 0f
        val timestamp = prefs.getLong(KEY_TIMESTAMP_MS, 0L)
        if (timestamp <= 0L) return null
        val deviceName = prefs.getString(KEY_DEVICE_NAME, null).orEmpty().ifBlank { "AirPods Pro 3" }
        return DropLocation(
            latitude = lat,
            longitude = lon,
            accuracyMeters = accuracy,
            timestampEpochMs = timestamp,
            deviceName = deviceName
        )
    }

    override fun save(location: DropLocation) {
        val safeAccuracy = location.accuracyMeters.takeIf { it.isFinite() && it >= 0f } ?: 0f
        prefs.edit {
            putString(KEY_LATITUDE, location.latitude.toString())
            putString(KEY_LONGITUDE, location.longitude.toString())
            putFloat(KEY_ACCURACY, safeAccuracy)
            putLong(KEY_TIMESTAMP_MS, location.timestampEpochMs)
            putString(KEY_DEVICE_NAME, location.deviceName)
        }
    }

    override fun clear() {
        prefs.edit {
            remove(KEY_LATITUDE)
            remove(KEY_LONGITUDE)
            remove(KEY_ACCURACY)
            remove(KEY_TIMESTAMP_MS)
            remove(KEY_DEVICE_NAME)
        }
    }

    private companion object {
        const val PREFS_NAME = "apods_findmy_prefs"
        const val KEY_LATITUDE = "drop_latitude"
        const val KEY_LONGITUDE = "drop_longitude"
        const val KEY_ACCURACY = "drop_accuracy_m"
        const val KEY_TIMESTAMP_MS = "drop_timestamp_ms"
        const val KEY_DEVICE_NAME = "drop_device_name"
    }
}

class AndroidLocationProviderBridge(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val wallClockEpochMs: () -> Long = { System.currentTimeMillis() }
) : LocationProviderBridge {

    private val appContext = context.applicationContext
    private val locationManager: LocationManager? =
        appContext.getSystemService(LocationManager::class.java)
    private val directExecutor = Executor { runnable -> runnable.run() }

    override fun hasLocationPermission(): Boolean =
        hasFineLocationPermission() || hasCoarseLocationPermission()

    private fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    private fun hasCoarseLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override suspend fun fetchCurrentOrLastLocation(): LocationFix? {
        if (!hasLocationPermission()) return null
        val manager = locationManager ?: return null

        return withContext(ioDispatcher) {
            val includeGps = hasFineLocationPermission()
            val cached = readBestLastKnownLocation(manager, includeGps)
            val nowMs = wallClockEpochMs()
            if (cached != null && (nowMs - cached.time) <= FRESH_FIX_MAX_AGE_MS) {
                return@withContext cached.toLocationFix(nowMs)
            }

            val current = queryCurrentLocation(manager, includeGps)
            val chosen = pickBetterLocation(current, cached)
            chosen?.toLocationFix(wallClockEpochMs())
        }
    }

    @SuppressLint("MissingPermission")
    private fun readBestLastKnownLocation(
        manager: LocationManager,
        includeGps: Boolean
    ): Location? {
        val candidates = buildList {
            add(LocationManager.FUSED_PROVIDER)
            if (includeGps) {
                add(LocationManager.GPS_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        var best: Location? = null
        for (provider in candidates) {
            val loc = try {
                manager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } catch (_: Throwable) {
                null
            } ?: continue
            if (!isValidCoordinate(loc)) continue
            best = pickBetterLocation(loc, best)
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun queryCurrentLocation(
        manager: LocationManager,
        includeGps: Boolean
    ): Location? {
        val activeProviders = buildList {
            add(LocationManager.FUSED_PROVIDER)
            if (includeGps) {
                add(LocationManager.GPS_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { provider ->
            runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (activeProviders.isEmpty()) return null

        return withTimeoutOrNull(CURRENT_FIX_TIMEOUT_MS) {
            val perProviderBudgetMs = (CURRENT_FIX_TIMEOUT_MS / activeProviders.size.toLong())
                .coerceAtLeast(600L)
            for (provider in activeProviders) {
                val loc = withTimeoutOrNull(perProviderBudgetMs) {
                    suspendCancellableCoroutine { continuation ->
                        val signal = CancellationSignal()
                        val resumed = AtomicBoolean(false)
                        continuation.invokeOnCancellation {
                            runCatching { signal.cancel() }
                        }
                        try {
                            manager.getCurrentLocation(
                                provider,
                                signal,
                                directExecutor
                            ) { location ->
                                if (resumed.compareAndSet(false, true) && continuation.isActive) {
                                    continuation.resume(location?.takeIf(::isValidCoordinate))
                                }
                            }
                        } catch (_: SecurityException) {
                            if (resumed.compareAndSet(false, true) && continuation.isActive) {
                                continuation.resume(null)
                            }
                        } catch (_: Throwable) {
                            if (resumed.compareAndSet(false, true) && continuation.isActive) {
                                continuation.resume(null)
                            }
                        }
                    }
                }
                if (loc != null) return@withTimeoutOrNull loc
            }
            null
        }
    }

    private fun pickBetterLocation(a: Location?, b: Location?): Location? {
        if (a == null) return b
        if (b == null) return a
        val timeDelta = a.time - b.time
        return when {
            timeDelta > SIGNIF_NEWER_MS -> a
            timeDelta < -SIGNIF_NEWER_MS -> b
            else -> {
                val accA = if (a.hasAccuracy()) a.accuracy else Float.MAX_VALUE
                val accB = if (b.hasAccuracy()) b.accuracy else Float.MAX_VALUE
                if (accA <= accB) a else b
            }
        }
    }

    private fun isValidCoordinate(location: Location): Boolean {
        val lat = location.latitude
        val lon = location.longitude
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return false
        return !(lat == 0.0 && lon == 0.0)
    }

    private fun Location.toLocationFix(fallbackEpochMs: Long): LocationFix = LocationFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = if (hasAccuracy() && accuracy.isFinite()) accuracy.coerceAtLeast(0f) else 0f,
        timestampEpochMs = time.takeIf { it > 0L } ?: fallbackEpochMs
    )

    private companion object {
        const val FRESH_FIX_MAX_AGE_MS: Long = 120_000L
        const val CURRENT_FIX_TIMEOUT_MS: Long = 2_000L
        const val SIGNIF_NEWER_MS: Long = 60_000L
    }
}

/**
 * Records and persists the AirPods' last-known GPS drop location whenever an active
 * `ConnectionPhase.READY` session drops to `ConnectionPhase.DISCONNECTED` or `ConnectionPhase.BLE_NEARBY`
 * (including transitions through `ConnectionPhase.RECONNECTING`) when location permission is
 * granted, while isolating all location/persistence exceptions away from `:engine`.
 */
class LastLocationStore(
    private val locationProvider: LocationProviderBridge,
    private val persistence: DropLocationPersistence,
    private val wallClockEpochMs: () -> Long = { System.currentTimeMillis() }
) {
    private val phaseLock = Any()
    private val writeLock = Any()
    private val captureGeneration = AtomicLong(0L)
    private var hadReadySession: Boolean = false

    private val _lastDropLocation = MutableStateFlow(
        runCatching { persistence.load() }.getOrNull()
    )
    val lastDropLocation: StateFlow<DropLocation?> = _lastDropLocation.asStateFlow()

    private val _lastLocationError = MutableStateFlow<String?>(null)
    val lastLocationError: StateFlow<String?> = _lastLocationError.asStateFlow()

    fun hasLocationPermission(): Boolean =
        runCatching { locationProvider.hasLocationPermission() }.getOrDefault(false)

    fun shouldCaptureOnPhaseTransition(phase: ConnectionPhase): Boolean {
        val lostReadySession = synchronized(phaseLock) {
            when (phase) {
                ConnectionPhase.READY -> {
                    hadReadySession = true
                    false
                }
                ConnectionPhase.DISCONNECTED,
                ConnectionPhase.BLE_NEARBY -> {
                    val wasReady = hadReadySession
                    hadReadySession = false
                    wasReady
                }
                else -> false
            }
        }
        return lostReadySession && hasLocationPermission()
    }

    suspend fun onConnectionPhaseChanged(
        phase: ConnectionPhase,
        deviceName: String
    ): DropLocation? {
        if (!shouldCaptureOnPhaseTransition(phase)) return null
        return captureAndPersist(deviceName = deviceName, surfaceUnavailableNotice = false)
    }

    suspend fun captureOnDisconnectTransition(deviceName: String): DropLocation? {
        if (!hasLocationPermission()) return null
        return captureAndPersist(deviceName = deviceName, surfaceUnavailableNotice = false)
    }

    suspend fun captureCurrentLocation(deviceName: String): DropLocation? {
        if (!hasLocationPermission()) {
            _lastLocationError.value = "Grant location permission to pin AirPods coordinates"
            return null
        }
        return captureAndPersist(deviceName = deviceName, surfaceUnavailableNotice = true)
    }

    fun clearDropLocation() {
        synchronized(writeLock) {
            captureGeneration.incrementAndGet()
            runCatching { persistence.clear() }
            _lastDropLocation.value = null
            _lastLocationError.value = null
        }
    }

    fun clearError() {
        _lastLocationError.value = null
    }

    private suspend fun captureAndPersist(
        deviceName: String,
        surfaceUnavailableNotice: Boolean
    ): DropLocation? {
        val myGen = captureGeneration.incrementAndGet()
        val fix = try {
            locationProvider.fetchCurrentOrLastLocation()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            synchronized(writeLock) {
                if (captureGeneration.get() == myGen) {
                    _lastLocationError.value = "Location unavailable: ${t.message ?: "provider error"}"
                }
            }
            return null
        }

        if (fix == null) {
            if (surfaceUnavailableNotice) {
                synchronized(writeLock) {
                    if (captureGeneration.get() == myGen) {
                        _lastLocationError.value = "No recent GPS or network fix available yet"
                    }
                }
            }
            return null
        }

        if (!fix.latitude.isFinite() || !fix.longitude.isFinite() ||
            fix.latitude !in -90.0..90.0 || fix.longitude !in -180.0..180.0
        ) {
            synchronized(writeLock) {
                if (captureGeneration.get() == myGen) {
                    _lastLocationError.value = "Discarded invalid location fix"
                }
            }
            return null
        }

        val drop = DropLocation(
            latitude = fix.latitude,
            longitude = fix.longitude,
            accuracyMeters = fix.accuracyMeters.takeIf { it.isFinite() && it >= 0f } ?: 0f,
            timestampEpochMs = fix.timestampEpochMs.takeIf { it > 0L } ?: wallClockEpochMs(),
            deviceName = deviceName.ifBlank { "AirPods Pro 3" }
        )

        synchronized(writeLock) {
            if (captureGeneration.get() != myGen) {
                return null
            }
            runCatching { persistence.save(drop) }
                .onSuccess {
                    _lastLocationError.value = null
                }
                .onFailure { err ->
                    _lastLocationError.value = "Could not persist location pin: ${err.message ?: "storage error"}"
                }
            _lastDropLocation.value = drop
            return drop
        }
    }
}
