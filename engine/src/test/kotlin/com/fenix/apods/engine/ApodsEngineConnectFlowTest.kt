package com.fenix.apods.engine

import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsStateReconciler
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.transport.AacpTransport
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.engine.transport.ConnectionStateMachine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApodsEngineConnectFlowTest {

    private class FakeTransport : AacpTransport {
        private val channel = Channel<ByteArray>(Channel.UNLIMITED)
        override var isConnected: Boolean = false
            private set

        override suspend fun connect() {
            isConnected = true
        }

        override suspend fun read(buffer: ByteArray): Int {
            val bytes = channel.receiveCatching().getOrNull() ?: return -1
            val count = minOf(buffer.size, bytes.size)
            bytes.copyInto(buffer, 0, 0, count)
            return count
        }

        override suspend fun write(packet: ByteArray) = Unit

        override fun close() {
            isConnected = false
            channel.close()
        }
    }

    @Test
    fun testConnectAudioFailureResetsStateMachineFromConnectingAudioToDisconnected() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val reconciler = ApodsStateReconciler(clock = clock)
        val stateMachine = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        val observeJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            stateMachine.connectionPhase.collect { phase ->
                reconciler.onConnectionPhaseChanged(phase)
            }
        }

        // 1. NeedsUserPrompt resets BOTH stateMachine and reconciler to DISCONNECTED.
        val promptResult = runAudioConnectAttempt(
            stateMachine = stateMachine,
            reconciler = reconciler,
            connectAudio = {
                assertEquals(ConnectionPhase.CONNECTING_AUDIO, stateMachine.connectionPhase.value)
                ProfileResult.NeedsUserPrompt
            },
            currentTier = { ProfileDriverTier.USER_PROMPT_FALLBACK },
            transportFactory = { FakeTransport() }
        )
        assertEquals(ProfileResult.NeedsUserPrompt, promptResult)
        assertEquals(ConnectionPhase.DISCONNECTED, stateMachine.connectionPhase.value)
        assertEquals(ConnectionPhase.DISCONNECTED, reconciler.snapshot.value.connectionPhase)
        assertEquals(ProfileDriverTier.USER_PROMPT_FALLBACK, reconciler.snapshot.value.profileDriverTier)

        // 2. Failed resets BOTH stateMachine and reconciler to DISCONNECTED (no stuck CONNECTING_AUDIO).
        stateMachine.onBleNearby()
        assertEquals(ConnectionPhase.BLE_NEARBY, stateMachine.connectionPhase.value)
        val failedResult = runAudioConnectAttempt(
            stateMachine = stateMachine,
            reconciler = reconciler,
            connectAudio = {
                assertEquals(ConnectionPhase.CONNECTING_AUDIO, stateMachine.connectionPhase.value)
                ProfileResult.Failed("A2DP proxy unavailable")
            },
            currentTier = { ProfileDriverTier.USER_PROMPT_FALLBACK },
            transportFactory = { FakeTransport() }
        )
        assertEquals(ProfileResult.Failed("A2DP proxy unavailable"), failedResult)
        assertEquals(ConnectionPhase.DISCONNECTED, stateMachine.connectionPhase.value)
        assertEquals(ConnectionPhase.DISCONNECTED, reconciler.snapshot.value.connectionPhase)
        assertEquals("A2DP proxy unavailable", reconciler.snapshot.value.lastErrorBanner)

        // 3. Subsequent retry & onBleNearby work cleanly after failure reset.
        stateMachine.onBleNearby()
        assertEquals(ConnectionPhase.BLE_NEARBY, stateMachine.connectionPhase.value)
        val transport = FakeTransport()
        val okResult = runAudioConnectAttempt(
            stateMachine = stateMachine,
            reconciler = reconciler,
            connectAudio = { ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM) },
            currentTier = { ProfileDriverTier.DIRECT_CDM },
            transportFactory = { transport }
        )
        runCurrent()
        assertEquals(ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM), okResult)
        assertEquals(ConnectionPhase.HANDSHAKING, stateMachine.connectionPhase.value)
        assertNull(reconciler.snapshot.value.lastErrorBanner)

        stateMachine.disconnect()
        runCurrent()
        observeJob.cancel()
    }

    @Test
    fun testBareIncomingAclStartingAacpStillAttachesAudioProfilesWithoutDroppingAacp() = runTest {
        val clock = MonotonicClock { testScheduler.currentTime }
        val reconciler = ApodsStateReconciler(clock = clock)
        val stateMachine = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        val observeJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            stateMachine.connectionPhase.collect { phase ->
                reconciler.onConnectionPhaseChanged(phase)
            }
        }

        // Simulate AirPods initiating a bare Classic ACL -> startSession puts AACP in HANDSHAKING
        // while A2DP/HFP is still disconnected.
        val activeTransport = FakeTransport()
        stateMachine.startSession { activeTransport }
        runCurrent()
        assertEquals(ConnectionPhase.HANDSHAKING, stateMachine.connectionPhase.value)

        var connectAudioCalls = 0
        var a2dpConnected = false
        val attachResult = runConnectOrAttachAudio(
            stateMachine = stateMachine,
            reconciler = reconciler,
            isAudioConnected = { a2dpConnected },
            connectAudio = {
                connectAudioCalls++
                a2dpConnected = true
                ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM)
            },
            currentTier = { ProfileDriverTier.DIRECT_CDM },
            transportFactory = { FakeTransport() }
        )
        runCurrent()

        assertEquals(1, connectAudioCalls)
        assertEquals(ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM), attachResult)
        // Active AACP transport must stay alive (not torn down) while audio attaches.
        assertEquals(true, activeTransport.isConnected)
        assertEquals(ConnectionPhase.HANDSHAKING, stateMachine.connectionPhase.value)

        // Second call when A2DP is already connected is a clean no-op.
        val secondResult = runConnectOrAttachAudio(
            stateMachine = stateMachine,
            reconciler = reconciler,
            isAudioConnected = { a2dpConnected },
            connectAudio = {
                connectAudioCalls++
                ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM)
            },
            currentTier = { ProfileDriverTier.DIRECT_CDM },
            transportFactory = { FakeTransport() }
        )
        assertEquals(1, connectAudioCalls)
        assertEquals(ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM), secondResult)

        stateMachine.disconnect()
        runCurrent()
        observeJob.cancel()
    }

    @Test
    fun testAudioConnectFinishingWhileAclFastPathAacpIsConnectingDoesNotRestartSession() = runTest {
        // 06:23 X10 trace: CDM presence + ACTION_ACL_CONNECTED fired 30ms apart. The ACL fast path
        // started AACP while A2DP/HFP was still connecting; when audio connected, the audio path
        // started a second session that closed the first socket 6ms into its connect().
        val clock = MonotonicClock { testScheduler.currentTime }
        val reconciler = ApodsStateReconciler(clock = clock)
        val stateMachine = ConnectionStateMachine(
            scope = this,
            clockElapsedMs = { testScheduler.currentTime }
        )
        val audioResult = CompletableDeferred<ProfileResult>()
        var audioPathTransportsCreated = 0

        val attempt = async {
            runAudioConnectAttempt(
                stateMachine = stateMachine,
                reconciler = reconciler,
                connectAudio = { audioResult.await() },
                currentTier = { ProfileDriverTier.DIRECT_CDM },
                transportFactory = {
                    audioPathTransportsCreated++
                    FakeTransport()
                }
            )
        }
        runCurrent()
        assertEquals(ConnectionPhase.CONNECTING_AUDIO, stateMachine.connectionPhase.value)

        val fastPath = GatedConnectTransport()
        stateMachine.startSession { fastPath }
        runCurrent()
        assertEquals(ConnectionPhase.CONNECTING_AACP, stateMachine.connectionPhase.value)

        audioResult.complete(ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM))
        assertEquals(ProfileResult.Connected(ProfileDriverTier.DIRECT_CDM), attempt.await())
        runCurrent()

        assertEquals(0, fastPath.closeCount)
        assertEquals(0, audioPathTransportsCreated)

        fastPath.connectGate.complete(Unit)
        runCurrent()
        assertEquals(ConnectionPhase.HANDSHAKING, stateMachine.connectionPhase.value)

        stateMachine.disconnect()
        runCurrent()
    }

    private class GatedConnectTransport : AacpTransport {
        val connectGate = CompletableDeferred<Unit>()
        private val channel = Channel<ByteArray>(Channel.UNLIMITED)
        var closeCount: Int = 0
            private set
        override var isConnected: Boolean = false
            private set

        override suspend fun connect() {
            connectGate.await()
            isConnected = true
        }

        override suspend fun read(buffer: ByteArray): Int {
            val bytes = channel.receiveCatching().getOrNull() ?: return -1
            val count = minOf(buffer.size, bytes.size)
            bytes.copyInto(buffer, 0, 0, count)
            return count
        }

        override suspend fun write(packet: ByteArray) = Unit

        override fun close() {
            closeCount++
            isConnected = false
            connectGate.cancel()
            channel.close()
        }
    }
}
