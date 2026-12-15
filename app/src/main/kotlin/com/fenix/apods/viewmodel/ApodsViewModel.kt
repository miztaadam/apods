package com.fenix.apods.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.audio.PhoneEqualizer
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.AutoConnectTraceEntry
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.system.ApodsNotificationManager
import com.fenix.apods.system.ApodsPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

enum class StemPressSpeed(val label: String, val wireByte: Byte) {
    DEFAULT("Default", 0x00),
    SLOW("Slow", 0x01),
    SLOWEST("Slowest", 0x02);

    companion object {
        fun fromWireByte(value: Byte): StemPressSpeed? = entries.firstOrNull { it.wireByte == value }
    }
}

enum class StemHoldDuration(val label: String, val wireByte: Byte) {
    DEFAULT("Default", 0x00),
    SHORTER("Shorter", 0x01),
    SHORTEST("Shortest", 0x02);

    companion object {
        fun fromWireByte(value: Byte): StemHoldDuration? = entries.firstOrNull { it.wireByte == value }
    }
}

enum class MicModeOption(val label: String, val wireByte: Byte) {
    AUTO("Automatic", 0x00),
    ALWAYS_RIGHT("Always Right", 0x01),
    ALWAYS_LEFT("Always Left", 0x02);

    companion object {
        fun fromWireByte(value: Byte): MicModeOption? = entries.firstOrNull { it.wireByte == value }
    }
}

enum class CustomEqPreset(
    val label: String,
    val low: Int,
    val mid: Int,
    val high: Int
) {
    FLAT("Flat", 50, 50, 50),
    BASS_BOOST("Bass Boost", 78, 52, 45),
    VOCAL("Vocal", 42, 74, 58),
    TREBLE("Treble", 45, 54, 80)
}

@Immutable
data class BondedDeviceItem(
    val mac: String,
    val name: String
)

@Immutable
data class StemAndSettingsState(
    val listeningModeCycleMask: Int = MASK_ANC or MASK_TRANSPARENCY or MASK_ADAPTIVE,
    val pressSpeed: StemPressSpeed = StemPressSpeed.DEFAULT,
    val holdDuration: StemHoldDuration = StemHoldDuration.DEFAULT,
    val swipeVolumeEnabled: Boolean = true,
    val swipeVolumeSpeed: StemPressSpeed = StemPressSpeed.DEFAULT,
    val callMutePressTwice: Boolean = false,
    val callEndPressTwice: Boolean = true,
    val micMode: MicModeOption = MicModeOption.AUTO,
    val chimeVolume: Int = 80,
    val inCaseToneEnabled: Boolean = true,
    val inCaseToneVolume: Int = 80,
    val earDetectionPolicy: EarDetectionPolicy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL,
    val autoConnectEnabled: Boolean = false,
    val shizukuFallbackEnabled: Boolean = true,
    val qsTileOpensSheet: Boolean = false,
    val showStatusNotification: Boolean = true
) {
    fun selectedCycleModes(): Set<ListeningMode> = buildSet {
        if ((listeningModeCycleMask and MASK_OFF) != 0) add(ListeningMode.OFF)
        if ((listeningModeCycleMask and MASK_ANC) != 0) add(ListeningMode.ANC)
        if ((listeningModeCycleMask and MASK_TRANSPARENCY) != 0) add(ListeningMode.TRANSPARENCY)
        if ((listeningModeCycleMask and MASK_ADAPTIVE) != 0) add(ListeningMode.ADAPTIVE)
    }

    companion object {
        const val MASK_OFF = 0x01
        const val MASK_ANC = 0x02
        const val MASK_TRANSPARENCY = 0x04
        const val MASK_ADAPTIVE = 0x08

        fun maskForModes(modes: Set<ListeningMode>): Int {
            var mask = 0
            for (mode in modes) {
                mask = mask or when (mode) {
                    ListeningMode.OFF -> MASK_OFF
                    ListeningMode.ANC -> MASK_ANC
                    ListeningMode.TRANSPARENCY -> MASK_TRANSPARENCY
                    ListeningMode.ADAPTIVE -> MASK_ADAPTIVE
                }
            }
            return mask
        }
    }
}

data class ApodsUiState(
    val snapshot: ApodsSnapshot = ApodsSnapshot(),
    val pendingListeningMode: ListeningMode? = null,
    val adaptiveStrengthSlider: Int = 50,
    val ppeCapSlider: Int = 0,
    val customEqDraft: CustomEq = CustomEq(enabled = false, low = 50, mid = 50, high = 50),
    /** Music sessions the phone-side EQ is currently applied to. */
    val phoneEqAttachedSessions: Int = 0,
    val accommodationDraft: HeadphoneAccommodation = HeadphoneAccommodation(
        eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 50f },
        mediaEnabled = false,
        phoneEnabled = false
    ),
    val stemAndSettings: StemAndSettingsState = StemAndSettingsState(),
    val bondedDevices: List<BondedDeviceItem> = emptyList(),
    val errorBanner: String? = null,
    val statusNotice: String? = null,
    val isConnectInProgress: Boolean = false
)

