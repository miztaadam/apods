package com.fenix.apods.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.audio.AndroidMediaPlaybackBridge
import com.fenix.apods.engine.audio.AndroidProfileConnectionDriver
import com.fenix.apods.engine.audio.EarDetectionAudioController
import com.fenix.apods.engine.audio.PhoneEqualizer
import com.fenix.apods.engine.audio.ProfileConnectionDriver
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.ble.ApodsBleScanner
import com.fenix.apods.engine.ble.BleScanPriority
import com.fenix.apods.engine.service.ApodsNotificationBridge
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.ApodsStateReconciler
import com.fenix.apods.engine.store.AutoConnectTrace
import com.fenix.apods.engine.store.AutoConnectTraceEntry
import com.fenix.apods.engine.store.DynamicEndOfChargeGuard
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.store.MagicKeyStore
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.store.ReconcilerEffect
import com.fenix.apods.engine.transport.AacpTransport
import com.fenix.apods.engine.transport.CommandResult
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.engine.transport.ConnectionStateMachine
import com.fenix.apods.engine.transport.L2capAacpTransport
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.hiddenapi.HiddenApiBridge
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpOpcodes
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.aacp.MicrophoneFrameParser
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

interface MediaSessionInspector {
    fun activePlayingPackages(): Set<String>
}

/**
 * Core AirPods orchestration facade managing BLE Continuity scanning, `CompanionDeviceManager`
 * presence, Classic L2CAP AACP sessions, ACK-verified control dispatch, ear-detection audio control,
 * encrypted key storage, and dual-OPPO handoff hooks.
 */
