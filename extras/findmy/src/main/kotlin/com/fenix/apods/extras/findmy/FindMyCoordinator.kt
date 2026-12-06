package com.fenix.apods.extras.findmy

import android.content.Context
import androidx.compose.runtime.Immutable
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

interface FindMyEngineBridge {
    val snapshot: StateFlow<ApodsSnapshot>
    fun setBleScanHighPriority(highPriority: Boolean)
}

class AndroidFindMyEngineBridge(
    private val engine: ApodsEngine
) : FindMyEngineBridge {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot

    override fun setBleScanHighPriority(highPriority: Boolean) {
        engine.setBleScanHighPriority(highPriority)
    }
}

@Immutable
data class FindMyUiState(
    val targetName: String = "AirPods Pro 3",
    val targetMac: String? = null,
    val connectionPhase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val isAudioConnected: Boolean = false,
    val leftPlacement: EarPlacement = EarPlacement.IN_CASE,
    val rightPlacement: EarPlacement = EarPlacement.IN_CASE,
    val rawRssiDbm: Int? = null,
    val proximity: ProximityEstimate = RssiProximityEstimator.UNKNOWN_ESTIMATE,
    val bleRadarHighPriority: Boolean = false,
    val dropLocation: DropLocation? = null,
    val hasLocationPermission: Boolean = false,
    val isPinging: Boolean = false,
    val activePingTarget: PingTarget? = null,
    val blockedInEarPrompt: PingTarget? = null,
    val pendingRequestedPingTarget: PingTarget? = null,
    val statusMessage: String? = null
)

/**
 * Coordinates Find My BLE RSSI radar priority, EMA proximity estimation, strict disconnect
 * GPS drop-pin recording, and eardrum-safe per-bud stereo chime pinging.
 */
