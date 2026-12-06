package com.fenix.apods.extras.heartrate

import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.heartrate.db.HeartRateRepository
import com.fenix.apods.extras.heartrate.db.HeartRateSampleRecord
import com.fenix.apods.extras.heartrate.db.HeartRateSessionSummary
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.rtbuddy.RtBuddyCodec
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class HeartRateStatus {
    IDLE,
    WAITING_FOR_SENSOR,
    STREAMING,
    DISCONNECTED
}

data class HeartRateUiState(
    val status: HeartRateStatus = HeartRateStatus.IDLE,
    val currentBpm: Int? = null,
    val sessionMinBpm: Int? = null,
    val sessionAvgBpm: Int? = null,
    val sessionMaxBpm: Int? = null,
    val recentSamples: List<HeartRateSampleRecord> = emptyList(),
    val sessions: List<HeartRateSessionSummary> = emptyList(),
    val healthConnectAvailable: Boolean = false,
    val healthConnectGranted: Boolean = false,
    val unsyncedCount: Int = 0,
    val statusMessage: String? = null,
    val isAirPodsReady: Boolean = false
)

/** Transport abstraction decoupling `:extras:heartrate` tests from Android [ApodsEngine]. */
interface HeartRateTransport {
    val snapshot: StateFlow<ApodsSnapshot>
    val events: SharedFlow<AacpEvent>
    suspend fun sendPacket(raw: ByteArray): Boolean
}

class EngineHeartRateTransport(
    private val engine: ApodsEngine
) : HeartRateTransport {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val events: SharedFlow<AacpEvent> = engine.events
    override suspend fun sendPacket(raw: ByteArray): Boolean = engine.sendFireAndForget(raw)
}

/**
 * Coordinates optical heart-rate monitoring over AACP `RTBuddy`, persists readings to Room, and
 * syncs unsynced readings to Android Health Connect. All transport, storage, and Health Connect
 * exceptions are isolated into [uiState] so `:engine` and core AirPods controls never fail.
 */