class ApodsEngine private constructor(
    private val application: Application
) {
    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connectMutex = Mutex()

    private val monotonicClock = MonotonicClock {
        try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }

    private val bluetoothManager: BluetoothManager? =
        application.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    val keyStore: MagicKeyStore = MagicKeyStore(application)

    @Volatile
    var shizukuFallbackEnabled: Boolean = true

    val profileDriver: ProfileConnectionDriver = AndroidProfileConnectionDriver(
        context = application,
        adapter = bluetoothAdapter,
        shizukuEnabled = { shizukuFallbackEnabled }
    )

    private val autoConnectTraceLog = AutoConnectTrace(
        clock = monotonicClock,
        logcat = { message -> Log.i(AUTO_CONNECT_TAG, message) }
    )

    /** Why each lid advert and auto-connect did or did not connect, for the Diagnostics copy. */
    val autoConnectTrace: StateFlow<List<AutoConnectTraceEntry>> = autoConnectTraceLog.entries

    private val reconciler = ApodsStateReconciler(
        clock = monotonicClock,
        trace = autoConnectTraceLog::record
    )
    private val stateMachine = ConnectionStateMachine(
        scope = engineScope,
        clockElapsedMs = { monotonicClock.elapsedRealtimeMs() },
        reconnectDelaysMs = FAST_AACP_RECONNECT_DELAYS_MS,
        handshakePacingDelayMs = HANDSHAKE_PACING_DELAY_MS,
        isAclConnected = { isTargetAclConnected() }
    )
    private val earController = EarDetectionAudioController(
        bridge = AndroidMediaPlaybackBridge(application),
        clock = monotonicClock,
        scope = engineScope
    )
    private val rawGestureCoordinator = RawGestureConfigCoordinator { packet ->
        stateMachine.sendFireAndForget(packet)
    }
    private val micStreamCoordinator = MicStreamLeaseCoordinator { packet ->
        stateMachine.sendFireAndForget(packet)
    }
    private val bleScanner = ApodsBleScanner(
        context = application,
        scope = engineScope,
        keyStore = keyStore,
        clock = monotonicClock,
        onAdParsed = { parsed ->
            reconciler.onBleAdvertisement(
                mac = parsed.resolvedMac,
                ad = parsed.ad,
                smoothedRssiDbm = parsed.smoothedRssiDbm
            )
        },
        onStalenessTick = {
            reconciler.onBleTick()
        },
        onTrace = autoConnectTraceLog::record
    )

    val snapshot: StateFlow<ApodsSnapshot> = reconciler.snapshot
    val events: SharedFlow<AacpEvent> = stateMachine.events
    val effects: SharedFlow<ReconcilerEffect> = reconciler.effects
    val diagnostics: StateFlow<List<PacketLogEntry>> = stateMachine.diagnostics
    val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = stateMachine.confirmedControls

    @Volatile
    var mediaSessionInspector: MediaSessionInspector? = null

    @Volatile
    var notificationBridge: ApodsNotificationBridge? = null

    @Volatile
    var earDetectionPolicy: EarDetectionPolicy = EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL

    var autoConnectEnabled: Boolean
        get() = _autoConnectEnabled
        set(value) {
            if (_autoConnectEnabled == value) return
            _autoConnectEnabled = value
            lastKnownPrefs.edit().putBoolean(KEY_AUTO_CONNECT_ENABLED, value).apply()
            syncBleScanState()
            _idlePolicySignal.value += 1L
        }

    @Volatile
    private var _autoConnectEnabled: Boolean = false
    @Volatile
    private var monitoringActive: Boolean = false
    private val _idlePolicySignal = MutableStateFlow(0L)
    val idlePolicySignal: StateFlow<Long> = _idlePolicySignal.asStateFlow()

    private val handoffSuppressionLock = Any()
    private var handoffSuppressionJob: Job? = null
    private val scanPriorityLock = Any()
    private var radarHighPriorityRequested: Boolean = false
    private var appForegroundActive: Boolean = false
    private var presenceBoostActive: Boolean = false
    private var presenceBoostJob: Job? = null
    private var screenInteractive: Boolean = false
    private val autoConnectLock = Any()
    private var autoConnectJob: Job? = null
    private var pendingCdmCallback: ((Boolean) -> Unit)? = null
    private var pendingCdmLifecycleCleanup: (() -> Unit)? = null
    private val listeningModeRequestSeq = AtomicLong(0L)
    private val lastEarResyncElapsedMs = AtomicLong(Long.MIN_VALUE)

    private val lastKnownPrefs by lazy {
        application.getSharedPreferences(LAST_KNOWN_PREFS, Context.MODE_PRIVATE)
    }

    /** Holds the user's 80% charge-hold choice and puts it back if the earbuds change it. */
    private val dynamicEndOfChargeGuard = DynamicEndOfChargeGuard(wanted = null)

    /** Phone-side 3-band EQ; the on-chip `CUSTOM_EQ` command drops the AirPods' link. */
    val phoneEqualizer = PhoneEqualizer(application)

    init {
        HiddenApiBridge.ensureExemptions()
        phoneEqualizer.start()
        observeStateMachine()
        observeReconcilerEffects()
        restoreLastKnownCaseBattery()
        persistLiveCaseBattery()
        restoreDynamicEndOfCharge()
        _autoConnectEnabled = lastKnownPrefs.getBoolean(KEY_AUTO_CONNECT_ENABLED, false)
        engineScope.launch {
            try {
                bleScanner.refreshKeys()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // KeyStore/DataStore unavailable during cold start; retry on next scan/event.
            }
            syncInitialBondedTarget()
        }
    }

    /**
     * The case only reports its battery while open or charging, and the in-memory snapshot is lost
     * whenever the app process restarts. Restore the last live case reading so the UI can show it
     * as last known instead of a blank.
     */
    private fun restoreLastKnownCaseBattery() {
        val level = lastKnownPrefs.getInt(KEY_CASE_LEVEL, -1)
        if (level !in 0..100) return
        val status = ChargeStatus.entries.firstOrNull {
            it.name == lastKnownPrefs.getString(KEY_CASE_STATUS, null)
        } ?: ChargeStatus.UNKNOWN
        reconciler.seedLastKnownCaseBattery(
            BatteryReading(
                component = PodComponent.CASE,
                level = level,
                status = status,
                source = DataSource.AACP,
                timestampElapsedMs = monotonicClock.elapsedRealtimeMs()
            )
        )
    }

    private fun persistLiveCaseBattery() {
        engineScope.launch {
            reconciler.snapshot
                .map { s -> s.caseBattery?.takeIf { !s.caseBatteryIsLastKnown } }
                .filterNotNull()
                .distinctUntilChanged { a, b -> a.level == b.level && a.status == b.status }
                .collect { reading ->
                    lastKnownPrefs.edit()
                        .putInt(KEY_CASE_LEVEL, reading.level)
                        .putString(KEY_CASE_STATUS, reading.status.name)
                        .apply()
                }
        }
    }

    /**
     * Before the earbuds connect, the snapshot would say the 80% hold is off whatever they really
     * have. Restore what they last reported, and the user's own choice for [dynamicEndOfChargeGuard].
     */
    private fun restoreDynamicEndOfCharge() {
        if (lastKnownPrefs.contains(KEY_DEOC_REPORTED)) {
            reconciler.seedLastKnownDynamicEndOfCharge(lastKnownPrefs.getBoolean(KEY_DEOC_REPORTED, false))
        }
        if (lastKnownPrefs.contains(KEY_DEOC_WANTED)) {
            dynamicEndOfChargeGuard.choose(lastKnownPrefs.getBoolean(KEY_DEOC_WANTED, false))
        }
    }

    /**
     * The earbuds reported their 80% hold (on connect, or echoing a change). Remember it, and if it
     * no longer matches what the user chose in Apods, set it back once the session is ready.
     */
    private fun onDynamicEndOfChargeReported(value: ByteArray) {
        val enabled = value.firstOrNull() == 0x01.toByte()
        lastKnownPrefs.edit().putBoolean(KEY_DEOC_REPORTED, enabled).apply()
        val restore = dynamicEndOfChargeGuard.onReported(enabled) ?: return
        runCatching { Log.i(CHARGE_TAG, "Earbuds report 80% hold ${if (enabled) "on" else "off"}; restoring user's choice") }
        engineScope.launch {
            val ready = withTimeoutOrNull(DEOC_RESTORE_READY_TIMEOUT_MS) {
                stateMachine.connectionPhase.first { it == ConnectionPhase.READY }
            }
            if (ready != null) {
                setConfigBoolControl("Optimized Battery Charging", ControlId.DYNAMIC_END_OF_CHARGE, restore)
            }
        }
    }

    fun startMonitoring() {
        monitoringActive = true
        val target = findTargetAirPodsDevice()
        if (target != null) {
            setTargetFromDevice(target)
        }
        bleScanner.setTargetMacHint(reconciler.snapshot.value.targetMac)
        syncBleScanState()
        ensureCdmPresenceObservation()
        engineScope.launch {
            runCatching { profileDriver.warmUpProxies() }
        }
        syncConnectedA2dpIfNeeded()
    }

    fun stopMonitoring() {
        monitoringActive = false
        synchronized(scanPriorityLock) {
            presenceBoostJob?.cancel()
            presenceBoostJob = null
            presenceBoostActive = false
        }
        bleScanner.stopScan()
    }

    fun isAppForegroundActive(): Boolean = synchronized(scanPriorityLock) { appForegroundActive }

    fun setScanPriority(priority: BleScanPriority) {
        bleScanner.setPriority(priority)
    }

    fun setBleScanHighPriority(highPriority: Boolean) {
        synchronized(scanPriorityLock) {
            radarHighPriorityRequested = highPriority
        }
        syncBleScanState()
    }

    fun setAppForeground(foreground: Boolean) {
        val changed = synchronized(scanPriorityLock) {
            if (appForegroundActive == foreground) {
                false
            } else {
                appForegroundActive = foreground
                true
            }
        }
        if (changed) {
            syncBleScanState()
            _idlePolicySignal.value += 1L
        }
    }

    /**
     * Updates BLE scan priority on screen state changes when background scanning is enabled.
     * In manual-connect mode (autoConnectEnabled == false), screen-on/off does not wake BLE.
     */
    internal fun onScreenInteractiveChanged(interactive: Boolean) {
        val changed = synchronized(scanPriorityLock) {
            if (screenInteractive == interactive) {
                false
            } else {
                screenInteractive = interactive
                if (!interactive) {
                    presenceBoostJob?.cancel()
                    presenceBoostJob = null
                    presenceBoostActive = false
                }
                true
            }
        }
        if (changed) {
            syncBleScanState()
            _idlePolicySignal.value += 1L
        }
    }

    suspend fun connect(): ProfileResult {
        reconciler.clearManualDisconnectSuppression()
        return connectInternal(preferredMac = reconciler.snapshot.value.targetMac)
    }

    suspend fun disconnect(): ProfileResult = connectMutex.withLock {
        reconciler.suppressAutoConnectFor(MANUAL_DISCONNECT_SUPPRESS_MS)
        synchronized(autoConnectLock) {
            autoConnectJob?.cancel()
            autoConnectJob = null
        }
        stateMachine.disconnect()
        earController.reset()
        val device = findTargetAirPodsDevice(reconciler.snapshot.value.targetMac)
            ?: return@withLock ProfileResult.Disconnected(profileDriver.currentTier())
        val result = profileDriver.disconnectAudio(device)
        reconciler.setProfileDriverTier(profileDriver.currentTier())
        result
    }

    suspend fun setListeningMode(mode: ListeningMode): CommandResult {
        val requestSeq = listeningModeRequestSeq.incrementAndGet()
        reconciler.setPendingListeningMode(mode)
        return try {
            val result = stateMachine.setListeningMode(mode)
            if (listeningModeRequestSeq.get() == requestSeq) {
                if (result is CommandResult.Confirmed) {
                    reconciler.setErrorBanner(null)
                } else {
                    reconciler.setErrorBanner(formatCommandError("Listening mode", result))
                }
            }
            result
        } finally {
            if (listeningModeRequestSeq.get() == requestSeq) {
                reconciler.setPendingListeningMode(null)
            }
        }
    }

    suspend fun setAdaptiveStrength(strength: Int): CommandResult =
        setConfigIntControl(
            label = "Adaptive strength",
            id = ControlId.AUTO_ANC_STRENGTH,
            value = strength.coerceIn(0, 100),
            preflight = { AacpPacketCodec.encodeSourceFeatureCapabilities() }
        )

    suspend fun setConversationAwareness(enabled: Boolean): CommandResult {
        val result = setConfigBoolControl(
            label = "Conversational Awareness",
            id = ControlId.CONVERSATION_DETECT_CONFIG,
            enabled = enabled,
            preflight = { AacpPacketCodec.encodeSourceFeatureCapabilities() }
        )
        if (result is CommandResult.Confirmed && !enabled) {
            earController.onConversationLevelChanged(9)
        }
        return result
    }

    suspend fun setPersonalizedVolume(enabled: Boolean): CommandResult =
        setConfigBoolControl(
            label = "Personalized Volume",
            id = ControlId.ADAPTIVE_VOLUME_CONFIG,
            enabled = enabled,
            preflight = { AacpPacketCodec.encodeSourceFeatureCapabilities() }
        )

    suspend fun setOneBudAnc(enabled: Boolean): CommandResult =
        setConfigBoolControl("One-Bud ANC", ControlId.ONE_BUD_ANC_MODE, enabled)

    suspend fun setAllowOffMode(enabled: Boolean): CommandResult =
        setConfigBoolControl("Allow Off mode", ControlId.ALLOW_OFF_OPTION, enabled)

    suspend fun setSleepDetection(enabled: Boolean): CommandResult =
        setConfigBoolControl("Sleep Detection", ControlId.SLEEP_DETECTION_CONFIG, enabled)

    suspend fun setPpe(enabled: Boolean, capLevel: Int = snapshot.value.ppeCapLevel): CommandResult {
        val toggleResult = setConfigBoolControl("Hearing Protection", ControlId.PPE_TOGGLE_CONFIG, enabled)
        if (toggleResult !is CommandResult.Confirmed || !enabled) return toggleResult
        return setPpeCapLevel(capLevel)
    }

    suspend fun setPpeCapLevel(capLevel: Int): CommandResult =
        setConfigIntControl(
            label = "Hearing Protection limit",
            id = ControlId.PPE_CAP_LEVEL_CONFIG,
            value = capLevel.coerceIn(0, 100)
        )

    suspend fun setDynamicEndOfCharge(enabled: Boolean): CommandResult {
        dynamicEndOfChargeGuard.choose(enabled)
        lastKnownPrefs.edit().putBoolean(KEY_DEOC_WANTED, enabled).apply()
        return setConfigBoolControl("Optimized Battery Charging", ControlId.DYNAMIC_END_OF_CHARGE, enabled)
    }

    suspend fun setHeadphoneAccommodation(accommodation: HeadphoneAccommodation): Boolean =
        stateMachine.sendFireAndForget(AacpPacketCodec.encodeHeadphoneAccommodation(accommodation))

    suspend fun renameAirPods(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return stateMachine.sendFireAndForget(AacpPacketCodec.encodeRename(trimmed))
    }

    suspend fun setControl(id: ControlId, value: ByteArray): CommandResult {
        val result = if (id == ControlId.LISTENING_MODE) {
            stateMachine.sendVerifiedControl(id, value)
        } else {
            stateMachine.sendConfigControl(id, value)
        }
        if (result is CommandResult.Confirmed) {
            reconciler.setErrorBanner(null)
        } else {
            reconciler.setErrorBanner(formatCommandError(id.name, result))
        }
        return result
    }

    suspend fun sendFireAndForget(raw: ByteArray): Boolean =
        stateMachine.sendFireAndForget(raw)

    /**
     * Registers or updates this owner's `RAW_GESTURES_CONFIG` (`0x39`) stem-press subscription bits
     * and dispatches the merged union mask across all active modules.
     */
    suspend fun updateRawGestureSubscription(
        owner: String,
        single: Boolean = false,
        double: Boolean = false,
        triple: Boolean = false,
        long: Boolean = false
    ): Boolean = rawGestureCoordinator.updateSubscription(
        owner = owner,
        single = single,
        double = double,
        triple = triple,
        long = long
    )

    /**
     * Acquires the exclusive lease on the AirPods `MICROPHONE_STREAM` (`0x58`) channel for [owner]
     * (`"wav_recorder"` or `"live_translation"`).
     */
    suspend fun acquireMicStream(owner: String): MicStreamAcquireResult =
        micStreamCoordinator.acquire(owner)

    /**
     * Releases the `MICROPHONE_STREAM` (`0x58`) lease only if [owner] is the active lease holder.
     */
    suspend fun releaseMicStream(owner: String, sendStopPacket: Boolean = true): Boolean =
        micStreamCoordinator.release(owner, sendStopPacket)

    fun currentMicStreamOwner(): String? = micStreamCoordinator.currentOwner()

    suspend fun disconnectForHandoff(): ProfileResult = connectMutex.withLock {
        reconciler.setHandoffSuppressed(true)
        synchronized(handoffSuppressionLock) {
            handoffSuppressionJob?.cancel()
            lateinit var thisJob: Job
            thisJob = engineScope.launch(start = CoroutineStart.LAZY) {
                delay(HANDOFF_SUPPRESSION_COOLDOWN_MS)
                val shouldClear = synchronized(handoffSuppressionLock) {
                    if (handoffSuppressionJob === thisJob) {
                        handoffSuppressionJob = null
                        true
                    } else {
                        false
                    }
                }
                if (shouldClear) {
                    reconciler.setHandoffSuppressed(false)
                }
            }
            handoffSuppressionJob = thisJob
            thisJob.start()
        }
        stateMachine.disconnect()
        earController.reset()
        val device = findTargetAirPodsDevice(reconciler.snapshot.value.targetMac)
            ?: return@withLock ProfileResult.Failed("Target AirPods device not paired")
        val result = profileDriver.disconnectAudio(device)
        reconciler.setProfileDriverTier(profileDriver.currentTier())
        result
    }

    suspend fun connectForHandoff(): ProfileResult {
        synchronized(handoffSuppressionLock) {
            handoffSuppressionJob?.cancel()
            handoffSuppressionJob = null
        }
        reconciler.setHandoffSuppressed(false)
        return connectInternal(preferredMac = reconciler.snapshot.value.targetMac)
    }

    fun requestCdmAssociation(
        activity: Activity,
        macAddress: String,
        onResult: (Boolean) -> Unit
    ) {
        val cdm = application.getSystemService(CompanionDeviceManager::class.java)
        if (cdm == null) {
            onResult(false)
            return
        }
        val normalized = macAddress.trim().uppercase(Locale.US)
        if (normalized.isNotEmpty()) {
            val existing = findMatchingAssociation(cdm, normalized)
            if (existing != null) {
                observeAssociationPresence(cdm, existing)
                onResult(true)
                return
            }
        }

        val filterBuilder = BluetoothDeviceFilter.Builder()
        if (normalized.isNotEmpty()) {
            filterBuilder.setAddress(normalized)
        }
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filterBuilder.build())
            .setSingleDevice(true)
            .build()

        pendingCdmCallback?.invoke(false)
        pendingCdmLifecycleCleanup?.invoke()
        pendingCdmLifecycleCleanup = null

        val completed = AtomicBoolean(false)
        fun completeOnce(success: Boolean) {
            if (completed.compareAndSet(false, true)) {
                pendingCdmCallback = null
                pendingCdmLifecycleCleanup?.invoke()
                pendingCdmLifecycleCleanup = null
                onResult(success)
            }
        }

        pendingCdmCallback = ::completeOnce

        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                observeAssociationPresence(cdm, associationInfo)
                completeOnce(true)
            }

            override fun onAssociationPending(intentSender: IntentSender) {
                registerResumeFallback(activity, cdm, normalized, ::completeOnce)
                try {
                    @Suppress("DEPRECATION")
                    activity.startIntentSenderForResult(
                        intentSender,
                        CDM_ASSOCIATION_REQUEST_CODE,
                        null,
                        0,
                        0,
                        0
                    )
                } catch (_: Throwable) {
                    completeOnce(false)
                }
            }

            override fun onFailure(error: CharSequence?) {
                completeOnce(false)
            }
        }

        try {
            cdm.associate(request, ContextCompat.getMainExecutor(application), callback)
        } catch (_: Throwable) {
            completeOnce(false)
        }
    }

    fun handleCdmAssociationResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != CDM_ASSOCIATION_REQUEST_CODE) return
        val callback = pendingCdmCallback ?: return
        if (resultCode != Activity.RESULT_OK) {
            callback(false)
            return
        }
        val cdm = application.getSystemService(CompanionDeviceManager::class.java)
        val association = data?.getParcelableExtra(
            CompanionDeviceManager.EXTRA_ASSOCIATION,
            AssociationInfo::class.java
        )
        if (cdm != null && association != null) {
            observeAssociationPresence(cdm, association)
            callback(true)
            return
        }
        val fallbackMac = reconciler.snapshot.value.targetMac.orEmpty()
        val matched = if (cdm != null) findMatchingAssociation(cdm, fallbackMac) else null
        if (cdm != null && matched != null) {
            observeAssociationPresence(cdm, matched)
            callback(true)
        } else {
            val hasAny = cdm != null && runCatching { cdm.myAssociations.isNotEmpty() }.getOrDefault(false)
            callback(hasAny)
        }
    }

    @SuppressLint("MissingPermission")
    fun ensureCdmPresenceObservation() {
        val cdm = application.getSystemService(CompanionDeviceManager::class.java) ?: return
        val associations = runCatching { cdm.myAssociations }.getOrDefault(emptyList())
        if (associations.isEmpty()) return

        val bondedMacs = if (hasBluetoothConnectPermission()) {
            runCatching { bluetoothAdapter?.bondedDevices.orEmpty() }
                .getOrDefault(emptySet())
                .mapNotNull { it.address?.uppercase(Locale.US) }
                .toSet()
        } else {
            emptySet()
        }
        val targetMac = reconciler.snapshot.value.targetMac?.uppercase(Locale.US)
        val hasValidBondedAssoc = bondedMacs.isNotEmpty() && associations.any { assoc ->
            val mac = assoc.deviceMacAddress?.toString()?.uppercase(Locale.US)
            mac != null && (mac == targetMac || mac in bondedMacs)
        }

        for (assoc in associations) {
            val mac = assoc.deviceMacAddress?.toString()?.uppercase(Locale.US)
            val isStaleGhost = hasValidBondedAssoc && (mac == null || (mac != targetMac && mac !in bondedMacs))
            if (isStaleGhost) {
                pruneStaleCdmAssociation(cdm, assoc)
            } else {
                observeAssociationPresence(cdm, assoc)
            }
        }
    }

    fun hasCdmAssociation(macAddress: String? = reconciler.snapshot.value.targetMac): Boolean {
        val cdm = application.getSystemService(CompanionDeviceManager::class.java) ?: return false
        val associations = runCatching { cdm.myAssociations }.getOrDefault(emptyList())
        if (associations.isEmpty()) return false
        val target = macAddress?.trim()?.uppercase(Locale.US)
        if (target.isNullOrEmpty()) return true
        return associations.any {
            it.deviceMacAddress?.toString()?.uppercase(Locale.US) == target
        }
    }

    internal fun onCompanionDeviceAppeared(
        macAddress: String?,
        isBluetoothConnected: Boolean = false
    ) {
        val normalized = macAddress?.trim()?.uppercase(Locale.US)
        val matchedDevice = if (!normalized.isNullOrEmpty()) {
            findTargetAirPodsDevice(normalized)
        } else {
            findTargetAirPodsDevice()
        }
        if (matchedDevice != null && reconciler.snapshot.value.targetMac == null) {
            setTargetFromDevice(matchedDevice)
        } else if (!normalized.isNullOrEmpty() && reconciler.snapshot.value.targetMac == null) {
            reconciler.setTargetDevice(normalized, reconciler.snapshot.value.targetName)
        }
        bleScanner.setTargetMacHint(reconciler.snapshot.value.targetMac ?: normalized)

        if (isBluetoothConnected) {
            // CDM EVENT_BT_CONNECTED uses a direct binder callback that often beats the ordered
            // ACTION_ACL_CONNECTED broadcast by 20-50ms. Trigger the ACL fast-path immediately and
            // NEVER boost BLE to LOW_LATENCY here (which contends with Classic A2DP/L2CAP radio).
            if (matchedDevice != null) {
                onBluetoothAclConnected(matchedDevice)
            }
            return
        }

        if (!autoConnectEnabled) {
            syncConnectedA2dpIfNeeded()
            return
        }

        val phase = stateMachine.connectionPhase.value
        if (phase == ConnectionPhase.DISCONNECTED) {
            stateMachine.onBleNearby()
        }
        if (phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.BLE_NEARBY) {
            triggerPresenceScanBoost(durationMs = CDM_PRESENCE_BOOST_MS)
        }
        syncConnectedA2dpIfNeeded()
    }

    internal fun onCompanionDeviceDisappeared(macAddress: String?) {
        val target = reconciler.snapshot.value.targetMac
        if (macAddress != null && target != null && !macAddress.equals(target, ignoreCase = true)) {
            return
        }
        reconciler.onBleTick()
    }

    internal fun onBluetoothAclConnected(device: BluetoothDevice?) {
        if (device == null || !isTargetOrAirPodsDevice(device)) return
        setTargetFromDevice(device)
        if (reconciler.snapshot.value.isHandoffSuppressed) {
            logAutoConnect("ACL connected ignored (handoff suppressed): ${device.address}")
            return
        }
        // AirPods Pro 3 frequently initiate a bare Classic ACL on lid open without bringing up
        // A2DP/HFP on their own. Fire audio profile connect FIRST so A2DP/HFP enters the HCI
        // queue ahead of L2CAP 0x1001, then start AACP immediately in parallel.
        if (autoConnectEnabled && !reconciler.isManualDisconnectSuppressed()) {
            logAutoConnect("ACL connected -> fast-attaching audio + AACP for ${device.address}")
            val launched = launchAutoConnectWithRetry(device.address, reason = REASON_ACL_CONNECTED)
            if (!launched) {
                startAacpSessionIfIdle(device)
            }
        } else {
            logAutoConnect("ACL connected -> audio auto-connect skipped (enabled=$autoConnectEnabled, manualSuppressed=${reconciler.isManualDisconnectSuppressed()})")
            startAacpSessionIfIdle(device)
        }
    }

    internal fun onBluetoothAclDisconnected(device: BluetoothDevice?) {
        if (device == null || !isTargetOrAirPodsDevice(device)) return
        synchronized(autoConnectLock) {
            autoConnectJob?.cancel()
            autoConnectJob = null
        }
        val phase = stateMachine.connectionPhase.value
        if (phase != ConnectionPhase.DISCONNECTED && phase != ConnectionPhase.BLE_NEARBY) {
            stateMachine.disconnect()
            earController.reset()
        }
    }

    internal fun onProfileConnectionStateChanged(profile: Int, state: Int, device: BluetoothDevice?) {
        if (device == null || !isTargetOrAirPodsDevice(device)) return
        if (state == BluetoothProfile.STATE_CONNECTED && profile == BluetoothProfile.A2DP) {
            setTargetFromDevice(device)
            if (!reconciler.snapshot.value.isHandoffSuppressed) {
                startAacpSessionIfIdle(device)
                reopenUnansweredAacpSession(device)
            }
        }
    }

    private fun reopenUnansweredAacpSession(device: BluetoothDevice) {
        val adapter = bluetoothAdapter ?: return
        stateMachine.restartSessionIfHandshakeUnanswered { L2capAacpTransport(adapter, device) }
    }

    internal fun onBluetoothAdapterStateChanged(state: Int) {
        when (state) {
            BluetoothAdapter.STATE_TURNING_OFF,
            BluetoothAdapter.STATE_OFF -> {
                bleScanner.stopScan()
                stateMachine.disconnect()
                earController.reset()
            }

            BluetoothAdapter.STATE_ON -> {
                syncBleScanState()
                syncConnectedA2dpIfNeeded()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun listBondedAirPodsDevices(): List<BluetoothDevice> {
        if (!hasBluetoothConnectPermission()) return emptyList()
        val adapter = bluetoothAdapter ?: return emptyList()
        val bonded = try {
            adapter.bondedDevices
        } catch (_: SecurityException) {
            return emptyList()
        } ?: return emptyList()

        val currentTarget = reconciler.snapshot.value.targetMac
        return bonded.filter { device ->
            hasAacpUuid(device) ||
                (currentTarget != null && device.address.equals(currentTarget, ignoreCase = true))
        }.sortedByDescending { hasAacpUuid(it) }
    }

    fun selectTargetDevice(mac: String, name: String) {
        val normalized = mac.trim().uppercase(Locale.US)
        if (normalized.isEmpty()) return
        reconciler.setTargetDevice(normalized, name)
        bleScanner.setTargetMacHint(normalized)
    }

    fun dismissErrorBanner() {
        reconciler.setErrorBanner(null)
    }

    @SuppressLint("MissingPermission")
    fun findTargetAirPodsDevice(preferredMac: String? = null): BluetoothDevice? {
        if (!hasBluetoothConnectPermission()) return null
        val adapter = bluetoothAdapter ?: return null
        val bonded = try {
            adapter.bondedDevices
        } catch (_: SecurityException) {
            return null
        } ?: return null

        val normalizedPreferred = preferredMac?.trim()?.uppercase(Locale.US)
        if (!normalizedPreferred.isNullOrEmpty()) {
            bonded.firstOrNull { it.address.equals(normalizedPreferred, ignoreCase = true) }?.let {
                return it
            }
        }

        val currentTarget = reconciler.snapshot.value.targetMac
        if (!currentTarget.isNullOrEmpty()) {
            bonded.firstOrNull { it.address.equals(currentTarget, ignoreCase = true) }?.let {
                return it
            }
        }

        return bonded.firstOrNull { hasAacpUuid(it) }
    }

    private fun observeStateMachine() {
        engineScope.launch {
            stateMachine.connectionPhase.collect { phase ->
                autoConnectTraceLog.record("Phase -> $phase")
                reconciler.onConnectionPhaseChanged(phase)
                if (phase == ConnectionPhase.CONNECTING_AUDIO ||
                    phase == ConnectionPhase.CONNECTING_AACP ||
                    phase == ConnectionPhase.HANDSHAKING ||
                    phase == ConnectionPhase.READY
                ) {
                    synchronized(scanPriorityLock) {
                        presenceBoostJob?.cancel()
                        presenceBoostJob = null
                        presenceBoostActive = false
                    }
                }
                syncBleScanState()
                when (phase) {
                    ConnectionPhase.DISCONNECTED -> {
                        earController.reset()
                        dynamicEndOfChargeGuard.onConnectionLost()
                    }
                    ConnectionPhase.READY -> rawGestureCoordinator.syncCurrent()
                    else -> Unit
                }
            }
        }
        engineScope.launch {
            stateMachine.events.collect { event ->
                reconciler.onAacpEvent(event)
                if (event is AacpEvent.ControlCommandReceived &&
                    event.command.id == ControlId.DYNAMIC_END_OF_CHARGE
                ) {
                    onDynamicEndOfChargeReported(event.command.value)
                }
                if (event is AacpEvent.ControlCommandReceived &&
                    event.command.id == ControlId.LISTENING_MODE
                ) {
                    val mode = ListeningMode.fromWireByte(event.command.value.getOrElse(0) { 0 })
                    val snap = reconciler.snapshot.value
                    val bothInEar = snap.leftPlacement == com.fenix.apods.protocol.model.EarPlacement.IN_EAR &&
                        snap.rightPlacement == com.fenix.apods.protocol.model.EarPlacement.IN_EAR
                    if ((mode == ListeningMode.ANC || mode == ListeningMode.ADAPTIVE) &&
                        !snap.oneBudAnc &&
                        !bothInEar
                    ) {
                        // AirPods switched to ANC/Adaptive with One-Bud ANC off -> both buds are
                        // physically in ear, so request a fresh state sync in case rapid reinsert
                        // during primary-bud handoff dropped the 0x06 (00 00) notification.
                        val nowMs = monotonicClock.elapsedRealtimeMs()
                        val prevMs = lastEarResyncElapsedMs.get()
                        if (prevMs == Long.MIN_VALUE || (nowMs - prevMs) >= EAR_RESYNC_COOLDOWN_MS) {
                            if (lastEarResyncElapsedMs.compareAndSet(prevMs, nowMs)) {
                                stateMachine.sendFireAndForget(AacpPacketCodec.encodeRequestNotifications())
                            }
                        }
                    }
                }
                if (event is AacpEvent.MagicKeys) {
                    val mac = reconciler.snapshot.value.targetMac
                    if (!mac.isNullOrEmpty() && (event.irk != null || event.encKey != null)) {
                        try {
                            keyStore.saveMagicKeys(mac, event.irk, event.encKey)
                            bleScanner.refreshKeys()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Never let KeyStore/DataStore errors kill the AACP event collector.
                        }
                    }
                }
            }
        }
    }

    private fun observeReconcilerEffects() {
        engineScope.launch {
            reconciler.effects.collect { effect ->
                when (effect) {
                    is ReconcilerEffect.EarPlacementChanged -> {
                        earController.onEarPlacementChanged(
                            left = effect.left,
                            right = effect.right,
                            policy = earDetectionPolicy
                        )
                        val worn = effect.left == com.fenix.apods.protocol.model.EarPlacement.IN_EAR ||
                            effect.right == com.fenix.apods.protocol.model.EarPlacement.IN_EAR
                        val mac = reconciler.snapshot.value.targetMac
                        if (worn &&
                            !mac.isNullOrEmpty() &&
                            autoConnectEnabled &&
                            !reconciler.snapshot.value.isHandoffSuppressed &&
                            !reconciler.isManualDisconnectSuppressed()
                        ) {
                            launchAutoConnectWithRetry(mac, reason = "aacp_in_ear")
                        }
                    }

                    is ReconcilerEffect.ConversationLevelChanged -> {
                        if (reconciler.snapshot.value.conversationAwarenessEnabled) {
                            earController.onConversationLevelChanged(effect.level)
                        }
                    }

                    ReconcilerEffect.SleepDetected -> {
                        if (reconciler.snapshot.value.sleepDetectionEnabled) {
                            earController.onSleepDetected()
                        }
                    }

                    is ReconcilerEffect.TriggerAutoConnect -> {
                        if (autoConnectEnabled && !reconciler.snapshot.value.isHandoffSuppressed) {
                            logAutoConnect("BLE/Reconciler trigger (${effect.reason}) -> ${effect.mac}")
                            if (!launchAutoConnectWithRetry(effect.mac, effect.reason)) {
                                logAutoConnect("Trigger (${effect.reason}) skipped: a connect attempt is already running")
                            }
                        } else {
                            logAutoConnect(
                                "Trigger (${effect.reason}) skipped: " +
                                    if (!autoConnectEnabled) "auto-connect is off in Settings" else "handoff hold"
                            )
                        }
                    }

                    is ReconcilerEffect.ShowCasePopup -> Unit
                }
            }
        }
    }

    private suspend fun connectInternal(preferredMac: String?): ProfileResult = connectMutex.withLock {
        if (reconciler.snapshot.value.isHandoffSuppressed) {
            return@withLock ProfileResult.Failed("Auto-connect suppressed during handoff")
        }
        val adapter = bluetoothAdapter ?: return@withLock ProfileResult.Failed("Bluetooth adapter unavailable")
        val device = findTargetAirPodsDevice(preferredMac)
            ?: return@withLock ProfileResult.Failed("No paired AirPods Pro 3 device found")

        setTargetFromDevice(device)
        val result = runConnectOrAttachAudio(
            stateMachine = stateMachine,
            reconciler = reconciler,
            isAudioConnected = { profileDriver.isAudioConnected(device) },
            connectAudio = { profileDriver.connectAudio(device) },
            currentTier = { profileDriver.currentTier() },
            transportFactory = { L2capAacpTransport(adapter, device) }
        )
        logAutoConnect("connectInternal(${device.address}) phase=${stateMachine.connectionPhase.value} -> $result")
        return@withLock result
    }

    private fun startAacpSessionIfIdle(device: BluetoothDevice) {
        val adapter = bluetoothAdapter ?: return
        val phase = stateMachine.connectionPhase.value
        if (phase == ConnectionPhase.DISCONNECTED ||
            phase == ConnectionPhase.BLE_NEARBY ||
            phase == ConnectionPhase.CONNECTING_AUDIO
        ) {
            stateMachine.startSession { L2capAacpTransport(adapter, device) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun syncConnectedA2dpIfNeeded() {
        if (!hasBluetoothConnectPermission()) return
        val adapter = bluetoothAdapter ?: return
        val target = findTargetAirPodsDevice() ?: return
        val isA2dpConnected = try {
            adapter.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothAdapter.STATE_CONNECTED
        } catch (_: SecurityException) {
            false
        }
        if (isA2dpConnected && isDeviceConnected(target) && !reconciler.snapshot.value.isHandoffSuppressed) {
            startAacpSessionIfIdle(target)
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun syncInitialBondedTarget() {
        if (!reconciler.snapshot.value.targetMac.isNullOrEmpty()) return
        val keys = runCatching { keyStore.getAllKeys() }.getOrDefault(emptyMap())
        if (!reconciler.snapshot.value.targetMac.isNullOrEmpty()) return
        val firstMac = keys.keys.firstOrNull()
        val device = findTargetAirPodsDevice(firstMac)
        if (device != null) {
            setTargetFromDevice(device)
        } else if (firstMac != null) {
            reconciler.setTargetDevice(firstMac, reconciler.snapshot.value.targetName)
        }
    }

    @SuppressLint("MissingPermission")
    private fun setTargetFromDevice(device: BluetoothDevice) {
        if (!hasBluetoothConnectPermission()) return
        val mac = device.address ?: return
        val name = try {
            device.name ?: reconciler.snapshot.value.targetName
        } catch (_: SecurityException) {
            reconciler.snapshot.value.targetName
        }
        reconciler.setTargetDevice(mac, name)
        bleScanner.setTargetMacHint(mac)
    }

    @SuppressLint("MissingPermission")
    private fun isTargetOrAirPodsDevice(device: BluetoothDevice): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val currentTarget = reconciler.snapshot.value.targetMac
        if (currentTarget != null && device.address.equals(currentTarget, ignoreCase = true)) {
            return true
        }
        return hasAacpUuid(device)
    }

    @SuppressLint("MissingPermission")
    private fun hasAacpUuid(device: BluetoothDevice): Boolean {
        if (!hasBluetoothConnectPermission()) return false
        val uuids = try {
            device.uuids
        } catch (_: SecurityException) {
            null
        } ?: return false
        return uuids.any { parcelUuid ->
            parcelUuid.uuid.toString().equals(AacpOpcodes.UUID_AACP, ignoreCase = true)
        }
    }

    private fun isTargetAclConnected(): Boolean {
        val device = findTargetAirPodsDevice(reconciler.snapshot.value.targetMac) ?: return false
        return isDeviceConnected(device)
    }

    private fun isDeviceConnected(device: BluetoothDevice): Boolean = try {
        val method = BluetoothDevice::class.java.getMethod("isConnected")
        method.isAccessible = true
        (method.invoke(device) as? Boolean) == true
    } catch (_: Throwable) {
        false
    }

    private fun hasBluetoothConnectPermission(): Boolean =
        ContextCompat.checkSelfPermission(application, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    private suspend fun setConfigBoolControl(
        label: String,
        id: ControlId,
        enabled: Boolean,
        preflight: (() -> ByteArray)? = null
    ): CommandResult {
        val wireValue = byteArrayOf(if (enabled) 0x01 else 0x02)
        val result = stateMachine.sendConfigControl(id, wireValue, preflight = preflight)
        if (result is CommandResult.Confirmed) {
            reconciler.setErrorBanner(null)
        } else {
            reconciler.setErrorBanner(formatCommandError(label, result))
        }
        return result
    }

    private suspend fun setConfigIntControl(
        label: String,
        id: ControlId,
        value: Int,
        preflight: (() -> ByteArray)? = null
    ): CommandResult {
        val wireValue = byteArrayOf(
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            ((value ushr 16) and 0xFF).toByte(),
            ((value ushr 24) and 0xFF).toByte()
        )
        val result = stateMachine.sendConfigControl(id, wireValue, preflight = preflight)
        if (result is CommandResult.Confirmed) {
            reconciler.setErrorBanner(null)
        } else {
            reconciler.setErrorBanner(formatCommandError(label, result))
        }
        return result
    }

    private fun formatCommandError(label: String, result: CommandResult): String = when (result) {
        CommandResult.TimedOut -> "$label timed out waiting for AirPods confirmation"
        is CommandResult.TransportError -> "$label failed: ${result.reason}"
        is CommandResult.Confirmed -> ""
    }

    private fun findMatchingAssociation(
        cdm: CompanionDeviceManager,
        normalizedMac: String
    ): AssociationInfo? {
        val associations = runCatching { cdm.myAssociations }.getOrDefault(emptyList())
        return if (normalizedMac.isEmpty()) {
            associations.firstOrNull()
        } else {
            associations.firstOrNull {
                it.deviceMacAddress?.toString()?.uppercase(Locale.US) == normalizedMac
            }
        }
    }

    private fun pruneStaleCdmAssociation(
        cdm: CompanionDeviceManager,
        association: AssociationInfo
    ) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val req = ObservingDevicePresenceRequest.Builder()
                    .setAssociationId(association.id)
                    .build()
                runCatching { cdm.stopObservingDevicePresence(req) }
            }
            cdm.disassociate(association.id)
        } catch (_: Throwable) {
            // Best-effort cleanup of stale non-bonded CDM association.
        }
    }

    private fun observeAssociationPresence(
        cdm: CompanionDeviceManager,
        association: AssociationInfo
    ) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                val req = ObservingDevicePresenceRequest.Builder()
                    .setAssociationId(association.id)
                    .build()
                cdm.startObservingDevicePresence(req)
            } else {
                val mac = association.deviceMacAddress?.toString() ?: return
                @Suppress("DEPRECATION")
                cdm.startObservingDevicePresence(mac)
            }
        } catch (_: Throwable) {
            // Presence already observed or permission/association unavailable.
        }
    }

    private fun registerResumeFallback(
        targetActivity: Activity,
        cdm: CompanionDeviceManager,
        normalizedMac: String,
        completeOnce: (Boolean) -> Unit
    ) {
        pendingCdmLifecycleCleanup?.invoke()
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            private var sawPause = false

            override fun onActivityPaused(activity: Activity) {
                if (activity === targetActivity) {
                    sawPause = true
                }
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity !== targetActivity || !sawPause) return
                val matched = findMatchingAssociation(cdm, normalizedMac)
                if (matched != null) {
                    observeAssociationPresence(cdm, matched)
                    completeOnce(true)
                } else {
                    completeOnce(false)
                }
            }

            override fun onActivityDestroyed(activity: Activity) {
                if (activity === targetActivity) {
                    completeOnce(false)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        application.registerActivityLifecycleCallbacks(callbacks)
        pendingCdmLifecycleCleanup = {
            application.unregisterActivityLifecycleCallbacks(callbacks)
        }
    }

    private fun computeDesiredScanPriority(): BleScanPriority? =
        synchronized(scanPriorityLock) { computeDesiredScanPriorityLocked() }

    private fun computeDesiredScanPriorityLocked(): BleScanPriority? = desiredBleScanPriority(
        phase = stateMachine.connectionPhase.value,
        autoConnectEnabled = _autoConnectEnabled,
        radarHighPriorityRequested = radarHighPriorityRequested,
        appForegroundActive = appForegroundActive,
        presenceBoostActive = presenceBoostActive,
        screenInteractive = screenInteractive
    )

    private fun syncBleScanState() {
        val desired = computeDesiredScanPriority()
        if (desired == null) {
            bleScanner.stopScan()
        } else if (monitoringActive || synchronized(scanPriorityLock) { radarHighPriorityRequested || appForegroundActive }) {
            bleScanner.startScan(desired)
        }
    }

    private fun triggerPresenceScanBoost(durationMs: Long = CDM_PRESENCE_BOOST_MS) {
        if (!_autoConnectEnabled) return
        synchronized(scanPriorityLock) {
            presenceBoostActive = true
            presenceBoostJob?.cancel()
            lateinit var thisJob: Job
            thisJob = engineScope.launch(start = CoroutineStart.LAZY) {
                delay(durationMs)
                synchronized(scanPriorityLock) {
                    if (presenceBoostJob === thisJob) {
                        presenceBoostJob = null
                        presenceBoostActive = false
                    }
                }
                syncBleScanState()
            }
            presenceBoostJob = thisJob
            thisJob.start()
        }
        syncBleScanState()
    }

    private fun launchAutoConnectWithRetry(mac: String, reason: String): Boolean {
        synchronized(autoConnectLock) {
            if (autoConnectJob?.isActive == true) return false
            lateinit var thisJob: Job
            thisJob = engineScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val first = connectInternal(preferredMac = mac)
                    if (first is ProfileResult.Failed &&
                        autoConnectEnabled &&
                        !reconciler.snapshot.value.isHandoffSuppressed
                    ) {
                        // AirPods BLE 0x07 lid-open fires ~100ms before Classic BR/EDR finishes
                        // waking up; retry once after a short settle delay if still open/in-ear.
                        delay(AUTO_CONNECT_WAKEUP_RETRY_MS)
                        val snap = reconciler.snapshot.value
                        val phaseEligible = snap.connectionPhase == ConnectionPhase.DISCONNECTED ||
                            snap.connectionPhase == ConnectionPhase.BLE_NEARBY ||
                            snap.connectionPhase == ConnectionPhase.CONNECTING_AACP ||
                            snap.connectionPhase == ConnectionPhase.HANDSHAKING ||
                            snap.connectionPhase == ConnectionPhase.READY
                        val stillEligible = autoConnectEnabled &&
                            !snap.isHandoffSuppressed &&
                            !reconciler.isManualDisconnectSuppressed() &&
                            phaseEligible &&
                            (snap.lidOpen ||
                                reason == "ear_detected" ||
                                reason == "aacp_in_ear" ||
                                reason == "link_dropout" ||
                                reason == REASON_ACL_CONNECTED)
                        if (stillEligible) {
                            logAutoConnect("Retrying audio connect ($reason) for $mac")
                            connectInternal(preferredMac = mac)
                        }
                    }
                } finally {
                    synchronized(autoConnectLock) {
                        if (autoConnectJob === thisJob) {
                            autoConnectJob = null
                        }
                    }
                }
            }
            autoConnectJob = thisJob
            thisJob.start()
            return true
        }
    }

    private fun logAutoConnect(message: String) {
        autoConnectTraceLog.record(message)
    }

    companion object {
        private const val LAST_KNOWN_PREFS = "apods_last_known"
        private const val KEY_CASE_LEVEL = "case_level"
        private const val KEY_CASE_STATUS = "case_status"
        private const val KEY_DEOC_REPORTED = "deoc_reported"
        private const val KEY_DEOC_WANTED = "deoc_wanted"
        private const val KEY_AUTO_CONNECT_ENABLED = "auto_connect_enabled"
        private const val CHARGE_TAG: String = "ApodsCharge"
        private const val DEOC_RESTORE_READY_TIMEOUT_MS: Long = 15_000L
        const val CDM_ASSOCIATION_REQUEST_CODE: Int = 9401
        private const val AUTO_CONNECT_TAG: String = "ApodsAutoConnect"
        private const val REASON_ACL_CONNECTED: String = "acl_connected"
        private const val HANDOFF_SUPPRESSION_COOLDOWN_MS: Long = 15_000L
        private const val MANUAL_DISCONNECT_SUPPRESS_MS: Long = 10_000L
        private const val CDM_PRESENCE_BOOST_MS: Long = 8_000L
        private const val AUTO_CONNECT_WAKEUP_RETRY_MS: Long = 450L
        private const val HANDSHAKE_PACING_DELAY_MS: Long = 120L
        private const val EAR_RESYNC_COOLDOWN_MS: Long = 2_000L
        private val FAST_AACP_RECONNECT_DELAYS_MS: List<Long> = listOf(250L, 600L, 1_500L)

        @Volatile
        private var instance: ApodsEngine? = null

        fun getInstance(application: Application): ApodsEngine {
            return instance ?: synchronized(this) {
                instance ?: ApodsEngine(application).also { instance = it }
            }
        }

        fun getInstance(context: Context): ApodsEngine =
            getInstance(context.applicationContext as Application)
    }
}

