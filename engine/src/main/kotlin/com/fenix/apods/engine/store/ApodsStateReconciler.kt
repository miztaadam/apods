package com.fenix.apods.engine.store

import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.ble.BleAdResult
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.CustomEq
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

fun interface MonotonicClock {
    fun elapsedRealtimeMs(): Long
}

enum class EarDetectionPolicy {
    PAUSE_ON_SINGLE_REMOVAL,
    PAUSE_ON_BOTH_REMOVED,
    DISABLED
}

data class ApodsSnapshot(
    val targetMac: String? = null,
    val targetName: String = "AirPods Pro 3",
    val connectionPhase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val metadata: DeviceMetadata? = null,
    val leftBattery: BatteryReading? = null,
    val rightBattery: BatteryReading? = null,
    val caseBattery: BatteryReading? = null,
    /** True when [caseBattery] is an earlier reading kept because the case stopped reporting (closed, out of range, or restored after an app restart). */
    val caseBatteryIsLastKnown: Boolean = false,
    val lidOpen: Boolean = false,
    val leftPlacement: EarPlacement = EarPlacement.IN_CASE,
    val rightPlacement: EarPlacement = EarPlacement.IN_CASE,
    val listeningMode: ListeningMode = ListeningMode.OFF,
    val pendingListeningMode: ListeningMode? = null,
    val allowOffMode: Boolean = true,
    val adaptiveStrength: Int = 50,
    val conversationAwarenessEnabled: Boolean = false,
    val conversationSpeakingLevel: Int = 9,
    val personalizedVolume: Boolean = false,
    val oneBudAnc: Boolean = false,
    val sleepDetectionEnabled: Boolean = false,
    val ppeEnabled: Boolean = false,
    val ppeCapLevel: Int = 0,
    val dynamicEndOfCharge: Boolean = false,
    val customEq: CustomEq = CustomEq(enabled = false, low = 50, mid = 50, high = 50),
    val headphoneAccommodation: HeadphoneAccommodation? = null,
    val bleRssiDbm: Int? = null,
    val bleLastSeenElapsedMs: Long? = null,
    val lastErrorBanner: String? = null,
    val profileDriverTier: ProfileDriverTier = ProfileDriverTier.DIRECT_A2DP,
    val isHandoffSuppressed: Boolean = false
)

sealed interface ReconcilerEffect {
    data class ShowCasePopup(val snapshot: ApodsSnapshot) : ReconcilerEffect
    data class TriggerAutoConnect(val mac: String, val reason: String) : ReconcilerEffect
    data class EarPlacementChanged(val left: EarPlacement, val right: EarPlacement) : ReconcilerEffect
    data class ConversationLevelChanged(val level: Int) : ReconcilerEffect
    data object SleepDetected : ReconcilerEffect
}

/**
 * Reconciles authoritative AACP telemetry/controls and BLE Continuity advertisements into a single
 * immutable [ApodsSnapshot] while preserving battery readings across `0xFF` closed-case sentinels,
 * `DISCONNECTED` zero-overwrites, and wall-clock jumps via monotonic [MonotonicClock].
 */