private val EMPTY_AUTO_CONNECT_TRACE: StateFlow<List<AutoConnectTraceEntry>> =
    MutableStateFlow<List<AutoConnectTraceEntry>>(emptyList()).asStateFlow()

/**
 * Abstract action facade enabling pure JVM testing of [ApodsViewModel] without Android Context.
 */
interface ApodsActions {
    val snapshot: StateFlow<ApodsSnapshot>
    val diagnostics: StateFlow<List<PacketLogEntry>>

    /** Lid-open and auto-connect decisions; empty for test and preview fakes. */
    val autoConnectTrace: StateFlow<List<AutoConnectTraceEntry>>
        get() = EMPTY_AUTO_CONNECT_TRACE
    val events: SharedFlow<AacpEvent>
    val confirmedControls: StateFlow<Map<ControlId, ByteArray>>
    val phoneEq: StateFlow<PhoneEqualizer.State>
    var earDetectionPolicy: EarDetectionPolicy
    var autoConnectEnabled: Boolean
    var shizukuFallbackEnabled: Boolean
    var qsTileOpensSheet: Boolean
        get() = false
        set(_) {}
    var showStatusNotification: Boolean
        get() = true
        set(_) {}

    suspend fun connect(): ProfileResult
    suspend fun disconnect(): ProfileResult
    suspend fun setListeningMode(mode: ListeningMode): CommandResult
    suspend fun setAdaptiveStrength(strength: Int): CommandResult
    suspend fun setConversationAwareness(enabled: Boolean): CommandResult
    suspend fun setPersonalizedVolume(enabled: Boolean): CommandResult
    suspend fun setOneBudAnc(enabled: Boolean): CommandResult
    suspend fun setAllowOffMode(enabled: Boolean): CommandResult
    suspend fun setSleepDetection(enabled: Boolean): CommandResult
    suspend fun setPpe(enabled: Boolean, capLevel: Int): CommandResult
    suspend fun setPpeCapLevel(capLevel: Int): CommandResult
    suspend fun setDynamicEndOfCharge(enabled: Boolean): CommandResult
    fun setPhoneEq(eq: CustomEq)
    suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean
    suspend fun renameAirPods(name: String): Boolean
    suspend fun setControl(id: ControlId, value: ByteArray): CommandResult
    fun listBondedAirPodsDevices(): List<BondedDeviceItem> = emptyList()
    fun selectTargetDevice(mac: String, name: String)
    fun dismissErrorBanner()
}

class EngineApodsActions(
    private val engine: ApodsEngine,
    private val preferences: ApodsPreferences,
    private val appContext: Context
) : ApodsActions {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val diagnostics: StateFlow<List<PacketLogEntry>> = engine.diagnostics
    override val autoConnectTrace: StateFlow<List<AutoConnectTraceEntry>> = engine.autoConnectTrace
    override val events: SharedFlow<AacpEvent> = engine.events
    override val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = engine.confirmedControls
    override val phoneEq: StateFlow<PhoneEqualizer.State> = engine.phoneEqualizer.state

    override var earDetectionPolicy: EarDetectionPolicy
        get() = engine.earDetectionPolicy
        set(value) {
            engine.earDetectionPolicy = value
        }

    override var autoConnectEnabled: Boolean
        get() = engine.autoConnectEnabled
        set(value) {
            engine.autoConnectEnabled = value
        }

    override var shizukuFallbackEnabled: Boolean
        get() = engine.shizukuFallbackEnabled
        set(value) {
            engine.shizukuFallbackEnabled = value
        }

    override var qsTileOpensSheet: Boolean
        get() = preferences.isQsTileOpensSheet()
        set(value) {
            preferences.setQsTileOpensSheet(value)
        }

    override var showStatusNotification: Boolean
        get() = preferences.isShowStatusNotification()
        set(value) {
            preferences.setShowStatusNotification(value)
            ApodsNotificationManager.refresh(appContext, engine.snapshot.value)
        }

    override suspend fun connect(): ProfileResult = engine.connect()
    override suspend fun disconnect(): ProfileResult = engine.disconnect()
    override suspend fun setListeningMode(mode: ListeningMode): CommandResult = engine.setListeningMode(mode)
    override suspend fun setAdaptiveStrength(strength: Int): CommandResult = engine.setAdaptiveStrength(strength)
    override suspend fun setConversationAwareness(enabled: Boolean): CommandResult = engine.setConversationAwareness(enabled)
    override suspend fun setPersonalizedVolume(enabled: Boolean): CommandResult = engine.setPersonalizedVolume(enabled)
    override suspend fun setOneBudAnc(enabled: Boolean): CommandResult = engine.setOneBudAnc(enabled)
    override suspend fun setAllowOffMode(enabled: Boolean): CommandResult = engine.setAllowOffMode(enabled)
    override suspend fun setSleepDetection(enabled: Boolean): CommandResult = engine.setSleepDetection(enabled)
    override suspend fun setPpe(enabled: Boolean, capLevel: Int): CommandResult = engine.setPpe(enabled, capLevel)
    override suspend fun setPpeCapLevel(capLevel: Int): CommandResult = engine.setPpeCapLevel(capLevel)
    override suspend fun setDynamicEndOfCharge(enabled: Boolean): CommandResult = engine.setDynamicEndOfCharge(enabled)
    override fun setPhoneEq(eq: CustomEq) = engine.phoneEqualizer.update(eq)
    override suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean =
        engine.setHeadphoneAccommodation(accommodation)
    override suspend fun renameAirPods(name: String): Boolean = engine.renameAirPods(name)
    override suspend fun setControl(id: ControlId, value: ByteArray): CommandResult = engine.setControl(id, value)

    @SuppressLint("MissingPermission")
    override fun listBondedAirPodsDevices(): List<BondedDeviceItem> =
        engine.listBondedAirPodsDevices().mapNotNull { device: BluetoothDevice ->
            val mac = device.address ?: return@mapNotNull null
            val name = runCatching { device.name }.getOrNull().orEmpty().ifBlank { "AirPods Pro 3" }
            BondedDeviceItem(mac = mac, name = name)
        }

    override fun selectTargetDevice(mac: String, name: String) {
        engine.selectTargetDevice(mac, name)
    }

    override fun dismissErrorBanner() {
        engine.dismissErrorBanner()
    }
}