/**
 * Thread-safe coordinator merging `RAW_GESTURES_CONFIG` (`0x39`) stem-press bitmasks across
 * independent feature owners (`"camera_remote"`, `"live_translation"`) without cross-module coupling.
 */
class RawGestureConfigCoordinator(
    private val sendPacket: suspend (ByteArray) -> Boolean
) {
    data class Mask(
        val single: Boolean = false,
        val double: Boolean = false,
        val triple: Boolean = false,
        val long: Boolean = false
    ) {
        val isEmpty: Boolean
            get() = !single && !double && !triple && !long
    }

    private val mutex = Mutex()
    private val owners = LinkedHashMap<String, Mask>()

    suspend fun updateSubscription(
        owner: String,
        single: Boolean = false,
        double: Boolean = false,
        triple: Boolean = false,
        long: Boolean = false
    ): Boolean = mutex.withLock {
        val mask = Mask(single = single, double = double, triple = triple, long = long)
        synchronized(owners) {
            if (mask.isEmpty) {
                owners.remove(owner)
            } else {
                owners[owner] = mask
            }
        }
        sendMergedLocked()
    }

    suspend fun syncCurrent(): Boolean = mutex.withLock {
        val hasOwners = synchronized(owners) { owners.isNotEmpty() }
        if (!hasOwners) return@withLock true
        sendMergedLocked()
    }

    fun currentMergedMask(): Mask = synchronized(owners) {
        mergeLocked()
    }

    private suspend fun sendMergedLocked(): Boolean {
        val merged = synchronized(owners) { mergeLocked() }
        val packet = AacpPacketCodec.encodeRawGesturesConfig(
            single = merged.single,
            double = merged.double,
            triple = merged.triple,
            long = merged.long
        )
        return sendPacket(packet)
    }

    private fun mergeLocked(): Mask = Mask(
        single = owners.values.any { it.single },
        double = owners.values.any { it.double },
        triple = owners.values.any { it.triple },
        long = owners.values.any { it.long }
    )
}

