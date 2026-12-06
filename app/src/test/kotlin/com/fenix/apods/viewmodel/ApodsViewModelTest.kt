package com.fenix.apods.viewmodel

import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApodsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeApodsActions(
        initialSnapshot: ApodsSnapshot = ApodsSnapshot(
            connectionPhase = ConnectionPhase.READY,
            listeningMode = ListeningMode.ANC,
            allowOffMode = true
        )
    ) : ApodsActions {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        private val _diagnostics = MutableStateFlow<List<PacketLogEntry>>(emptyList())
        override val diagnostics: StateFlow<List<PacketLogEntry>> = _diagnostics.asStateFlow()

        private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = 32)
        override val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

        override var earDetectionPolicy: EarDetectionPolicy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        override var autoConnectEnabled: Boolean = true
        override var shizukuFallbackEnabled: Boolean = true

        var nextListeningModeDeferred: CompletableDeferred<CommandResult>? = null
        val listeningModeCalls = mutableListOf<ListeningMode>()
        val adaptiveStrengthCalls = mutableListOf<Int>()
        val customEqCalls = mutableListOf<CustomEq>()
        val accommodationCalls = mutableListOf<HeadphoneAccommodation>()
        val controlCalls = mutableListOf<Pair<ControlId, ByteArray>>()
        var controlResult: CommandResult = CommandResult.Confirmed(byteArrayOf(0x01))

        override suspend fun connect(): ProfileResult = ProfileResult.Connected(ProfileDriverTier.DIRECT_A2DP)
        override suspend fun disconnect(): ProfileResult = ProfileResult.Disconnected(ProfileDriverTier.DIRECT_A2DP)

        override suspend fun setListeningMode(mode: ListeningMode): CommandResult {
            listeningModeCalls += mode
            _snapshot.value = _snapshot.value.copy(pendingListeningMode = mode)
            val deferred = nextListeningModeDeferred
            val result = deferred?.await() ?: CommandResult.Confirmed(byteArrayOf(mode.wireByte))
            _snapshot.value = when (result) {
                is CommandResult.Confirmed -> _snapshot.value.copy(
                    listeningMode = mode,
                    pendingListeningMode = null,
                    lastErrorBanner = null
                )
                CommandResult.TimedOut -> _snapshot.value.copy(
                    pendingListeningMode = null,
                    lastErrorBanner = "Listening mode timed out waiting for AirPods confirmation"
                )
                is CommandResult.TransportError -> _snapshot.value.copy(
                    pendingListeningMode = null,
                    lastErrorBanner = result.reason
                )
            }
            return result
        }

        override suspend fun setAdaptiveStrength(strength: Int): CommandResult {
            val clamped = strength.coerceIn(0, 100)
            adaptiveStrengthCalls += clamped
            _snapshot.value = _snapshot.value.copy(adaptiveStrength = clamped, lastErrorBanner = null)
            return CommandResult.Confirmed(byteArrayOf(clamped.toByte()))
        }

        override suspend fun setConversationAwareness(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setPersonalizedVolume(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setOneBudAnc(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setAllowOffMode(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setSleepDetection(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setPpe(enabled: Boolean, capLevel: Int): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setDynamicEndOfCharge(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override suspend fun setCustomEq(eq: CustomEq): Boolean {
            customEqCalls += eq
            _snapshot.value = _snapshot.value.copy(customEq = eq)
            return true
        }

        override suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean {
            accommodationCalls += accommodation
            _snapshot.value = _snapshot.value.copy(headphoneAccommodation = accommodation)
            return true
        }

        override suspend fun renameAirPods(name: String): Boolean = true

        override suspend fun setControl(id: ControlId, value: ByteArray): CommandResult {
            controlCalls += id to value.copyOf()
            return controlResult
        }

        override fun selectTargetDevice(mac: String, name: String) {
            _snapshot.value = _snapshot.value.copy(targetMac = mac, targetName = name)
        }

        override fun dismissErrorBanner() {
            _snapshot.value = _snapshot.value.copy(lastErrorBanner = null)
        }
    }

    @Test
    fun testListeningModeTapReflectsPendingThenConfirmedAndRevertsWithBannerOnTimeout() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        val vm = ApodsViewModel(actions)
        runCurrent()

        // 1. Tap TRANSPARENCY -> enters pending before hardware confirms
        val ackGate1 = CompletableDeferred<CommandResult>()
        actions.nextListeningModeDeferred = ackGate1
        vm.selectListeningMode(ListeningMode.TRANSPARENCY)
        runCurrent()

        assertEquals(ListeningMode.ANC, vm.uiState.value.snapshot.listeningMode)
        assertEquals(ListeningMode.TRANSPARENCY, vm.uiState.value.pendingListeningMode)

        // Hardware confirms TRANSPARENCY
        ackGate1.complete(CommandResult.Confirmed(byteArrayOf(ListeningMode.TRANSPARENCY.wireByte)))
        runCurrent()

        assertEquals(ListeningMode.TRANSPARENCY, vm.uiState.value.snapshot.listeningMode)
        assertNull(vm.uiState.value.pendingListeningMode)
        assertNull(vm.uiState.value.errorBanner)

        // 2. Tap ADAPTIVE -> pending -> TimedOut -> reverts to TRANSPARENCY and surfaces banner
        val ackGate2 = CompletableDeferred<CommandResult>()
        actions.nextListeningModeDeferred = ackGate2
        vm.selectListeningMode(ListeningMode.ADAPTIVE)
        runCurrent()

        assertEquals(ListeningMode.ADAPTIVE, vm.uiState.value.pendingListeningMode)
        ackGate2.complete(CommandResult.TimedOut)
        runCurrent()

        assertEquals(ListeningMode.TRANSPARENCY, vm.uiState.value.snapshot.listeningMode)
        assertNull(vm.uiState.value.pendingListeningMode)
        assertNotNull(vm.uiState.value.errorBanner)
        assertTrue(vm.uiState.value.errorBanner!!.contains("timed out", ignoreCase = true))
    }

    @Test
    fun testAdaptiveSliderDebounces250msAndClamps0To100() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        val vm = ApodsViewModel(actions)
        runCurrent()

        vm.onAdaptiveStrengthChanged(20)
        advanceTimeBy(100)
        vm.onAdaptiveStrengthChanged(65)
        advanceTimeBy(150)
        vm.onAdaptiveStrengthChanged(135) // out of bounds -> clamps to 100

        // Immediate UI preview clamped, nothing dispatched before 250ms quiet window
        assertEquals(100, vm.uiState.value.adaptiveStrengthSlider)
        assertTrue(actions.adaptiveStrengthCalls.isEmpty())

        advanceTimeBy(249)
        runCurrent()
        assertTrue(actions.adaptiveStrengthCalls.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(100), actions.adaptiveStrengthCalls)
        assertEquals(100, vm.uiState.value.snapshot.adaptiveStrength)

        // Lower bound clamping check
        vm.onAdaptiveStrengthChanged(-25)
        assertEquals(0, vm.uiState.value.adaptiveStrengthSlider)
        advanceTimeBy(250)
        runCurrent()
        assertEquals(listOf(100, 0), actions.adaptiveStrengthCalls)
    }

    @Test
    fun testCustomEqAndHeadphoneAccommodationDispatchVerifiedCommands() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        val vm = ApodsViewModel(actions)
        runCurrent()

        vm.setCustomEqEnabled(true)
        vm.onCustomEqBandsChanged(low = 120, mid = 55, high = -10)
        advanceTimeBy(250)
        runCurrent()

        val expectedEq = CustomEq(enabled = true, low = 100, mid = 55, high = 0)
        assertTrue(actions.customEqCalls.contains(expectedEq))
        assertEquals(expectedEq, vm.uiState.value.snapshot.customEq)

        val bands = floatArrayOf(10f, 20f, 30f, 40f, 50f, 60f, 70f, 150f)
        vm.updateAccommodationToggles(mediaEnabled = true, phoneEnabled = false)
        bands.forEachIndexed { idx, value ->
            vm.updateAccommodationBand(idx, value)
        }
        vm.applyHeadphoneAccommodation()
        runCurrent()

        assertEquals(1, actions.accommodationCalls.size)
        val sentAcc = actions.accommodationCalls.single()
        assertTrue(sentAcc.mediaEnabled)
        assertEquals(false, sentAcc.phoneEnabled)
        assertArrayEquals(
            floatArrayOf(10f, 20f, 30f, 40f, 50f, 60f, 70f, 100f),
            sentAcc.eq,
            0.001f
        )
    }

    @Test
    fun testListeningModeCycleConfigRejectsFewerThanTwoModes() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        val vm = ApodsViewModel(actions)
        runCurrent()

        // 0 modes -> rejected
        vm.setListeningModeCycle(emptySet())
        runCurrent()
        assertTrue(actions.controlCalls.isEmpty())
        assertNotNull(vm.uiState.value.errorBanner)

        // 1 mode -> rejected
        vm.dismissErrorBanner()
        vm.setListeningModeCycle(setOf(ListeningMode.ANC))
        runCurrent()
        assertTrue(actions.controlCalls.isEmpty())
        assertNotNull(vm.uiState.value.errorBanner)

        // 3 modes (ANC=0x02 | TRANSPARENCY=0x04 | ADAPTIVE=0x08 = 0x0E) -> accepted & dispatched
        vm.dismissErrorBanner()
        vm.setListeningModeCycle(
            setOf(ListeningMode.ANC, ListeningMode.TRANSPARENCY, ListeningMode.ADAPTIVE)
        )
        runCurrent()
        assertEquals(1, actions.controlCalls.size)
        assertEquals(ControlId.LISTENING_MODE_CONFIGS, actions.controlCalls[0].first)
        assertArrayEquals(byteArrayOf(0x0E), actions.controlCalls[0].second)
        assertNull(vm.uiState.value.errorBanner)
    }
}
