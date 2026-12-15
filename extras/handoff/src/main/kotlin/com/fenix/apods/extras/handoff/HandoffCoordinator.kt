package com.fenix.apods.extras.handoff

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.audio.ProfileResult
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.MonotonicClock
import com.fenix.apods.engine.transport.ConnectionPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

interface HandoffEngineBridge {
    val snapshot: StateFlow<ApodsSnapshot>
    suspend fun disconnectForHandoff(): ProfileResult
    suspend fun connectForHandoff(): ProfileResult
    fun pauseLocalMedia()
    fun isInVoiceCall(): Boolean
}

class AndroidHandoffEngineBridge(
    context: Context,
    private val engine: ApodsEngine
) : HandoffEngineBridge {
    private val appContext = context.applicationContext
    private val audioManager: AudioManager? = appContext.getSystemService(AudioManager::class.java)

    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot

    override suspend fun disconnectForHandoff(): ProfileResult = engine.disconnectForHandoff()

    override suspend fun connectForHandoff(): ProfileResult = engine.connectForHandoff()

    override fun pauseLocalMedia() {
        val am = audioManager ?: return
        runCatching {
            if (am.isMusicActive) {
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
                am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            }
        }
    }

    override fun isInVoiceCall(): Boolean {
        val mode = runCatching { audioManager?.mode ?: AudioManager.MODE_NORMAL }
            .getOrDefault(AudioManager.MODE_NORMAL)
        return mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
    }
}

interface HandoffNotificationBanner {
    fun showMovedToPeer(peerDeviceId: String, peerName: String)
    fun dismissMovedBanner()
}

class AndroidHandoffNotificationBanner(
    context: Context
) : HandoffNotificationBanner {

    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override fun showMovedToPeer(peerDeviceId: String, peerName: String) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)

        val undoIntent = Intent(appContext, HandoffUndoReceiver::class.java).apply {
            action = HandoffUndoReceiver.ACTION_UNDO_HANDOFF
            putExtra(HandoffUndoReceiver.EXTRA_PEER_DEVICE_ID, peerDeviceId)
        }
        val undoPendingIntent = PendingIntent.getBroadcast(
            appContext,
            REQ_UNDO_HANDOFF,
            undoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val launchPendingIntent = appContext.packageManager
            .getLaunchIntentForPackage(appContext.packageName)
            ?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            ?.let { launchIntent ->
                PendingIntent.getActivity(
                    appContext,
                    REQ_OPEN_APP,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
            }

        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_handoff_swap)
            .setContentTitle("AirPods Moved")
            .setContentText("Moved to $peerName")
            .setAutoCancel(true)
            .apply {
                if (launchPendingIntent != null) {
                    setContentIntent(launchPendingIntent)
                }
            }
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(appContext, R.drawable.ic_handoff_swap),
                    "Move Back",
                    undoPendingIntent
                ).build()
            )
            .build()

        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notification permission revoked dynamically.
        }
    }

    override fun dismissMovedBanner() {
        runCatching {
            appContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Quick undo notifications when AirPods move between paired phones"
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "apods_peer_handoff"
        const val CHANNEL_NAME = "AirPods Auto-Handoff"
        const val NOTIFICATION_ID = 4301
        private const val REQ_UNDO_HANDOFF = 5301
        private const val REQ_OPEN_APP = 5302
    }
}

internal object HandoffUndoBridge {
    @Volatile
    var activeCoordinator: HandoffCoordinator? = null
    val receiverScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
}

/**
 * Non-exported receiver invoked by the `"Moved to <PeerName> — [Move Back]"` notification action.
 */
class HandoffUndoReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_UNDO_HANDOFF) return
        val coordinator = HandoffUndoBridge.activeCoordinator ?: return
        val preferredPeerId = intent.getStringExtra(EXTRA_PEER_DEVICE_ID)
        val pendingResult = goAsync()
        HandoffUndoBridge.receiverScope.launch {
            try {
                withTimeoutOrNull(UNDO_RECEIVER_TIMEOUT_MS) {
                    coordinator.undoLastHandoff(preferredPeerDeviceId = preferredPeerId)
                }
            } catch (_: Throwable) {
                // Keep receiver crash-free across transient state/BT errors.
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_UNDO_HANDOFF = "com.fenix.apods.extras.handoff.ACTION_UNDO_HANDOFF"
        const val EXTRA_PEER_DEVICE_ID = "extra_peer_device_id"
        private const val UNDO_RECEIVER_TIMEOUT_MS = 8_000L
    }
}

data class GrabCandidate(
    val reason: GrabReason,
    val timestampEpochMs: Long,
    val senderDeviceId: String
)