class FindMyCoordinator(
    private val engineBridge: FindMyEngineBridge,
    private val locationStore: LastLocationStore,
    private val pingPlayer: BudPingPlayer,
    private val proximityEstimator: RssiProximityEstimator,
    private val scope: CoroutineScope
) {
    private var radarActive: Boolean = false
    private var lastFedBleRssi: Int? = null
    private var lastFedBleTimestampMs: Long? = null

    private val _uiState = MutableStateFlow(buildInitialState())
    val uiState: StateFlow<FindMyUiState> = _uiState.asStateFlow()

    init {
        observeEngineSnapshot()
        observePingPlayer()
        observeLocationStore()
    }

    fun setRadarActive(active: Boolean) {
        if (radarActive == active) return
        radarActive = active
        runCatching { engineBridge.setBleScanHighPriority(active) }
        _uiState.update {
            it.copy(
                bleRadarHighPriority = active,
                hasLocationPermission = locationStore.hasLocationPermission()
            )
        }
    }

    fun refreshLocationPermission() {
        _uiState.update {
            it.copy(hasLocationPermission = locationStore.hasLocationPermission())
        }
    }

    suspend fun playPing(
        target: PingTarget,
        allowInEarOverride: Boolean = false
    ): PingResult {
        val snap = engineBridge.snapshot.value
        if (snap.connectionPhase != ConnectionPhase.READY) {
            val failed = PingResult.Failed("Connect AirPods over Bluetooth to chime")
            _uiState.update {
                it.copy(
                    blockedInEarPrompt = null,
                    pendingRequestedPingTarget = null,
                    statusMessage = failed.reason
                )
            }
            return failed
        }

        val preflightBlocked = !allowInEarOverride && isTargetInEar(
            target = target,
            leftPlacement = snap.leftPlacement,
            rightPlacement = snap.rightPlacement
        )
        val result = pingPlayer.play(
            target = target,
            leftPlacement = snap.leftPlacement,
            rightPlacement = snap.rightPlacement,
            allowInEarOverride = allowInEarOverride,
            liveEarPlacements = {
                val s = engineBridge.snapshot.value
                s.leftPlacement to s.rightPlacement
            }
        )

        when (result) {
            is PingResult.BlockedInEar -> {
                _uiState.update {
                    if (preflightBlocked) {
                        it.copy(
                            blockedInEarPrompt = result.inEarTarget,
                            pendingRequestedPingTarget = target
                        )
                    } else {
                        it.copy(
                            isPinging = false,
                            activePingTarget = null,
                            blockedInEarPrompt = null,
                            pendingRequestedPingTarget = null,
                            statusMessage = "Ping stopped — AirPod detected in ear"
                        )
                    }
                }
            }
            is PingResult.Failed -> {
                _uiState.update {
                    it.copy(
                        isPinging = false,
                        activePingTarget = null,
                        blockedInEarPrompt = null,
                        pendingRequestedPingTarget = null,
                        statusMessage = result.reason
                    )
                }
            }
            PingResult.Playing -> {
                val latestSnap = engineBridge.snapshot.value
                val stopNotice = enforceLiveEarSafety(latestSnap)
                val stillPlaying = pingPlayer.isPlaying.value
                val currentTarget = pingPlayer.activeTarget.value
                if (!stillPlaying) {
                    val stoppedByInEar = stopNotice == EarStopNotice.IN_EAR ||
                        (!allowInEarOverride && isTargetInEar(target, latestSnap.leftPlacement, latestSnap.rightPlacement))
                    val stoppedByDisconnect = stopNotice == EarStopNotice.DISCONNECTED ||
                        latestSnap.connectionPhase != ConnectionPhase.READY
                    _uiState.update { current ->
                        current.copy(
                            isPinging = false,
                            activePingTarget = null,
                            blockedInEarPrompt = null,
                            pendingRequestedPingTarget = null,
                            statusMessage = when {
                                stoppedByInEar -> "Ping stopped — AirPod detected in ear"
                                stoppedByDisconnect -> "Connect AirPods over Bluetooth to chime"
                                else -> current.statusMessage ?: "Ping stopped"
                            }
                        )
                    }
                    return when {
                        stoppedByInEar -> PingResult.BlockedInEar(
                            resolveInEarTarget(target, latestSnap.leftPlacement, latestSnap.rightPlacement)
                        )
                        stoppedByDisconnect -> PingResult.Failed("Connect AirPods over Bluetooth to chime")
                        else -> PingResult.Failed("Ping stopped")
                    }
                }
                _uiState.update {
                    it.copy(
                        isPinging = true,
                        activePingTarget = currentTarget ?: target,
                        blockedInEarPrompt = null,
                        pendingRequestedPingTarget = null,
                        statusMessage = null
                    )
                }
            }
        }
        return result
    }

    suspend fun confirmInEarOverridePing(): PingResult {
        val state = _uiState.value
        val target = state.pendingRequestedPingTarget
            ?: state.blockedInEarPrompt
            ?: return PingResult.Failed("No pending ping confirmation")
        _uiState.update {
            it.copy(blockedInEarPrompt = null, pendingRequestedPingTarget = null)
        }
        return playPing(target = target, allowInEarOverride = true)
    }

    fun dismissInEarPrompt() {
        _uiState.update {
            it.copy(blockedInEarPrompt = null, pendingRequestedPingTarget = null)
        }
    }

    fun stopPing() {
        pingPlayer.stop()
        _uiState.update {
            it.copy(isPinging = false, activePingTarget = null)
        }
    }

    suspend fun captureLocationNow(): DropLocation? {
        val snap = engineBridge.snapshot.value
        val recorded = locationStore.captureCurrentLocation(snap.targetName)
        if (recorded != null) {
            _uiState.update {
                it.copy(
                    dropLocation = recorded,
                    hasLocationPermission = locationStore.hasLocationPermission(),
                    statusMessage = "Updated drop pin for ${recorded.deviceName}"
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    hasLocationPermission = locationStore.hasLocationPermission(),
                    statusMessage = locationStore.lastLocationError.value ?: it.statusMessage
                )
            }
        }
        return recorded
    }

    fun clearDropPin() {
        locationStore.clearDropLocation()
        _uiState.update {
            it.copy(dropLocation = null, statusMessage = "Cleared saved location pin")
        }
    }

    fun setStatusMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun clearStatusMessage() {
        locationStore.clearError()
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun observeEngineSnapshot() {
        scope.launch {
            engineBridge.snapshot.collect { snap ->
                val proximity = updateProximityFromSnapshot(snap)
                val targetStillPlaying = enforceLiveEarSafety(snap)
                val shouldCaptureDisconnect = locationStore.shouldCaptureOnPhaseTransition(snap.connectionPhase)

                _uiState.update { current ->
                    val pendingTarget = current.pendingRequestedPingTarget
                    val (updatedPrompt, updatedPending) = if (pendingTarget != null) {
                        if (snap.connectionPhase != ConnectionPhase.READY) {
                            null to null
                        } else {
                            val detected = detectInEarTarget(
                                requested = pendingTarget,
                                leftPlacement = snap.leftPlacement,
                                rightPlacement = snap.rightPlacement
                            )
                            if (detected == null) null to null else detected to pendingTarget
                        }
                    } else {
                        current.blockedInEarPrompt to null
                    }
                    current.copy(
                        targetName = snap.targetName,
                        targetMac = snap.targetMac,
                        connectionPhase = snap.connectionPhase,
                        isAudioConnected = snap.connectionPhase == ConnectionPhase.READY,
                        leftPlacement = snap.leftPlacement,
                        rightPlacement = snap.rightPlacement,
                        rawRssiDbm = snap.bleRssiDbm,
                        proximity = proximity,
                        isPinging = pingPlayer.isPlaying.value,
                        activePingTarget = pingPlayer.activeTarget.value,
                        blockedInEarPrompt = updatedPrompt,
                        pendingRequestedPingTarget = updatedPending,
                        dropLocation = locationStore.lastDropLocation.value,
                        hasLocationPermission = locationStore.hasLocationPermission(),
                        statusMessage = if (targetStillPlaying == EarStopNotice.IN_EAR) {
                            "Ping stopped — AirPod detected in ear"
                        } else {
                            current.statusMessage
                        }
                    )
                }

                if (shouldCaptureDisconnect) {
                    val capturedName = snap.targetName
                    scope.launch {
                        locationStore.captureOnDisconnectTransition(capturedName)
                    }
                }
            }
        }
    }

    private fun observePingPlayer() {
        scope.launch {
            combine(pingPlayer.isPlaying, pingPlayer.activeTarget) { playing, target ->
                playing to target
            }.collect { (playing, target) ->
                _uiState.update {
                    it.copy(
                        isPinging = playing,
                        activePingTarget = target
                    )
                }
            }
        }
    }

    private fun observeLocationStore() {
        scope.launch {
            locationStore.lastDropLocation.collect { drop ->
                _uiState.update { it.copy(dropLocation = drop) }
            }
        }
        scope.launch {
            locationStore.lastLocationError.collect { err ->
                if (!err.isNullOrBlank()) {
                    _uiState.update { it.copy(statusMessage = err) }
                }
            }
        }
    }

    private fun updateProximityFromSnapshot(snap: ApodsSnapshot): ProximityEstimate {
        val raw = snap.bleRssiDbm
        val seenAt = snap.bleLastSeenElapsedMs
        return if (raw == null) {
            lastFedBleRssi = null
            lastFedBleTimestampMs = null
            proximityEstimator.reset()
        } else if (raw != lastFedBleRssi || seenAt != lastFedBleTimestampMs) {
            lastFedBleRssi = raw
            lastFedBleTimestampMs = seenAt
            proximityEstimator.update(raw)
        } else {
            proximityEstimator.current()
        }
    }

    private fun enforceLiveEarSafety(snap: ApodsSnapshot): EarStopNotice {
        val activeTarget = pingPlayer.activeTarget.value ?: return EarStopNotice.NONE
        if (!pingPlayer.isPlaying.value) return EarStopNotice.NONE

        if (snap.connectionPhase != ConnectionPhase.READY) {
            pingPlayer.stop()
            return EarStopNotice.DISCONNECTED
        }

        if (!pingPlayer.isOverrideActive) {
            val targetPutInEar = when (activeTarget) {
                PingTarget.LEFT -> snap.leftPlacement == EarPlacement.IN_EAR
                PingTarget.RIGHT -> snap.rightPlacement == EarPlacement.IN_EAR
                PingTarget.BOTH ->
                    snap.leftPlacement == EarPlacement.IN_EAR ||
                        snap.rightPlacement == EarPlacement.IN_EAR
            }
            if (targetPutInEar) {
                pingPlayer.stop()
                return EarStopNotice.IN_EAR
            }
        }
        return EarStopNotice.NONE
    }

    private fun buildInitialState(): FindMyUiState {
        val snap = engineBridge.snapshot.value
        if (snap.connectionPhase == ConnectionPhase.READY) {
            locationStore.shouldCaptureOnPhaseTransition(ConnectionPhase.READY)
        }
        val initialEstimate = snap.bleRssiDbm?.let { rssi ->
            lastFedBleRssi = rssi
            lastFedBleTimestampMs = snap.bleLastSeenElapsedMs
            proximityEstimator.update(rssi)
        } ?: RssiProximityEstimator.UNKNOWN_ESTIMATE
        return FindMyUiState(
            targetName = snap.targetName,
            targetMac = snap.targetMac,
            connectionPhase = snap.connectionPhase,
            isAudioConnected = snap.connectionPhase == ConnectionPhase.READY,
            leftPlacement = snap.leftPlacement,
            rightPlacement = snap.rightPlacement,
            rawRssiDbm = snap.bleRssiDbm,
            proximity = initialEstimate,
            dropLocation = locationStore.lastDropLocation.value,
            hasLocationPermission = locationStore.hasLocationPermission()
        )
    }

    private fun detectInEarTarget(
        requested: PingTarget,
        leftPlacement: EarPlacement,
        rightPlacement: EarPlacement
    ): PingTarget? {
        if (!isTargetInEar(requested, leftPlacement, rightPlacement)) return null
        return resolveInEarTarget(requested, leftPlacement, rightPlacement)
    }

    private fun isTargetInEar(
        target: PingTarget,
        leftPlacement: EarPlacement,
        rightPlacement: EarPlacement
    ): Boolean = when (target) {
        PingTarget.LEFT -> leftPlacement == EarPlacement.IN_EAR
        PingTarget.RIGHT -> rightPlacement == EarPlacement.IN_EAR
        PingTarget.BOTH ->
            leftPlacement == EarPlacement.IN_EAR || rightPlacement == EarPlacement.IN_EAR
    }

    private fun resolveInEarTarget(
        requested: PingTarget,
        leftPlacement: EarPlacement,
        rightPlacement: EarPlacement
    ): PingTarget = when (requested) {
        PingTarget.LEFT -> PingTarget.LEFT
        PingTarget.RIGHT -> PingTarget.RIGHT
        PingTarget.BOTH -> {
            val leftIn = leftPlacement == EarPlacement.IN_EAR
            val rightIn = rightPlacement == EarPlacement.IN_EAR
            when {
                leftIn && rightIn -> PingTarget.BOTH
                leftIn -> PingTarget.LEFT
                rightIn -> PingTarget.RIGHT
                else -> PingTarget.BOTH
            }
        }
    }

    private enum class EarStopNotice {
        NONE,
        IN_EAR,
        DISCONNECTED
    }

    companion object {
        fun createAndroid(
            context: Context,
            engine: ApodsEngine,
            scope: CoroutineScope
        ): FindMyCoordinator {
            val appContext = context.applicationContext
            val locationStore = LastLocationStore(
                locationProvider = AndroidLocationProviderBridge(appContext),
                persistence = SharedPreferencesDropLocationPersistence(appContext)
            )
            val sink = AndroidStereoAudioSink(appContext, scope)
            val player = BudPingPlayer(audioSink = sink, scope = scope)
            return FindMyCoordinator(
                engineBridge = AndroidFindMyEngineBridge(engine),
                locationStore = locationStore,
                pingPlayer = player,
                proximityEstimator = RssiProximityEstimator(),
                scope = scope
            )
        }
    }
}
