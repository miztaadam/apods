package com.fenix.apods.extras.findmy

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class FindMyTest {

    private class FakeStereoAudioSink : StereoAudioSink {
        var openCount: Int = 0
        var openReturn: Boolean = true
        var failWriteWith: Throwable? = null
        var openGate: CompletableDeferred<Boolean>? = null
        var writeGate: CompletableDeferred<Int>? = null
        var writeReturnOverride: Int? = null
        val writtenChunks = mutableListOf<ShortArray>()
        var drainCalls: Int = 0
        var interruptCalls: Int = 0

        val totalSamplesWritten: Int
            get() = writtenChunks.sumOf { it.size }

        override suspend fun open(sampleRateHz: Int): Boolean {
            openCount++
            val gate = openGate
            if (gate != null) {
                return gate.await()
            }
            return openReturn
        }

        override suspend fun writeStereoPcm(samples: ShortArray): Int {
            failWriteWith?.let { throw it }
            val gate = writeGate
            if (gate != null) {
                val res = gate.await()
                if (res > 0) {
                    writtenChunks += samples.copyOf()
                }
                return res
            }
            val override = writeReturnOverride
            if (override != null) {
                if (override > 0) writtenChunks += samples.copyOf()
                return override
            }
            writtenChunks += samples.copyOf()
            return samples.size
        }

        override suspend fun drainAndClose() {
            drainCalls++
        }

        override fun interruptAndCloseAsync() {
            interruptCalls++
        }
    }

    private class FakeLocationProviderBridge(
        var permissionGranted: Boolean = true
    ) : LocationProviderBridge {
        var nextFix: LocationFix? = null
        var throwOnFetch: Throwable? = null
        var fetchCalls: Int = 0

        override fun hasLocationPermission(): Boolean = permissionGranted

        override suspend fun fetchCurrentOrLastLocation(): LocationFix? {
            fetchCalls++
            throwOnFetch?.let { throw it }
            return nextFix
        }
    }

    private class InMemoryDropLocationPersistence : DropLocationPersistence {
        var stored: DropLocation? = null
        var throwOnSave: Throwable? = null

        override fun load(): DropLocation? = stored

        override fun save(location: DropLocation) {
            throwOnSave?.let { throw it }
            stored = location
        }

        override fun clear() {
            stored = null
        }
    }

    private class FakeFindMyEngineBridge(
        initialSnapshot: ApodsSnapshot = ApodsSnapshot()
    ) : FindMyEngineBridge {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        val priorityHistory = mutableListOf<Boolean>()

        fun updateSnapshot(transform: (ApodsSnapshot) -> ApodsSnapshot) {
            _snapshot.value = transform(_snapshot.value)
        }

        override fun setBleScanHighPriority(highPriority: Boolean) {
            priorityHistory += highPriority
        }
    }

    @Test
    fun testBudPingBlocksWhenTargetBudIsInEarUnlessExplicitlyOverridden() =
        runTest(StandardTestDispatcher()) {
            val sink = FakeStereoAudioSink()
            val player = BudPingPlayer(
                audioSink = sink,
                scope = backgroundScope
            )

            // Targeted LEFT bud is IN_EAR -> MUST return BlockedInEar(LEFT) and write ZERO frames.
            val leftBlocked = player.play(
                target = PingTarget.LEFT,
                leftPlacement = EarPlacement.IN_EAR,
                rightPlacement = EarPlacement.OUT_OF_EAR
            )
            assertEquals(PingResult.BlockedInEar(PingTarget.LEFT), leftBlocked)
            assertEquals(0, sink.openCount)
            assertEquals(0, sink.totalSamplesWritten)
            assertFalse(player.isPlaying.value)

            // Targeted BOTH with RIGHT bud IN_EAR -> MUST return BlockedInEar(RIGHT) and write ZERO frames.
            val bothBlockedByRight = player.play(
                target = PingTarget.BOTH,
                leftPlacement = EarPlacement.OUT_OF_EAR,
                rightPlacement = EarPlacement.IN_EAR
            )
            assertEquals(PingResult.BlockedInEar(PingTarget.RIGHT), bothBlockedByRight)
            assertEquals(0, sink.openCount)
            assertEquals(0, sink.totalSamplesWritten)
            assertFalse(player.isPlaying.value)

            // Targeted BOTH with both buds IN_EAR -> MUST return BlockedInEar(BOTH) and write ZERO frames.
            val bothBlockedByBoth = player.play(
                target = PingTarget.BOTH,
                leftPlacement = EarPlacement.IN_EAR,
                rightPlacement = EarPlacement.IN_EAR
            )
            assertEquals(PingResult.BlockedInEar(PingTarget.BOTH), bothBlockedByBoth)
            assertEquals(0, sink.openCount)
            assertEquals(0, sink.totalSamplesWritten)

            // Non-targeted RIGHT bud IN_EAR while targeting LEFT -> allowed and writes frames.
            val rightOnlyInEarLeftTarget = player.play(
                target = PingTarget.LEFT,
                leftPlacement = EarPlacement.OUT_OF_EAR,
                rightPlacement = EarPlacement.IN_EAR
            )
            assertEquals(PingResult.Playing, rightOnlyInEarLeftTarget)
            assertTrue(sink.totalSamplesWritten > 0)
            player.stop()
            runCurrent()

            val framesBeforeOverride = sink.totalSamplesWritten
            // Explicit user confirmation override -> succeeds even when targeted bud is IN_EAR.
            val overridden = player.play(
                target = PingTarget.LEFT,
                leftPlacement = EarPlacement.IN_EAR,
                rightPlacement = EarPlacement.OUT_OF_EAR,
                allowInEarOverride = true
            )
            assertEquals(PingResult.Playing, overridden)
            assertTrue(sink.totalSamplesWritten > framesBeforeOverride)
            assertTrue(player.isPlaying.value)
            player.stop()
            runCurrent()
            assertFalse(player.isPlaying.value)
        }

    @Test
    fun testStereoPanZeroesOppositeChannelForLeftAndRightPing() {
        val leftSamples = synthesizeChimeFrame(
            target = PingTarget.LEFT,
            sampleRateHz = 44_100,
            durationMs = 250,
            rampScale = 1.0f
        )
        assertEquals(44_100 / 4 * 2, leftSamples.size)
        var leftNonZeroCount = 0
        for (i in leftSamples.indices step 2) {
            if (leftSamples[i].toInt() != 0) leftNonZeroCount++
            assertEquals("Right sample at index ${i + 1} must be 0 for LEFT ping", 0, leftSamples[i + 1].toInt())
        }
        assertTrue("LEFT ping must contain audible signal on left channel", leftNonZeroCount > 1_000)

        val rightSamples = synthesizeChimeFrame(
            target = PingTarget.RIGHT,
            sampleRateHz = 44_100,
            durationMs = 250,
            rampScale = 1.0f
        )
        assertEquals(leftSamples.size, rightSamples.size)
        var rightNonZeroCount = 0
        for (i in rightSamples.indices step 2) {
            assertEquals("Left sample at index $i must be 0 for RIGHT ping", 0, rightSamples[i].toInt())
            if (rightSamples[i + 1].toInt() != 0) rightNonZeroCount++
        }
        assertTrue("RIGHT ping must contain audible signal on right channel", rightNonZeroCount > 1_000)

        val bothSamples = synthesizeChimeFrame(
            target = PingTarget.BOTH,
            sampleRateHz = 44_100,
            durationMs = 250,
            rampScale = 1.0f
        )
        var bothLeftNonZero = 0
        var bothRightNonZero = 0
        for (i in bothSamples.indices step 2) {
            if (bothSamples[i].toInt() != 0) bothLeftNonZero++
            if (bothSamples[i + 1].toInt() != 0) bothRightNonZero++
        }
        assertTrue("BOTH ping must drive left channel", bothLeftNonZero > 1_000)
        assertTrue("BOTH ping must drive right channel", bothRightNonZero > 1_000)
    }

    @Test
    fun testRssiEstimatorSmoothsSpikesAndMapsProximityBands() {
        // Steady bands: -48 -> IMMEDIATE, -65 -> NEAR, -85 -> FAR
        val immediateEst = RssiProximityEstimator(alpha = 0.25f)
        repeat(4) { immediateEst.update(-48) }
        val immediate = immediateEst.current()
        assertEquals(ProximityBand.IMMEDIATE, immediate.band)
        assertEquals(-48f, immediate.smoothedDbm!!, 0.01f)
        assertTrue(immediate.normalizedStrength in 0.8f..1.0f)

        val nearEst = RssiProximityEstimator(alpha = 0.25f)
        repeat(4) { nearEst.update(-65) }
        val near = nearEst.current()
        assertEquals(ProximityBand.NEAR, near.band)
        assertEquals(-65f, near.smoothedDbm!!, 0.01f)
        assertTrue(near.normalizedStrength in 0.4f..0.7f)

        val farEst = RssiProximityEstimator(alpha = 0.25f)
        repeat(4) { farEst.update(-85) }
        val far = farEst.current()
        assertEquals(ProximityBand.FAR, far.band)
        assertEquals(-85f, far.smoothedDbm!!, 0.01f)
        assertTrue(far.normalizedStrength in 0.1f..0.3f)

        // Single -30 dBm spike amidst -85 dBm readings MUST NOT jump to IMMEDIATE.
        val spikeEst = RssiProximityEstimator(alpha = 0.25f)
        repeat(5) { spikeEst.update(-85) }
        val afterSpike = spikeEst.update(-30)
        assertTrue(
            "Single -30 dBm spike must not jump to IMMEDIATE (smoothed=${afterSpike.smoothedDbm})",
            afterSpike.band != ProximityBand.IMMEDIATE
        )
        assertEquals(-71.25f, afterSpike.smoothedDbm!!, 0.01f)

        // Subsequent -85 reading returns smoothly to FAR.
        val recovered = spikeEst.update(-85)
        assertEquals(ProximityBand.FAR, recovered.band)

        // Clamping across -95..-40 dBm and reset behavior
        val clampEst = RssiProximityEstimator(alpha = 0.25f)
        val clampedLow = clampEst.update(-110)
        assertEquals(0f, clampedLow.normalizedStrength, 0.001f)
        val resetEstimate = clampEst.reset()
        assertEquals(ProximityBand.UNKNOWN, resetEstimate.band)
        assertNull(resetEstimate.smoothedDbm)
        assertEquals(0f, resetEstimate.normalizedStrength, 0.001f)
        val clampedHigh = clampEst.update(-20)
        assertEquals(1f, clampedHigh.normalizedStrength, 0.001f)
    }

    @Test
    fun testDisconnectTransitionRecordsLastKnownLocationAndIsolatesLocationErrors() =
        runTest(StandardTestDispatcher()) {
            val locationProvider = FakeLocationProviderBridge(permissionGranted = true)
            val persistence = InMemoryDropLocationPersistence()
            var nowWallMs = 1_700_000_000_000L
            val store = LastLocationStore(
                locationProvider = locationProvider,
                persistence = persistence,
                wallClockEpochMs = { nowWallMs }
            )

            locationProvider.nextFix = LocationFix(
                latitude = 37.3346,
                longitude = -122.0090,
                accuracyMeters = 8.5f,
                timestampEpochMs = 1_700_000_001_000L
            )

            // Non-READY -> DISCONNECTED transitions (without ever reaching READY) MUST NOT record a drop pin.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.BLE_NEARBY, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "AirPods Pro 3"))
            assertEquals(0, locationProvider.fetchCalls)
            assertNull(store.lastDropLocation.value)
            assertNull(persistence.stored)

            // READY -> RECONNECTING -> DISCONNECTED captures a drop pin on real walk-away disconnects.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.RECONNECTING, "AirPods Pro 3"))
            val walkAwayDrop = store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "AirPods Pro 3")
            assertNotNull(walkAwayDrop)
            assertEquals(1, locationProvider.fetchCalls)

            // READY -> RECONNECTING -> BLE_NEARBY -> DISCONNECTED captures once on BLE_NEARBY and not again on DISCONNECTED.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.RECONNECTING, "AirPods Pro 3"))
            val nearbyDrop = store.onConnectionPhaseChanged(ConnectionPhase.BLE_NEARBY, "AirPods Pro 3")
            assertNotNull(nearbyDrop)
            assertEquals(2, locationProvider.fetchCalls)
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "AirPods Pro 3"))
            assertEquals(2, locationProvider.fetchCalls)

            // Strict READY -> DISCONNECTED transition records & persists DropLocation.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "Alex's AirPods Pro 3"))
            val recorded = store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "Alex's AirPods Pro 3")
            assertNotNull(recorded)
            assertEquals(37.3346, recorded!!.latitude, 0.0001)
            assertEquals(-122.0090, recorded.longitude, 0.0001)
            assertEquals(8.5f, recorded.accuracyMeters, 0.01f)
            assertEquals("Alex's AirPods Pro 3", recorded.deviceName)
            assertEquals(recorded, store.lastDropLocation.value)
            assertEquals(recorded, persistence.stored)

            // Location provider exception is caught & isolated without clearing existing drop pin.
            locationProvider.throwOnFetch = SecurityException("Location provider killed")
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "Alex's AirPods Pro 3"))
            val failedDisconnect = store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "Alex's AirPods Pro 3")
            assertNull(failedDisconnect)
            assertEquals(recorded, store.lastDropLocation.value)
            assertNotNull(store.lastLocationError.value)

            // Missing permission skips fetch cleanly without overwriting stored pin.
            locationProvider.throwOnFetch = null
            locationProvider.permissionGranted = false
            val beforePermCount = locationProvider.fetchCalls
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "Alex's AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "Alex's AirPods Pro 3"))
            assertEquals(beforePermCount, locationProvider.fetchCalls)
            assertEquals(recorded, store.lastDropLocation.value)
        }

    @Test
    fun testCoordinatorBoostsScanPriorityAndEnforcesInEarDialogFlowAndAutoStopsOnEarInsertion() =
        runTest(StandardTestDispatcher()) {
            val engine = FakeFindMyEngineBridge(
                ApodsSnapshot(
                    targetName = "AirPods Pro 3",
                    targetMac = "AA:BB:CC:DD:EE:FF",
                    connectionPhase = ConnectionPhase.READY,
                    leftPlacement = EarPlacement.IN_EAR,
                    rightPlacement = EarPlacement.OUT_OF_EAR,
                    bleRssiDbm = -64
                )
            )
            val sink = FakeStereoAudioSink()
            val locationProvider = FakeLocationProviderBridge(permissionGranted = true).apply {
                nextFix = LocationFix(51.5074, -0.1278, 10f, 1_700_000_050_000L)
            }
            val persistence = InMemoryDropLocationPersistence()
            val coordinator = FindMyCoordinator(
                engineBridge = engine,
                locationStore = LastLocationStore(locationProvider, persistence),
                pingPlayer = BudPingPlayer(sink, backgroundScope, pulseGapMs = 200L, maxPulses = 5),
                proximityEstimator = RssiProximityEstimator(alpha = 0.25f),
                scope = backgroundScope
            )
            runCurrent()

            assertEquals(ProximityBand.NEAR, coordinator.uiState.value.proximity.band)
            assertTrue(coordinator.uiState.value.isAudioConnected)

            // Opening/closing radar boosts & restores BLE scan priority.
            coordinator.setRadarActive(true)
            coordinator.setRadarActive(false)
            assertEquals(listOf(true, false), engine.priorityHistory)

            // Pinging IN_EAR left bud sets prompt without writing audio frames.
            val blocked = coordinator.playPing(PingTarget.LEFT)
            assertEquals(PingResult.BlockedInEar(PingTarget.LEFT), blocked)
            assertEquals(PingTarget.LEFT, coordinator.uiState.value.blockedInEarPrompt)
            assertEquals(0, sink.totalSamplesWritten)

            // Pinging OUT_OF_EAR right bud succeeds; putting right bud IN_EAR mid-ping auto-stops!
            val started = coordinator.playPing(PingTarget.RIGHT)
            assertEquals(PingResult.Playing, started)
            assertTrue(coordinator.uiState.value.isPinging)
            engine.updateSnapshot { it.copy(rightPlacement = EarPlacement.IN_EAR) }
            runCurrent()
            assertFalse(coordinator.uiState.value.isPinging)

            // Confirming in-ear override plays even while IN_EAR, then capture & clear drop pin work.
            val blockedBoth = coordinator.playPing(PingTarget.BOTH)
            assertEquals(PingResult.BlockedInEar(PingTarget.BOTH), blockedBoth)
            val overridden = coordinator.confirmInEarOverridePing()
            assertEquals(PingResult.Playing, overridden)
            assertNull(coordinator.uiState.value.blockedInEarPrompt)
            advanceTimeBy(250L)
            runCurrent()
            coordinator.stopPing()
            runCurrent()

            val pinned = coordinator.captureLocationNow()
            assertNotNull(pinned)
            assertEquals(pinned, coordinator.uiState.value.dropLocation)
            coordinator.clearDropPin()
            assertNull(coordinator.uiState.value.dropLocation)
        }

    @Test
    fun testAndroidStereoAudioSinkRapidInterruptDoesNotKillNewTrackAndCancellationReleasesTrack() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val createdTracks = mutableListOf<FakeStereoTrackHandle>()
            var onTrackCreated: ((FakeStereoTrackHandle) -> Unit)? = null
            var deferNextLaunch = false
            val deferredTasks = ArrayDeque<Pair<CoroutineContext, Runnable>>()
            val controllableDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    if (deferNextLaunch) {
                        deferNextLaunch = false
                        deferredTasks.addLast(context to block)
                    } else {
                        dispatcher.dispatch(context, block)
                    }
                }
            }
            val sink = AndroidStereoAudioSink(
                scope = backgroundScope,
                ioDispatcher = controllableDispatcher,
                trackFactory = {
                    FakeStereoTrackHandle().also { handle ->
                        createdTracks += handle
                        onTrackCreated?.invoke(handle)
                    }
                }
            )

            // 1. Open track 1 (activeTrackGeneration = 1).
            assertTrue(sink.open(44_100))
            assertEquals(1, createdTracks.size)
            val track1 = createdTracks[0]
            assertEquals(1, track1.playCalls)

            // Defer stopGen=2 cleanup coroutine so track 2 opens and sets activeTrackGeneration=3 FIRST.
            deferNextLaunch = true
            sink.interruptAndCloseAsync()
            assertEquals(1, deferredTasks.size)

            assertTrue(sink.open(44_100))
            assertEquals(2, createdTracks.size)
            val track2 = createdTracks[1]
            assertEquals(1, track2.playCalls)
            assertTrue("Old track1 must be released when track2 opens", track1.released)
            assertFalse("New track2 must be alive before stale cleanup runs", track2.released)

            // Now dispatch and drain the stale stopGen=2 cleanup coroutine after track2 is already active.
            val (staleCtx, staleBlock) = deferredTasks.removeFirst()
            dispatcher.dispatch(staleCtx, staleBlock)
            runCurrent()
            assertEquals(0, deferredTasks.size)
            assertFalse("New track2 must NOT be killed by older interruptAndCloseAsync()", track2.released)

            // Subsequent interruptAndCloseAsync() (stopGen=4) MUST release track2.
            sink.interruptAndCloseAsync()
            runCurrent()
            assertTrue("New track2 must be released by subsequent interrupt", track2.released)

            // 2. Cancellation occurring during track creation/before play() MUST release track without calling play().
            lateinit var openJob: kotlinx.coroutines.Job
            onTrackCreated = {
                openJob.cancel()
            }
            openJob = launch {
                sink.open(44_100)
            }
            runCurrent()
            assertEquals(3, createdTracks.size)
            val cancelledTrack = createdTracks[2]
            assertEquals("Cancelled track must not call play()", 0, cancelledTrack.playCalls)
            assertTrue("Cancelled track must be released immediately without leaking", cancelledTrack.released)
        }
    }

    @Test
    fun testBudPingConcurrentStopAndCancelDuringOpenOrWriteNeverLeaveIsPlayingTrue() =
        runTest(StandardTestDispatcher()) {
            // A. stop() called while suspended inside open()
            val openGate = CompletableDeferred<Boolean>()
            val sinkA = FakeStereoAudioSink().apply { this.openGate = openGate }
            val playerA = BudPingPlayer(sinkA, backgroundScope, pulseGapMs = 200L, maxPulses = 5)

            val deferredPlayA = async {
                playerA.play(PingTarget.LEFT, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR)
            }
            runCurrent()
            playerA.stop()
            openGate.complete(true)
            val resA = deferredPlayA.await()
            runCurrent()

            assertTrue("Play aborted mid-open should fail cleanly", resA is PingResult.Failed)
            assertFalse(playerA.isPlaying.value)
            assertNull(playerA.activeTarget.value)
            assertEquals(0, sinkA.totalSamplesWritten)
            assertTrue(sinkA.interruptCalls > 0)

            // B. Cancellation during open() invokes interruptAndCloseAsync()
            val neverOpenGate = CompletableDeferred<Boolean>()
            val sinkB = FakeStereoAudioSink().apply { this.openGate = neverOpenGate }
            val playerB = BudPingPlayer(sinkB, backgroundScope, pulseGapMs = 200L, maxPulses = 5)
            val jobB = launch {
                playerB.play(PingTarget.RIGHT, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR)
            }
            runCurrent()
            val interruptsBeforeCancel = sinkB.interruptCalls
            jobB.cancel()
            runCurrent()
            assertTrue(
                "Cancellation during open() must trigger interruptAndCloseAsync()",
                sinkB.interruptCalls > interruptsBeforeCancel
            )
            assertFalse(playerB.isPlaying.value)

            // C. stop() called while suspended inside writeStereoPcm(initialFrame)
            val writeGate = CompletableDeferred<Int>()
            val sinkC = FakeStereoAudioSink().apply { this.writeGate = writeGate }
            val playerC = BudPingPlayer(sinkC, backgroundScope, pulseGapMs = 200L, maxPulses = 5)
            val deferredPlayC = async {
                playerC.play(PingTarget.BOTH, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR)
            }
            runCurrent()
            playerC.stop()
            writeGate.complete(22_050)
            val resC = deferredPlayC.await()
            runCurrent()

            assertTrue("Play stopped mid-write should return Failed", resC is PingResult.Failed)
            assertFalse("isPlaying must stay false when stopped mid-write", playerC.isPlaying.value)
            assertNull("activeTarget must stay null when stopped mid-write", playerC.activeTarget.value)
        }

    @Test
    fun testCoordinatorMidOpenInEarInsertionStopsPingImmediately() =
        runTest(StandardTestDispatcher()) {
            val engine = FakeFindMyEngineBridge(
                ApodsSnapshot(
                    targetName = "AirPods Pro 3",
                    connectionPhase = ConnectionPhase.READY,
                    leftPlacement = EarPlacement.OUT_OF_EAR,
                    rightPlacement = EarPlacement.OUT_OF_EAR
                )
            )
            val openGate = CompletableDeferred<Boolean>()
            val sink = FakeStereoAudioSink().apply { this.openGate = openGate }
            val coordinator = FindMyCoordinator(
                engineBridge = engine,
                locationStore = LastLocationStore(
                    FakeLocationProviderBridge(permissionGranted = false),
                    InMemoryDropLocationPersistence()
                ),
                pingPlayer = BudPingPlayer(sink, backgroundScope, pulseGapMs = 200L, maxPulses = 5),
                proximityEstimator = RssiProximityEstimator(),
                scope = backgroundScope
            )
            runCurrent()

            val deferred = async { coordinator.playPing(PingTarget.LEFT) }
            runCurrent()

            // User places Left bud in ear WHILE AudioTrack.open() is suspended!
            engine.updateSnapshot { it.copy(leftPlacement = EarPlacement.IN_EAR) }
            runCurrent()

            // Now open() completes: coordinator must immediately stop ping & sync UI state.
            openGate.complete(true)
            val result = deferred.await()
            runCurrent()

            assertTrue("Result must reflect in-ear safety stop", result is PingResult.BlockedInEar)
            assertEquals(
                "Zero audio frames may be written when bud enters ear mid-open",
                0,
                sink.totalSamplesWritten
            )
            assertTrue(sink.writtenChunks.isEmpty())
            assertFalse("isPinging must be false after mid-open IN_EAR stop", coordinator.uiState.value.isPinging)
            assertNull(coordinator.uiState.value.activePingTarget)
            assertTrue(sink.interruptCalls > 0)
            assertTrue(
                coordinator.uiState.value.statusMessage.orEmpty().contains("in ear", ignoreCase = true)
            )
        }

    @Test
    fun testSlowLocationProviderDoesNotStallSnapshotUpdatesOrLoseRapidDisconnectSequence() =
        runTest(StandardTestDispatcher()) {
            val engine = FakeFindMyEngineBridge(
                ApodsSnapshot(
                    targetName = "AirPods Pro 3",
                    connectionPhase = ConnectionPhase.READY
                )
            )
            val fetchGates = ArrayDeque<CompletableDeferred<LocationFix?>>()
            val slowProvider = object : LocationProviderBridge {
                override fun hasLocationPermission(): Boolean = true
                override suspend fun fetchCurrentOrLastLocation(): LocationFix? {
                    val gate = CompletableDeferred<LocationFix?>()
                    fetchGates.addLast(gate)
                    return gate.await()
                }
            }
            val persistence = InMemoryDropLocationPersistence()
            val coordinator = FindMyCoordinator(
                engineBridge = engine,
                locationStore = LastLocationStore(slowProvider, persistence),
                pingPlayer = BudPingPlayer(FakeStereoAudioSink(), backgroundScope),
                proximityEstimator = RssiProximityEstimator(),
                scope = backgroundScope
            )
            runCurrent()
            assertTrue(coordinator.uiState.value.isAudioConnected)

            // Disconnect #1 triggers async location fetch; uiState MUST update immediately while fetch suspends!
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertEquals(ConnectionPhase.DISCONNECTED, coordinator.uiState.value.connectionPhase)
            assertFalse(coordinator.uiState.value.isAudioConnected)
            assertEquals(1, fetchGates.size)

            // Fast reconnect + Disconnect #2 while fetch #1 is STILL suspended must NOT be lost!
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY, targetName = "Alex's Pro 3") }
            runCurrent()
            assertTrue(coordinator.uiState.value.isAudioConnected)
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertEquals(ConnectionPhase.DISCONNECTED, coordinator.uiState.value.connectionPhase)
            assertEquals(2, fetchGates.size)

            // Fetch #1 finishes late after Fetch #2 already succeeded -> older fetch #1 MUST NOT overwrite newer fix!
            val gate1 = fetchGates.removeFirst()
            val gate2 = fetchGates.removeFirst()
            gate2.complete(LocationFix(48.8566, 2.3522, 6f, 2_000_000L))
            runCurrent()
            assertEquals(48.8566, coordinator.uiState.value.dropLocation!!.latitude, 0.0001)

            gate1.complete(LocationFix(10.0, 20.0, 50f, 1_000_000L))
            runCurrent()
            assertEquals(48.8566, coordinator.uiState.value.dropLocation!!.latitude, 0.0001)

            // Clearing pin while another fetch is in flight prevents stale resurrection.
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertEquals(1, fetchGates.size)
            coordinator.clearDropPin()
            assertNull(coordinator.uiState.value.dropLocation)

            fetchGates.removeFirst().complete(LocationFix(35.6762, 139.6503, 9f, 3_000_000L))
            runCurrent()
            assertNull("Cleared pin must not be resurrected by stale in-flight fix", coordinator.uiState.value.dropLocation)
        }

    @Test
    fun testPulseLoopExitsPromptlyWhenMidLoopWriteFails() =
        runTest(StandardTestDispatcher()) {
            val sink = FakeStereoAudioSink()
            val player = BudPingPlayer(sink, backgroundScope, pulseGapMs = 100L, maxPulses = 10)
            assertEquals(PingResult.Playing, player.play(PingTarget.LEFT, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR))
            assertEquals(1, sink.writtenChunks.size)

            // Subsequent write returns 0 -> loop must break promptly instead of looping 9 more times.
            sink.writeReturnOverride = 0
            advanceTimeBy(1_000L)
            runCurrent()
            assertEquals(1, sink.writtenChunks.size)
            assertFalse(player.isPlaying.value)
        }

    @Test
    fun testBlockedInEarPromptUpdatesAndClearsWhenPlacementsOrConnectionChange() =
        runTest(StandardTestDispatcher()) {
            val engine = FakeFindMyEngineBridge(
                ApodsSnapshot(
                    targetName = "AirPods Pro 3",
                    connectionPhase = ConnectionPhase.READY,
                    leftPlacement = EarPlacement.IN_EAR,
                    rightPlacement = EarPlacement.OUT_OF_EAR
                )
            )
            val coordinator = FindMyCoordinator(
                engineBridge = engine,
                locationStore = LastLocationStore(
                    FakeLocationProviderBridge(permissionGranted = false),
                    InMemoryDropLocationPersistence()
                ),
                pingPlayer = BudPingPlayer(FakeStereoAudioSink(), backgroundScope),
                proximityEstimator = RssiProximityEstimator(),
                scope = backgroundScope
            )
            runCurrent()

            val blocked = coordinator.playPing(PingTarget.BOTH)
            assertEquals(PingResult.BlockedInEar(PingTarget.LEFT), blocked)
            assertEquals(PingTarget.LEFT, coordinator.uiState.value.blockedInEarPrompt)
            assertEquals(PingTarget.BOTH, coordinator.uiState.value.pendingRequestedPingTarget)

            // Putting the second bud in ear while dialog is visible updates prompt to BOTH.
            engine.updateSnapshot { it.copy(rightPlacement = EarPlacement.IN_EAR) }
            runCurrent()
            assertEquals(PingTarget.BOTH, coordinator.uiState.value.blockedInEarPrompt)
            assertEquals(PingTarget.BOTH, coordinator.uiState.value.pendingRequestedPingTarget)

            // Removing both buds clears the prompt cleanly.
            engine.updateSnapshot {
                it.copy(
                    leftPlacement = EarPlacement.OUT_OF_EAR,
                    rightPlacement = EarPlacement.OUT_OF_EAR
                )
            }
            runCurrent()
            assertNull(coordinator.uiState.value.blockedInEarPrompt)
            assertNull(coordinator.uiState.value.pendingRequestedPingTarget)

            // Disconnecting AirPods while dialog is open also clears the prompt cleanly.
            engine.updateSnapshot { it.copy(leftPlacement = EarPlacement.IN_EAR) }
            runCurrent()
            coordinator.playPing(PingTarget.LEFT)
            assertEquals(PingTarget.LEFT, coordinator.uiState.value.blockedInEarPrompt)
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertNull(coordinator.uiState.value.blockedInEarPrompt)
            assertNull(coordinator.uiState.value.pendingRequestedPingTarget)
        }

    @Test
    fun testSwitchingPingTargetDoesNotKillNewTrackWithStalePulseCleanup() {
        val dispatcher = StandardTestDispatcher()
        runTest(dispatcher) {
            val createdTracks = mutableListOf<FakeStereoTrackHandle>()
            val sink = AndroidStereoAudioSink(
                scope = backgroundScope,
                ioDispatcher = dispatcher,
                trackFactory = { FakeStereoTrackHandle().also { createdTracks += it } }
            )
            val player = BudPingPlayer(
                audioSink = sink,
                scope = backgroundScope,
                pulseGapMs = 150L,
                maxPulses = 5
            )

            // Start LEFT ping (creates track 1 and launches pulse loop 1).
            assertEquals(
                PingResult.Playing,
                player.play(PingTarget.LEFT, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR)
            )
            runCurrent()
            assertEquals(1, createdTracks.size)
            assertFalse(createdTracks[0].released)

            // Switch immediately to RIGHT ping while LEFT pulse loop is suspended.
            assertEquals(
                PingResult.Playing,
                player.play(PingTarget.RIGHT, EarPlacement.OUT_OF_EAR, EarPlacement.OUT_OF_EAR)
            )
            runCurrent()
            assertEquals(2, createdTracks.size)
            assertTrue("Old LEFT track must be released", createdTracks[0].released)
            assertFalse(
                "New RIGHT track must NOT be killed by cancelled LEFT pulse loop finally block",
                createdTracks[1].released
            )
            assertTrue(player.isPlaying.value)
            assertEquals(PingTarget.RIGHT, player.activeTarget.value)

            // Advancing time drives RIGHT pulses cleanly on track 2.
            advanceTimeBy(160L)
            runCurrent()
            assertFalse(createdTracks[1].released)
            assertTrue(player.isPlaying.value)

            player.stop()
            runCurrent()
            assertTrue(createdTracks[1].released)
            assertFalse(player.isPlaying.value)
        }
    }

    @Test
    fun testPulseLoopStopsBeforeNextPulseIfLiveEarPlacementEntersEarAndNonFiniteInputsAreSanitized() =
        runTest(StandardTestDispatcher()) {
            var leftPlacement = EarPlacement.OUT_OF_EAR
            val sink = FakeStereoAudioSink()
            val player = BudPingPlayer(
                audioSink = sink,
                scope = backgroundScope,
                pulseGapMs = 100L,
                maxPulses = 5
            )
            assertEquals(
                PingResult.Playing,
                player.play(
                    target = PingTarget.LEFT,
                    leftPlacement = leftPlacement,
                    rightPlacement = EarPlacement.OUT_OF_EAR,
                    liveEarPlacements = { leftPlacement to EarPlacement.OUT_OF_EAR }
                )
            )
            assertEquals(1, sink.writtenChunks.size)

            // Bud enters ear before pulse #2 fires -> pulse loop must abort without writing pulse #2.
            leftPlacement = EarPlacement.IN_EAR
            advanceTimeBy(250L)
            runCurrent()
            assertEquals(1, sink.writtenChunks.size)
            assertFalse(player.isPlaying.value)

            // Non-finite rampScale, alpha, and accuracy must never throw or propagate NaN.
            val silent = synthesizeChimeFrame(PingTarget.BOTH, rampScale = Float.NaN)
            assertTrue(silent.all { it.toInt() == 0 })

            val nanAlphaEstimator = RssiProximityEstimator(alpha = Float.NaN)
            val est = nanAlphaEstimator.update(-60)
            assertTrue(est.smoothedDbm!!.isFinite())
            assertEquals(ProximityBand.NEAR, est.band)

            val provider = FakeLocationProviderBridge(permissionGranted = true).apply {
                nextFix = LocationFix(37.7749, -122.4194, Float.NaN, 1_700_000_000_000L)
            }
            val persistence = InMemoryDropLocationPersistence()
            val engine = FakeFindMyEngineBridge(
                ApodsSnapshot(targetName = "AirPods Pro 3", connectionPhase = ConnectionPhase.READY)
            )
            val coordinator = FindMyCoordinator(
                engineBridge = engine,
                locationStore = LastLocationStore(provider, persistence),
                pingPlayer = BudPingPlayer(FakeStereoAudioSink(), backgroundScope),
                proximityEstimator = RssiProximityEstimator(),
                scope = backgroundScope
            )
            // Transition READY -> DISCONNECTED even before first runCurrent() must still capture drop pin
            // and sanitize NaN accuracy to 0f.
            engine.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            val drop = coordinator.uiState.value.dropLocation
            assertNotNull(drop)
            assertEquals(0f, drop!!.accuracyMeters, 0.001f)
        }

    private class FakeStereoTrackHandle : StereoTrackHandle {
        override val isInitialized: Boolean = true
        override val playbackHeadFrames: Long = 0L
        var playCalls: Int = 0
        var released: Boolean = false

        override fun play() {
            playCalls++
        }

        override fun writeBlocking(samples: ShortArray, offset: Int, size: Int): Int = size
        override fun pause() = Unit
        override fun flush() = Unit
        override fun stop() = Unit
        override fun release() {
            released = true
        }
    }
}