class ApodsViewModel(
    private val actions: ApodsActions
) : ViewModel() {

    val diagnostics: StateFlow<List<PacketLogEntry>> = actions.diagnostics
    val autoConnectTrace: StateFlow<List<AutoConnectTraceEntry>> = actions.autoConnectTrace

    private var lastObservedHardwareAccommodation: HeadphoneAccommodation? =
        actions.snapshot.value.headphoneAccommodation
    private var accommodationDirty: Boolean = false
    private val initialStemAndSettings = applyConfirmedControlsMap(
        StemAndSettingsState(
            earDetectionPolicy = actions.earDetectionPolicy,
            autoConnectEnabled = actions.autoConnectEnabled,
            shizukuFallbackEnabled = actions.shizukuFallbackEnabled,
            qsTileOpensSheet = actions.qsTileOpensSheet,
            showStatusNotification = actions.showStatusNotification
        ),
        actions.confirmedControls.value
    )
    private var lastConfirmedChimeVolume: Int = initialStemAndSettings.chimeVolume
    private var lastConfirmedInCaseToneVolume: Int = initialStemAndSettings.inCaseToneVolume

    private val _uiState = MutableStateFlow(
        ApodsUiState(
            snapshot = actions.snapshot.value,
            adaptiveStrengthSlider = actions.snapshot.value.adaptiveStrength.coerceIn(0, 100),
            ppeCapSlider = actions.snapshot.value.ppeCapLevel.coerceIn(0, 100),
            customEqDraft = actions.phoneEq.value.settings,
            phoneEqAttachedSessions = actions.phoneEq.value.attachedSessions,
            accommodationDraft = actions.snapshot.value.headphoneAccommodation
                ?: HeadphoneAccommodation(
                    eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 50f },
                    mediaEnabled = false,
                    phoneEnabled = false
                ),
            stemAndSettings = initialStemAndSettings,
            bondedDevices = actions.listBondedAirPodsDevices()
        )
    )
    val uiState: StateFlow<ApodsUiState> = _uiState.asStateFlow()

    private val listeningModeSeq = AtomicLong(0L)
    private var activeConnectOps: Int = 0
    private var localPendingListeningMode: ListeningMode? = null
    private var localErrorBanner: String? = null
    private var adaptiveDebounceJob: Job? = null
    private var ppeCapDebounceJob: Job? = null
    private var chimeVolumeDebounceJob: Job? = null
    private var inCaseToneVolumeDebounceJob: Job? = null

    init {
        observeSnapshot()
        observePhoneEq()
        observeConfirmedControls()
        observeEvents()
    }

    private fun observeSnapshot() {
        viewModelScope.launch {
            actions.snapshot.collect { snap ->
                val incomingAcc = snap.headphoneAccommodation
                val hwAccChanged = incomingAcc != null && incomingAcc != lastObservedHardwareAccommodation
                if (hwAccChanged) {
                    lastObservedHardwareAccommodation = incomingAcc
                }

                _uiState.update { current ->
                    val resolvedPending = localPendingListeningMode ?: snap.pendingListeningMode
                    val resolvedAdaptive = if (adaptiveDebounceJob?.isActive == true) {
                        current.adaptiveStrengthSlider
                    } else {
                        snap.adaptiveStrength.coerceIn(0, 100)
                    }
                    val resolvedPpeCap = if (ppeCapDebounceJob?.isActive == true) {
                        current.ppeCapSlider
                    } else {
                        snap.ppeCapLevel.coerceIn(0, 100)
                    }

                    val resolvedAccommodation = if (hwAccChanged && !accommodationDirty) {
                        incomingAcc
                    } else {
                        current.accommodationDraft
                    }

                    current.copy(
                        snapshot = snap,
                        pendingListeningMode = resolvedPending,
                        adaptiveStrengthSlider = resolvedAdaptive,
                        ppeCapSlider = resolvedPpeCap,
                        accommodationDraft = resolvedAccommodation,
                        errorBanner = localErrorBanner ?: snap.lastErrorBanner
                    )
                }
            }
        }
    }

    private fun observePhoneEq() {
        viewModelScope.launch {
            actions.phoneEq.collect { eq ->
                _uiState.update {
                    it.copy(customEqDraft = eq.settings, phoneEqAttachedSessions = eq.attachedSessions)
                }
            }
        }
    }

    private fun observeConfirmedControls() {
        viewModelScope.launch {
            actions.confirmedControls.collect { controls ->
                if (controls.isEmpty()) return@collect
                controls[ControlId.CHIME_VOLUME]?.takeIf { it.isNotEmpty() }?.let { raw ->
                    lastConfirmedChimeVolume = decodeLeInt(raw).coerceIn(0, 100)
                }
                controls[ControlId.IN_CASE_TONE_VOLUME]?.takeIf { it.isNotEmpty() }?.let { raw ->
                    lastConfirmedInCaseToneVolume = decodeLeInt(raw).coerceIn(0, 100)
                }
                val chimeDebounceActive = chimeVolumeDebounceJob?.isActive == true
                val caseToneDebounceActive = inCaseToneVolumeDebounceJob?.isActive == true
                val filteredControls = if (!chimeDebounceActive && !caseToneDebounceActive) {
                    controls
                } else {
                    controls.filterKeys { key ->
                        !(chimeDebounceActive && key == ControlId.CHIME_VOLUME) &&
                            !(caseToneDebounceActive && key == ControlId.IN_CASE_TONE_VOLUME)
                    }
                }
                if (filteredControls.isEmpty()) return@collect
                _uiState.update { state ->
                    val hydrated = applyConfirmedControlsMap(state.stemAndSettings, filteredControls)
                    if (hydrated === state.stemAndSettings) state else state.copy(stemAndSettings = hydrated)
                }
            }
        }
    }

    private fun observeEvents() {
        viewModelScope.launch {
            actions.events.collect { event ->
                if (event is AacpEvent.ControlCommandReceived) {
                    applyHardwareControlEcho(event.command.id, event.command.value)
                }
            }
        }
    }

    fun refreshBondedDevices() {
        val bonded = actions.listBondedAirPodsDevices()
        _uiState.update { it.copy(bondedDevices = bonded) }
    }

    fun selectTargetDevice(device: BondedDeviceItem) {
        actions.selectTargetDevice(device.mac, device.name)
    }

    fun connect() {
        viewModelScope.launch {
            activeConnectOps++
            clearLocalError()
            _uiState.update { it.copy(isConnectInProgress = true, errorBanner = null) }
            try {
                val result = actions.connect()
                val error = formatProfileError(result)
                if (error != null) {
                    localErrorBanner = error
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                localErrorBanner = t.message?.takeIf { it.isNotBlank() } ?: "Failed to connect AirPods"
            } finally {
                activeConnectOps = (activeConnectOps - 1).coerceAtLeast(0)
                _uiState.update { state ->
                    state.copy(
                        isConnectInProgress = activeConnectOps > 0,
                        errorBanner = localErrorBanner ?: state.snapshot.lastErrorBanner
                    )
                }
            }
        }
    }

    fun disconnect() {
        viewModelScope.launch {
            activeConnectOps++
            clearLocalError()
            _uiState.update { it.copy(isConnectInProgress = true, errorBanner = null) }
            try {
                val result = actions.disconnect()
                val error = formatProfileError(result)
                if (error != null) {
                    localErrorBanner = error
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                localErrorBanner = t.message?.takeIf { it.isNotBlank() } ?: "Failed to disconnect AirPods"
            } finally {
                activeConnectOps = (activeConnectOps - 1).coerceAtLeast(0)
                _uiState.update { state ->
                    state.copy(
                        isConnectInProgress = activeConnectOps > 0,
                        errorBanner = localErrorBanner ?: state.snapshot.lastErrorBanner
                    )
                }
            }
        }
    }

    fun selectListeningMode(mode: ListeningMode) {
        val seq = listeningModeSeq.incrementAndGet()
        localPendingListeningMode = mode
        localErrorBanner = null
        _uiState.update { it.copy(pendingListeningMode = mode, errorBanner = null) }

        viewModelScope.launch {
            val outcome = try {
                actions.setListeningMode(mode)
            } catch (ce: CancellationException) {
                if (listeningModeSeq.get() == seq) {
                    localPendingListeningMode = null
                }
                throw ce
            } catch (t: Throwable) {
                CommandResult.TransportError(t.message?.takeIf { it.isNotBlank() } ?: "Listening mode failed")
            }
            if (listeningModeSeq.get() == seq) {
                localPendingListeningMode = null
                localErrorBanner = when (outcome) {
                    is CommandResult.Confirmed -> null
                    CommandResult.TimedOut -> "Listening mode timed out waiting for AirPods confirmation"
                    is CommandResult.TransportError -> outcome.reason
                }
                _uiState.update { state ->
                    state.copy(
                        pendingListeningMode = state.snapshot.pendingListeningMode,
                        errorBanner = localErrorBanner ?: state.snapshot.lastErrorBanner
                    )
                }
            }
        }
    }

    fun onAdaptiveStrengthChanged(strength: Int) {
        val clamped = strength.coerceIn(0, 100)
        _uiState.update { it.copy(adaptiveStrengthSlider = clamped) }
        adaptiveDebounceJob?.cancel()
        adaptiveDebounceJob = viewModelScope.launch {
            delay(SLIDER_DEBOUNCE_MS)
            val result = actions.setAdaptiveStrength(clamped)
            if (result is CommandResult.Confirmed) {
                clearLocalError()
            } else {
                localErrorBanner = formatCommandFailure("Adaptive strength", result)
                _uiState.update { state ->
                    state.copy(
                        adaptiveStrengthSlider = state.snapshot.adaptiveStrength,
                        errorBanner = localErrorBanner ?: state.snapshot.lastErrorBanner
                    )
                }
            }
        }
    }

    fun setConversationAwareness(enabled: Boolean) = launchVerifiedToggle("Conversational Awareness") {
        actions.setConversationAwareness(enabled)
    }

    fun setPersonalizedVolume(enabled: Boolean) = launchVerifiedToggle("Personalized Volume") {
        actions.setPersonalizedVolume(enabled)
    }

    fun setOneBudAnc(enabled: Boolean) = launchVerifiedToggle("One-Bud ANC") {
        actions.setOneBudAnc(enabled)
    }

    fun setAllowOffMode(enabled: Boolean) = launchVerifiedToggle("Allow Off mode") {
        actions.setAllowOffMode(enabled)
    }

    fun setSleepDetection(enabled: Boolean) = launchVerifiedToggle("Sleep Detection") {
        actions.setSleepDetection(enabled)
    }

    fun setPpe(enabled: Boolean, capLevel: Int = uiState.value.ppeCapSlider) {
        ppeCapDebounceJob?.cancel()
        launchVerifiedToggle("Hearing Protection") {
            actions.setPpe(enabled, capLevel.coerceIn(0, 100))
        }
    }

    fun onPpeCapLevelChanged(capLevel: Int) {
        val clamped = capLevel.coerceIn(0, 100)
        _uiState.update { it.copy(ppeCapSlider = clamped) }
        ppeCapDebounceJob?.cancel()
        ppeCapDebounceJob = viewModelScope.launch {
            delay(SLIDER_DEBOUNCE_MS)
            val result = if (actions.snapshot.value.ppeEnabled) {
                actions.setPpeCapLevel(clamped)
            } else {
                actions.setPpe(true, clamped)
            }
            if (result is CommandResult.Confirmed) {
                clearLocalError()
            } else {
                localErrorBanner = formatCommandFailure("Hearing Protection limit", result)
                _uiState.update { state ->
                    state.copy(
                        ppeCapSlider = state.snapshot.ppeCapLevel,
                        errorBanner = localErrorBanner ?: state.snapshot.lastErrorBanner
                    )
                }
            }
        }
    }

    fun setDynamicEndOfCharge(enabled: Boolean) = launchVerifiedToggle("Optimized Battery Charging") {
        actions.setDynamicEndOfCharge(enabled)
    }

    fun setCustomEqEnabled(enabled: Boolean) {
        val next = _uiState.value.customEqDraft.copy(enabled = enabled)
        applyPhoneEq(next)
    }

    fun applyCustomEqPreset(preset: CustomEqPreset) {
        val next = _uiState.value.customEqDraft.copy(
            enabled = true,
            low = preset.low,
            mid = preset.mid,
            high = preset.high
        )
        applyPhoneEq(next)
    }

    fun onCustomEqBandsChanged(low: Int, mid: Int, high: Int) {
        val next = _uiState.value.customEqDraft.copy(
            low = low.coerceIn(0, 100),
            mid = mid.coerceIn(0, 100),
            high = high.coerceIn(0, 100)
        )
        applyPhoneEq(next)
    }

    /** The EQ runs on the phone, so it applies at once and needs no AirPods connection. */
    private fun applyPhoneEq(next: CustomEq) {
        _uiState.update { it.copy(customEqDraft = next) }
        actions.setPhoneEq(next)
    }

    fun updateAccommodationToggles(mediaEnabled: Boolean, phoneEnabled: Boolean) {
        accommodationDirty = true
        _uiState.update { state ->
            state.copy(
                accommodationDraft = state.accommodationDraft.copy(
                    mediaEnabled = mediaEnabled,
                    phoneEnabled = phoneEnabled
                )
            )
        }
    }

    fun updateAccommodationBand(index: Int, value: Float) {
        if (index !in 0 until HeadphoneAccommodation.BAND_COUNT) return
        accommodationDirty = true
        val clamped = value.coerceIn(0f, 100f)
        _uiState.update { state ->
            val copy = state.accommodationDraft.eq.copyOf()
            copy[index] = clamped
            state.copy(
                accommodationDraft = state.accommodationDraft.copy(eq = copy)
            )
        }
    }

    fun resetAccommodationFlat() {
        accommodationDirty = true
        _uiState.update { state ->
            state.copy(
                accommodationDraft = state.accommodationDraft.copy(
                    eq = FloatArray(HeadphoneAccommodation.BAND_COUNT) { 50f }
                )
            )
        }
    }

    fun applyHeadphoneAccommodation() {
        val draft = _uiState.value.accommodationDraft
        val clamped = FloatArray(HeadphoneAccommodation.BAND_COUNT) { i ->
            draft.eq[i].coerceIn(0f, 100f)
        }
        val payload = HeadphoneAccommodation(
            eq = clamped,
            mediaEnabled = draft.mediaEnabled,
            phoneEnabled = draft.phoneEnabled
        )
        viewModelScope.launch {
            val sent = actions.setHeadphoneAccommodation(payload)
            if (!sent) {
                setLocalError("Connect AirPods before applying Headphone Accommodation")
            } else {
                accommodationDirty = false
                clearLocalError()
                _uiState.update { it.copy(statusNotice = "Headphone Accommodation sent to AirPods") }
            }
        }
    }

    fun setListeningModeCycle(modes: Set<ListeningMode>) {
        if (modes.size < 2) {
            setLocalError("Select at least 2 listening modes for stem press-and-hold cycle")
            return
        }
        val mask = StemAndSettingsState.maskForModes(modes)
        clearLocalError()
        viewModelScope.launch {
            val result = actions.setControl(
                ControlId.LISTENING_MODE_CONFIGS,
                byteArrayOf(mask.toByte())
            )
            if (result is CommandResult.Confirmed) {
                _uiState.update { state ->
                    state.copy(
                        stemAndSettings = state.stemAndSettings.copy(listeningModeCycleMask = mask)
                    )
                }
            } else {
                setLocalError(formatCommandFailure("Listening mode cycle", result))
            }
        }
    }

    fun setPressSpeed(speed: StemPressSpeed) {
        launchStemControl("Press speed", ControlId.DOUBLE_CLICK_INTERVAL, byteArrayOf(speed.wireByte)) {
            it.copy(pressSpeed = speed)
        }
    }

    fun setHoldDuration(duration: StemHoldDuration) {
        launchStemControl("Hold duration", ControlId.CLICK_HOLD_INTERVAL, byteArrayOf(duration.wireByte)) {
            it.copy(holdDuration = duration)
        }
    }

    fun setSwipeVolumeEnabled(enabled: Boolean) {
        val wire = byteArrayOf(if (enabled) 0x01 else 0x02)
        launchStemControl("Swipe volume", ControlId.VOLUME_SWIPE_MODE, wire) {
            it.copy(swipeVolumeEnabled = enabled)
        }
    }

    fun setSwipeVolumeSpeed(speed: StemPressSpeed) {
        launchStemControl("Swipe speed", ControlId.VOLUME_SWIPE_INTERVAL, byteArrayOf(speed.wireByte)) {
            it.copy(swipeVolumeSpeed = speed)
        }
    }

    fun setCallControls(mutePressTwice: Boolean, endPressTwice: Boolean) {
        val muteByte: Byte = if (mutePressTwice) 0x03 else 0x02
        val endByte: Byte = if (endPressTwice) 0x03 else 0x02
        launchStemControl(
            "Call controls",
            ControlId.CALL_MANAGEMENT_CONFIG,
            byteArrayOf(muteByte, endByte)
        ) {
            it.copy(callMutePressTwice = mutePressTwice, callEndPressTwice = endPressTwice)
        }
    }

    fun setMicMode(mode: MicModeOption) {
        launchStemControl("Microphone mode", ControlId.MIC_MODE, byteArrayOf(mode.wireByte)) {
            it.copy(micMode = mode)
        }
    }

    fun onChimeVolumeChanged(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(chimeVolume = clamped))
        }
        chimeVolumeDebounceJob?.cancel()
        chimeVolumeDebounceJob = viewModelScope.launch {
            delay(SLIDER_DEBOUNCE_MS)
            val result = actions.setControl(ControlId.CHIME_VOLUME, intToLe4(clamped))
            if (result is CommandResult.Confirmed) {
                lastConfirmedChimeVolume = clamped
                clearLocalError()
            } else {
                setLocalError(formatCommandFailure("Chime volume", result))
                _uiState.update { state ->
                    state.copy(
                        stemAndSettings = state.stemAndSettings.copy(chimeVolume = lastConfirmedChimeVolume)
                    )
                }
            }
        }
    }

    fun setInCaseToneEnabled(enabled: Boolean) {
        val wire = byteArrayOf(if (enabled) 0x01 else 0x02)
        launchStemControl("Charging case sounds", ControlId.IN_CASE_TONE_CONFIG, wire) {
            it.copy(inCaseToneEnabled = enabled)
        }
    }

    fun onInCaseToneVolumeChanged(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(inCaseToneVolume = clamped))
        }
        inCaseToneVolumeDebounceJob?.cancel()
        inCaseToneVolumeDebounceJob = viewModelScope.launch {
            delay(SLIDER_DEBOUNCE_MS)
            val result = actions.setControl(ControlId.IN_CASE_TONE_VOLUME, intToLe4(clamped))
            if (result is CommandResult.Confirmed) {
                lastConfirmedInCaseToneVolume = clamped
                clearLocalError()
            } else {
                setLocalError(formatCommandFailure("Case tone volume", result))
                _uiState.update { state ->
                    state.copy(
                        stemAndSettings = state.stemAndSettings.copy(
                            inCaseToneVolume = lastConfirmedInCaseToneVolume
                        )
                    )
                }
            }
        }
    }

    fun setEarDetectionPolicy(policy: EarDetectionPolicy) {
        actions.earDetectionPolicy = policy
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(earDetectionPolicy = policy))
        }
    }

    fun setAutoConnectEnabled(enabled: Boolean) {
        actions.autoConnectEnabled = enabled
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(autoConnectEnabled = enabled))
        }
    }

    fun setShizukuFallbackEnabled(enabled: Boolean) {
        actions.shizukuFallbackEnabled = enabled
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(shizukuFallbackEnabled = enabled))
        }
    }

    fun setQsTileOpensSheet(opensSheet: Boolean) {
        actions.qsTileOpensSheet = opensSheet
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(qsTileOpensSheet = opensSheet))
        }
    }

    fun setShowStatusNotification(show: Boolean) {
        actions.showStatusNotification = show
        _uiState.update { state ->
            state.copy(stemAndSettings = state.stemAndSettings.copy(showStatusNotification = show))
        }
    }

    fun renameAirPods(newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            setLocalError("Device name cannot be empty")
            return
        }
        viewModelScope.launch {
            val sent = actions.renameAirPods(trimmed)
            if (sent) {
                clearLocalError()
                _uiState.update {
                    it.copy(statusNotice = "Rename sent. Toggle Bluetooth if Android keeps cached name.")
                }
            } else {
                setLocalError("Connect AirPods before renaming")
            }
        }
    }

    fun dismissErrorBanner() {
        localErrorBanner = null
        actions.dismissErrorBanner()
        _uiState.update { it.copy(errorBanner = null) }
    }

    fun dismissStatusNotice() {
        _uiState.update { it.copy(statusNotice = null) }
    }

    private fun launchVerifiedToggle(label: String, call: suspend () -> CommandResult) {
        viewModelScope.launch {
            clearLocalError()
            val result = call()
            if (result !is CommandResult.Confirmed) {
                setLocalError(formatCommandFailure(label, result))
            }
        }
    }

    private fun launchStemControl(
        label: String,
        id: ControlId,
        wireValue: ByteArray,
        onConfirmed: (StemAndSettingsState) -> StemAndSettingsState
    ) {
        viewModelScope.launch {
            clearLocalError()
            val result = actions.setControl(id, wireValue)
            if (result is CommandResult.Confirmed) {
                _uiState.update { state ->
                    state.copy(stemAndSettings = onConfirmed(state.stemAndSettings))
                }
            } else {
                setLocalError(formatCommandFailure(label, result))
            }
        }
    }

    private fun applyHardwareControlEcho(id: ControlId, value: ByteArray) {
        if (value.isNotEmpty()) {
            when (id) {
                ControlId.CHIME_VOLUME -> {
                    lastConfirmedChimeVolume = decodeLeInt(value).coerceIn(0, 100)
                    if (chimeVolumeDebounceJob?.isActive == true) return
                }
                ControlId.IN_CASE_TONE_VOLUME -> {
                    lastConfirmedInCaseToneVolume = decodeLeInt(value).coerceIn(0, 100)
                    if (inCaseToneVolumeDebounceJob?.isActive == true) return
                }
                else -> Unit
            }
        }
        _uiState.update { state ->
            val current = state.stemAndSettings
            val next = reduceStemControl(current, id, value)
            if (next === current) state else state.copy(stemAndSettings = next)
        }
    }

    private fun applyConfirmedControlsMap(
        base: StemAndSettingsState,
        controls: Map<ControlId, ByteArray>
    ): StemAndSettingsState {
        var acc = base
        for ((id, value) in controls) {
            acc = reduceStemControl(acc, id, value)
        }
        return acc
    }

    private fun reduceStemControl(
        current: StemAndSettingsState,
        id: ControlId,
        value: ByteArray
    ): StemAndSettingsState {
        if (value.isEmpty()) return current
        val first = value[0]
        return when (id) {
            ControlId.LISTENING_MODE_CONFIGS -> {
                val mask = first.toInt() and 0x0F
                if (Integer.bitCount(mask) >= 2) {
                    current.copy(listeningModeCycleMask = mask)
                } else {
                    current
                }
            }
            ControlId.DOUBLE_CLICK_INTERVAL -> {
                StemPressSpeed.fromWireByte(first)?.let { current.copy(pressSpeed = it) } ?: current
            }
            ControlId.CLICK_HOLD_INTERVAL -> {
                StemHoldDuration.fromWireByte(first)?.let { current.copy(holdDuration = it) } ?: current
            }
            ControlId.VOLUME_SWIPE_MODE -> {
                current.copy(swipeVolumeEnabled = first == 0x01.toByte())
            }
            ControlId.VOLUME_SWIPE_INTERVAL -> {
                StemPressSpeed.fromWireByte(first)?.let { current.copy(swipeVolumeSpeed = it) } ?: current
            }
            ControlId.CALL_MANAGEMENT_CONFIG -> {
                val muteTwice = first == 0x03.toByte()
                val endTwice = value.getOrElse(1) { 0x03 } == 0x03.toByte()
                current.copy(callMutePressTwice = muteTwice, callEndPressTwice = endTwice)
            }
            ControlId.MIC_MODE -> {
                MicModeOption.fromWireByte(first)?.let { current.copy(micMode = it) } ?: current
            }
            ControlId.CHIME_VOLUME -> {
                current.copy(chimeVolume = decodeLeInt(value).coerceIn(0, 100))
            }
            ControlId.IN_CASE_TONE_CONFIG -> {
                current.copy(inCaseToneEnabled = first == 0x01.toByte())
            }
            ControlId.IN_CASE_TONE_VOLUME -> {
                current.copy(inCaseToneVolume = decodeLeInt(value).coerceIn(0, 100))
            }
            else -> current
        }
    }

    private fun setLocalError(message: String) {
        localErrorBanner = message
        _uiState.update { it.copy(errorBanner = message) }
    }

    private fun clearLocalError() {
        localErrorBanner = null
        actions.dismissErrorBanner()
        _uiState.update { it.copy(errorBanner = null) }
    }

    private fun formatProfileError(result: ProfileResult): String? = when (result) {
        is ProfileResult.Connected -> null
        is ProfileResult.Disconnected -> null
        ProfileResult.NeedsUserPrompt ->
            "Enable Companion Device pairing or Shizuku for auto-connect"
        is ProfileResult.Failed -> result.reason
    }

    private fun formatCommandFailure(label: String, result: CommandResult): String = when (result) {
        CommandResult.TimedOut -> "$label timed out waiting for AirPods confirmation"
        is CommandResult.TransportError -> "$label failed: ${result.reason}"
        is CommandResult.Confirmed -> ""
    }

    private fun intToLe4(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 24) and 0xFF).toByte()
    )

    private fun decodeLeInt(value: ByteArray): Int {
        var acc = 0
        for (i in 0 until minOf(value.size, 4)) {
            acc = acc or ((value[i].toInt() and 0xFF) shl (i * 8))
        }
        return acc
    }

    companion object {
        const val SLIDER_DEBOUNCE_MS = 250L

        fun factory(application: Application): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    val engine = ApodsEngine.getInstance(application)
                    val prefs = ApodsPreferences(application)
                    return ApodsViewModel(EngineApodsActions(engine, prefs, application)) as T
                }
            }
    }
}
