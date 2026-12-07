package com.fenix.apods.engine.transport

import android.os.SystemClock
import android.util.Log
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpFramer
import com.fenix.apods.protocol.aacp.AacpOpcodes
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.model.ControlCommand
import com.fenix.apods.protocol.model.ControlId
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.protocol.model.ListeningMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

enum class ConnectionPhase {
    DISCONNECTED,
    BLE_NEARBY,
    CONNECTING_AUDIO,
    CONNECTING_AACP,
    HANDSHAKING,
    READY,
    RECONNECTING
}

/**
 * Deterministic AACP session state machine.
 *
 * Guarantees:
 * - Single `SupervisorJob` per active L2CAP session; all child jobs cancel cleanly on EOF/`IOException`.
 * - Transitions to [ConnectionPhase.READY] ONLY after receiving the first valid hardware [AacpEvent].
 * - [confirmedControls] updates strictly from hardware `ControlCommandReceived` echoes.
 * - Diagnostics stay strictly bounded at 256 packets via [PacketRingBuffer].
 */
class ConnectionStateMachine(
    private val scope: CoroutineScope,
    private val clockElapsedMs: () -> Long = { defaultElapsedRealtimeMs() },
    private val handshakeTimeoutMs: Long = DEFAULT_HANDSHAKE_TIMEOUT_MS,
    private val ackTimeoutMs: Long = DEFAULT_ACK_TIMEOUT_MS,
    private val maxCommandRetries: Int = DEFAULT_MAX_COMMAND_RETRIES,
    private val reconnectDelaysMs: List<Long> = DEFAULT_RECONNECT_DELAYS_MS,
    private val variableFlushDelayMs: Long = DEFAULT_VARIABLE_FLUSH_DELAY_MS,
    private val handshakePacingDelayMs: Long = 0L,
    private val isAclConnected: () -> Boolean = { true },
    private val aacpConnectTimeoutMs: Long = DEFAULT_AACP_CONNECT_TIMEOUT_MS
) {
    private val stateLock = Any()
    private val diagnosticsLock = Any()

    private val _connectionPhase = MutableStateFlow(ConnectionPhase.DISCONNECTED)
    val connectionPhase: StateFlow<ConnectionPhase> = _connectionPhase.asStateFlow()

    private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = EVENTS_BUFFER_CAPACITY)
    val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

    private val packetBuffer = PacketRingBuffer(PacketRingBuffer.DEFAULT_CAPACITY)
    private val _diagnostics = MutableStateFlow<List<PacketLogEntry>>(emptyList())
    val diagnostics: StateFlow<List<PacketLogEntry>> = _diagnostics.asStateFlow()

    private val _confirmedControls = MutableStateFlow<Map<ControlId, ByteArray>>(emptyMap())
    val confirmedControls: StateFlow<Map<ControlId, ByteArray>> = _confirmedControls.asStateFlow()

    private val hardwareEchoSeqByControl = java.util.concurrent.ConcurrentHashMap<ControlId, Long>()

    private val commandQueue = AacpCommandQueue(
        scope = scope,
        writePacket = { packet -> writeToActiveTransport(packet) },
        ackTimeoutMs = ackTimeoutMs,
        maxRetries = maxCommandRetries
    )

    @Volatile
    private var activeTransport: AacpTransport? = null

    @Volatile
    private var primaryIsLeft: Boolean = true

    @Volatile
    private var lastRawEarPlacement: Pair<EarPlacement, EarPlacement>? = null

    @Volatile
    private var explicitDisconnect: Boolean = false

    private var sessionManagerJob: Job? = null

    /** When the current channel entered HANDSHAKING; guarded by [stateLock]. */
    private var handshakeStartedAtMs: Long? = null

    private data class SessionOutcome(
        val reachedReadyDurationMs: Long
    )

    fun onBleNearby() {
        synchronized(stateLock) {
            if (_connectionPhase.value == ConnectionPhase.DISCONNECTED) {
                _connectionPhase.value = ConnectionPhase.BLE_NEARBY
            }
        }
    }

    fun onConnectingAudio() {
        synchronized(stateLock) {
            val current = _connectionPhase.value
            if (current == ConnectionPhase.DISCONNECTED || current == ConnectionPhase.BLE_NEARBY) {
                _connectionPhase.value = ConnectionPhase.CONNECTING_AUDIO
            }
        }
    }

    fun startSession(transportFactory: () -> AacpTransport) {
        startSessionInternal(transportFactory, onlyIfIdle = false)
    }

    /**
     * Starts a session only when none is running. Used once audio profiles connect, so an AACP
     * session the ACL fast path already started is never torn down mid-connect.
     */
    fun startSessionIfIdle(transportFactory: () -> AacpTransport): Boolean =
        startSessionInternal(transportFactory, onlyIfIdle = true)

    /**
     * On One UI an AACP channel opened while HFP/A2DP are still being set up is never answered,
     * not even after the audio profiles come up, and only a fresh channel works. When audio
     * connects and the current channel has had no answer for [minUnansweredMs], reopen it
     * instead of waiting out both handshake timeouts. A channel that has answered, or that only
     * just sent its handshake, is left alone.
     */
    fun restartSessionIfHandshakeUnanswered(
        minUnansweredMs: Long = AUDIO_REOPEN_MIN_UNANSWERED_MS,
        transportFactory: () -> AacpTransport
    ): Boolean {
        synchronized(stateLock) {
            val since = handshakeStartedAtMs ?: return false
            if (explicitDisconnect || _connectionPhase.value != ConnectionPhase.HANDSHAKING) return false
            if (clockElapsedMs() - since < minUnansweredMs) return false
        }
        runCatching { Log.i(AACP_LOG_TAG, "Audio connected but AACP handshake unanswered -> reopening channel") }
        return startSessionInternal(transportFactory, onlyIfIdle = false)
    }

    private fun startSessionInternal(
        transportFactory: () -> AacpTransport,
        onlyIfIdle: Boolean
    ): Boolean {
        val oldJob: Job?
        val oldTransport: AacpTransport?
        val newJob: Job
        synchronized(stateLock) {
            if (onlyIfIdle && !explicitDisconnect && sessionManagerJob?.isActive == true) {
                return false
            }
            explicitDisconnect = false
            oldJob = sessionManagerJob
            oldTransport = activeTransport
            activeTransport = null
            _connectionPhase.value = ConnectionPhase.CONNECTING_AACP
            newJob = scope.launch(start = CoroutineStart.LAZY) {
                runSessionWithReconnects(oldJob, transportFactory)
            }
            sessionManagerJob = newJob
        }
        oldTransport?.close()
        newJob.start()
        return true
    }

    suspend fun sendVerifiedControl(
        id: ControlId,
        value: ByteArray,
        preflight: (() -> ByteArray)? = null
    ): CommandResult {
        if (_connectionPhase.value != ConnectionPhase.READY || activeTransport?.isConnected != true) {
            return CommandResult.TransportError("AACP session not ready (phase=${_connectionPhase.value})")
        }
        return commandQueue.sendVerified(
            id = id,
            value = value,
            preflight = preflight,
            requireHardwareEcho = true
        )
    }

    /**
     * Dispatches a configuration `CONTROL_COMMAND` (`0x09`) whose AirPods firmware applies writes
     * silently without always echoing `0x09` back immediately (e.g., `CONVERSATION_DETECT_CONFIG`,
     * `ADAPTIVE_VOLUME_CONFIG`, `ONE_BUD_ANC_MODE`, stem & tone preferences).
     *
     * Waits briefly for an immediate hardware echo; if the L2CAP link stays `READY` with no error
     * and no immediate echo arrives, reconciles the written value cleanly while still allowing any
     * later unsolicited hardware `0x09` packet to override with authoritative device truth.
     */
    suspend fun sendConfigControl(
        id: ControlId,
        value: ByteArray,
        preflight: (() -> ByteArray)? = null
    ): CommandResult {
        if (_connectionPhase.value != ConnectionPhase.READY || activeTransport?.isConnected != true) {
            return CommandResult.TransportError("AACP session not ready (phase=${_connectionPhase.value})")
        }
        val echoCountBefore = hardwareEchoSeqByControl[id] ?: 0L
        val result = commandQueue.sendVerified(
            id = id,
            value = value,
            preflight = preflight,
            requireHardwareEcho = false
        )
        if (result is CommandResult.Confirmed &&
            _connectionPhase.value == ConnectionPhase.READY &&
            activeTransport?.isConnected == true &&
            (hardwareEchoSeqByControl[id] ?: 0L) == echoCountBefore
        ) {
            val applied = result.echoedValue.copyOf()
            _confirmedControls.update { current ->
                LinkedHashMap(current).apply {
                    put(id, applied)
                }
            }
            _events.emit(AacpEvent.ControlCommandReceived(ControlCommand(id, applied)))
        }
        return result
    }

    suspend fun setListeningMode(mode: ListeningMode): CommandResult {
        val preflight: (() -> ByteArray)? = when (mode) {
            ListeningMode.OFF -> {
                { AacpPacketCodec.encodeControlCommand(ControlId.ALLOW_OFF_OPTION, true) }
            }
            ListeningMode.ADAPTIVE -> {
                { AacpPacketCodec.encodeSourceFeatureCapabilities() }
            }
            ListeningMode.ANC, ListeningMode.TRANSPARENCY -> null
        }
        return sendVerifiedControl(
            id = ControlId.LISTENING_MODE,
            value = byteArrayOf(mode.wireByte),
            preflight = preflight
        )
    }

    suspend fun sendFireAndForget(raw: ByteArray): Boolean {
        if (_connectionPhase.value != ConnectionPhase.READY) return false
        return writeToActiveTransport(raw)
    }

    fun disconnect() {
        val transportToClose: AacpTransport?
        val jobToCancel: Job?
        synchronized(stateLock) {
            explicitDisconnect = true
            transportToClose = activeTransport
            activeTransport = null
            jobToCancel = sessionManagerJob
            sessionManagerJob = null
            _connectionPhase.value = ConnectionPhase.DISCONNECTED
        }
        transportToClose?.close()
        jobToCancel?.cancel()
        commandQueue.cancelAll("Disconnected")
    }

    private suspend fun runSessionWithReconnects(
        previousJob: Job?,
        transportFactory: () -> AacpTransport
    ) {
        val myJob = currentCoroutineContext()[Job]
        var retryIndex = 0
        try {
            previousJob?.cancelAndJoin()
            while (currentCoroutineContext().isActive && !explicitDisconnect) {
                if (!transitionSessionPhase(myJob, ConnectionPhase.CONNECTING_AACP)) {
                    break
                }
                val transport = try {
                    transportFactory()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }

                val outcome = if (transport != null) {
                    runSingleSession(transport, myJob)
                } else {
                    SessionOutcome(reachedReadyDurationMs = 0L)
                }

                if (explicitDisconnect || !currentCoroutineContext().isActive) {
                    break
                }

                if (outcome.reachedReadyDurationMs >= READY_RESET_THRESHOLD_MS) {
                    retryIndex = 0
                }

                if (retryIndex >= reconnectDelaysMs.size) {
                    break
                }

                // If Classic ACL is already dropped (e.g., user closed the case and socket EOF beat
                // ACTION_ACL_DISCONNECTED), bail immediately instead of paging a closed case.
                if (!isAclConnected()) {
                    break
                }

                if (!transitionSessionPhase(myJob, ConnectionPhase.RECONNECTING)) {
                    break
                }
                val backoffMs = reconnectDelaysMs[retryIndex]
                retryIndex++
                delay(backoffMs)
                if (explicitDisconnect || !currentCoroutineContext().isActive || !isAclConnected()) {
                    break
                }
            }
        } finally {
            withContext(NonCancellable) {
                synchronized(stateLock) {
                    if (sessionManagerJob === myJob) {
                        sessionManagerJob = null
                        _connectionPhase.value = ConnectionPhase.DISCONNECTED
                    }
                }
            }
        }
    }

    /**
     * BluetoothSocket.connect() blocks and ignores coroutine cancellation, so a stalled stack (no
     * L2CAP request ever sent) would hang CONNECTING_AACP indefinitely. Closing the socket is the
     * only way to unblock it; the IOException then feeds the normal reconnect backoff.
     */
    private suspend fun connectWithTimeout(transport: AacpTransport) = coroutineScope {
        val timedOut = AtomicBoolean(false)
        val watchdog = launch {
            delay(aacpConnectTimeoutMs)
            timedOut.set(true)
            runCatching { Log.w(AACP_LOG_TAG, "AACP L2CAP connect timed out after ${aacpConnectTimeoutMs}ms -> closing socket") }
            runCatching { transport.close() }
        }
        try {
            transport.connect()
        } catch (ce: CancellationException) {
            if (timedOut.get() && currentCoroutineContext().isActive) {
                throw IOException("AACP L2CAP connect timed out after ${aacpConnectTimeoutMs}ms")
            }
            throw ce
        } finally {
            watchdog.cancel()
        }
        if (timedOut.get()) {
            throw IOException("AACP L2CAP connect timed out after ${aacpConnectTimeoutMs}ms")
        }
    }

    private suspend fun runSingleSession(
        transport: AacpTransport,
        ownerJob: Job?
    ): SessionOutcome {
        val framer = AacpFramer()
        val framerMutex = Mutex()
        val inboundFrameMutex = Mutex()
        val firstHardwareEvent = CompletableDeferred<Unit>()
        var readyAtMs: Long? = null
        var sessionSupervisor: CompletableJob? = null
        var flushJob: Job? = null
        var infoProbe = ByteArray(0)

        synchronized(stateLock) {
            if (explicitDisconnect || ownerJob == null || sessionManagerJob !== ownerJob) {
                runCatching { transport.close() }
                return SessionOutcome(0L)
            }
            activeTransport = transport
            primaryIsLeft = true
            lastRawEarPlacement = null
        }

        try {
            connectWithTimeout(transport)
            if (explicitDisconnect || !currentCoroutineContext().isActive) {
                return SessionOutcome(0L)
            }

            if (!transitionSessionPhase(ownerJob, ConnectionPhase.HANDSHAKING)) {
                return SessionOutcome(0L)
            }

            val supervisor = SupervisorJob(currentCoroutineContext()[Job])
            sessionSupervisor = supervisor
            val sessionScope = CoroutineScope(currentCoroutineContext() + supervisor)

            val readerJob = sessionScope.launch {
                runReaderLoop(
                    transport = transport,
                    framerMutex = framerMutex,
                    onScheduleFlush = {
                        flushJob?.cancel()
                        flushJob = sessionScope.launch {
                            try {
                                delay(variableFlushDelayMs)
                                inboundFrameMutex.withLock {
                                    val flushed = framerMutex.withLock {
                                        val pending = framer.flushPending()
                                        if (pending.isNotEmpty()) {
                                            infoProbe = ByteArray(0)
                                        }
                                        pending
                                    }
                                    for (frame in flushed) {
                                        handleInboundFrame(
                                            frame = frame,
                                            ownerJob = ownerJob,
                                            firstHardwareEvent = firstHardwareEvent,
                                            onReady = {
                                                if (readyAtMs == null) readyAtMs = clockElapsedMs()
                                            }
                                        )
                                    }
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Throwable) {
                                // Ignore flush failure after cancellation/close.
                            }
                        }
                    },
                    onCancelFlush = {
                        val pending = flushJob
                        flushJob = null
                        pending?.cancelAndJoin()
                    },
                    onFeedChunk = { chunk ->
                        val emitted = framer.feed(chunk)
                        if (emitted.isNotEmpty()) {
                            infoProbe = ByteArray(0)
                            emitted to framer.hasPendingBytes()
                        } else {
                            infoProbe = appendBoundedProbe(infoProbe, chunk)
                            if (isCompleteInformationFrame(infoProbe)) {
                                infoProbe = ByteArray(0)
                                val flushed = framer.flushPending()
                                flushed to framer.hasPendingBytes()
                            } else {
                                emptyList<ByteArray>() to framer.hasPendingBytes()
                            }
                        }
                    },
                    onFlushEof = {
                        infoProbe = ByteArray(0)
                        framer.flushPending()
                    },
                    onFrame = { frame ->
                        inboundFrameMutex.withLock {
                            handleInboundFrame(
                                frame = frame,
                                ownerJob = ownerJob,
                                firstHardwareEvent = firstHardwareEvent,
                                onReady = {
                                    if (readyAtMs == null) readyAtMs = clockElapsedMs()
                                }
                            )
                        }
                    }
                )
            }

            val handshakeJob = sessionScope.launch {
                runHandshakeSequence(
                    transport = transport,
                    firstHardwareEvent = firstHardwareEvent
                )
            }

            readerJob.join()
            handshakeJob.cancel()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Connect or I/O error; fall through to cleanup and reconnect backoff.
        } finally {
            withContext(NonCancellable) {
                flushJob?.cancel()
                synchronized(stateLock) {
                    if (activeTransport === transport) {
                        activeTransport = null
                    }
                }
                runCatching { transport.close() }
                sessionSupervisor?.let { supervisor ->
                    supervisor.cancel()
                    supervisor.children.forEach { child -> child.join() }
                }
                commandQueue.cancelAll("AACP session closed")
            }
        }

        val readyDuration = readyAtMs?.let { (clockElapsedMs() - it).coerceAtLeast(0L) } ?: 0L
        return SessionOutcome(readyDuration)
    }

    private suspend fun runHandshakeSequence(
        transport: AacpTransport,
        firstHardwareEvent: CompletableDeferred<Unit>
    ) {
        try {
            if (!sendHandshakeBatch(transport, HANDSHAKE_PRIMARY)) {
                runCatching { transport.close() }
                return
            }
            if (firstHardwareEvent.isCompleted) {
                resendRequestNotifications(transport)
                return
            }

            val primaryAcked = withTimeoutOrNull(handshakeTimeoutMs) {
                firstHardwareEvent.await()
                true
            } ?: false
            if (primaryAcked) {
                resendRequestNotifications(transport)
                return
            }
            if (!currentCoroutineContext().isActive) return

            if (!sendHandshakeBatch(transport, HANDSHAKE_FALLBACK)) {
                runCatching { transport.close() }
                return
            }
            if (firstHardwareEvent.isCompleted) {
                resendRequestNotifications(transport)
                return
            }

            val fallbackAcked = withTimeoutOrNull(handshakeTimeoutMs) {
                firstHardwareEvent.await()
                true
            } ?: false
            if (fallbackAcked) {
                resendRequestNotifications(transport)
            } else if (currentCoroutineContext().isActive) {
                runCatching { transport.close() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            runCatching { transport.close() }
        }
    }

    /**
     * AirPods Pro 3 can ignore the `REQUEST_NOTIFICATIONS` (`0x0F`) sent in the handshake burst
     * before they have answered it, leaving the whole session without BATTERY_INFO or
     * EAR_DETECTION. Asking again once they have answered makes the subscription stick.
     *
     * Do not resend `SOURCE_FEATURE_CAPABILITIES` (`0x4D`) here: on the Galaxy Z Fold 8 the
     * AirPods dropped the whole Bluetooth link (AACP, HFP and A2DP) 0.5 s after it was resent.
     */
    private suspend fun resendRequestNotifications(transport: AacpTransport) {
        writePacketInternal(transport, AacpPacketCodec.encodeRequestNotifications())
    }

    private suspend fun sendHandshakeBatch(transport: AacpTransport, variant: Byte): Boolean {
        if (!writePacketInternal(transport, AacpPacketCodec.encodeHandshake(variant))) {
            return false
        }
        if (handshakePacingDelayMs > 0L) {
            delay(handshakePacingDelayMs)
        }
        val followUps = listOf(
            AacpPacketCodec.encodeSourceFeatureCapabilities(),
            AacpPacketCodec.encodeRequestNotifications(),
            AacpPacketCodec.encodeCountryCode(),
            AacpPacketCodec.encodeMagicKeysRequest()
        )
        for (packet in followUps) {
            if (!writePacketInternal(transport, packet)) {
                return false
            }
        }
        return true
    }

    /**
     * Reads L2CAP chunks into [AacpFramer].
     *
     * Variable-length opcodes (e.g. `INFORMATION 0x1D`, `BUD_ROLE 0x08`) lack an up-front length
     * header in [AacpFramer], so `feed()` buffers them until a subsequent header arrives. To avoid
     * dropping a lone variable packet while still reassembling split multi-chunk `INFORMATION`
     * packets, we:
     * 1. Flush immediately only once an accumulated `0x1D` frame holds all 11 NUL-delimited fields.
     * 2. Otherwise schedule a short [variableFlushDelayMs] idle flush that is cancelled immediately
     *    if the next socket chunk arrives in time.
     */
    private suspend fun runReaderLoop(
        transport: AacpTransport,
        framerMutex: Mutex,
        onScheduleFlush: () -> Unit,
        onCancelFlush: suspend () -> Unit,
        onFeedChunk: (ByteArray) -> Pair<List<ByteArray>, Boolean>,
        onFlushEof: () -> List<ByteArray>,
        onFrame: suspend (ByteArray) -> Unit
    ) {
        val readBuffer = ByteArray(READ_BUFFER_SIZE)
        try {
            while (currentCoroutineContext().isActive) {
                val bytesRead = transport.read(readBuffer)
                if (bytesRead < 0) {
                    onCancelFlush()
                    val tailFrames = framerMutex.withLock { onFlushEof() }
                    for (frame in tailFrames) {
                        onFrame(frame)
                    }
                    break
                }
                if (bytesRead == 0) continue

                onCancelFlush()
                val chunk = readBuffer.copyOfRange(0, bytesRead)
                val (frames, hasPendingTail) = framerMutex.withLock {
                    onFeedChunk(chunk)
                }

                for (frame in frames) {
                    onFrame(frame)
                }
                if (hasPendingTail) {
                    onScheduleFlush()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            // Normal socket close / link drop path.
        } finally {
            withContext(NonCancellable) {
                onCancelFlush()
            }
        }
    }

    private suspend fun handleInboundFrame(
        frame: ByteArray,
        ownerJob: Job?,
        firstHardwareEvent: CompletableDeferred<Unit>,
        onReady: () -> Unit
    ) {
        logPacket(PacketDirection.RX, frame)
        val event = AacpPacketCodec.decode(
            raw = frame,
            primaryIsLeft = primaryIsLeft,
            nowElapsedMs = clockElapsedMs()
        )
        var remappedEarEvent: AacpEvent.EarDetection? = null
        when (event) {
            is AacpEvent.BatteryInfo -> {
                val detectedPrimary = event.primaryIsLeft
                if (detectedPrimary != null && detectedPrimary != primaryIsLeft) {
                    primaryIsLeft = detectedPrimary
                    runCatching {
                        Log.d(AACP_LOG_TAG, "Primary bud role updated from BATTERY_INFO: primaryIsLeft=$primaryIsLeft")
                    }
                    lastRawEarPlacement?.let { (rawPrimary, rawSecondary) ->
                        if (rawPrimary != rawSecondary) {
                            remappedEarEvent = if (primaryIsLeft) {
                                AacpEvent.EarDetection(left = rawPrimary, right = rawSecondary)
                            } else {
                                AacpEvent.EarDetection(left = rawSecondary, right = rawPrimary)
                            }
                        }
                    }
                }
            }
            is AacpEvent.EarDetection -> {
                lastRawEarPlacement = if (primaryIsLeft) {
                    event.left to event.right
                } else {
                    event.right to event.left
                }
            }
            is AacpEvent.BudRole -> {
                primaryIsLeft = event.primaryIsLeft
            }
            is AacpEvent.ControlCommandReceived -> {
                hardwareEchoSeqByControl.compute(event.command.id) { _, prev -> (prev ?: 0L) + 1L }
                _confirmedControls.update { current ->
                    LinkedHashMap(current).apply {
                        put(event.command.id, event.command.value.copyOf())
                    }
                }
                commandQueue.onControlEcho(event.command)
            }
            else -> Unit
        }

        if (event !is AacpEvent.Unknown) {
            if (transitionHandshakingToReady(ownerJob)) {
                onReady()
            }
            firstHardwareEvent.complete(Unit)
        }

        _events.emit(event)
        remappedEarEvent?.let { _events.emit(it) }
    }

    private fun transitionSessionPhase(ownerJob: Job?, target: ConnectionPhase): Boolean =
        synchronized(stateLock) {
            if (explicitDisconnect || ownerJob == null || sessionManagerJob !== ownerJob) {
                false
            } else {
                _connectionPhase.value = target
                handshakeStartedAtMs = if (target == ConnectionPhase.HANDSHAKING) clockElapsedMs() else null
                true
            }
        }

    private fun transitionHandshakingToReady(ownerJob: Job?): Boolean =
        synchronized(stateLock) {
            if (explicitDisconnect || ownerJob == null || sessionManagerJob !== ownerJob) {
                false
            } else if (_connectionPhase.value == ConnectionPhase.HANDSHAKING) {
                _connectionPhase.value = ConnectionPhase.READY
                true
            } else {
                false
            }
        }

    private suspend fun writeToActiveTransport(packet: ByteArray): Boolean {
        val transport = activeTransport ?: return false
        if (!transport.isConnected) return false
        return writePacketInternal(transport, packet)
    }

    private suspend fun writePacketInternal(transport: AacpTransport, packet: ByteArray): Boolean {
        return try {
            transport.write(packet)
            logPacket(PacketDirection.TX, packet)
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            false
        }
    }

    private fun logPacket(direction: PacketDirection, packet: ByteArray) {
        val entry = PacketLogEntry(
            timestampElapsedMs = clockElapsedMs(),
            direction = direction,
            opcodeHex = extractOpcodeHex(packet),
            rawHex = packet.toHexString()
        )
        synchronized(diagnosticsLock) {
            _diagnostics.value = packetBuffer.appendAndSnapshot(entry)
        }
        if (packet.size >= 6 &&
            (packet[4] == AacpOpcodes.CONTROL_COMMAND ||
                packet[4] == AacpOpcodes.EAR_DETECTION ||
                packet[4] == AacpOpcodes.BUD_ROLE ||
                packet[4] == AacpOpcodes.BATTERY_INFO ||
                packet[4] == AacpOpcodes.HEADPHONE_ACCOMMODATION ||
                packet[4] == AacpOpcodes.CUSTOM_EQ ||
                packet[4] == AacpOpcodes.REQUEST_NOTIFICATIONS)
        ) {
            runCatching { Log.d(AACP_LOG_TAG, "${direction.name} ${entry.rawHex}") }
        }
    }

    private fun appendBoundedProbe(existing: ByteArray, chunk: ByteArray): ByteArray {
        val combined = existing + chunk
        return if (combined.size <= MAX_INFO_PROBE_BYTES) {
            combined
        } else {
            ByteArray(0)
        }
    }

    private fun isCompleteInformationFrame(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        var headerIndex = -1
        for (i in 0..(bytes.size - AacpOpcodes.MIN_PACKET_SIZE)) {
            if (AacpOpcodes.isMessageHeader(bytes, i) && bytes[i + 4] == AacpOpcodes.INFORMATION) {
                headerIndex = i
                break
            }
        }
        if (headerIndex < 0) return false
        if (bytes.last() != 0x00.toByte()) return false

        var nulCount = 0
        val stringsOffset = AacpPacketCodec.informationStringsOffset(bytes.copyOfRange(headerIndex, bytes.size))
        for (i in (headerIndex + stringsOffset) until bytes.size) {
            if (bytes[i] == 0x00.toByte()) {
                nulCount++
            }
        }
        return nulCount >= INFORMATION_FIELD_COUNT
    }

    companion object {
        const val DEFAULT_HANDSHAKE_TIMEOUT_MS: Long = 1_200L
        const val DEFAULT_ACK_TIMEOUT_MS: Long = 800L
        const val DEFAULT_MAX_COMMAND_RETRIES: Int = 2
        const val DEFAULT_VARIABLE_FLUSH_DELAY_MS: Long = 35L
        val DEFAULT_RECONNECT_DELAYS_MS: List<Long> = listOf(500L, 1_000L, 2_000L)
        const val DEFAULT_AACP_CONNECT_TIMEOUT_MS: Long = 8_000L

        private const val AACP_LOG_TAG: String = "ApodsAacp"
        private const val HANDSHAKE_PRIMARY: Byte = 0x03
        private const val HANDSHAKE_FALLBACK: Byte = 0x02
        private const val EVENTS_BUFFER_CAPACITY: Int = 64
        private const val READ_BUFFER_SIZE: Int = 4096
        private const val MAX_INFO_PROBE_BYTES: Int = 4096
        private const val INFORMATION_FIELD_COUNT: Int = 11
        private const val READY_RESET_THRESHOLD_MS: Long = 10_000L

        // A live channel answers the handshake in ~200 ms (0.18 s seen on the Fold 8); audio
        // connected 1.23 s after a dead one opened, so 600 ms leaves margin both ways.
        private const val AUDIO_REOPEN_MIN_UNANSWERED_MS: Long = 600L

        private fun defaultElapsedRealtimeMs(): Long = try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }
}
