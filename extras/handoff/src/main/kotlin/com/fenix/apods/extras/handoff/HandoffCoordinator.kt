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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
        val pendingResult = goAsync()
        HandoffUndoBridge.receiverScope.launch {
            try {
                coordinator.undoLastHandoff()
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
    private val stateMutex = Mutex()
    private val detector = MediaGrabDetector(clock = clock, debounceMs = debounceMs)

    private var started = false
    private var observerJobs = mutableListOf<Job>()
    private var debounceJob: Job? = null
    private var manualFallbackJob: Job? = null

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
        if (started) return
        started = true
        if (registerUndoReceiver) {
            HandoffUndoBridge.activeCoordinator = this
        }
        peerTransport.start()
        playbackProvider.registerListener {
            scope.launch {
                evaluatePlaybackNow()
            }
        }

        observerJobs += scope.launch {
            peerTransport.incomingMessages.collect { incoming ->
                try {
                    stateMutex.withLock {
                        handleIncomingMessageLocked(incoming)
                    }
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
            engineBridge.snapshot.collect { snap ->
                val holding = isPhaseHoldingAudio(snap.connectionPhase)
                val inCall = engineBridge.isInVoiceCall()
                _uiState.update {
                    it.copy(
                        localHoldsAudio = holding,
                        localInVoiceCall = inCall
                    )
                }
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        if (registerUndoReceiver && HandoffUndoBridge.activeCoordinator === this) {
            HandoffUndoBridge.activeCoordinator = null
        }
        debounceJob?.cancel()
        debounceJob = null
        manualFallbackJob?.cancel()
        manualFallbackJob = null
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()
        runCatching { playbackProvider.unregisterListener() }
        runCatching { peerTransport.stop() }
    }

    suspend fun evaluatePlaybackNow() {
        stateMutex.withLock {
            val pState = pairingStore.state.value
            if (!pState.handoffEnabled) {
                debounceJob?.cancel()
                debounceJob = null
                detector.reset()
                return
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
                    } else {
                        initiateGrabLocked(reason)
                    }
                }
            } else {
                val remaining = detector.remainingDebounceMs(sample, ignored)
                if (remaining != null && !holdsAudio()) {
                    scheduleDebounceCheckLocked(remaining)
                } else {
                    debounceJob?.cancel()
                    debounceJob = null
                }
            }
        }
    }

    suspend fun grabManually() {
        stateMutex.withLock {
            debounceJob?.cancel()
            debounceJob = null
            if (holdsAudio()) {
                _uiState.update { it.copy(statusMessage = "AirPods are already active on this phone") }
                return
            }
            initiateGrabLocked(GrabReason.MANUAL)
        }
    }

    suspend fun undoLastHandoff(): Boolean = stateMutex.withLock {
        val targetPeerId = lastMovedToPeerId
            ?: peerTransport.peerStatuses.value.values.firstOrNull { it.holdsAudio }?.deviceId
            ?: return@withLock false

        debounceJob?.cancel()
        debounceJob = null
        manualFallbackJob?.cancel()
        manualFallbackJob = null
        pendingOutgoingGrab = null

        val nowElapsed = clock.elapsedRealtimeMs()
        cooldownUntilElapsedMs = nowElapsed + cooldownMs

        val pState = pairingStore.state.value
        val undoMsg = HandoffMessage(
            type = HandoffMessageType.UNDO_HANDOFF,
            senderDeviceId = pState.localDeviceId,
            senderName = pState.localDeviceName,
            airPodsMac = engineBridge.snapshot.value.targetMac.orEmpty(),
            reason = GrabReason.MANUAL,
            timestampEpochMs = wallClockEpochMs(),
            nonce = HandoffSigner.generateNonce(),
            holdsAudio = false,
            inVoiceCall = engineBridge.isInVoiceCall()
        )

        lastMovedToPeerId = null
        lastMovedToPeerName = null
        notificationBanner.dismissMovedBanner()

        runCatching { peerTransport.sendToPeer(targetPeerId, undoMsg) }
        runCatching { engineBridge.connectForHandoff() }

        _uiState.update {
            it.copy(
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false,
                localHoldsAudio = holdsAudio(),
                isCooldownActive = true,
                statusMessage = "Moving AirPods back here"
            )
        }
        true
    }

    fun dismissUndoBanner() {
        lastMovedToPeerId = null
        lastMovedToPeerName = null
        notificationBanner.dismissMovedBanner()
        _uiState.update {
            it.copy(movedToPeerId = null, movedToPeerName = null, canUndo = false)
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun setHandoffEnabled(enabled: Boolean) {
        pairingStore.setHandoffEnabled(enabled)
        if (!enabled) {
            debounceJob?.cancel()
            debounceJob = null
            detector.reset()
        }
    }

    fun setLocalDeviceName(name: String) {
        pairingStore.setLocalDeviceName(name)
    }

    fun setCustomAdvertiseIp(ip: String) {
        pairingStore.setCustomAdvertiseIp(ip)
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
                it.copy(statusMessage = "Paired with ${peer.displayName}")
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
        pairingStore.updatePeerEndpoints(
            deviceId = deviceId,
            tailscaleIp = if (isTailscaleIp(trimmed) || trimmed.isEmpty()) trimmed else null,
            lanHost = if (trimmed.isNotEmpty() && !isTailscaleIp(trimmed)) trimmed else null
        )
        _uiState.update { it.copy(statusMessage = "Updated peer endpoint") }
    }

    suspend fun removePeer(deviceId: String) {
        pairingStore.removePeer(deviceId)
        _uiState.update { it.copy(statusMessage = "Removed paired peer") }
    }

    fun addIgnoredPackage(packageName: String) {
        pairingStore.addIgnoredPackage(packageName)
    }

    fun removeIgnoredPackage(packageName: String) {
        pairingStore.removeIgnoredPackage(packageName)
    }

    private fun scheduleDebounceCheckLocked(delayMs: Long) {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(delayMs.coerceAtLeast(1L))
            evaluatePlaybackNow()
        }
    }

    private suspend fun initiateGrabLocked(reason: GrabReason) {
        val pState = pairingStore.state.value
        val nowWall = wallClockEpochMs()
        val candidate = GrabCandidate(
            reason = reason,
            timestampEpochMs = nowWall,
            senderDeviceId = pState.localDeviceId
        )
        pendingOutgoingGrab = candidate
        lastMovedToPeerId = null
        lastMovedToPeerName = null
        notificationBanner.dismissMovedBanner()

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

        if (pState.peers.isEmpty()) {
            pendingOutgoingGrab = null
            if (reason != GrabReason.MEDIA) {
                runCatching { engineBridge.connectForHandoff() }
                _uiState.update {
                    it.copy(
                        movedToPeerId = null,
                        movedToPeerName = null,
                        canUndo = false,
                        localHoldsAudio = holdsAudio(),
                        statusMessage = "Connected locally (no peer paired)"
                    )
                }
            }
            return
        }

        val delivered = runCatching { peerTransport.broadcast(msg) }.getOrDefault(0)
        if (delivered == 0) {
            pendingOutgoingGrab = null
            if (reason != GrabReason.MEDIA) {
                runCatching { engineBridge.connectForHandoff() }
                _uiState.update {
                    it.copy(
                        movedToPeerId = null,
                        movedToPeerName = null,
                        canUndo = false,
                        localHoldsAudio = holdsAudio(),
                        statusMessage = "Peer offline — connected locally"
                    )
                }
            } else {
                _uiState.update { it.copy(statusMessage = "Peer unreachable for auto-handoff") }
            }
            return
        }

        if (reason == GrabReason.MANUAL) {
            manualFallbackJob?.cancel()
            manualFallbackJob = scope.launch {
                delay(MANUAL_FALLBACK_CONNECT_DELAY_MS)
                stateMutex.withLock {
                    if (pendingOutgoingGrab == candidate) {
                        pendingOutgoingGrab = null
                        cooldownUntilElapsedMs = clock.elapsedRealtimeMs() + cooldownMs
                        runCatching { engineBridge.connectForHandoff() }
                        _uiState.update {
                            it.copy(
                                localHoldsAudio = holdsAudio(),
                                isCooldownActive = true,
                                statusMessage = "Moved AirPods here"
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun handleIncomingMessageLocked(incoming: IncomingPeerMessage) {
        val msg = incoming.message
        val nowElapsed = clock.elapsedRealtimeMs()
        when (msg.type) {
            HandoffMessageType.HEARTBEAT -> Unit
            HandoffMessageType.GRAB_AIRPODS -> handleIncomingGrabLocked(msg, nowElapsed)
            HandoffMessageType.RELEASED -> handleIncomingReleasedLocked(msg, nowElapsed)
            HandoffMessageType.REJECTED_IN_CALL -> handleIncomingRejectedInCallLocked(msg, nowElapsed)
            HandoffMessageType.UNDO_HANDOFF -> handleIncomingUndoLocked(msg, nowElapsed)
        }
    }

    private suspend fun handleIncomingGrabLocked(msg: HandoffMessage, nowElapsed: Long) {
        // Rule 1 (Call Priority): Active voice call on current holder ALWAYS rejects media grabs.
        if (holdsAudio() && engineBridge.isInVoiceCall() && msg.reason == GrabReason.MEDIA) {
            sendReplyLocked(msg.senderDeviceId, HandoffMessageType.REJECTED_IN_CALL, msg.reason)
            _uiState.update {
                it.copy(statusMessage = "Kept AirPods on active call (blocked ${msg.senderName})")
            }
            return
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
                return
            }
            // Local claim lost deterministically: yield cleanly without retrying in a loop.
            pendingOutgoingGrab = null
            manualFallbackJob?.cancel()
            manualFallbackJob = null
            debounceJob?.cancel()
            debounceJob = null
            detector.suppressCurrentMediaSession()
            cooldownUntilElapsedMs = nowElapsed + cooldownMs

            engineBridge.pauseLocalMedia()
            runCatching { engineBridge.disconnectForHandoff() }
            sendReplyLocked(msg.senderDeviceId, HandoffMessageType.RELEASED, msg.reason)

            _uiState.update {
                it.copy(
                    localHoldsAudio = holdsAudio(),
                    isCooldownActive = true,
                    statusMessage = "Yielded AirPods to ${msg.senderName}"
                )
            }
            return
        }

        // Rule 3 (Anti-Ping-Pong Cooldown): Suppress automatic MEDIA grabs within 4000ms window.
        if (isInCooldown(nowElapsed) && msg.reason == GrabReason.MEDIA) {
            return
        }

        // Rule 4 (Normal Release): Holder pauses media, disconnects, sends RELEASED, shows Undo.
        val wasHolding = holdsAudio()
        cooldownUntilElapsedMs = nowElapsed + cooldownMs
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()

        if (wasHolding) {
            engineBridge.pauseLocalMedia()
            runCatching { engineBridge.disconnectForHandoff() }
            lastMovedToPeerId = msg.senderDeviceId
            lastMovedToPeerName = msg.senderName
            notificationBanner.showMovedToPeer(msg.senderDeviceId, msg.senderName)
        }

        sendReplyLocked(msg.senderDeviceId, HandoffMessageType.RELEASED, msg.reason)

        _uiState.update {
            it.copy(
                localHoldsAudio = holdsAudio(),
                movedToPeerId = if (wasHolding) msg.senderDeviceId else it.movedToPeerId,
                movedToPeerName = if (wasHolding) msg.senderName else it.movedToPeerName,
                canUndo = if (wasHolding) true else it.canUndo,
                isCooldownActive = true,
                statusMessage = if (wasHolding) "Moved to ${msg.senderName}" else it.statusMessage
            )
        }
    }

    private suspend fun handleIncomingReleasedLocked(msg: HandoffMessage, nowElapsed: Long) {
        if (pendingOutgoingGrab == null) {
            return
        }
        pendingOutgoingGrab = null
        manualFallbackJob?.cancel()
        manualFallbackJob = null
        cooldownUntilElapsedMs = nowElapsed + cooldownMs

        lastMovedToPeerId = null
        lastMovedToPeerName = null
        notificationBanner.dismissMovedBanner()

        runCatching { engineBridge.connectForHandoff() }

        _uiState.update {
            it.copy(
                localHoldsAudio = holdsAudio(),
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false,
                isCooldownActive = true,
                statusMessage = "Moved AirPods from ${msg.senderName}"
            )
        }
    }

    private fun handleIncomingRejectedInCallLocked(msg: HandoffMessage, nowElapsed: Long) {
        pendingOutgoingGrab = null
        manualFallbackJob?.cancel()
        manualFallbackJob = null
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()
        cooldownUntilElapsedMs = nowElapsed + cooldownMs

        _uiState.update {
            it.copy(
                isCooldownActive = true,
                statusMessage = "${msg.senderName} kept AirPods (in active call)"
            )
        }
    }

    private suspend fun handleIncomingUndoLocked(msg: HandoffMessage, nowElapsed: Long) {
        pendingOutgoingGrab = null
        manualFallbackJob?.cancel()
        manualFallbackJob = null
        debounceJob?.cancel()
        debounceJob = null
        detector.suppressCurrentMediaSession()
        cooldownUntilElapsedMs = nowElapsed + cooldownMs

        lastMovedToPeerId = null
        lastMovedToPeerName = null
        notificationBanner.dismissMovedBanner()

        engineBridge.pauseLocalMedia()
        runCatching { engineBridge.disconnectForHandoff() }

        _uiState.update {
            it.copy(
                localHoldsAudio = holdsAudio(),
                movedToPeerId = null,
                movedToPeerName = null,
                canUndo = false,
                isCooldownActive = true,
                statusMessage = "Moved back to ${msg.senderName}"
            )
        }
    }

    private suspend fun sendReplyLocked(
        peerDeviceId: String,
        type: HandoffMessageType,
        reason: GrabReason
    ) {
        val pState = pairingStore.state.value
        val reply = HandoffMessage(
            type = type,
            senderDeviceId = pState.localDeviceId,
            senderName = pState.localDeviceName,
            airPodsMac = engineBridge.snapshot.value.targetMac.orEmpty(),
            reason = reason,
            timestampEpochMs = wallClockEpochMs(),
            nonce = HandoffSigner.generateNonce(),
            holdsAudio = holdsAudio(),
            inVoiceCall = engineBridge.isInVoiceCall()
        )
        runCatching { peerTransport.sendToPeer(peerDeviceId, reply) }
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
        const val MANUAL_FALLBACK_CONNECT_DELAY_MS: Long = 1_500L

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