sealed interface MicStreamAcquireResult {
    data object Acquired : MicStreamAcquireResult
    data class HeldByOther(val activeOwner: String) : MicStreamAcquireResult
    data object TransportFailed : MicStreamAcquireResult
}

/**
 * Thread-safe exclusive lease coordinator arbitrating the shared AirPods `MICROPHONE_STREAM`
 * (`0x58`) channel between independent feature owners (`"wav_recorder"`, `"live_translation"`).
 */
class MicStreamLeaseCoordinator(
    private val sendPacket: suspend (ByteArray) -> Boolean
) {
    private val mutex = Mutex()

    @Volatile
    private var activeOwner: String? = null

    fun currentOwner(): String? = activeOwner

    suspend fun acquire(owner: String): MicStreamAcquireResult = mutex.withLock {
        require(owner.isNotBlank()) { "Mic stream owner must not be blank" }
        val existing = activeOwner
        if (existing != null && existing != owner) {
            return@withLock MicStreamAcquireResult.HeldByOther(existing)
        }
        if (existing == owner) {
            return@withLock MicStreamAcquireResult.Acquired
        }
        val sent = sendPacket(MicrophoneFrameParser.encodeStartStream())
        if (sent) {
            activeOwner = owner
            MicStreamAcquireResult.Acquired
        } else {
            MicStreamAcquireResult.TransportFailed
        }
    }

    suspend fun release(owner: String, sendStopPacket: Boolean = true): Boolean = mutex.withLock {
        val existing = activeOwner
        if (existing != owner) {
            return@withLock false
        }
        activeOwner = null
        if (sendStopPacket) {
            sendPacket(MicrophoneFrameParser.encodeStopStream())
        } else {
            true
        }
    }
}