class HeartRateController(
    private val transport: HeartRateTransport,
    private val repository: HeartRateRepository,
    private val healthConnect: HealthConnectClientBridge,
    private val scope: CoroutineScope,
    private val clockEpochMs: () -> Long = System::currentTimeMillis
) {
    private val stateMutex = Mutex()
    private val syncMutex = Mutex()
    private var nextSeq: Int = 1
    private var isMonitoring: Boolean = false
    private var needsSensorRestart: Boolean = false
    private var activeSessionId: Long? = null
    private var activeService: SensorServiceType? = null
    private var sessionSampleCount: Int = 0
    private var sessionSampleSum: Long = 0L
    private var sessionMin: Int? = null
    private var sessionMax: Int? = null
    private var silenceDeadline: Job? = null
    private var serviceFallbackUsed: Boolean = false

    private val _uiState = MutableStateFlow(
        HeartRateUiState(
            status = if (transport.snapshot.value.connectionPhase == ConnectionPhase.READY) {
                HeartRateStatus.IDLE
            } else {
                HeartRateStatus.DISCONNECTED
            },
            healthConnectAvailable = runCatching { healthConnect.isAvailable() }.getOrDefault(false),
            isAirPodsReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
        )
    )
    val uiState: StateFlow<HeartRateUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            stateMutex.withLock {
                if (!isMonitoring && activeSessionId == null) {
                    runCatching { repository.closeOrphanedSessions(clockEpochMs()) }
                }
            }
        }
        observeConnectionSnapshot()
        observeHeartRateEvents()
        observeHistory()
        scope.launch {
            refreshHealthConnectStatus()
        }
    }

    suspend fun startMonitoring(): Boolean = stateMutex.withLock {
        if (isMonitoring) return true

        val snap = transport.snapshot.value
        if (snap.connectionPhase != ConnectionPhase.READY) {
            _uiState.update {
                it.copy(
                    status = HeartRateStatus.DISCONNECTED,
                    isAirPodsReady = false,
                    statusMessage = "Connect AirPods Pro 3 before starting heart rate monitoring"
                )
            }
            return false
        }

        val service = RtBuddyCodec.selectHeartRateService(snap.metadata?.version3.orEmpty())
        val seq = nextSeq++
        val packet = RtBuddyCodec.encodeSetReportInterval(service, REPORT_INTERVAL_MICROS, seq)
        val sent = try {
            transport.sendPacket(packet)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(statusMessage = "Failed to start heart rate sensor: ${t.message ?: "transport error"}")
            }
            return false
        }

        if (!sent) {
            _uiState.update {
                it.copy(statusMessage = "AirPods could not accept heart rate start command")
            }
            return false
        }

        withContext(NonCancellable) {
            var storageError: String? = null
            val sessionId = try {
                repository.startSession(clockEpochMs())
            } catch (t: Throwable) {
                storageError = "Heart rate history unavailable: ${t.message ?: "storage error"}"
                null
            }

            isMonitoring = true
            needsSensorRestart = false
            activeSessionId = sessionId
            activeService = service
            serviceFallbackUsed = false
            armSilenceDeadline()
            sessionSampleCount = 0
            sessionSampleSum = 0L
            sessionMin = null
            sessionMax = null

            _uiState.update {
                it.copy(
                    status = HeartRateStatus.WAITING_FOR_SENSOR,
                    currentBpm = null,
                    sessionMinBpm = null,
                    sessionAvgBpm = null,
                    sessionMaxBpm = null,
                    statusMessage = storageError,
                    isAirPodsReady = true
                )
            }
        }
        true
    }

    suspend fun stopMonitoring(): Boolean = stateMutex.withLock {
        if (!isMonitoring) return false

        val snap = transport.snapshot.value
        val service = activeService ?: RtBuddyCodec.selectHeartRateService(snap.metadata?.version3.orEmpty())
        val sessionId = activeSessionId

        isMonitoring = false
        needsSensorRestart = false
        activeSessionId = null
        activeService = null
        cancelSilenceDeadline()

        withContext(NonCancellable) {
            var stopError: String? = null
            if (snap.connectionPhase == ConnectionPhase.READY) {
                val stopPacket = RtBuddyCodec.encodeSetReportInterval(service, 0L, nextSeq++)
                try {
                    if (!transport.sendPacket(stopPacket)) {
                        stopError = "AirPods did not confirm heart rate sensor stop"
                    }
                } catch (t: Throwable) {
                    stopError = "Failed to stop sensor cleanly: ${t.message ?: "transport error"}"
                }
            }

            val closeError = closeSessionSafely(sessionId, "Failed to close session record")
            stopError = stopError ?: closeError

            val isReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY
            _uiState.update {
                it.copy(
                    status = if (isReady) HeartRateStatus.IDLE else HeartRateStatus.DISCONNECTED,
                    currentBpm = null,
                    isAirPodsReady = isReady,
                    statusMessage = stopError ?: it.statusMessage
                )
            }
        }
        true
    }

    suspend fun syncToHealthConnect(): SyncResult = syncMutex.withLock {
        return try {
            val available = healthConnect.isAvailable()
            if (!available) {
                _uiState.update {
                    it.copy(
                        healthConnectAvailable = false,
                        healthConnectGranted = false,
                        statusMessage = "Health Connect is not available on this device"
                    )
                }
                return SyncResult.Unavailable
            }

            val granted = healthConnect.hasWritePermission()
            if (!granted) {
                _uiState.update {
                    it.copy(
                        healthConnectAvailable = true,
                        healthConnectGranted = false,
                        statusMessage = "Grant Health Connect Heart Rate permission to sync"
                    )
                }
                return SyncResult.PermissionDenied
            }

            _uiState.update {
                it.copy(healthConnectAvailable = true, healthConnectGranted = true)
            }

            val unsynced = repository.getUnsyncedSamples()
            if (unsynced.isEmpty()) {
                _uiState.update {
                    it.copy(statusMessage = "All heart rate readings are already synced")
                }
                return SyncResult.NothingToSync
            }

            val writeResult = healthConnect.writeHeartRateSamples(unsynced)
            if (writeResult.isSuccess) {
                val syncedCount = writeResult.getOrDefault(unsynced.size)
                withContext(NonCancellable) {
                    repository.markSynced(unsynced.map { it.id })
                    _uiState.update {
                        it.copy(
                            statusMessage = "Synced $syncedCount heart rate reading${if (syncedCount == 1) "" else "s"} to Health Connect"
                        )
                    }
                }
                SyncResult.Success(syncedCount)
            } else {
                val reason = writeResult.exceptionOrNull()?.message ?: "Health Connect write failed"
                _uiState.update {
                    it.copy(statusMessage = "Health Connect sync failed: $reason")
                }
                SyncResult.Failed(reason)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val reason = t.message ?: "Health Connect error"
            _uiState.update {
                it.copy(statusMessage = "Health Connect sync failed: $reason")
            }
            SyncResult.Failed(reason)
        }
    }

    suspend fun refreshHealthConnectStatus() {
        try {
            val available = healthConnect.isAvailable()
            val granted = if (available) healthConnect.hasWritePermission() else false
            _uiState.update {
                it.copy(
                    healthConnectAvailable = available,
                    healthConnectGranted = granted
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(
                    healthConnectAvailable = false,
                    healthConnectGranted = false,
                    statusMessage = "Health Connect check failed: ${t.message ?: "unknown error"}"
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun observeConnectionSnapshot() {
        scope.launch {
            transport.snapshot
                .map { it.connectionPhase to it.metadata?.version3 }
                .distinctUntilChanged()
                .collect { (phase, version3) ->
                    handleConnectionPhase(phase, version3)
                }
        }
    }

    private suspend fun handleConnectionPhase(phase: ConnectionPhase, version3: String?) {
        if (phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.BLE_NEARBY) {
            stateMutex.withLock {
                val wasMonitoring = isMonitoring
                val sessionId = activeSessionId
                isMonitoring = false
                needsSensorRestart = false
                activeSessionId = null
                activeService = null
                cancelSilenceDeadline()

                val closeError = closeSessionSafely(sessionId, "Failed to save session end on disconnect")

                _uiState.update {
                    it.copy(
                        status = HeartRateStatus.DISCONNECTED,
                        currentBpm = null,
                        isAirPodsReady = false,
                        statusMessage = closeError ?: if (wasMonitoring) {
                            DISCONNECTED_WHILE_MONITORING_MSG
                        } else {
                            it.statusMessage
                        }
                    )
                }
            }
            return
        }

        val isReady = phase == ConnectionPhase.READY
        stateMutex.withLock {
            if (!isReady) {
                if (isMonitoring) {
                    needsSensorRestart = true
                    cancelSilenceDeadline()
                }
                _uiState.update { current ->
                    current.copy(
                        status = if (isMonitoring) HeartRateStatus.WAITING_FOR_SENSOR else HeartRateStatus.DISCONNECTED,
                        currentBpm = null,
                        isAirPodsReady = false
                    )
                }
                return@withLock
            }

            if (isMonitoring && needsSensorRestart) {
                // Resume whatever service was running (possibly the silent-service fallback).
                val service = activeService ?: RtBuddyCodec.selectHeartRateService(version3.orEmpty())
                val restartPacket = RtBuddyCodec.encodeSetReportInterval(service, REPORT_INTERVAL_MICROS, nextSeq++)
                val resumeFailureReason: String? = try {
                    if (transport.sendPacket(restartPacket)) null else "AirPods rejected heart rate restart"
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    t.message ?: "transport error"
                }

                if (resumeFailureReason == null) {
                    needsSensorRestart = false
                    activeService = service
                    if (sessionSampleCount == 0) armSilenceDeadline()
                    _uiState.update { current ->
                        current.copy(
                            status = HeartRateStatus.WAITING_FOR_SENSOR,
                            isAirPodsReady = true,
                            statusMessage = clearDisconnectBannerIfNeeded(current.statusMessage)
                        )
                    }
                } else {
                    val sessionId = activeSessionId
                    isMonitoring = false
                    needsSensorRestart = false
                    activeSessionId = null
                    activeService = null
                    cancelSilenceDeadline()
                    val closeError = closeSessionSafely(sessionId, "Failed to close session record")
                    _uiState.update { current ->
                        current.copy(
                            status = HeartRateStatus.IDLE,
                            currentBpm = null,
                            isAirPodsReady = true,
                            statusMessage = closeError
                                ?: "Failed to resume heart rate sensor after reconnect: $resumeFailureReason"
                        )
                    }
                }
                return@withLock
            }

            val preferredService = RtBuddyCodec.selectHeartRateService(version3.orEmpty())
            if (isMonitoring &&
                !needsSensorRestart &&
                sessionSampleCount == 0 &&
                !serviceFallbackUsed &&
                activeService != null &&
                activeService != preferredService
            ) {
                val switchPacket = RtBuddyCodec.encodeSetReportInterval(
                    preferredService,
                    REPORT_INTERVAL_MICROS,
                    nextSeq++
                )
                val switched = try {
                    transport.sendPacket(switchPacket)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
                if (switched) {
                    activeService = preferredService
                    armSilenceDeadline()
                }
            }

            _uiState.update { current ->
                val nextStatus = if (isMonitoring) current.status else HeartRateStatus.IDLE
                current.copy(
                    status = nextStatus,
                    isAirPodsReady = true,
                    statusMessage = clearDisconnectBannerIfNeeded(current.statusMessage)
                )
            }
        }
    }

    private suspend fun closeSessionSafely(sessionId: Long?, errorPrefix: String): String? {
        if (sessionId == null) return null
        return try {
            repository.endSession(sessionId, clockEpochMs())
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            "$errorPrefix: ${t.message ?: "storage error"}"
        }
    }

    /**
     * Starts (or restarts) the deadline for the first reading from [activeService]. Firmware picks
     * the service by major version, but a model can acknowledge one service and never stream it
     * (AirPods Pro 3 does this with HEARTRATE 19), so silence past the deadline means "try the other one".
     * Call with [stateMutex] held.
     */
    private fun armSilenceDeadline() {
        silenceDeadline?.cancel()
        silenceDeadline = scope.launch {
            delay(SENSOR_SILENCE_TIMEOUT_MS)
            onSensorSilent()
        }
    }

    /** Call with [stateMutex] held. */
    private fun cancelSilenceDeadline() {
        silenceDeadline?.cancel()
        silenceDeadline = null
    }

    private suspend fun onSensorSilent() = stateMutex.withLock {
        // This coroutine is the deadline itself; forget it rather than cancel it.
        silenceDeadline = null
        if (!isMonitoring || needsSensorRestart || sessionSampleCount > 0) return@withLock
        val silentService = activeService ?: return@withLock

        if (serviceFallbackUsed) {
            _uiState.update { it.copy(statusMessage = NO_READINGS_MSG) }
            return@withLock
        }
        serviceFallbackUsed = true

        val fallbackService = if (silentService == SensorServiceType.HEARTRATE_COMMAND) {
            SensorServiceType.HEARTRATE
        } else {
            SensorServiceType.HEARTRATE_COMMAND
        }
        try {
            transport.sendPacket(RtBuddyCodec.encodeSetReportInterval(silentService, 0L, nextSeq++))
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best effort: a failed stop must not block trying the other service.
        }
        val started = try {
            transport.sendPacket(
                RtBuddyCodec.encodeSetReportInterval(fallbackService, REPORT_INTERVAL_MICROS, nextSeq++)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        if (started) {
            activeService = fallbackService
            armSilenceDeadline()
        } else {
            _uiState.update { it.copy(statusMessage = NO_READINGS_MSG) }
        }
    }

    private fun clearDisconnectBannerIfNeeded(message: String?): String? =
        if (message == DISCONNECTED_WHILE_MONITORING_MSG) null else message

    private fun observeHeartRateEvents() {
        scope.launch {
            transport.events.collect { event ->
                if (event is AacpEvent.RtBuddyReceived) {
                    val buddyEvent = event.event
                    if (buddyEvent is RtBuddyEvent.HeartRateReading) {
                        handleHeartRateReading(buddyEvent.bpm)
                    }
                }
            }
        }
    }

    private suspend fun handleHeartRateReading(bpm: Int) {
        if (bpm !in MIN_VALID_BPM..MAX_VALID_BPM) return

        stateMutex.withLock {
            if (!isMonitoring || needsSensorRestart) return

            cancelSilenceDeadline()
            sessionSampleCount += 1
            sessionSampleSum += bpm
            val min = minOf(sessionMin ?: bpm, bpm)
            val max = maxOf(sessionMax ?: bpm, bpm)
            val avg = (sessionSampleSum / sessionSampleCount).toInt()
            sessionMin = min
            sessionMax = max

            val sessionId = activeSessionId
            var storageError: String? = null
            if (sessionId != null) {
                try {
                    repository.insertSample(
                        HeartRateSampleRecord(
                            sessionId = sessionId,
                            bpm = bpm,
                            timestampEpochMs = clockEpochMs(),
                            syncedToHealthConnect = false
                        )
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    storageError = "Failed to save heart rate sample: ${t.message ?: "storage error"}"
                }
            }

            _uiState.update { current ->
                current.copy(
                    status = HeartRateStatus.STREAMING,
                    currentBpm = bpm,
                    sessionMinBpm = min,
                    sessionAvgBpm = avg,
                    sessionMaxBpm = max,
                    statusMessage = storageError
                        ?: if (current.statusMessage == NO_READINGS_MSG) null else current.statusMessage
                )
            }
        }
    }

    private fun observeHistory() {
        scope.launch {
            repository.observeRecentSamples(RECENT_SAMPLES_LIMIT)
                .catch { t ->
                    _uiState.update {
                        it.copy(statusMessage = "History stream unavailable: ${t.message ?: "storage error"}")
                    }
                }
                .collect { samples ->
                    _uiState.update { it.copy(recentSamples = samples) }
                }
        }
        scope.launch {
            repository.observeSessions(RECENT_SESSIONS_LIMIT)
                .catch { t ->
                    _uiState.update {
                        it.copy(statusMessage = "Session history unavailable: ${t.message ?: "storage error"}")
                    }
                }
                .collect { sessions ->
                    _uiState.update { it.copy(sessions = sessions) }
                }
        }
        scope.launch {
            repository.observeUnsyncedCount()
                .catch { t ->
                    _uiState.update {
                        it.copy(statusMessage = "Sync count unavailable: ${t.message ?: "storage error"}")
                    }
                }
                .collect { count ->
                    _uiState.update { it.copy(unsyncedCount = count) }
                }
        }
    }

    companion object {
        const val REPORT_INTERVAL_MICROS: Long = 1_000_000L
        const val SENSOR_SILENCE_TIMEOUT_MS: Long = 20_000L
        const val MIN_VALID_BPM: Int = 30
        const val MAX_VALID_BPM: Int = 240
        const val RECENT_SAMPLES_LIMIT: Int = 60
        const val RECENT_SESSIONS_LIMIT: Int = 20

        private const val NO_READINGS_MSG =
            "No heart rate yet — make sure both AirPods are in and fit snugly"

        private const val DISCONNECTED_WHILE_MONITORING_MSG =
            "AirPods disconnected — heart rate monitoring stopped"
    }
}
