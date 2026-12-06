package com.fenix.apods.viewmodel

import com.fenix.apods.engine.audio.PhoneEqualizer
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
import org.junit.Assert.assertFalse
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
        ),
        initialConfirmedControls: Map<ControlId, ByteArray> = emptyMap(),
        private val echoEqAndAccommodationToSnapshot: Boolean = true
    ) : ApodsActions {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        private val _diagnostics = MutableStateFlow<List<PacketLogEntry>>(emptyList())
        override val diagnostics: StateFlow<List<PacketLogEntry>> = _diagnostics.asStateFlow()

        private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = 32)
        override val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

        private val _confirmedControls = MutableStateFlow(initialConfirmedControls)
        override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = _confirmedControls.asStateFlow()
        private val _phoneEq = MutableStateFlow(
            PhoneEqualizer.State(CustomEq(enabled = false, low = 50, mid = 50, high = 50), attachedSessions = 0)
        )
        override val phoneEq: StateFlow<PhoneEqualizer.State> = _phoneEq.asStateFlow()

        override var earDetectionPolicy: EarDetectionPolicy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL
        override var autoConnectEnabled: Boolean = true
        override var shizukuFallbackEnabled: Boolean = true
        override var showStatusNotification: Boolean = true

        var nextListeningModeDeferred: CompletableDeferred<CommandResult>? = null
        var nextListeningModeThrow: Throwable? = null
        var nextConnectDeferred: CompletableDeferred<ProfileResult>? = null
        var nextDisconnectDeferred: CompletableDeferred<ProfileResult>? = null
        var nextDisconnectResult: ProfileResult = ProfileResult.Disconnected(ProfileDriverTier.DIRECT_A2DP)
        val listeningModeCalls = mutableListOf<ListeningMode>()
        val adaptiveStrengthCalls = mutableListOf<Int>()
        val ppeCalls = mutableListOf<Pair<Boolean, Int>>()
        val ppeCapLevelCalls = mutableListOf<Int>()
        val phoneEqCalls = mutableListOf<CustomEq>()
        val accommodationCalls = mutableListOf<HeadphoneAccommodation>()
        val controlCalls = mutableListOf<Pair<ControlId, ByteArray>>()
        var controlResult: CommandResult = CommandResult.Confirmed(byteArrayOf(0x01))
        var nextPpeCapResult: CommandResult? = null

        fun updateSnapshot(transform: (ApodsSnapshot) -> ApodsSnapshot) {
            _snapshot.value = transform(_snapshot.value)
        }

        fun updateConfirmedControls(controls: Map<ControlId, ByteArray>) {
            _confirmedControls.value = controls
        }

        override suspend fun connect(): ProfileResult =
            nextConnectDeferred?.await() ?: ProfileResult.Connected(ProfileDriverTier.DIRECT_A2DP)

        override suspend fun disconnect(): ProfileResult =
            nextDisconnectDeferred?.await() ?: nextDisconnectResult

        override suspend fun setListeningMode(mode: ListeningMode): CommandResult {
            listeningModeCalls += mode
            nextListeningModeThrow?.let { err ->
                nextListeningModeThrow = null
                throw err
            }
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

        override suspend fun setPpe(enabled: Boolean, capLevel: Int): CommandResult {
            ppeCalls += enabled to capLevel
            _snapshot.value = _snapshot.value.copy(ppeEnabled = enabled, ppeCapLevel = capLevel)
            return CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))
        }

        override suspend fun setPpeCapLevel(capLevel: Int): CommandResult {
            val clamped = capLevel.coerceIn(0, 100)
            ppeCapLevelCalls += clamped
            val result = nextPpeCapResult ?: CommandResult.Confirmed(byteArrayOf(clamped.toByte()))
            if (result is CommandResult.Confirmed) {
                _snapshot.value = _snapshot.value.copy(ppeCapLevel = clamped, lastErrorBanner = null)
            } else {
                _snapshot.value = _snapshot.value.copy(
                    lastErrorBanner = if (result is CommandResult.TimedOut) "Hearing Protection limit timed out" else "Error"
                )
            }
            return result
        }

        override suspend fun setDynamicEndOfCharge(enabled: Boolean): CommandResult =
            CommandResult.Confirmed(byteArrayOf(if (enabled) 0x01 else 0x02))

        override fun setPhoneEq(eq: CustomEq) {
            phoneEqCalls += eq
            _phoneEq.value = _phoneEq.value.copy(settings = eq)
        }

        fun setPhoneEqAttachedSessions(count: Int) {
            _phoneEq.value = _phoneEq.value.copy(attachedSessions = count)
        }

        override suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean {
            accommodationCalls += accommodation
            if (echoEqAndAccommodationToSnapshot) {
                _snapshot.value = _snapshot.value.copy(headphoneAccommodation = accommodation)
            }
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
        assertEquals(expectedEq, actions.phoneEqCalls.last())
        assertEquals(expectedEq, vm.uiState.value.customEqDraft)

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

    @Test
    fun testUnrelatedSnapshotEmissionsPreserveUnsavedAccommodationAndPresetCustomEq() = runTest(testDispatcher) {
        val initialAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 25f },
            mediaEnabled = false,
            phoneEnabled = false
        )
        val initialEq = CustomEq(enabled = false, low = 50, mid = 50, high = 50)
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(
                connectionPhase = ConnectionPhase.READY,
                headphoneAccommodation = initialAcc,
                customEq = initialEq,
                bleRssiDbm = -68
            ),
            echoEqAndAccommodationToSnapshot = false
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        // Edit 8-band accommodation without saving and apply 3-band EQ preset
        vm.updateAccommodationToggles(mediaEnabled = true, phoneEnabled = true)
        vm.updateAccommodationBand(0, 88f)
        vm.applyCustomEqPreset(CustomEqPreset.BASS_BOOST)
        runCurrent()

        val expectedPreset = CustomEq(
            enabled = true,
            low = CustomEqPreset.BASS_BOOST.low,
            mid = CustomEqPreset.BASS_BOOST.mid,
            high = CustomEqPreset.BASS_BOOST.high
        )
        assertEquals(expectedPreset, vm.uiState.value.customEqDraft)
        assertEquals(88f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)
        assertTrue(vm.uiState.value.accommodationDraft.mediaEnabled)

        // Emit unrelated RSSI update -> must NOT clobber unsaved 8-band edits or preset 3-band EQ
        actions.updateSnapshot { it.copy(bleRssiDbm = -52) }
        runCurrent()
        assertEquals(expectedPreset, vm.uiState.value.customEqDraft)
        assertEquals(88f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)
        assertTrue(vm.uiState.value.accommodationDraft.mediaEnabled)
        assertTrue(vm.uiState.value.accommodationDraft.phoneEnabled)

        // Even if hardware echoes old/different accommodation while dirty, unsaved user edits win
        val otherHwAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 33f },
            mediaEnabled = false,
            phoneEnabled = true
        )
        actions.updateSnapshot { it.copy(headphoneAccommodation = otherHwAcc) }
        runCurrent()
        assertEquals(88f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)

        // Save accommodation -> clears dirty, unrelated RSSI still preserves saved values
        vm.applyHeadphoneAccommodation()
        runCurrent()
        actions.updateSnapshot { it.copy(bleRssiDbm = -49) }
        runCurrent()
        assertEquals(88f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)

        // Genuinely new hardware accommodation & CustomEq from airpods sync once clean
        val freshHwAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 71f },
            mediaEnabled = true,
            phoneEnabled = false
        )
        val freshHwEq = CustomEq(enabled = true, low = 61, mid = 62, high = 63)
        actions.updateSnapshot { it.copy(headphoneAccommodation = freshHwAcc, customEq = freshHwEq) }
        runCurrent()
        assertEquals(71f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)
        // The EQ runs on the phone now, so a CUSTOM_EQ report from the AirPods must not replace it.
        assertEquals(expectedPreset, vm.uiState.value.customEqDraft)
    }

    @Test
    fun testPpeCapSliderDebounces250msClamps0To100DispatchesOnlyCapControlAndRevertsOnFailure() = runTest(testDispatcher) {
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(
                connectionPhase = ConnectionPhase.READY,
                ppeEnabled = true,
                ppeCapLevel = 40
            )
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        assertEquals(40, vm.uiState.value.ppeCapSlider)

        vm.onPpeCapLevelChanged(60)
        advanceTimeBy(100)
        vm.onPpeCapLevelChanged(130) // clamped to 100
        advanceTimeBy(150)
        vm.onPpeCapLevelChanged(-15) // clamped to 0

        assertEquals(0, vm.uiState.value.ppeCapSlider)
        assertTrue(actions.ppeCapLevelCalls.isEmpty())
        assertTrue(actions.ppeCalls.isEmpty())

        // Unrelated snapshot update while dragging must not fight user slider
        actions.updateSnapshot { it.copy(bleRssiDbm = -55) }
        runCurrent()
        assertEquals(0, vm.uiState.value.ppeCapSlider)

        advanceTimeBy(250)
        runCurrent()
        assertEquals(listOf(0), actions.ppeCapLevelCalls)
        assertTrue(actions.ppeCalls.isEmpty())
        assertEquals(0, vm.uiState.value.snapshot.ppeCapLevel)

        // Failure reverts ppeCapSlider to confirmed hardware value and surfaces errorBanner
        actions.nextPpeCapResult = CommandResult.TimedOut
        vm.onPpeCapLevelChanged(85)
        assertEquals(85, vm.uiState.value.ppeCapSlider)
        advanceTimeBy(250)
        runCurrent()

        assertEquals(listOf(0, 85), actions.ppeCapLevelCalls)
        assertEquals(0, vm.uiState.value.ppeCapSlider)
        assertNotNull(vm.uiState.value.errorBanner)
    }

    @Test
    fun testPrePopulatedConfirmedControlsHydrateStemAndSettingsOnInit() = runTest(testDispatcher) {
        val preConfirmed = mapOf(
            ControlId.LISTENING_MODE_CONFIGS to byteArrayOf(0x0B), // OFF | ANC | ADAPTIVE
            ControlId.DOUBLE_CLICK_INTERVAL to byteArrayOf(0x02), // SLOWEST
            ControlId.CLICK_HOLD_INTERVAL to byteArrayOf(0x01), // SHORTER
            ControlId.VOLUME_SWIPE_MODE to byteArrayOf(0x02), // disabled
            ControlId.VOLUME_SWIPE_INTERVAL to byteArrayOf(0x01), // SLOW
            ControlId.CALL_MANAGEMENT_CONFIG to byteArrayOf(0x03, 0x02), // mute=twice, end=once
            ControlId.MIC_MODE to byteArrayOf(0x02), // ALWAYS_LEFT
            ControlId.CHIME_VOLUME to byteArrayOf(42, 0, 0, 0),
            ControlId.IN_CASE_TONE_CONFIG to byteArrayOf(0x02), // disabled
            ControlId.IN_CASE_TONE_VOLUME to byteArrayOf(65, 0, 0, 0)
        )
        val actions = FakeApodsActions(initialConfirmedControls = preConfirmed)
        val vm = ApodsViewModel(actions)
        runCurrent()

        val settings = vm.uiState.value.stemAndSettings
        assertEquals(
            setOf(ListeningMode.OFF, ListeningMode.ANC, ListeningMode.ADAPTIVE),
            settings.selectedCycleModes()
        )
        assertEquals(StemPressSpeed.SLOWEST, settings.pressSpeed)
        assertEquals(StemHoldDuration.SHORTER, settings.holdDuration)
        assertFalse(settings.swipeVolumeEnabled)
        assertEquals(StemPressSpeed.SLOW, settings.swipeVolumeSpeed)
        assertTrue(settings.callMutePressTwice)
        assertFalse(settings.callEndPressTwice)
        assertEquals(MicModeOption.ALWAYS_LEFT, settings.micMode)
        assertEquals(42, settings.chimeVolume)
        assertFalse(settings.inCaseToneEnabled)
        assertEquals(65, settings.inCaseToneVolume)
    }

    @Test
    fun testChimeAndCaseToneSlidersRevertOnFailureClearErrorsOnConfirmAndIgnoreMidDebounceOverwrite() =
        runTest(testDispatcher) {
            val actions = FakeApodsActions(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    adaptiveStrength = 50,
                    ppeEnabled = true,
                    ppeCapLevel = 40
                ),
                initialConfirmedControls = mapOf(
                    ControlId.CHIME_VOLUME to byteArrayOf(70, 0, 0, 0),
                    ControlId.IN_CASE_TONE_VOLUME to byteArrayOf(55, 0, 0, 0)
                )
            )
            val vm = ApodsViewModel(actions)
            runCurrent()

            assertEquals(70, vm.uiState.value.stemAndSettings.chimeVolume)
            assertEquals(55, vm.uiState.value.stemAndSettings.inCaseToneVolume)

            // 1. Mid-debounce confirmedControls emission must NOT clobber active chime or case-tone slider drags.
            vm.onChimeVolumeChanged(25)
            vm.onInCaseToneVolumeChanged(15)
            assertEquals(25, vm.uiState.value.stemAndSettings.chimeVolume)
            assertEquals(15, vm.uiState.value.stemAndSettings.inCaseToneVolume)

            actions.updateConfirmedControls(
                mapOf(
                    ControlId.CHIME_VOLUME to byteArrayOf(72, 0, 0, 0),
                    ControlId.IN_CASE_TONE_VOLUME to byteArrayOf(58, 0, 0, 0)
                )
            )
            runCurrent()
            assertEquals(25, vm.uiState.value.stemAndSettings.chimeVolume)
            assertEquals(15, vm.uiState.value.stemAndSettings.inCaseToneVolume)

            // Simulate timeout on both sliders -> must revert to latest confirmed values (72 and 58).
            actions.controlResult = CommandResult.TimedOut
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertEquals(72, vm.uiState.value.stemAndSettings.chimeVolume)
            assertEquals(58, vm.uiState.value.stemAndSettings.inCaseToneVolume)
            assertNotNull(vm.uiState.value.errorBanner)

            // 2. Confirmed retries on adaptive, PPE cap, chime, and case-tone sliders clear errorBanner.
            actions.controlResult = CommandResult.Confirmed(byteArrayOf(0x01))
            vm.onChimeVolumeChanged(45)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertEquals(45, vm.uiState.value.stemAndSettings.chimeVolume)
            assertNull(vm.uiState.value.errorBanner)

            actions.controlResult = CommandResult.TimedOut
            vm.onInCaseToneVolumeChanged(90)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertEquals(58, vm.uiState.value.stemAndSettings.inCaseToneVolume)
            assertNotNull(vm.uiState.value.errorBanner)

            actions.controlResult = CommandResult.Confirmed(byteArrayOf(0x01))
            vm.onInCaseToneVolumeChanged(85)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertEquals(85, vm.uiState.value.stemAndSettings.inCaseToneVolume)
            assertNull(vm.uiState.value.errorBanner)

            // Adaptive strength & PPE cap clear a pre-existing errorBanner on Confirmed.
            actions.nextPpeCapResult = CommandResult.TimedOut
            vm.onPpeCapLevelChanged(80)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertNotNull(vm.uiState.value.errorBanner)

            actions.nextPpeCapResult = CommandResult.Confirmed(byteArrayOf(60))
            vm.onPpeCapLevelChanged(60)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertNull(vm.uiState.value.errorBanner)

            // Seed another errorBanner via PPE timeout, then clear it via confirmed Adaptive strength change.
            actions.nextPpeCapResult = CommandResult.TimedOut
            vm.onPpeCapLevelChanged(75)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertNotNull(vm.uiState.value.errorBanner)

            vm.onAdaptiveStrengthChanged(65)
            advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS)
            runCurrent()
            assertNull(vm.uiState.value.errorBanner)
        }

    @Test
    fun testSetPpeOffCancelsPendingCapDebounceSoHearingProtectionIsNotReEnabled() = runTest(testDispatcher) {
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(
                connectionPhase = ConnectionPhase.READY,
                ppeEnabled = true,
                ppeCapLevel = 50
            )
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        vm.onPpeCapLevelChanged(80)
        advanceTimeBy(100)
        vm.setPpe(enabled = false)
        runCurrent()

        advanceTimeBy(ApodsViewModel.SLIDER_DEBOUNCE_MS + 100)
        runCurrent()

        assertTrue("Pending cap debounce must be cancelled when PPE is toggled off", actions.ppeCapLevelCalls.isEmpty())
        assertEquals(listOf(false to 80), actions.ppeCalls)
        assertFalse(vm.uiState.value.snapshot.ppeEnabled)
    }

    @Test
    fun testResetAccommodationFlatMarksDraftDirtyAgainstHardwareEcho() = runTest(testDispatcher) {
        val initialAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 75f },
            mediaEnabled = true,
            phoneEnabled = false
        )
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(
                connectionPhase = ConnectionPhase.READY,
                headphoneAccommodation = initialAcc
            ),
            echoEqAndAccommodationToSnapshot = false
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        vm.resetAccommodationFlat()
        assertEquals(50f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)

        // Subsequent hardware emission must NOT overwrite the unsaved Reset Flat draft
        val incomingHwAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 82f },
            mediaEnabled = true,
            phoneEnabled = true
        )
        actions.updateSnapshot { it.copy(headphoneAccommodation = incomingHwAcc) }
        runCurrent()
        assertEquals(50f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)

        // After Save & Apply, dirty clears so subsequent fresh hardware updates sync normally
        vm.applyHeadphoneAccommodation()
        runCurrent()
        val newerHwAcc = HeadphoneAccommodation(
            eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 64f },
            mediaEnabled = false,
            phoneEnabled = false
        )
        actions.updateSnapshot { it.copy(headphoneAccommodation = newerHwAcc) }
        runCurrent()
        assertEquals(64f, vm.uiState.value.accommodationDraft.eq[0], 0.001f)
    }

    @Test
    fun testDisconnectSurfacesFailureAndOverlappingOpsTrackBusyState() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        val vm = ApodsViewModel(actions)
        runCurrent()

        val connectGate = CompletableDeferred<ProfileResult>()
        val disconnectGate = CompletableDeferred<ProfileResult>()
        actions.nextConnectDeferred = connectGate
        actions.nextDisconnectDeferred = disconnectGate

        vm.connect()
        vm.disconnect()
        runCurrent()
        assertTrue(vm.uiState.value.isConnectInProgress)

        connectGate.complete(ProfileResult.Connected(ProfileDriverTier.DIRECT_A2DP))
        runCurrent()
        assertTrue("Busy must remain true while disconnect is still in flight", vm.uiState.value.isConnectInProgress)

        disconnectGate.complete(ProfileResult.Failed("A2DP detach failed"))
        runCurrent()
        assertFalse(vm.uiState.value.isConnectInProgress)
        assertEquals("A2DP detach failed", vm.uiState.value.errorBanner)
    }

    @Test
    fun testSelectListeningModeExceptionClearsPendingAndOutOfRangeSlidersClamp() = runTest(testDispatcher) {
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(
                connectionPhase = ConnectionPhase.READY,
                adaptiveStrength = 140,
                ppeCapLevel = -15
            )
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        assertEquals(100, vm.uiState.value.adaptiveStrengthSlider)
        assertEquals(0, vm.uiState.value.ppeCapSlider)

        actions.nextListeningModeThrow = IllegalStateException("Socket closed")
        vm.selectListeningMode(ListeningMode.TRANSPARENCY)
        runCurrent()

        assertNull(vm.uiState.value.pendingListeningMode)
        assertEquals("Socket closed", vm.uiState.value.errorBanner)
    }
    @Test
    fun testPhoneEqAppliesWithoutAirPodsAndReportsAttachedSessions() = runTest(testDispatcher) {
        val actions = FakeApodsActions(
            initialSnapshot = ApodsSnapshot(connectionPhase = ConnectionPhase.DISCONNECTED)
        )
        val vm = ApodsViewModel(actions)
        runCurrent()

        vm.applyCustomEqPreset(CustomEqPreset.BASS_BOOST)
        runCurrent()

        val expected = CustomEq(
            enabled = true,
            low = CustomEqPreset.BASS_BOOST.low,
            mid = CustomEqPreset.BASS_BOOST.mid,
            high = CustomEqPreset.BASS_BOOST.high
        )
        assertEquals(listOf(expected), actions.phoneEqCalls)
        assertNull(vm.uiState.value.errorBanner)

        actions.setPhoneEqAttachedSessions(2)
        runCurrent()
        assertEquals(2, vm.uiState.value.phoneEqAttachedSessions)
        assertEquals(expected, vm.uiState.value.customEqDraft)
        assertEquals("On for 2 music apps", com.fenix.apods.ui.screens.phoneEqStatus(true, 2))
        assertEquals("On. Starts when a music app plays", com.fenix.apods.ui.screens.phoneEqStatus(true, 0))
    }

    @Test
    fun testStatusNotificationToggleIsStoredAndMovesToTheHiddenChannel() = runTest(testDispatcher) {
        val actions = FakeApodsActions()
        actions.showStatusNotification = false
        val vm = ApodsViewModel(actions)
        runCurrent()
        assertFalse(vm.uiState.value.stemAndSettings.showStatusNotification)

        vm.setShowStatusNotification(true)
        runCurrent()
        assertTrue(actions.showStatusNotification)
        assertTrue(vm.uiState.value.stemAndSettings.showStatusNotification)

        vm.setShowStatusNotification(false)
        runCurrent()
        assertFalse(actions.showStatusNotification)
        assertFalse(vm.uiState.value.stemAndSettings.showStatusNotification)

        val manager = com.fenix.apods.system.ApodsNotificationManager
        assertEquals("apods_engine_status", manager.statusChannelId(show = true))
        assertEquals("apods_engine_status_hidden", manager.statusChannelId(show = false))
    }
}