internal suspend fun runConnectOrAttachAudio(
    stateMachine: ConnectionStateMachine,
    reconciler: ApodsStateReconciler,
    isAudioConnected: suspend () -> Boolean,
    connectAudio: suspend () -> ProfileResult,
    currentTier: () -> ProfileDriverTier,
    transportFactory: () -> AacpTransport
): ProfileResult {
    val currentPhase = stateMachine.connectionPhase.value
    if (currentPhase == ConnectionPhase.READY ||
        currentPhase == ConnectionPhase.HANDSHAKING ||
        currentPhase == ConnectionPhase.CONNECTING_AACP
    ) {
        if (isAudioConnected()) {
            return ProfileResult.Connected(currentTier())
        }
        val audioResult = connectAudio()
        reconciler.setProfileDriverTier(currentTier())
        when (audioResult) {
            is ProfileResult.Connected -> reconciler.setErrorBanner(null)
            ProfileResult.NeedsUserPrompt -> {
                reconciler.setErrorBanner("Enable Companion Device pairing or Shizuku to auto-connect audio")
            }
            is ProfileResult.Failed -> reconciler.setErrorBanner(audioResult.reason)
            is ProfileResult.Disconnected -> Unit
        }
        return audioResult
    }

    return runAudioConnectAttempt(
        stateMachine = stateMachine,
        reconciler = reconciler,
        connectAudio = connectAudio,
        currentTier = currentTier,
        transportFactory = transportFactory
    )
}