data class HandoffUiState(
    val handoffEnabled: Boolean = true,
    val localDeviceId: String = "",
    val localDeviceName: String = "",
    val advertiseIp: String = "",
    val pairingUri: String = "",
    val peers: List<PairedPeer> = emptyList(),
    val peerStatuses: Map<String, PeerPresence> = emptyMap(),
    val ignoredPackages: Set<String> = emptySet(),
    val localHoldsAudio: Boolean = false,
    val localInVoiceCall: Boolean = false,
    val movedToPeerId: String? = null,
    val movedToPeerName: String? = null,
    val canUndo: Boolean = false,
    val statusMessage: String? = null,
    val isCooldownActive: Boolean = false
)

/**
 * Coordinates dual-OPPO (`CPH2841` <-> `CPH2913`) seamless AirPods auto-handoff with:
 * - Sustained non-muted playback policy (`>= 1500ms`) + ignored package filtering
 * - Immediate (`0ms`) incoming/active call grab & holder active-call protection (`REJECTED_IN_CALL`)
 * - Deterministic simultaneous-grab tie-breaking + `4000ms` anti-ping-pong cooldown
 * - 1-tap notification + in-app `"Move Back"` (`UNDO_HANDOFF`) reversal
 */
class HandoffCoordinator(
    private val engineBridge: HandoffEngineBridge,
    private val pairingStore: PeerPairingStore,
    private val playbackProvider: MediaPlaybackStateProvider,
    private val peerTransport: PeerTransport,
    private val notificationBanner: HandoffNotificationBanner,
    private val scope: CoroutineScope,
    private val clock: MonotonicClock,
    private val wallClockEpochMs: () -> Long = { System.currentTimeMillis() },
    debounceMs: Long = MediaGrabDetector.SUSTAINED_MEDIA_DEBOUNCE_MS,
    private val cooldownMs: Long = HANDOFF_COOLDOWN_MS,
    private val registerUndoReceiver: Boolean = false
) {
    private sealed interface GrabPlan {
        data object None : GrabPlan
        data class LocalConnect(val seq: Long) : GrabPlan
        data class SendBroadcast(
            val seq: Long,
            val candidate: GrabCandidate,
            val message: HandoffMessage
        ) : GrabPlan
    }

    private sealed interface IncomingEffect {
        data object None : IncomingEffect
        data class SendReply(val peerId: String, val message: HandoffMessage) : IncomingEffect
        data class DisconnectAndReply(
            val seq: Long,
            val peerId: String,
            val message: HandoffMessage
        ) : IncomingEffect
        data class ConnectEngine(val seq: Long) : IncomingEffect
        data class DisconnectOnly(val seq: Long) : IncomingEffect
    }

    private val lifecycleLock = Any()
    private val stateMutex = Mutex()
    private val detector = MediaGrabDetector(clock = clock, debounceMs = debounceMs)

    private var started = false
    private var observerJobs = mutableListOf<Job>()
    @Volatile
    private var debounceJob: Job? = null
    @Volatile
    private var outgoingGrabTimeoutJob: Job? = null
    @Volatile
    private var cooldownResetJob: Job? = null

    private var actionSeq: Long = 0L
    private var pendingOutgoingGrab: GrabCandidate? = null
    private var cooldownUntilElapsedMs: Long? = null
    private var lastMovedToPeerId: String? = null
    private var lastMovedToPeerName: String? = null

    private val _uiState = MutableStateFlow(buildInitialUiState())
    val uiState: StateFlow<HandoffUiState> = _uiState.asStateFlow()

    init {
        scope.coroutineContext[Job]?.invokeOnCompletion {
            stop()
        }
    }

    fun start() {
        synchronized(lifecycleLock) {
            if (started) return
            started = true
            if (registerUndoReceiver) {
                HandoffUndoBridge.activeCoordinator = this
            }
            syncPeerTransportLifecycle(pairingStore.state.value)
            playbackProvider.registerListener {
                scope.launch {
                    evaluatePlaybackNow()
                }
            }

            observerJobs += scope.launch {
                peerTransport.incomingMessages.collect { incoming ->
                    try {
                        val effect = stateMutex.withLock {
                            handleIncomingMessageLocked(incoming)
                        }
                        executeIncomingEffect(effect)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        _uiState.update {
                            it.copy(statusMessage = "Handoff packet error: ${t.message ?: "unknown"}")
                        }
                    }
                }
            }
            observerJobs += scope.launch {
                peerTransport.peerStatuses.collect { statuses ->
                    _uiState.update { it.copy(peerStatuses = statuses) }
                }
            }
            observerJobs += scope.launch {
                pairingStore.state.collect { pState ->
                    syncPeerTransportLifecycle(pState)
                    _uiState.update { current ->
                        current.copy(
                            handoffEnabled = pState.handoffEnabled,
                            localDeviceId = pState.localDeviceId,
                            localDeviceName = pState.localDeviceName,
                            peers = pState.peers,
                            ignoredPackages = pState.ignoredPackages
                        )
                    }
                }
            }
            observerJobs += scope.launch {
                var prevHolding = holdsAudio()
                engineBridge.snapshot.collect { snap ->
                    val holding = isPhaseHoldingAudio(snap.connectionPhase)
                    val inCall = engineBridge.isInVoiceCall()
                    val transitionedToHolding = !prevHolding && holding
                    prevHolding = holding
                    if (transitionedToHolding) {
                        stateMutex.withLock {
                            val hadUndo = clearUndoBannerLocked()
                            _uiState.update {
                                if (hadUndo) {
                                    it.copy(
                                        localHoldsAudio = holding,
                                        localInVoiceCall = inCall,
                                        movedToPeerId = null,
                                        movedToPeerName = null,
                                        canUndo = false,
                                        isCooldownActive = isInCooldown(clock.elapsedRealtimeMs())
                                    )
                                } else {
                                    it.copy(
                                        localHoldsAudio = holding,
                                        localInVoiceCall = inCall,
                                        isCooldownActive = isInCooldown(clock.elapsedRealtimeMs())
                                    )
                                }
                            }
                        }
                    } else {
                        _uiState.update {
                            it.copy(
                                localHoldsAudio = holding,
                                localInVoiceCall = inCall
                            )
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            if (!started) return
            started = false
            if (registerUndoReceiver && HandoffUndoBridge.activeCoordinator === this) {
                HandoffUndoBridge.activeCoordinator = null
            }
            debounceJob?.cancel()
            debounceJob = null
            outgoingGrabTimeoutJob?.cancel()
            outgoingGrabTimeoutJob = null
            cooldownResetJob?.cancel()
            cooldownResetJob = null
            observerJobs.forEach { it.cancel() }
            observerJobs.clear()
            runCatching { playbackProvider.unregisterListener() }
            runCatching { peerTransport.stop() }
        }
    }

    suspend fun evaluatePlaybackNow() {
        val plan = stateMutex.withLock {
            val pState = pairingStore.state.value
            if (!pState.handoffEnabled) {
                debounceJob?.cancel()
                debounceJob = null
                detector.reset()
                return@withLock GrabPlan.None
            }

            val sample = playbackProvider.currentSample()
            val ignored = pState.ignoredPackages
            val reason = detector.evaluate(sample, ignored)

            if (reason != null) {
                debounceJob?.cancel()
                debounceJob = null
                if (!holdsAudio()) {
                    val nowElapsed = clock.elapsedRealtimeMs()
                    val inCooldown = isInCooldown(nowElapsed)
                    if (reason == GrabReason.MEDIA && inCooldown) {
                        syncUiFlagsLocked(nowElapsed)
                        GrabPlan.None
                    } else {
                        prepareGrabLocked(reason)
                    }
                } else {
                    GrabPlan.None
                }
            } else {
                val remaining = detector.remainingDebounceMs(sample, ignored)
                if (remaining != null && !holdsAudio()) {
                    scheduleDebounceCheckLocked(remaining)
                } else {
                    debounceJob?.cancel()
                    debounceJob = null
                }
                GrabPlan.None
            }
        }
        executeGrabPlan(plan)
    }

    suspend fun grabManually() {
        val plan = stateMutex.withLock {
            debounceJob?.cancel()
            debounceJob = null
            if (holdsAudio()) {
                _uiState.update { it.copy(statusMessage = "AirPods are already active on this phone") }
                return@withLock GrabPlan.None
            }
            prepareGrabLocked(GrabReason.MANUAL)
        }
        executeGrabPlan(plan)
    }

    suspend fun undoLastHandoff(preferredPeerDeviceId: String? = null): Boolean {
        var targetPeerId: String? = null
        var undoMsg: HandoffMessage? = null
        var undoSeq = 0L
        var undoCandidate: GrabCandidate? = null

        stateMutex.withLock {
            if (holdsAudio()) {
                clearUndoBannerLocked()
                _uiState.update {
                    it.copy(
                        movedToPeerId = null,
                        movedToPeerName = null,
                        canUndo = false,
                        statusMessage = "AirPods are already active on this phone"
                    )
                }
                return@withLock
            }

            val pState = pairingStore.state.value
            val validPreferredPeer = preferredPeerDeviceId
                ?.trim()
                ?.takeIf { id -> id.isNotEmpty() && pState.peers.any { it.deviceId == id } }
            val resolvedPeer = lastMovedToPeerId
                ?: validPreferredPeer
                ?: peerTransport.peerStatuses.value.values.firstOrNull { it.holdsAudio }?.deviceId
                ?: return@withLock

            targetPeerId = resolvedPeer
            undoSeq = ++actionSeq
            debounceJob?.cancel()
            debounceJob = null
            outgoingGrabTimeoutJob?.cancel()
            outgoingGrabTimeoutJob = null

            val nowWall = wallClockEpochMs()
            val candidate = GrabCandidate(
                reason = GrabReason.MANUAL,
                timestampEpochMs = nowWall,
                senderDeviceId = pState.localDeviceId
            )
            undoCandidate = candidate
            pendingOutgoingGrab = candidate

            val nowElapsed = clock.elapsedRealtimeMs()
            armCooldownLocked(nowElapsed)

            undoMsg = HandoffMessage(
                type = HandoffMessageType.UNDO_HANDOFF,
                senderDeviceId = pState.localDeviceId,
                senderName = pState.localDeviceName,
                airPodsMac = engineBridge.snapshot.value.targetMac.orEmpty(),
                reason = GrabReason.MANUAL,
                timestampEpochMs = nowWall,
                nonce = HandoffSigner.generateNonce(),
                holdsAudio = false,
                inVoiceCall = engineBridge.isInVoiceCall()
            )

            clearUndoBannerLocked()

            _uiState.update {
                it.copy(
                    movedToPeerId = null,
                    movedToPeerName = null,
                    canUndo = false,
                    isCooldownActive = true,
                    statusMessage = "Moving AirPods back here"
                )
            }
        }

        val peerId = targetPeerId ?: return false
        val msg = undoMsg ?: return false
        val candidate = undoCandidate ?: return false

        val delivered = runCatching { peerTransport.sendToPeer(peerId, msg) }.getOrDefault(false)
        var connectImmediately = false
        stateMutex.withLock {
            if (actionSeq != undoSeq || pendingOutgoingGrab != candidate) {
                return@withLock
            }
            if (!delivered) {
                pendingOutgoingGrab = null
                connectImmediately = true
            } else {
                scheduleOutgoingGrabTimeoutLocked(undoSeq, candidate)
            }
        }
        if (connectImmediately && isActionSeqCurrent(undoSeq)) {
            runCatching { engineBridge.connectForHandoff() }
            refreshLocalFlags()
        }
        return true
    }

    fun dismissUndoBanner() {
        _uiState.update {
            it.copy(movedToPeerId = null, movedToPeerName = null, canUndo = false)
        }
        scope.launch {
            stateMutex.withLock {
                clearUndoBannerLocked()
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun setStatusMessage(message: String) {
        _uiState.update { it.copy(statusMessage = message) }
    }

    fun setHandoffEnabled(enabled: Boolean) {
        pairingStore.setHandoffEnabled(enabled)
        _uiState.update { it.copy(handoffEnabled = enabled) }
        if (!enabled) {
            scope.launch {
                stateMutex.withLock {
                    if (!pairingStore.state.value.handoffEnabled) {
                        debounceJob?.cancel()
                        debounceJob = null
                        detector.reset()
                    }
                }
            }
        }
    }

    fun setLocalDeviceName(name: String) {
        pairingStore.setLocalDeviceName(name)
        _uiState.update {
            it.copy(
                localDeviceName = pairingStore.state.value.localDeviceName,
                statusMessage = "Updated local device label"
            )
        }
    }

    fun setCustomAdvertiseIp(ip: String) {
        pairingStore.setCustomAdvertiseIp(ip)
        _uiState.update { it.copy(statusMessage = "Updated pairing IP") }
    }

    suspend fun refreshPairingUri() {
        val (ip, uri) = withContext(Dispatchers.IO) {
            val custom = pairingStore.state.value.customAdvertiseIp.trim()
            val resolvedIp = custom.ifEmpty { detectBestLocalIp() }
            val builtUri = pairingStore.buildPairingUri(advertiseIp = resolvedIp)
            resolvedIp to builtUri
        }
        _uiState.update { it.copy(advertiseIp = ip, pairingUri = uri) }
    }

    suspend fun rotatePairingSecret() {
        pairingStore.rotateLocalPairingSecret()
        refreshPairingUri()
        _uiState.update { it.copy(statusMessage = "Rotated 256-bit HMAC pairing secret") }
    }

    suspend fun importPairingUri(uri: String): Result<PairedPeer> {
        val result = pairingStore.importPairingUri(uri)
        result.onSuccess { peer ->
            _uiState.update {
                it.copy(
                    peers = pairingStore.state.value.peers,
                    statusMessage = "Paired with ${peer.displayName}"
                )
            }
        }.onFailure { err ->
            _uiState.update {
                it.copy(statusMessage = "Pairing failed: ${err.message ?: "invalid URI"}")
            }
        }
        return result
    }

    suspend fun updatePeerTailscaleIp(deviceId: String, ip: String) {
        val trimmed = ip.trim()
        val isTailscale = isTailscaleIp(trimmed)
        pairingStore.updatePeerEndpoints(
            deviceId = deviceId,
            tailscaleIp = if (isTailscale) trimmed else "",
            lanHost = if (trimmed.isNotEmpty() && !isTailscale) trimmed else ""
        )
        _uiState.update {
            it.copy(
                peers = pairingStore.state.value.peers,
                statusMessage = "Updated peer endpoint"
            )
        }
    }

    suspend fun removePeer(deviceId: String) {
        pairingStore.removePeer(deviceId)
        refreshPairingUri()
        _uiState.update {
            it.copy(
                peers = pairingStore.state.value.peers,
                statusMessage = "Removed paired peer & rotated pairing secret"
            )
        }
    }

    fun addIgnoredPackage(packageName: String) {
        pairingStore.addIgnoredPackage(packageName)
        _uiState.update { it.copy(ignoredPackages = pairingStore.state.value.ignoredPackages) }
    }

    fun removeIgnoredPackage(packageName: String) {
        pairingStore.removeIgnoredPackage(packageName)
        _uiState.update { it.copy(ignoredPackages = pairingStore.state.value.ignoredPackages) }
    }

    private fun scheduleDebounceCheckLocked(delayMs: Long) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(delayMs.coerceAtLeast(1L))
            evaluatePlaybackNow()
        }
    }

    private fun prepareGrabLocked(reason: GrabReason): GrabPlan {
        val pState = pairingStore.state.value
        val nowWall = wallClockEpochMs()
        val seq = ++actionSeq
        val candidate = GrabCandidate(
            reason = reason,
            timestampEpochMs = nowWall,
            senderDeviceId = pState.localDeviceId
        )
        clearUndoBannerLocked()

        if (pState.peers.isEmpty()) {
            outgoingGrabTimeoutJob?.cancel()
            outgoingGrabTimeoutJob = null
            pendingOutgoingGrab = null
            return if (reason != GrabReason.MEDIA) {
                _uiState.update {
                    it.copy(
                        movedToPeerId = null,
                        movedToPeerName = null,
                        canUndo = false,
                        statusMessage = "Connected locally (no peer paired)"
                    )
                }
                GrabPlan.LocalConnect(seq)
            } else {
                GrabPlan.None
            }
        }

        outgoingGrabTimeoutJob?.cancel()
        outgoingGrabTimeoutJob = null
        pendingOutgoingGrab = candidate
        _uiState.update {
            it.copy(
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false
            )
        }

        val msg = HandoffMessage(
            type = HandoffMessageType.GRAB_AIRPODS,
            senderDeviceId = pState.localDeviceId,
            senderName = pState.localDeviceName,
            airPodsMac = engineBridge.snapshot.value.targetMac.orEmpty(),
            reason = reason,
            timestampEpochMs = nowWall,
            nonce = HandoffSigner.generateNonce(),
            holdsAudio = false,
            inVoiceCall = engineBridge.isInVoiceCall()
        )
        return GrabPlan.SendBroadcast(seq = seq, candidate = candidate, message = msg)
    }

    private suspend fun executeGrabPlan(plan: GrabPlan) {
        when (plan) {
            GrabPlan.None -> Unit
            is GrabPlan.LocalConnect -> {
                if (isActionSeqCurrent(plan.seq)) {
                    runCatching { engineBridge.connectForHandoff() }
                    refreshLocalFlags()
                }
            }
            is GrabPlan.SendBroadcast -> {
                val delivered = runCatching { peerTransport.broadcast(plan.message) }.getOrDefault(0)
                var connectAfterLock = false
                stateMutex.withLock {
                    if (actionSeq != plan.seq || pendingOutgoingGrab != plan.candidate) {
                        return@withLock
                    }
                    if (delivered == 0) {
                        pendingOutgoingGrab = null
                        if (plan.candidate.reason != GrabReason.MEDIA) {
                            connectAfterLock = true
                            _uiState.update {
                                it.copy(
                                    movedToPeerId = null,
                                    movedToPeerName = null,
                                    canUndo = false,
                                    statusMessage = "Other phone unreachable — AirPods connected here"
                                )
                            }
                        } else {
                            _uiState.update { it.copy(statusMessage = "Other phone unreachable — auto-handoff skipped") }
                        }
                    } else {
                        scheduleOutgoingGrabTimeoutLocked(plan.seq, plan.candidate)
                    }
                }
                if (connectAfterLock && isActionSeqCurrent(plan.seq)) {
                    runCatching { engineBridge.connectForHandoff() }
                    refreshLocalFlags()
                }
            }
        }
    }

    private fun scheduleOutgoingGrabTimeoutLocked(seq: Long, candidate: GrabCandidate) {
        outgoingGrabTimeoutJob?.cancel()
        outgoingGrabTimeoutJob = scope.launch {
            delay(OUTGOING_GRAB_TIMEOUT_MS)
            var timeoutConnectSeq: Long? = null
            stateMutex.withLock {
                if (actionSeq != seq || pendingOutgoingGrab != candidate) {
                    return@withLock
                }
                pendingOutgoingGrab = null
                outgoingGrabTimeoutJob = null
                val nextSeq = ++actionSeq
                if (candidate.reason == GrabReason.MEDIA) {
                    detector.suppressCurrentMediaSession()
                    _uiState.update {
                        it.copy(statusMessage = "Auto-handoff timed out waiting for peer")
                    }
                } else {
                    armCooldownLocked(clock.elapsedRealtimeMs())
                    timeoutConnectSeq = nextSeq
                    _uiState.update {
                        it.copy(
                            isCooldownActive = true,
                            statusMessage = if (candidate.reason == GrabReason.MANUAL) {
                                "Moved AirPods here"
                            } else {
                                "Connected locally for call"
                            }
                        )
                    }
                }
            }
            val expectedSeq = timeoutConnectSeq
            if (expectedSeq != null && isActionSeqCurrent(expectedSeq)) {
                runCatching { engineBridge.connectForHandoff() }
                refreshLocalFlags()
            }
        }
    }

    private fun handleIncomingMessageLocked(incoming: IncomingPeerMessage): IncomingEffect {
        val msg = incoming.message
        val nowElapsed = clock.elapsedRealtimeMs()
        return when (msg.type) {
            HandoffMessageType.HEARTBEAT -> IncomingEffect.None
            HandoffMessageType.GRAB_AIRPODS -> handleIncomingGrabLocked(msg, nowElapsed)
            HandoffMessageType.RELEASED -> handleIncomingReleasedLocked(msg, nowElapsed)
            HandoffMessageType.REJECTED_IN_CALL -> handleIncomingRejectedInCallLocked(msg, nowElapsed)
            HandoffMessageType.UNDO_HANDOFF -> handleIncomingUndoLocked(msg, nowElapsed)
        }
    }

    private fun handleIncomingGrabLocked(msg: HandoffMessage, nowElapsed: Long): IncomingEffect {
        // Rule 1 (Call Priority): Active voice call on current holder ALWAYS rejects media grabs.
        if (holdsAudio() && engineBridge.isInVoiceCall() && msg.reason == GrabReason.MEDIA) {
            val reply = buildReplyMessageLocked(HandoffMessageType.REJECTED_IN_CALL, msg.reason)
            _uiState.update {
                it.copy(statusMessage = "Kept AirPods on active call (blocked ${msg.senderName})")
            }
            return IncomingEffect.SendReply(msg.senderDeviceId, reply)
        }

        // Rule 2 (Simultaneous Grab Tie-Breaker): Compare (CALL > MANUAL > MEDIA, ts asc, id asc).
        val pending = pendingOutgoingGrab
        if (pending != null) {
            val incomingCandidate = GrabCandidate(
                reason = msg.reason,
                timestampEpochMs = msg.timestampEpochMs,
                senderDeviceId = msg.senderDeviceId
            )
            if (compareGrabPriority(pending, incomingCandidate) <= 0) {
                // Local claim won deterministically; hold firm and ignore losing peer grab.
                return IncomingEffect.None
            }
            // Local claim lost deterministically: yield cleanly without retrying in a loop.
            val seq = ++actionSeq
            pendingOutgoingGrab = null
            outgoingGrabTimeoutJob?.cancel()
            outgoingGrabTimeoutJob = null
            debounceJob?.cancel()
            debounceJob = null
            detector.suppressCurrentMediaSession()
            armCooldownLocked(nowElapsed)

            engineBridge.pauseLocalMedia()
            val reply = buildReplyMessageLocked(
                type = HandoffMessageType.RELEASED,
                reason = msg.reason,
                holdsAudioOverride = false
            )
            _uiState.update {
                it.copy(
                    isCooldownActive = true,
                    statusMessage = "Yielded AirPods to ${msg.senderName}"
                )
            }
            return IncomingEffect.DisconnectAndReply(seq, msg.senderDeviceId, reply)
        }

        // Rule 3 (Anti-Ping-Pong Cooldown): Suppress automatic MEDIA grabs within 4000ms window.
        if (isInCooldown(nowElapsed) && msg.reason == GrabReason.MEDIA) {
            return IncomingEffect.None
        }

        // Rule 4 (Normal Release): Holder pauses media, disconnects, sends RELEASED, shows Undo.
        val seq = ++actionSeq
        val wasHolding = holdsAudio()
        armCooldownLocked(nowElapsed)
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()

        if (wasHolding) {
            engineBridge.pauseLocalMedia()
            lastMovedToPeerId = msg.senderDeviceId
            lastMovedToPeerName = msg.senderName
            notificationBanner.showMovedToPeer(msg.senderDeviceId, msg.senderName)
        }

        val reply = buildReplyMessageLocked(
            type = HandoffMessageType.RELEASED,
            reason = msg.reason,
            holdsAudioOverride = false
        )
        _uiState.update {
            it.copy(
                movedToPeerId = if (wasHolding) msg.senderDeviceId else it.movedToPeerId,
                movedToPeerName = if (wasHolding) msg.senderName else it.movedToPeerName,
                canUndo = if (wasHolding) true else it.canUndo,
                isCooldownActive = true,
                statusMessage = if (wasHolding) "Moved to ${msg.senderName}" else it.statusMessage
            )
        }
        return if (wasHolding) {
            IncomingEffect.DisconnectAndReply(seq, msg.senderDeviceId, reply)
        } else {
            IncomingEffect.SendReply(msg.senderDeviceId, reply)
        }
    }

    private fun handleIncomingReleasedLocked(msg: HandoffMessage, nowElapsed: Long): IncomingEffect {
        if (pendingOutgoingGrab == null) {
            return IncomingEffect.None
        }
        val seq = ++actionSeq
        pendingOutgoingGrab = null
        outgoingGrabTimeoutJob?.cancel()
        outgoingGrabTimeoutJob = null
        armCooldownLocked(nowElapsed)

        clearUndoBannerLocked()

        _uiState.update {
            it.copy(
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false,
                isCooldownActive = true,
                statusMessage = "Moved AirPods from ${msg.senderName}"
            )
        }
        return IncomingEffect.ConnectEngine(seq)
    }

    private fun handleIncomingRejectedInCallLocked(msg: HandoffMessage, nowElapsed: Long): IncomingEffect {
        actionSeq++
        pendingOutgoingGrab = null
        outgoingGrabTimeoutJob?.cancel()
        outgoingGrabTimeoutJob = null
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()
        armCooldownLocked(nowElapsed)

        _uiState.update {
            it.copy(
                isCooldownActive = true,
                statusMessage = "${msg.senderName} kept AirPods (in active call)"
            )
        }
        return IncomingEffect.None
    }

    private fun handleIncomingUndoLocked(msg: HandoffMessage, nowElapsed: Long): IncomingEffect {
        val seq = ++actionSeq
        val wasHolding = holdsAudio()
        pendingOutgoingGrab = null
        outgoingGrabTimeoutJob?.cancel()
        outgoingGrabTimeoutJob = null
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()
        armCooldownLocked(nowElapsed)

        clearUndoBannerLocked()

        if (wasHolding) {
            engineBridge.pauseLocalMedia()
        }
        val reply = buildReplyMessageLocked(
            type = HandoffMessageType.RELEASED,
            reason = msg.reason,
            holdsAudioOverride = false
        )

        _uiState.update {
            it.copy(
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false,
                isCooldownActive = true,
                statusMessage = "Moved back to ${msg.senderName}"
            )
        }
        return if (wasHolding) {
            IncomingEffect.DisconnectAndReply(seq, msg.senderDeviceId, reply)
        } else {
            IncomingEffect.SendReply(msg.senderDeviceId, reply)
        }
    }

    private suspend fun executeIncomingEffect(effect: IncomingEffect) {
        when (effect) {
            IncomingEffect.None -> Unit
            is IncomingEffect.SendReply -> {
                runCatching { peerTransport.sendToPeer(effect.peerId, effect.message) }
            }
            is IncomingEffect.DisconnectAndReply -> {
                if (isActionSeqCurrent(effect.seq)) {
                    runCatching { engineBridge.disconnectForHandoff() }
                    runCatching { peerTransport.sendToPeer(effect.peerId, effect.message) }
                    refreshLocalFlags()
                }
            }
            is IncomingEffect.ConnectEngine -> {
                if (isActionSeqCurrent(effect.seq)) {
                    runCatching { engineBridge.connectForHandoff() }
                    refreshLocalFlags()
                }
            }
            is IncomingEffect.DisconnectOnly -> {
                if (isActionSeqCurrent(effect.seq)) {
                    runCatching { engineBridge.disconnectForHandoff() }
                    refreshLocalFlags()
                }
            }
        }
    }

    private fun buildReplyMessageLocked(
        type: HandoffMessageType,
        reason: GrabReason,
        holdsAudioOverride: Boolean = holdsAudio()
    ): HandoffMessage {
        val pState = pairingStore.state.value
        return HandoffMessage(
            type = type,
            senderDeviceId = pState.localDeviceId,
            senderName = pState.localDeviceName,
            airPodsMac = engineBridge.snapshot.value.targetMac.orEmpty(),
            reason = reason,
            timestampEpochMs = wallClockEpochMs(),
            nonce = HandoffSigner.generateNonce(),
            holdsAudio = holdsAudioOverride,
            inVoiceCall = engineBridge.isInVoiceCall()
        )
    }

    private suspend fun isActionSeqCurrent(expectedSeq: Long): Boolean =
        stateMutex.withLock { actionSeq == expectedSeq }

    private fun refreshLocalFlags() {
        val nowElapsed = clock.elapsedRealtimeMs()
        _uiState.update {
            it.copy(
                localHoldsAudio = holdsAudio(),
                localInVoiceCall = engineBridge.isInVoiceCall(),
                isCooldownActive = isInCooldown(nowElapsed)
            )
        }
    }

    private fun clearUndoBannerLocked(): Boolean {
        val hadUndo = lastMovedToPeerId != null ||
            lastMovedToPeerName != null ||
            _uiState.value.canUndo
        lastMovedToPeerId = null
        lastMovedToPeerName = null
        if (hadUndo) {
            notificationBanner.dismissMovedBanner()
        }
        return hadUndo
    }

    private fun armCooldownLocked(nowElapsed: Long) {
        if (cooldownMs <= 0L) {
            cooldownUntilElapsedMs = null
            cooldownResetJob?.cancel()
            cooldownResetJob = null
            return
        }
        val until = nowElapsed + cooldownMs
        cooldownUntilElapsedMs = until
        cooldownResetJob?.cancel()
        cooldownResetJob = scope.launch {
            while (isActive) {
                val remainingMs = stateMutex.withLock {
                    val target = cooldownUntilElapsedMs ?: return@withLock 0L
                    (target - clock.elapsedRealtimeMs()).coerceAtLeast(0L)
                }
                if (remainingMs <= 0L) break
                delay(remainingMs)
            }
            stateMutex.withLock {
                if (!isInCooldown(clock.elapsedRealtimeMs())) {
                    cooldownUntilElapsedMs = null
                    cooldownResetJob = null
                    _uiState.update { it.copy(isCooldownActive = false) }
                }
            }
        }
    }

    private fun syncPeerTransportLifecycle(pState: PeerPairingState) {
        if (pState.handoffEnabled && pState.peers.isNotEmpty()) {
            peerTransport.start()
        } else {
            runCatching { peerTransport.stop() }
        }
    }

    private fun holdsAudio(): Boolean = isPhaseHoldingAudio(engineBridge.snapshot.value.connectionPhase)

    private fun isPhaseHoldingAudio(phase: ConnectionPhase): Boolean =
        phase == ConnectionPhase.READY ||
            phase == ConnectionPhase.HANDSHAKING ||
            phase == ConnectionPhase.CONNECTING_AACP

    private fun isInCooldown(nowElapsed: Long): Boolean {
        val until = cooldownUntilElapsedMs ?: return false
        return nowElapsed < until
    }

    private fun syncUiFlagsLocked(nowElapsed: Long) {
        _uiState.update {
            it.copy(
                localHoldsAudio = holdsAudio(),
                localInVoiceCall = engineBridge.isInVoiceCall(),
                isCooldownActive = isInCooldown(nowElapsed)
            )
        }
    }

    private fun buildInitialUiState(): HandoffUiState {
        val pState = pairingStore.state.value
        return HandoffUiState(
            handoffEnabled = pState.handoffEnabled,
            localDeviceId = pState.localDeviceId,
            localDeviceName = pState.localDeviceName,
            advertiseIp = pState.customAdvertiseIp,
            peers = pState.peers,
            ignoredPackages = pState.ignoredPackages,
            localHoldsAudio = holdsAudio(),
            localInVoiceCall = engineBridge.isInVoiceCall()
        )
    }

    companion object {
        const val HANDOFF_COOLDOWN_MS: Long = 4_000L
        const val OUTGOING_GRAB_TIMEOUT_MS: Long = 1_500L
        const val MANUAL_FALLBACK_CONNECT_DELAY_MS: Long = OUTGOING_GRAB_TIMEOUT_MS

        /**
         * Deterministic arbitration order:
         * `reasonPriority` (`CALL > MANUAL > MEDIA`), then `timestampEpochMs` ascending,
         * then `senderDeviceId` lexicographical. Negative means [a] wins over [b].
         */
        fun compareGrabPriority(a: GrabCandidate, b: GrabCandidate): Int {
            val rankCmp = reasonRank(a.reason).compareTo(reasonRank(b.reason))
            if (rankCmp != 0) return rankCmp
            val timeCmp = a.timestampEpochMs.compareTo(b.timestampEpochMs)
            if (timeCmp != 0) return timeCmp
            return a.senderDeviceId.compareTo(b.senderDeviceId)
        }

        private fun reasonRank(reason: GrabReason): Int = when (reason) {
            GrabReason.ACTIVE_CALL, GrabReason.INCOMING_CALL -> 0
            GrabReason.MANUAL -> 1
            GrabReason.MEDIA -> 2
        }

        fun createAndroid(
            context: Context,
            engine: ApodsEngine,
            scope: CoroutineScope
        ): HandoffCoordinator {
            val appContext = context.applicationContext
            val pairingStore = PeerPairingStore(
                persistence = SharedPreferencesPeerConfigPersistence(appContext),
                secretStore = MagicKeyStoreSecretStore(engine.keyStore)
            )
            val engineBridge = AndroidHandoffEngineBridge(appContext, engine)
            val playbackProvider = AndroidMediaPlaybackStateProvider(appContext, engine)
            val peerTransport = PeerNetworkTransport(
                context = appContext,
                pairingStore = pairingStore,
                localStatusProvider = {
                    val phase = engine.snapshot.value.connectionPhase
                    LocalHandoffStatus(
                        airPodsMac = engine.snapshot.value.targetMac.orEmpty(),
                        holdsAudio = phase == ConnectionPhase.READY ||
                            phase == ConnectionPhase.HANDSHAKING ||
                            phase == ConnectionPhase.CONNECTING_AACP,
                        inVoiceCall = engineBridge.isInVoiceCall()
                    )
                },
                scope = scope
            )
            val banner = AndroidHandoffNotificationBanner(appContext)
            return HandoffCoordinator(
                engineBridge = engineBridge,
                pairingStore = pairingStore,
                playbackProvider = playbackProvider,
                peerTransport = peerTransport,
                notificationBanner = banner,
                scope = scope,
                clock = MonotonicClock { SystemClock.elapsedRealtime() },
                registerUndoReceiver = true
            ).also {
                it.start()
            }
        }
    }
}