class ApodsStateReconciler(
    private val clock: MonotonicClock,
    private val bleStaleTimeoutMs: Long = 5_000L,
    private val lidPopupCooldownMs: Long = 8_000L,
    private val autoConnectCooldownMs: Long = 2_000L,
    private val lidOpenRetryIntervalMs: Long = 4_000L,
    private val postDisconnectBleGuardMs: Long = 2_500L,
    private val dropoutReconnectWindowMs: Long = 60_000L,
    private val dropoutRetryIntervalMs: Long = 5_000L,
    /** Receives one line per change in what a lid advert led to; see [AutoConnectTrace]. */
    private val trace: (String) -> Unit = {}
) {
    private val lock = Any()
    private var lastLidPopupElapsedMs: Long? = null
    private var lastAutoConnectElapsedMs: Long? = null
    private var lastLidOpenCounter: Int? = null
    private var openLidAutoConnectAttempts: Int = 0
    private var manualDisconnectUntilElapsedMs: Long = 0L
    private var postDisconnectBleGuardUntilElapsedMs: Long = 0L
    private var lastAacpEarPlacement: Pair<EarPlacement, EarPlacement>? = null
    private var dynamicEndOfChargeReported: Boolean = false

    /** The last lid decision traced, so a steady stream of identical adverts is traced once. */
    private var lastLidTraceKey: String? = null

    /**
     * Until this time, a bud the BLE advert reports in an ear triggers a reconnect. Set when an
     * established session drops without a manual Disconnect (link timeout, AirPods firmware reset,
     * out of range): the buds stay in the ear, so neither a lid opening nor a fresh in-ear change
     * would ever reconnect them.
     */
    private var dropoutReconnectUntilElapsedMs: Long = 0L

    private val _snapshot = MutableStateFlow(ApodsSnapshot())
    val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

    private val _effects = MutableSharedFlow<ReconcilerEffect>(extraBufferCapacity = EFFECTS_BUFFER_CAPACITY)
    val effects: SharedFlow<ReconcilerEffect> = _effects.asSharedFlow()

    fun onConnectionPhaseChanged(phase: ConnectionPhase) {
        synchronized(lock) {
            val current = _snapshot.value
            val clearedPending = if (phase == ConnectionPhase.DISCONNECTED) null else current.pendingListeningMode
            val nextConversationLevel = if (phase == ConnectionPhase.DISCONNECTED) {
                DEFAULT_CONVERSATION_IDLE_LEVEL
            } else {
                current.conversationSpeakingLevel
            }
            val nextLidOpen = if (phase == ConnectionPhase.DISCONNECTED) false else current.lidOpen
            if (phase == ConnectionPhase.DISCONNECTED &&
                (current.connectionPhase == ConnectionPhase.CONNECTING_AACP ||
                    current.connectionPhase == ConnectionPhase.HANDSHAKING ||
                    current.connectionPhase == ConnectionPhase.READY ||
                    current.connectionPhase == ConnectionPhase.RECONNECTING)
            ) {
                // Guard briefly against lingering in-flight lidOpen=true BLE packets right after
                // closing the case, which would otherwise trigger a 15s Classic PAGE_TIMEOUT storm.
                // A genuine immediate reopen increments lidOpenCounter and bypasses this guard.
                postDisconnectBleGuardUntilElapsedMs = clock.elapsedRealtimeMs() + postDisconnectBleGuardMs
            } else if (phase == ConnectionPhase.READY) {
                postDisconnectBleGuardUntilElapsedMs = 0L
            }
            val nowMs = clock.elapsedRealtimeMs()
            if (phase == ConnectionPhase.READY) {
                dropoutReconnectUntilElapsedMs = 0L
            } else if (phase == ConnectionPhase.DISCONNECTED &&
                (current.connectionPhase == ConnectionPhase.READY ||
                    current.connectionPhase == ConnectionPhase.RECONNECTING) &&
                nowMs >= manualDisconnectUntilElapsedMs &&
                nowMs >= dropoutReconnectUntilElapsedMs
            ) {
                // A failed reconnect attempt must not extend the window, so it is only armed when
                // none is running.
                dropoutReconnectUntilElapsedMs = nowMs + dropoutReconnectWindowMs
            }
            if (phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.READY) {
                openLidAutoConnectAttempts = 0
            }
            if (phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.CONNECTING_AACP) {
                lastAacpEarPlacement = null
            }
            _snapshot.value = current.copy(
                connectionPhase = phase,
                lidOpen = nextLidOpen,
                pendingListeningMode = clearedPending,
                conversationSpeakingLevel = nextConversationLevel
            )
        }
    }

    /**
     * Suppresses BLE-triggered auto-connect briefly after an explicit user Disconnect action so
     * an open case does not immediately bounce back to connected.
     */
    fun suppressAutoConnectFor(durationMs: Long) {
        synchronized(lock) {
            val targetUntil = clock.elapsedRealtimeMs() + durationMs.coerceAtLeast(0L)
            if (targetUntil > manualDisconnectUntilElapsedMs) {
                manualDisconnectUntilElapsedMs = targetUntil
            }
            // A manual Disconnect ends any dropout reconnect window.
            dropoutReconnectUntilElapsedMs = 0L
        }
    }

    fun clearManualDisconnectSuppression() {
        synchronized(lock) {
            manualDisconnectUntilElapsedMs = 0L
        }
    }

    fun isManualDisconnectSuppressed(): Boolean = synchronized(lock) {
        clock.elapsedRealtimeMs() < manualDisconnectUntilElapsedMs
    }

    fun onAacpEvent(event: AacpEvent) {
        val effectsToEmit = mutableListOf<ReconcilerEffect>()
        synchronized(lock) {
            val current = _snapshot.value
            val next = when (event) {
                is AacpEvent.BatteryInfo -> {
                    val byComp = event.readings.associateBy { it.component }
                    val incomingCase = byComp[PodComponent.CASE]
                    val nextCase = mergeAacpBattery(current.caseBattery, incomingCase)
                    current.copy(
                        leftBattery = mergeAacpBattery(current.leftBattery, byComp[PodComponent.LEFT]),
                        rightBattery = mergeAacpBattery(current.rightBattery, byComp[PodComponent.RIGHT]),
                        caseBattery = nextCase,
                        caseBatteryIsLastKnown = when {
                            incomingCase == null -> current.caseBatteryIsLastKnown
                            nextCase !== incomingCase -> nextCase != null
                            else -> false
                        }
                    )
                }

                is AacpEvent.DeviceInfo -> {
                    val resolvedName = if (event.metadata.name.isNotBlank()) {
                        event.metadata.name
                    } else {
                        current.targetName
                    }
                    current.copy(
                        metadata = event.metadata,
                        targetName = resolvedName
                    )
                }

                is AacpEvent.EarDetection -> {
                    val newPair = event.left to event.right
                    if (lastAacpEarPlacement != newPair) {
                        lastAacpEarPlacement = newPair
                        effectsToEmit.add(ReconcilerEffect.EarPlacementChanged(event.left, event.right))
                    }
                    current.copy(
                        leftPlacement = event.left,
                        rightPlacement = event.right
                    )
                }

                is AacpEvent.ControlCommandReceived -> applyControlCommand(current, event)

                is AacpEvent.CustomEqReceived -> current.copy(customEq = event.eq)

                is AacpEvent.HeadphoneAccommodationReceived -> current.copy(
                    headphoneAccommodation = event.accommodation
                )

                is AacpEvent.ConversationAwareness -> {
                    if (event.speakingLevel != current.conversationSpeakingLevel) {
                        effectsToEmit.add(ReconcilerEffect.ConversationLevelChanged(event.speakingLevel))
                    }
                    current.copy(conversationSpeakingLevel = event.speakingLevel)
                }

                is AacpEvent.SleepDetectionUpdate -> {
                    if (event.sleeping) {
                        effectsToEmit.add(ReconcilerEffect.SleepDetected)
                    }
                    current
                }

                is AacpEvent.BudRole,
                is AacpEvent.MagicKeys,
                is AacpEvent.StemPress,
                is AacpEvent.RtBuddyReceived,
                is AacpEvent.MicrophoneFrames,
                is AacpEvent.Unknown -> current
            }
            _snapshot.value = next
        }
        for (effect in effectsToEmit) {
            _effects.tryEmit(effect)
        }
    }

    fun onBleAdvertisement(mac: String, ad: BleAdResult, smoothedRssiDbm: Int) {
        val effectsToEmit = mutableListOf<ReconcilerEffect>()
        var lidTraceLine: String? = null
        synchronized(lock) {
            val nowMs = clock.elapsedRealtimeMs()
            val current = _snapshot.value
            val resolvedMac = current.targetMac ?: mac
            val isReady = current.connectionPhase == ConnectionPhase.READY
            val isConnectingOrReady = isConnectingOrReady(current.connectionPhase)
            val batteries = ad.batteries.associateBy { it.component }

            val nextLeftBattery = if (!isReady) {
                batteries[PodComponent.LEFT] ?: current.leftBattery
            } else {
                current.leftBattery
            }
            val nextRightBattery = if (!isReady) {
                batteries[PodComponent.RIGHT] ?: current.rightBattery
            } else {
                current.rightBattery
            }
            val bleCase = batteries[PodComponent.CASE]
            val nextCaseBattery = when {
                bleCase == null -> current.caseBattery
                !isReady -> bleCase
                current.caseBattery == null || current.caseBatteryIsLastKnown ||
                    current.caseBattery.source != DataSource.AACP -> bleCase
                else -> current.caseBattery
            }

            val nextLidOpen = ad.lidOpen ?: current.lidOpen
            val nextLeftPlacement = if (!isReady) {
                mapBlePlacement(ad.leftInEar, current.leftPlacement, nextLidOpen)
            } else {
                current.leftPlacement
            }
            val nextRightPlacement = if (!isReady) {
                mapBlePlacement(ad.rightInEar, current.rightPlacement, nextLidOpen)
            } else {
                current.rightPlacement
            }

            // The buds' own advert repeats the case level they last saw. With both buds out of the case
            // and the lid closed that is a remembered value, not a live case reading.
            val caseFromBudsMemory = bleCase != null && bleCase.source == DataSource.BLE_BUDS &&
                !nextLidOpen &&
                nextLeftPlacement != EarPlacement.IN_CASE &&
                nextRightPlacement != EarPlacement.IN_CASE

            val nextPhase = if (current.connectionPhase == ConnectionPhase.DISCONNECTED) {
                ConnectionPhase.BLE_NEARBY
            } else {
                current.connectionPhase
            }

            val updated = current.copy(
                targetMac = resolvedMac,
                connectionPhase = nextPhase,
                leftBattery = nextLeftBattery,
                rightBattery = nextRightBattery,
                caseBattery = nextCaseBattery,
                caseBatteryIsLastKnown = if (nextCaseBattery !== current.caseBattery) {
                    caseFromBudsMemory
                } else {
                    current.caseBatteryIsLastKnown
                },
                lidOpen = nextLidOpen,
                leftPlacement = nextLeftPlacement,
                rightPlacement = nextRightPlacement,
                bleRssiDbm = smoothedRssiDbm,
                bleLastSeenElapsedMs = nowMs
            )
            _snapshot.value = updated

            val lidCounterChanged = ad.lidOpen == true &&
                ad.lidOpenCounter != null &&
                lastLidOpenCounter != null &&
                ad.lidOpenCounter != lastLidOpenCounter
            if (ad.lidOpenCounter != null) {
                lastLidOpenCounter = ad.lidOpenCounter
            }
            if (ad.lidOpen == false) {
                openLidAutoConnectAttempts = 0
                postDisconnectBleGuardUntilElapsedMs = 0L
            }

            val inPostDisconnectGuard = nowMs < postDisconnectBleGuardUntilElapsedMs && !lidCounterChanged
            val lidRisingEdge = ((!current.lidOpen && ad.lidOpen == true) && !inPostDisconnectGuard) || lidCounterChanged
            val canAutoConnect = !isConnectingOrReady &&
                current.connectionPhase != ConnectionPhase.RECONNECTING &&
                !current.isHandoffSuppressed &&
                nowMs >= manualDisconnectUntilElapsedMs

            val freshInEar = canAutoConnect &&
                ((ad.leftInEar == true && current.leftPlacement != EarPlacement.IN_EAR) ||
                    (ad.rightInEar == true && current.rightPlacement != EarPlacement.IN_EAR))

            var triggeredAutoConnect = false
            var lidTriggered = false
            if (lidRisingEdge && canAutoConnect) {
                openLidAutoConnectAttempts = 0
                val lastPopup = lastLidPopupElapsedMs
                if (lastPopup == null || (nowMs - lastPopup) >= lidPopupCooldownMs) {
                    lastLidPopupElapsedMs = nowMs
                    effectsToEmit.add(ReconcilerEffect.ShowCasePopup(updated))
                }
                val lastAuto = lastAutoConnectElapsedMs
                if (lastAuto == null || (nowMs - lastAuto) >= autoConnectCooldownMs) {
                    lastAutoConnectElapsedMs = nowMs
                    openLidAutoConnectAttempts = 1
                    effectsToEmit.add(ReconcilerEffect.TriggerAutoConnect(resolvedMac, REASON_LID_OPEN))
                    triggeredAutoConnect = true
                    lidTriggered = true
                }
            } else if (ad.lidOpen == true && canAutoConnect && openLidAutoConnectAttempts in 1 until MAX_OPEN_LID_AUTO_CONNECT_ATTEMPTS) {
                val lastAuto = lastAutoConnectElapsedMs
                if (lastAuto == null || (nowMs - lastAuto) >= lidOpenRetryIntervalMs) {
                    lastAutoConnectElapsedMs = nowMs
                    openLidAutoConnectAttempts++
                    effectsToEmit.add(ReconcilerEffect.TriggerAutoConnect(resolvedMac, REASON_LID_OPEN))
                    triggeredAutoConnect = true
                    lidTriggered = true
                }
            }
            lidTraceLine = traceLidDecisionLocked(
                ad = ad,
                current = current,
                smoothedRssiDbm = smoothedRssiDbm,
                lidTriggered = lidTriggered,
                lidRisingEdge = lidRisingEdge,
                lidCounterChanged = lidCounterChanged,
                inPostDisconnectGuard = inPostDisconnectGuard,
                canAutoConnect = canAutoConnect,
                manualDisconnectActive = nowMs < manualDisconnectUntilElapsedMs
            )
            if (!triggeredAutoConnect && freshInEar) {
                lastAutoConnectElapsedMs = nowMs
                effectsToEmit.add(ReconcilerEffect.TriggerAutoConnect(resolvedMac, REASON_EAR_DETECTED))
                triggeredAutoConnect = true
            }
            val budInEar = ad.leftInEar == true || ad.rightInEar == true
            if (!triggeredAutoConnect &&
                budInEar &&
                canAutoConnect &&
                !inPostDisconnectGuard &&
                nowMs < dropoutReconnectUntilElapsedMs
            ) {
                val lastAuto = lastAutoConnectElapsedMs
                if (lastAuto == null || (nowMs - lastAuto) >= dropoutRetryIntervalMs) {
                    lastAutoConnectElapsedMs = nowMs
                    effectsToEmit.add(ReconcilerEffect.TriggerAutoConnect(resolvedMac, REASON_LINK_DROPOUT))
                }
            }
        }
        lidTraceLine?.let { trace(it) }
        for (effect in effectsToEmit) {
            if (!_effects.tryEmit(effect)) {
                trace("Dropped ${effect::class.simpleName}: effects buffer full")
            }
        }
    }

    /**
     * Describes what a lid advert led to, and why when it did not connect. Returns null when the
     * outcome is the same as the last one traced, so a run of identical adverts is traced once.
     */
    private fun traceLidDecisionLocked(
        ad: BleAdResult,
        current: ApodsSnapshot,
        smoothedRssiDbm: Int,
        lidTriggered: Boolean,
        lidRisingEdge: Boolean,
        lidCounterChanged: Boolean,
        inPostDisconnectGuard: Boolean,
        canAutoConnect: Boolean,
        manualDisconnectActive: Boolean
    ): String? {
        val lidOpen = ad.lidOpen ?: return null
        val waitingForRetry = lidOpen && !lidTriggered && !lidRisingEdge && canAutoConnect &&
            openLidAutoConnectAttempts in 1 until MAX_OPEN_LID_AUTO_CONNECT_ATTEMPTS
        // Between open-lid retries nothing has been decided yet; the next try is traced.
        if (waitingForRetry) return null
        val decision = when {
            !lidOpen -> "Lid closed"
            lidTriggered -> "Lid open -> connecting (try $openLidAutoConnectAttempts of $MAX_OPEN_LID_AUTO_CONNECT_ATTEMPTS)"
            else -> {
                val reasons = buildList {
                    if (!lidRisingEdge) {
                        if (current.lidOpen && !lidCounterChanged) add("lid was already open")
                        if (inPostDisconnectGuard) add("just disconnected (guard)")
                    }
                    if (isConnectingOrReady(current.connectionPhase) ||
                        current.connectionPhase == ConnectionPhase.RECONNECTING
                    ) {
                        add("already ${current.connectionPhase}")
                    }
                    if (current.isHandoffSuppressed) add("handoff hold")
                    if (manualDisconnectActive) add("manual-disconnect hold")
                    if (isEmpty()) {
                        add(
                            if (lidRisingEdge) {
                                "connect cooldown"
                            } else {
                                "tries used ($openLidAutoConnectAttempts of $MAX_OPEN_LID_AUTO_CONNECT_ATTEMPTS)"
                            }
                        )
                    }
                }
                "Lid open, not connecting: ${reasons.joinToString(", ")}"
            }
        }
        if (decision == lastLidTraceKey) return null
        lastLidTraceKey = decision
        val counter = ad.lidOpenCounter?.toString() ?: "-"
        return "$decision [phase=${current.connectionPhase}, counter=$counter, $smoothedRssiDbm dBm]"
    }

    /**
     * Restores a case reading saved before the app last stopped, marked as last known. Ignored once a
     * live case reading has arrived.
     */
    fun seedLastKnownCaseBattery(reading: BatteryReading) {
        synchronized(lock) {
            val current = _snapshot.value
            if (current.caseBattery == null) {
                _snapshot.value = current.copy(caseBattery = reading, caseBatteryIsLastKnown = true)
            }
        }
    }

    /**
     * Restores the 80% hold setting the earbuds last reported, so Settings shows it while they are
     * away instead of a default "off". Ignored once the earbuds have reported it this session.
     */
    fun seedLastKnownDynamicEndOfCharge(enabled: Boolean) {
        synchronized(lock) {
            if (!dynamicEndOfChargeReported) {
                _snapshot.value = _snapshot.value.copy(dynamicEndOfCharge = enabled)
            }
        }
    }

    fun onBleTick() {
        var staleTraceLine: String? = null
        synchronized(lock) {
            staleTraceLine = onBleTickLocked()
        }
        staleTraceLine?.let { trace(it) }
    }

    /** Returns a trace line when the AirPods' adverts just went stale with the lid open. */
    private fun onBleTickLocked(): String? {
        val current = _snapshot.value
        val case = current.caseBattery
        if (case != null && !current.caseBatteryIsLastKnown && case.source == DataSource.BLE_CASE &&
            (clock.elapsedRealtimeMs() - case.timestampElapsedMs) > bleStaleTimeoutMs
        ) {
            // The case stopped advertising (out of range) while the buds keep the BLE link fresh.
            _snapshot.value = current.copy(caseBatteryIsLastKnown = true)
            return null
        }
        val lastSeen = current.bleLastSeenElapsedMs ?: return null
        val sinceLastSeenMs = clock.elapsedRealtimeMs() - lastSeen
        if (sinceLastSeenMs <= bleStaleTimeoutMs) return null
        val nextPhase = if (current.connectionPhase == ConnectionPhase.BLE_NEARBY) {
            ConnectionPhase.DISCONNECTED
        } else {
            current.connectionPhase
        }
        _snapshot.value = current.copy(
            lidOpen = false,
            bleRssiDbm = null,
            connectionPhase = nextPhase
        )
        openLidAutoConnectAttempts = 0
        if (!current.lidOpen) return null
        lastLidTraceKey = null
        return "No advert from the AirPods for ${sinceLastSeenMs / 1000} s; lid treated as closed " +
            "[phase=${current.connectionPhase}]"
    }

    fun setPendingListeningMode(mode: ListeningMode?) {
        synchronized(lock) {
            _snapshot.value = _snapshot.value.copy(pendingListeningMode = mode)
        }
    }

    fun setErrorBanner(message: String?) {
        synchronized(lock) {
            _snapshot.value = _snapshot.value.copy(lastErrorBanner = message)
        }
    }

    fun setHandoffSuppressed(suppressed: Boolean) {
        synchronized(lock) {
            _snapshot.value = _snapshot.value.copy(isHandoffSuppressed = suppressed)
        }
    }

    fun setProfileDriverTier(tier: ProfileDriverTier) {
        synchronized(lock) {
            _snapshot.value = _snapshot.value.copy(profileDriverTier = tier)
        }
    }

    fun setTargetDevice(mac: String, name: String) {
        synchronized(lock) {
            val current = _snapshot.value
            _snapshot.value = current.copy(
                targetMac = mac,
                targetName = name.ifBlank { current.targetName }
            )
        }
    }

    private fun applyControlCommand(
        current: ApodsSnapshot,
        event: AacpEvent.ControlCommandReceived
    ): ApodsSnapshot {
        val cmd = event.command
        return when (cmd.id) {
            ControlId.LISTENING_MODE -> {
                val mode = ListeningMode.fromWireByte(cmd.value.getOrElse(0) { 0 }) ?: return current
                val nextPending = if (current.pendingListeningMode == mode) null else current.pendingListeningMode
                current.copy(
                    listeningMode = mode,
                    pendingListeningMode = nextPending
                )
            }

            ControlId.ALLOW_OFF_OPTION -> current.copy(allowOffMode = decodeBoolControl(cmd.value))

            ControlId.AUTO_ANC_STRENGTH -> current.copy(
                adaptiveStrength = decodeIntControl(cmd.value).coerceIn(0, 100)
            )

            ControlId.CONVERSATION_DETECT_CONFIG -> current.copy(
                conversationAwarenessEnabled = decodeBoolControl(cmd.value)
            )

            ControlId.ADAPTIVE_VOLUME_CONFIG -> current.copy(
                personalizedVolume = decodeBoolControl(cmd.value)
            )

            ControlId.ONE_BUD_ANC_MODE -> current.copy(
                oneBudAnc = decodeBoolControl(cmd.value)
            )

            ControlId.SLEEP_DETECTION_CONFIG -> current.copy(
                sleepDetectionEnabled = decodeBoolControl(cmd.value)
            )

            ControlId.PPE_TOGGLE_CONFIG -> current.copy(
                ppeEnabled = decodeBoolControl(cmd.value)
            )

            ControlId.PPE_CAP_LEVEL_CONFIG -> current.copy(
                ppeCapLevel = decodeIntControl(cmd.value).coerceIn(0, 100)
            )

            ControlId.DYNAMIC_END_OF_CHARGE -> {
                dynamicEndOfChargeReported = true
                current.copy(dynamicEndOfCharge = decodeBoolControl(cmd.value))
            }

            else -> current
        }
    }

    private fun mergeAacpBattery(existing: BatteryReading?, incoming: BatteryReading?): BatteryReading? {
        if (incoming == null) return existing
        if (incoming.status == ChargeStatus.DISCONNECTED && incoming.level == 0) {
            return existing
        }
        return incoming
    }

    private fun mapBlePlacement(
        inEar: Boolean?,
        existing: EarPlacement,
        lidOpen: Boolean
    ): EarPlacement = when (inEar) {
        true -> EarPlacement.IN_EAR
        false -> when {
            !lidOpen -> EarPlacement.IN_CASE
            existing == EarPlacement.IN_EAR -> EarPlacement.OUT_OF_EAR
            else -> existing
        }
        null -> existing
    }

    private fun isConnectingOrReady(phase: ConnectionPhase): Boolean =
        phase == ConnectionPhase.CONNECTING_AUDIO ||
            phase == ConnectionPhase.CONNECTING_AACP ||
            phase == ConnectionPhase.HANDSHAKING ||
            phase == ConnectionPhase.READY

    private fun decodeBoolControl(value: ByteArray): Boolean =
        value.firstOrNull() == 0x01.toByte()

    private fun decodeIntControl(value: ByteArray): Int {
        if (value.isEmpty()) return 0
        var acc = 0
        val count = minOf(value.size, 4)
        for (i in 0 until count) {
            acc = acc or ((value[i].toInt() and 0xFF) shl (i * 8))
        }
        return acc
    }

    private companion object {
        const val EFFECTS_BUFFER_CAPACITY = 64
        const val DEFAULT_CONVERSATION_IDLE_LEVEL = 9
        const val MAX_OPEN_LID_AUTO_CONNECT_ATTEMPTS = 3
        const val REASON_LID_OPEN = "lid_open"
        const val REASON_EAR_DETECTED = "ear_detected"
        const val REASON_LINK_DROPOUT = "link_dropout"
    }
}
