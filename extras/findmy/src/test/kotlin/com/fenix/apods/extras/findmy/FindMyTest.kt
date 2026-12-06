package com.fenix.apods.extras.findmy

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

@OptIn(ExperimentalCoroutinesApi::class)
class FindMyTest {

    private class FakeStereoAudioSink : StereoAudioSink {
        var openCount: Int = 0
        var openReturn: Boolean = true
        var failWriteWith: Throwable? = null
        val writtenChunks = mutableListOf<ShortArray>()
        var drainCalls: Int = 0
        var interruptCalls: Int = 0

        val totalSamplesWritten: Int
            get() = writtenChunks.sumOf { it.size }

        override suspend fun open(sampleRateHz: Int): Boolean {
            openCount++
            return openReturn
        }

        override suspend fun writeStereoPcm(samples: ShortArray): Int {
            failWriteWith?.let { throw it }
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

            // Non-READY -> DISCONNECTED transitions MUST NOT record a drop pin.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.BLE_NEARBY, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "AirPods Pro 3"))
            assertEquals(0, locationProvider.fetchCalls)
            assertNull(store.lastDropLocation.value)
            assertNull(persistence.stored)

            // READY -> RECONNECTING -> DISCONNECTED is not strict READY -> DISCONNECTED.
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.READY, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.RECONNECTING, "AirPods Pro 3"))
            assertNull(store.onConnectionPhaseChanged(ConnectionPhase.DISCONNECTED, "AirPods Pro 3"))
            assertEquals(0, locationProvider.fetchCalls)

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
}
