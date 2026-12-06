package com.fenix.apods.extras.heartrate

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.heartrate.db.HeartRateRepository
import com.fenix.apods.extras.heartrate.db.HeartRateSampleRecord
import com.fenix.apods.extras.heartrate.db.HeartRateSessionSummary
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.rtbuddy.RtBuddyCodec
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class HeartRateControllerTest {

    private fun testMetadata(version3: String = "9A123"): DeviceMetadata = DeviceMetadata(
        name = "AirPods Pro 3",
        modelNumber = "A3063",
        manufacturer = "Apple",
        serialNumber = "SERIAL001",
        firmwareVersion1 = version3,
        firmwareVersion2 = version3,
        hardwareRevision = "1.0",
        updaterId = "0",
        leftSerialNumber = "LEFT001",
        rightSerialNumber = "RIGHT001",
        version3 = version3
    )

    private class FakeHeartRateTransport(
        initialSnapshot: ApodsSnapshot = ApodsSnapshot(
            connectionPhase = ConnectionPhase.READY,
            metadata = DeviceMetadata(
                name = "AirPods Pro 3",
                modelNumber = "A3063",
                manufacturer = "Apple",
                serialNumber = "SERIAL001",
                firmwareVersion1 = "9A123",
                firmwareVersion2 = "9A123",
                hardwareRevision = "1.0",
                updaterId = "0",
                leftSerialNumber = "LEFT001",
                rightSerialNumber = "RIGHT001",
                version3 = "9A123"
            )
        )
    ) : HeartRateTransport {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

        val sentPackets = mutableListOf<ByteArray>()
        var throwOnSend: Throwable? = null
        var sendReturnValue: Boolean = true

        fun updateSnapshot(transform: (ApodsSnapshot) -> ApodsSnapshot) {
            _snapshot.value = transform(_snapshot.value)
        }

        suspend fun emitEvent(event: AacpEvent) {
            _events.emit(event)
        }

        override suspend fun sendPacket(raw: ByteArray): Boolean {
            throwOnSend?.let { throw it }
            sentPackets += raw.copyOf()
            return sendReturnValue
        }
    }

    private class InMemoryHeartRateRepository : HeartRateRepository {
        private data class SessionData(
            val sessionId: Long,
            val startedAtEpochMs: Long,
            val endedAtEpochMs: Long?
        )

        private var nextSessionId = 1L
        private var nextSampleId = 1L
        private val sessionsFlow = MutableStateFlow<List<SessionData>>(emptyList())
        private val samplesFlow = MutableStateFlow<List<HeartRateSampleRecord>>(emptyList())

        var throwOnInsert: Throwable? = null
        var throwOnStartSession: Throwable? = null
        var throwOnEndSession: Throwable? = null
        var markSyncedGate: CompletableDeferred<Unit>? = null

        override suspend fun startSession(startedAtEpochMs: Long): Long {
            throwOnStartSession?.let { throw it }
            val id = nextSessionId++
            sessionsFlow.value = sessionsFlow.value + SessionData(
                sessionId = id,
                startedAtEpochMs = startedAtEpochMs,
                endedAtEpochMs = null
            )
            return id
        }

        override suspend fun endSession(sessionId: Long, endedAtEpochMs: Long) {
            throwOnEndSession?.let { throw it }
            sessionsFlow.value = sessionsFlow.value.map { session ->
                if (session.sessionId == sessionId) {
                    session.copy(endedAtEpochMs = endedAtEpochMs)
                } else {
                    session
                }
            }
        }

        override suspend fun closeOrphanedSessions(fallbackEndedAtEpochMs: Long) {
            val allSamples = samplesFlow.value
            sessionsFlow.value = sessionsFlow.value.map { session ->
                if (session.endedAtEpochMs == null) {
                    val lastSampleTs = allSamples
                        .filter { it.sessionId == session.sessionId }
                        .maxOfOrNull { it.timestampEpochMs }
                    session.copy(endedAtEpochMs = lastSampleTs ?: session.startedAtEpochMs)
                } else {
                    session
                }
            }
        }

        override suspend fun insertSample(sample: HeartRateSampleRecord): Long {
            throwOnInsert?.let { throw it }
            val id = nextSampleId++
            val stored = sample.copy(id = id)
            samplesFlow.value = samplesFlow.value + stored
            return id
        }

        override fun observeRecentSamples(limit: Int): Flow<List<HeartRateSampleRecord>> =
            samplesFlow.map { list ->
                list.sortedWith(
                    compareByDescending<HeartRateSampleRecord> { it.timestampEpochMs }
                        .thenByDescending { it.id }
                ).take(limit)
            }

        override fun observeSessions(limit: Int): Flow<List<HeartRateSessionSummary>> =
            combine(sessionsFlow, samplesFlow) { sessions, allSamples ->
                sessions.sortedWith(
                    compareByDescending<SessionData> { it.startedAtEpochMs }
                        .thenByDescending { it.sessionId }
                ).take(limit).map { session ->
                    val sessionSamples = allSamples.filter { it.sessionId == session.sessionId }
                    if (sessionSamples.isEmpty()) {
                        HeartRateSessionSummary(
                            sessionId = session.sessionId,
                            startedAtEpochMs = session.startedAtEpochMs,
                            endedAtEpochMs = session.endedAtEpochMs,
                            minBpm = 0,
                            avgBpm = 0,
                            maxBpm = 0,
                            sampleCount = 0
                        )
                    } else {
                        val min = sessionSamples.minOf { it.bpm }
                        val max = sessionSamples.maxOf { it.bpm }
                        val avg = sessionSamples.sumOf { it.bpm } / sessionSamples.size
                        HeartRateSessionSummary(
                            sessionId = session.sessionId,
                            startedAtEpochMs = session.startedAtEpochMs,
                            endedAtEpochMs = session.endedAtEpochMs,
                            minBpm = min,
                            avgBpm = avg,
                            maxBpm = max,
                            sampleCount = sessionSamples.size
                        )
                    }
                }
            }

        override fun observeUnsyncedCount(): Flow<Int> =
            samplesFlow.map { list -> list.count { !it.syncedToHealthConnect } }

        override suspend fun getUnsyncedSamples(): List<HeartRateSampleRecord> =
            samplesFlow.value.filter { !it.syncedToHealthConnect }

        override suspend fun markSynced(ids: List<Long>) {
            markSyncedGate?.await()
            val idSet = ids.toSet()
            samplesFlow.value = samplesFlow.value.map { sample ->
                if (sample.id in idSet) sample.copy(syncedToHealthConnect = true) else sample
            }
        }
    }

    private class FakeHealthConnectBridge(
        var available: Boolean = true,
        var granted: Boolean = true
    ) : HealthConnectClientBridge {
        val writtenBatches = mutableListOf<List<HeartRateSampleRecord>>()
        var overrideWriteResult: Result<Int>? = null
        var throwOnWrite: Throwable? = null

        override fun isAvailable(): Boolean = available

        override suspend fun hasWritePermission(): Boolean = granted

        override suspend fun writeHeartRateSamples(samples: List<HeartRateSampleRecord>): Result<Int> {
            throwOnWrite?.let { throw it }
            overrideWriteResult?.let { return it }
            writtenBatches += samples.toList()
            return Result.success(samples.size)
        }
    }

    @Test
    fun testStartMonitoringSelectsHeartRateCommandForFirmware9PlusAndFallbackFor8AndStopsOnDisconnect() =
        runTest(StandardTestDispatcher()) {
            var nowEpochMs = 1_000_000L
            val transport = FakeHeartRateTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val repo = InMemoryHeartRateRepository()
            val hc = FakeHealthConnectBridge()
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { nowEpochMs }
            )
            runCurrent()

            assertEquals(HeartRateStatus.IDLE, controller.uiState.value.status)
            assertTrue(controller.uiState.value.isAirPodsReady)

            // Firmware 9+ uses HEARTRATE_COMMAND (84)
            assertTrue(controller.startMonitoring())
            runCurrent()
            assertEquals(1, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 1_000_000L, seq = 1),
                transport.sentPackets[0]
            )
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertEquals(1, controller.uiState.value.sessions.size)
            assertNull(controller.uiState.value.sessions[0].endedAtEpochMs)

            nowEpochMs += 5_000L
            assertTrue(controller.stopMonitoring())
            runCurrent()
            assertEquals(2, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 0L, seq = 2),
                transport.sentPackets[1]
            )
            assertEquals(HeartRateStatus.IDLE, controller.uiState.value.status)
            assertEquals(nowEpochMs, controller.uiState.value.sessions[0].endedAtEpochMs)

            // Firmware 8 falls back to HEARTRATE (19)
            nowEpochMs += 5_000L
            transport.updateSnapshot {
                it.copy(metadata = testMetadata(version3 = "8B25"))
            }
            runCurrent()

            assertTrue(controller.startMonitoring())
            runCurrent()
            assertEquals(3, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE, 1_000_000L, seq = 3),
                transport.sentPackets[2]
            )

            // Streaming starts when valid HR packet arrives
            nowEpochMs += 1_000L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(72, 100L)))
            runCurrent()
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)

            // Disconnecting auto-stops monitoring and ends the active DB session cleanly
            nowEpochMs += 2_000L
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()

            assertEquals(HeartRateStatus.DISCONNECTED, controller.uiState.value.status)
            assertFalse(controller.uiState.value.isAirPodsReady)
            assertEquals(nowEpochMs, controller.uiState.value.sessions.first().endedAtEpochMs)

            // Cannot start while disconnected
            assertFalse(controller.startMonitoring())
            assertEquals(3, transport.sentPackets.size)
        }

    @Test
    fun testValidBpmSamplesPersistAndComputeSessionMinAvgMax() =
        runTest(StandardTestDispatcher()) {
            var nowEpochMs = 10_000L
            val transport = FakeHeartRateTransport()
            val repo = InMemoryHeartRateRepository()
            val hc = FakeHealthConnectBridge()
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { nowEpochMs }
            )
            runCurrent()

            assertTrue(controller.startMonitoring())
            runCurrent()

            val bpms = listOf(62, 84, 73)
            for (bpm in bpms) {
                nowEpochMs += 1_000L
                transport.emitEvent(
                    AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(bpm, nowEpochMs))
                )
                runCurrent()
            }

            val state = controller.uiState.value
            assertEquals(HeartRateStatus.STREAMING, state.status)
            assertEquals(73, state.currentBpm)
            assertEquals(62, state.sessionMinBpm)
            assertEquals(73, state.sessionAvgBpm)
            assertEquals(84, state.sessionMaxBpm)
            assertEquals(3, state.recentSamples.size)
            assertEquals(3, state.unsyncedCount)

            nowEpochMs += 1_000L
            assertTrue(controller.stopMonitoring())
            runCurrent()

            val session = controller.uiState.value.sessions.single()
            assertEquals(10_000L, session.startedAtEpochMs)
            assertEquals(14_000L, session.endedAtEpochMs)
            assertEquals(62, session.minBpm)
            assertEquals(73, session.avgBpm)
            assertEquals(84, session.maxBpm)
            assertEquals(3, session.sampleCount)
        }

    @Test
    fun testOutOfRangeBpmIgnoredAndStorageOrHealthConnectErrorsIsolatedFromCoreEngine() =
        runTest(StandardTestDispatcher()) {
            var nowEpochMs = 50_000L
            val transport = FakeHeartRateTransport()
            val repo = InMemoryHeartRateRepository()
            val hc = FakeHealthConnectBridge()
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { nowEpochMs }
            )
            runCurrent()

            assertTrue(controller.startMonitoring())
            runCurrent()

            // Out-of-range BPMs outside 30..240 are ignored completely
            for (badBpm in listOf(-5, 0, 29, 241, 255)) {
                nowEpochMs += 500L
                transport.emitEvent(
                    AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(badBpm, nowEpochMs))
                )
                runCurrent()
            }
            assertNull(controller.uiState.value.currentBpm)
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertTrue(controller.uiState.value.recentSamples.isEmpty())
            assertEquals(0, controller.uiState.value.unsyncedCount)

            // Inclusive boundaries 30 and 240 are accepted
            nowEpochMs += 500L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(30, nowEpochMs)))
            nowEpochMs += 500L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(240, nowEpochMs)))
            runCurrent()
            assertEquals(2, controller.uiState.value.recentSamples.size)

            // Storage write exception is caught & isolated without breaking streaming or engine
            repo.throwOnInsert = IllegalStateException("SQLite disk full")
            nowEpochMs += 500L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(78, nowEpochMs)))
            runCurrent()

            assertEquals(78, controller.uiState.value.currentBpm)
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)
            assertNotNull(controller.uiState.value.statusMessage)

            // Subsequent valid sample still streams once storage recovers
            repo.throwOnInsert = null
            nowEpochMs += 500L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(80, nowEpochMs)))
            runCurrent()
            assertEquals(80, controller.uiState.value.currentBpm)
            assertEquals(3, controller.uiState.value.recentSamples.size)

            // Health Connect write exception is caught & returns Failed without crashing
            hc.throwOnWrite = RuntimeException("Health Connect IPC error")
            val syncResult = controller.syncToHealthConnect()
            runCurrent()
            assertTrue(syncResult is SyncResult.Failed)
            assertNotNull(controller.uiState.value.statusMessage)
            assertEquals(3, controller.uiState.value.unsyncedCount)

            // Transport send failure is isolated and returns false cleanly
            assertTrue(controller.stopMonitoring())
            transport.throwOnSend = IOException("L2CAP write broken")
            assertFalse(controller.startMonitoring())
            assertNotNull(controller.uiState.value.statusMessage)
        }

    @Test
    fun testHealthConnectSyncMarksSyncedOnlyOnSuccess() =
        runTest(StandardTestDispatcher()) {
            var nowEpochMs = 100_000L
            val transport = FakeHeartRateTransport()
            val repo = InMemoryHeartRateRepository()
            val hc = FakeHealthConnectBridge(available = true, granted = false)
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { nowEpochMs }
            )
            runCurrent()

            assertTrue(controller.startMonitoring())
            nowEpochMs += 1_000L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(68, nowEpochMs)))
            nowEpochMs += 1_000L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(74, nowEpochMs)))
            runCurrent()
            assertTrue(controller.stopMonitoring())
            runCurrent()

            assertEquals(2, controller.uiState.value.unsyncedCount)

            // Permission denied -> does not mark synced
            assertEquals(SyncResult.PermissionDenied, controller.syncToHealthConnect())
            assertEquals(2, repo.getUnsyncedSamples().size)
            assertEquals(2, controller.uiState.value.unsyncedCount)
            assertTrue(hc.writtenBatches.isEmpty())

            // Granted, but Health Connect write fails -> does not mark synced
            hc.granted = true
            controller.refreshHealthConnectStatus()
            hc.overrideWriteResult = Result.failure(IOException("Remote failure"))
            val failResult = controller.syncToHealthConnect()
            assertTrue(failResult is SyncResult.Failed)
            assertEquals(2, repo.getUnsyncedSamples().size)
            assertEquals(2, controller.uiState.value.unsyncedCount)

            // Granted & write succeeds -> marks all samples synced
            hc.overrideWriteResult = null
            val successResult = controller.syncToHealthConnect()
            runCurrent()
            assertEquals(SyncResult.Success(2), successResult)
            assertEquals(listOf(68, 74), hc.writtenBatches.single().map { it.bpm })
            assertTrue(repo.getUnsyncedSamples().isEmpty())
            assertEquals(0, controller.uiState.value.unsyncedCount)

            // Subsequent sync with nothing left returns NothingToSync
            assertEquals(SyncResult.NothingToSync, controller.syncToHealthConnect())
        }

    @Test
    fun testTransientReconnectTransitionsToWaitingAndResumesSensorOnReady() =
        runTest(StandardTestDispatcher()) {
            var nowEpochMs = 200_000L
            val transport = FakeHeartRateTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val repo = InMemoryHeartRateRepository()
            val hc = FakeHealthConnectBridge()
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { nowEpochMs }
            )
            runCurrent()

            assertTrue(controller.startMonitoring())
            runCurrent()
            assertEquals(1, transport.sentPackets.size)

            nowEpochMs += 1_000L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(74, nowEpochMs)))
            runCurrent()
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)
            assertEquals(74, controller.uiState.value.currentBpm)

            // Transient L2CAP drop: READY -> RECONNECTING -> HANDSHAKING
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.RECONNECTING) }
            runCurrent()
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertNull(controller.uiState.value.currentBpm)
            assertFalse(controller.uiState.value.isAirPodsReady)
            assertNull(controller.uiState.value.sessions.single().endedAtEpochMs)

            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.HANDSHAKING) }
            runCurrent()
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertEquals(1, transport.sentPackets.size)

            // Return to READY automatically re-sends 1 Hz start packet on new L2CAP socket
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()
            assertTrue(controller.uiState.value.isAirPodsReady)
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertEquals(2, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 1_000_000L, seq = 2),
                transport.sentPackets[1]
            )

            // Subsequent BPM reading resumes STREAMING in the same session
            nowEpochMs += 1_000L
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(82, nowEpochMs)))
            runCurrent()
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)
            assertEquals(82, controller.uiState.value.currentBpm)
            val activeSession = controller.uiState.value.sessions.single()
            assertNull(activeSession.endedAtEpochMs)
            assertEquals(2, activeSession.sampleCount)
            assertEquals(74, activeSession.minBpm)
            assertEquals(78, activeSession.avgBpm)
            assertEquals(82, activeSession.maxBpm)

            // If a subsequent RECONNECTING ends in DISCONNECTED, session closes cleanly
            nowEpochMs += 1_000L
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.RECONNECTING) }
            runCurrent()
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)

            nowEpochMs += 1_000L
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertEquals(HeartRateStatus.DISCONNECTED, controller.uiState.value.status)
            assertFalse(controller.uiState.value.isAirPodsReady)
            assertEquals(nowEpochMs, controller.uiState.value.sessions.single().endedAtEpochMs)
        }

    @Test
    fun testOrphanedOpenSessionsClosedOnStartupAndLateMetadataSwitchesService() =
        runTest(StandardTestDispatcher()) {
            val repo = InMemoryHeartRateRepository()
            val orphanId = repo.startSession(1_000L)
            repo.insertSample(
                HeartRateSampleRecord(
                    sessionId = orphanId,
                    bpm = 70,
                    timestampEpochMs = 4_500L,
                    syncedToHealthConnect = false
                )
            )

            // Start READY before firmware metadata has arrived (version3 == null -> defaults to HEARTRATE).
            val transport = FakeHeartRateTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = null
                )
            )
            val hc = FakeHealthConnectBridge()
            val controller = HeartRateController(
                transport = transport,
                repository = repo,
                healthConnect = hc,
                scope = backgroundScope,
                clockEpochMs = { 9_000L }
            )
            runCurrent()

            // Orphaned session from a prior killed process must be closed to its last sample timestamp.
            val closedOrphan = controller.uiState.value.sessions.single()
            assertEquals(4_500L, closedOrphan.endedAtEpochMs)

            // Starting monitoring before metadata arrives uses fallback HEARTRATE (19).
            assertTrue(controller.startMonitoring())
            runCurrent()
            assertEquals(1, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE, 1_000_000L, seq = 1),
                transport.sentPackets[0]
            )

            // When firmware 9+ metadata arrives while still WAITING_FOR_SENSOR, controller switches to HEARTRATE_COMMAND (84).
            transport.updateSnapshot { it.copy(metadata = testMetadata(version3 = "9A123")) }
            runCurrent()
            assertEquals(2, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 1_000_000L, seq = 2),
                transport.sentPackets[1]
            )

            // Cancelling caller after Health Connect write succeeded still commits markSynced() via NonCancellable.
            val markGate = CompletableDeferred<Unit>()
            repo.markSyncedGate = markGate
            val callerJob = launch { controller.syncToHealthConnect() }
            runCurrent()
            assertEquals(1, hc.writtenBatches.size)
            callerJob.cancel()
            runCurrent()
            markGate.complete(Unit)
            runCurrent()
            assertTrue(repo.getUnsyncedSamples().isEmpty())
        }

    @Test
    fun testSilentHeartRateServiceFallsBackToTheOtherServiceOnceAndKeepsItAcrossReconnect() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeHeartRateTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val controller = HeartRateController(
                transport = transport,
                repository = InMemoryHeartRateRepository(),
                healthConnect = FakeHealthConnectBridge(),
                scope = backgroundScope,
                clockEpochMs = { 50_000L }
            )
            runCurrent()

            // Firmware 9+ picks HEARTRATE_COMMAND (84) first.
            assertTrue(controller.startMonitoring())
            runCurrent()
            assertEquals(1, transport.sentPackets.size)

            // Nothing arrives before the deadline -> stop 84 and start HEARTRATE (19) instead.
            advanceTimeBy(HeartRateController.SENSOR_SILENCE_TIMEOUT_MS - 1_000L)
            runCurrent()
            assertEquals(1, transport.sentPackets.size)
            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(3, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 0L, seq = 2),
                transport.sentPackets[1]
            )
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE, 1_000_000L, seq = 3),
                transport.sentPackets[2]
            )
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)

            // The fallback is silent too -> no ping-pong, keep waiting and tell the user to check fit.
            advanceTimeBy(HeartRateController.SENSOR_SILENCE_TIMEOUT_MS * 3)
            runCurrent()
            assertEquals(3, transport.sentPackets.size)
            assertEquals(HeartRateStatus.WAITING_FOR_SENSOR, controller.uiState.value.status)
            assertNotNull(controller.uiState.value.statusMessage)

            // A transient reconnect restarts the service that is now active, not the firmware default.
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.RECONNECTING) }
            runCurrent()
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()
            assertEquals(4, transport.sentPackets.size)
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE, 1_000_000L, seq = 4),
                transport.sentPackets[3]
            )

            // Readings arrive -> streaming, and the hint is cleared.
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(66, 51_000L)))
            runCurrent()
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)
            assertNull(controller.uiState.value.statusMessage)

            // Stopping stops the service that is actually running.
            assertTrue(controller.stopMonitoring())
            runCurrent()
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE, 0L, seq = 5),
                transport.sentPackets.last()
            )
        }

    @Test
    fun testStreamingHeartRateServiceIsNeverSwitchedBySilenceDeadline() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeHeartRateTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val controller = HeartRateController(
                transport = transport,
                repository = InMemoryHeartRateRepository(),
                healthConnect = FakeHealthConnectBridge(),
                scope = backgroundScope,
                clockEpochMs = { 50_000L }
            )
            runCurrent()

            assertTrue(controller.startMonitoring())
            runCurrent()
            advanceTimeBy(5_000L)
            transport.emitEvent(AacpEvent.RtBuddyReceived(RtBuddyEvent.HeartRateReading(70, 55_000L)))
            runCurrent()

            advanceTimeBy(HeartRateController.SENSOR_SILENCE_TIMEOUT_MS * 4)
            runCurrent()
            assertEquals(1, transport.sentPackets.size)
            assertEquals(HeartRateStatus.STREAMING, controller.uiState.value.status)

            // Stopping cancels the deadline: a new session starts fresh with the firmware default.
            assertTrue(controller.stopMonitoring())
            runCurrent()
            assertTrue(controller.startMonitoring())
            runCurrent()
            assertArrayEquals(
                RtBuddyCodec.encodeSetReportInterval(SensorServiceType.HEARTRATE_COMMAND, 1_000_000L, seq = 3),
                transport.sentPackets.last()
            )
        }
}