internal suspend fun runAudioConnectAttempt(
    stateMachine: ConnectionStateMachine,
    reconciler: ApodsStateReconciler,
    connectAudio: suspend () -> ProfileResult,
    currentTier: () -> ProfileDriverTier,
    transportFactory: () -> AacpTransport
): ProfileResult {
    stateMachine.onConnectingAudio()
    val result = connectAudio()
    reconciler.setProfileDriverTier(currentTier())

    when (result) {
        is ProfileResult.Connected -> {
            reconciler.setErrorBanner(null)
            stateMachine.startSessionIfIdle(transportFactory)
        }

        ProfileResult.NeedsUserPrompt -> {
            reconciler.setErrorBanner("Enable Companion Device pairing or Shizuku to auto-connect audio")
            stateMachine.disconnect()
        }

        is ProfileResult.Failed -> {
            reconciler.setErrorBanner(result.reason)
            stateMachine.disconnect()
        }

        is ProfileResult.Disconnected -> {
            stateMachine.disconnect()
        }
    }
    return result
}

/**
 * BLE scan priority for the current state, or `null` when BLE scanning should stay completely off
 * to save battery.
 *
 * - Find My proximity radar always gets `HIGH_ACCURACY` while open.
 * - While connecting or connected over Classic Bluetooth + AACP, BLE scanning is stopped (`null`)
 *   because L2CAP AACP already delivers battery, ear detection, ANC, HR, gestures, and mic.
 * - When `autoConnectEnabled` is `false` (manual-connect mode), BLE scanning is completely off
 *   in the background and only runs at `BALANCED` while the Apods UI is actively open.
 * - When `autoConnectEnabled` is `true`, BLE scans at `HIGH_ACCURACY` only while the app is open
 *   or during a brief CDM presence boost, `BALANCED` with the screen on, and `LOW_POWER` with the
 *   screen off.
 */
internal fun desiredBleScanPriority(
    phase: ConnectionPhase,
    autoConnectEnabled: Boolean = false,
    radarHighPriorityRequested: Boolean,
    appForegroundActive: Boolean,
    presenceBoostActive: Boolean,
    screenInteractive: Boolean
): BleScanPriority? {
    if (radarHighPriorityRequested) return BleScanPriority.HIGH_ACCURACY
    if (phase == ConnectionPhase.CONNECTING_AUDIO ||
        phase == ConnectionPhase.CONNECTING_AACP ||
        phase == ConnectionPhase.HANDSHAKING ||
        phase == ConnectionPhase.READY
    ) {
        return null
    }
    if (!autoConnectEnabled) {
        return if (appForegroundActive) BleScanPriority.BALANCED else null
    }
    return when {
        appForegroundActive || presenceBoostActive -> BleScanPriority.HIGH_ACCURACY
        screenInteractive -> BleScanPriority.BALANCED
        else -> BleScanPriority.LOW_POWER
    }
}
