package com.fenix.apods.extras.gestures

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.model.StemPressType
import com.fenix.apods.protocol.rtbuddy.RtBuddyCodec
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Transport abstraction decoupling [GesturesCoordinator] tests from Android [ApodsEngine]. */
interface GesturesTransport {
    val snapshot: StateFlow<ApodsSnapshot>
    val events: SharedFlow<AacpEvent>
    suspend fun sendPacket(raw: ByteArray): Boolean

    suspend fun updateRawGestureSubscription(
        owner: String,
        single: Boolean = false,
        double: Boolean = false,
        triple: Boolean = false,
        long: Boolean = false
    ): Boolean = sendPacket(
        AacpPacketCodec.encodeRawGesturesConfig(
            single = single,
            double = double,
            triple = triple,
            long = long
        )
    )
}

class EngineGesturesTransport(
    private val engine: ApodsEngine
) : GesturesTransport {
    override val snapshot: StateFlow<ApodsSnapshot> = engine.snapshot
    override val events: SharedFlow<AacpEvent> = engine.events
    override suspend fun sendPacket(raw: ByteArray): Boolean = engine.sendFireAndForget(raw)
    override suspend fun updateRawGestureSubscription(
        owner: String,
        single: Boolean,
        double: Boolean,
        triple: Boolean,
        long: Boolean
    ): Boolean = engine.updateRawGestureSubscription(
        owner = owner,
        single = single,
        double = double,
        triple = triple,
        long = long
    )
}

/** Notification alert hook invoked when [PostureMonitor] detects sustained neck slouching. */
interface PostureAlertBridge {
    fun notifySlouch(state: PostureState)
}

/** Android notification alert implementation guarded by `POST_NOTIFICATIONS` permission checks. */
class AndroidPostureAlertBridge(context: Context) : PostureAlertBridge {
    private val appContext = context.applicationContext

    override fun notifySlouch(state: PostureState) {
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)

        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_ROUTE, ROUTE_GESTURES_POSTURE)
        }
        val contentPendingIntent = if (launchIntent != null) {
            PendingIntent.getActivity(
                appContext,
                REQ_POSTURE_OPEN,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            null
        }

        val durationSeconds = (state.slouchElapsedMs / 1_000L).coerceAtLeast(1L)
        val notification = Notification.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_gestures_posture_alert)
            .setContentTitle("Neck Posture Check")
            .setContentText(
                "Head tilted ${state.currentTiltDegrees}° from upright for ${durationSeconds}s. Straighten up or recalibrate."
            )
            .setAutoCancel(true)
            .apply {
                if (contentPendingIntent != null) {
                    setContentIntent(contentPendingIntent)
                }
            }
            .build()

        try {
            manager.notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notification permission revoked dynamically.
        }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Sustained neck-slouch reminders from 6-DOF AirPods posture tracking"
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "apods_posture_alerts"
        const val CHANNEL_NAME = "Neck Posture Reminders"
        const val NOTIFICATION_ID = 4201
        const val EXTRA_OPEN_ROUTE = "com.fenix.apods.extra.OPEN_ROUTE"
        const val ROUTE_GESTURES_POSTURE = "gestures_posture"
        private const val REQ_POSTURE_OPEN = 5201
    }
}

data class GesturesUiState(
    val connectionPhase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val isAirPodsReady: Boolean = false,
    val isMotionStreaming: Boolean = false,
    val callGesturesEnabled: Boolean = false,
    val notificationGesturesEnabled: Boolean = false,
    val postureConfig: PostureConfig = PostureConfig(),
    val postureState: PostureState = PostureState(),
    val latestReading: RtBuddyEvent.MotionReading? = null,
    val lastDetectedGesture: HeadGesture? = null,
    val lastGestureElapsedMs: Long? = null,
    val cameraStemTrigger: CameraStemTrigger = CameraStemTrigger.OFF,
    val calibratedPoints: Map<String, CalibratedPoint> = emptyMap(),
    val statusMessage: String? = null
)

/**
 * Coordinates the 6-DOF `RTBuddy` motion stream (`20_000L` us / 50 Hz), routes recognized head
 * gestures to calls & actionable notifications, evaluates neck posture alerts, and dispatches
 * `StemPress` camera shutter triggers over `RAW_GESTURES_CONFIG` (`0x39`).
 */
class GesturesCoordinator(
    private val transport: GesturesTransport,
    private val settingsStore: GesturesSettingsStore,
    private val callGestureCoordinator: CallGestureCoordinator,
    private val notificationBridge: NotificationGestureBridge,
    private val postureAlertBridge: PostureAlertBridge,
    private val cameraShutterBridge: CameraShutterBridge,
    private val scope: CoroutineScope,
    private val detector: HeadGestureDetector = HeadGestureDetector(),
    private val postureMonitor: PostureMonitor = PostureMonitor(settingsStore.calibratedBaseline)
) {
    private val stateMutex = Mutex()
    private var nextSeq: Int = 1
    private var motionStreamActive: Boolean = false
    private var activeMotionService: SensorServiceType? = null
    private var needsCameraConfigSync: Boolean = settingsStore.cameraStemTrigger != CameraStemTrigger.OFF
    private var cameraSubscriptionRegistered: Boolean = false
    private var testShutterJob: Job? = null

    private val _uiState = MutableStateFlow(
        GesturesUiState(
            connectionPhase = transport.snapshot.value.connectionPhase,
            isAirPodsReady = transport.snapshot.value.connectionPhase == ConnectionPhase.READY,
            callGesturesEnabled = settingsStore.callGesturesEnabled,
            notificationGesturesEnabled = settingsStore.notificationGesturesEnabled,
            postureConfig = settingsStore.postureConfig,
            postureState = postureMonitor.state.value,
            cameraStemTrigger = settingsStore.cameraStemTrigger,
            calibratedPoints = settingsStore.loadCalibratedPoints()
        )
    )
    val uiState: StateFlow<GesturesUiState> = _uiState.asStateFlow()

    init {
        refreshCallMonitoring()
        scope.coroutineContext[Job]?.invokeOnCompletion {
            shutdown()
        }
        observeSnapshot()
        observeEvents()
    }

    fun setCallGesturesEnabled(enabled: Boolean) {
        runCatching { settingsStore.callGesturesEnabled = enabled }
        _uiState.update { it.copy(callGesturesEnabled = enabled) }
        if (!enabled && !_uiState.value.notificationGesturesEnabled) {
            detector.reset()
        }
        runCatching { callGestureCoordinator.setMonitoringEnabled(enabled) }
        requestSync()
    }

    fun refreshCallMonitoring() {
        runCatching {
            callGestureCoordinator.setMonitoringEnabled(_uiState.value.callGesturesEnabled)
        }
    }

    fun shutdown() {
        runCatching { callGestureCoordinator.setMonitoringEnabled(false) }
    }

    fun setNotificationGesturesEnabled(enabled: Boolean) {
        runCatching { settingsStore.notificationGesturesEnabled = enabled }
        _uiState.update { it.copy(notificationGesturesEnabled = enabled) }
        if (!enabled && !_uiState.value.callGesturesEnabled) {
            detector.reset()
        }
        requestSync()
    }

    fun setPostureEnabled(enabled: Boolean) {
        updatePostureConfig { it.copy(enabled = enabled) }
    }

    fun updatePostureConfig(transform: (PostureConfig) -> PostureConfig) {
        val updated = transform(_uiState.value.postureConfig)
        runCatching { settingsStore.postureConfig = updated }
        if (!updated.enabled) {
            postureMonitor.resetTimer()
        }
        _uiState.update {
            it.copy(
                postureConfig = updated,
                postureState = postureMonitor.state.value
            )
        }
        requestSync()
    }

    fun calibratePosture() {
        val reading = _uiState.value.latestReading ?: run {
            _uiState.update {
                it.copy(statusMessage = "Wait for live 6-DOF IMU reading before calibrating")
            }
            return
        }
        val upright = reading.headOrientation()
        postureMonitor.calibrate(upright)
        runCatching { settingsStore.calibratedBaseline = upright }
        _uiState.update {
            it.copy(
                postureState = postureMonitor.state.value,
                statusMessage = "Calibrated upright posture. Tilt is now measured from here."
            )
        }
    }

    fun setCameraStemTrigger(trigger: CameraStemTrigger) {
        runCatching { settingsStore.cameraStemTrigger = trigger }
        _uiState.update { it.copy(cameraStemTrigger = trigger) }
        scope.launch {
            stateMutex.withLock {
                needsCameraConfigSync = true
                syncDevicesLocked(transport.snapshot.value)
            }
        }
    }

    fun saveCalibratedPoint(point: CalibratedPoint) {
        val pkg = point.packageName.trim()
        if (pkg.isEmpty() || !point.normalizedX.isFinite() || !point.normalizedY.isFinite()) return
        val normalized = CalibratedPoint(
            packageName = pkg,
            normalizedX = point.normalizedX.coerceIn(0f, 1f),
            normalizedY = point.normalizedY.coerceIn(0f, 1f)
        )
        runCatching { settingsStore.saveCalibratedPoint(normalized) }
        _uiState.update { current ->
            val next = LinkedHashMap(current.calibratedPoints).apply { put(pkg, normalized) }
            current.copy(
                calibratedPoints = next,
                statusMessage = "Saved crosshair target for $pkg"
            )
        }
    }

    fun removeCalibratedPoint(packageName: String) {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return
        runCatching { settingsStore.removeCalibratedPoint(pkg) }
        _uiState.update { current ->
            val next = LinkedHashMap(current.calibratedPoints).apply { remove(pkg) }
            current.copy(calibratedPoints = next)
        }
    }

    fun simulateHeadGesture(gesture: HeadGesture) {
        scope.launch {
            val timestamp = _uiState.value.latestReading?.receivedAtElapsedMs ?: 0L
            _uiState.update {
                it.copy(lastDetectedGesture = gesture, lastGestureElapsedMs = timestamp)
            }
            dispatchHeadGestureSafely(gesture, bypassEnabledGuard = false)
        }
    }

    /**
     * Opens the default camera, waits until it is in front, then fires the shutter once.
     * Tapping straight away would only ever hit Apods itself, which is in front when the button is pressed.
     */
    fun triggerTestCameraShutter() {
        if (!cameraShutterBridge.isAccessibilityActive()) {
            _uiState.update {
                it.copy(statusMessage = "Enable Apods Camera Accessibility Service to trigger shutter")
            }
            return
        }
        testShutterJob?.cancel()
        testShutterJob = scope.launch {
            try {
                if (!cameraShutterBridge.launchCamera()) {
                    _uiState.update { it.copy(statusMessage = "No camera app could be opened for the test") }
                    return@launch
                }
                var waitedMs = 0L
                while (!cameraShutterBridge.isCameraInForeground() && waitedMs < TEST_SHUTTER_CAMERA_WAIT_MS) {
                    delay(TEST_SHUTTER_POLL_MS)
                    waitedMs += TEST_SHUTTER_POLL_MS
                }
                if (!cameraShutterBridge.isCameraInForeground()) {
                    _uiState.update { it.copy(statusMessage = "Camera did not open in time, so no photo was taken") }
                    return@launch
                }
                // Give the viewfinder a moment to finish starting before pressing its shutter.
                delay(TEST_SHUTTER_SETTLE_MS)
                val triggered = cameraShutterBridge.triggerShutter(_uiState.value.calibratedPoints)
                _uiState.update {
                    it.copy(
                        statusMessage = if (triggered) {
                            "Test shutter fired in the camera"
                        } else {
                            "No camera shutter detected (set a crosshair for this camera)"
                        }
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(statusMessage = "Camera shutter action failed: ${t.message ?: "accessibility error"}")
                }
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun requestSync() {
        scope.launch {
            stateMutex.withLock {
                syncDevicesLocked(transport.snapshot.value)
            }
        }
    }

    private fun observeSnapshot() {
        scope.launch {
            transport.snapshot
                .map { it.connectionPhase to it.metadata?.version3 }
                .distinctUntilChanged()
                .collect {
                    stateMutex.withLock {
                        syncDevicesLocked(transport.snapshot.value)
                    }
                }
        }
    }

    private fun observeEvents() {
        scope.launch {
            transport.events.collect { event ->
                handleEventSafely(event)
            }
        }
    }

    private suspend fun syncDevicesLocked(snap: ApodsSnapshot) {
        val phase = snap.connectionPhase
        val isReady = phase == ConnectionPhase.READY
        val wantsMotion = wantsMotionStream(_uiState.value)

        when {
            isReady -> {
                val version3 = snap.metadata?.version3.orEmpty()
                val preferredService = RtBuddyCodec.selectMotionService(version3)
                if (wantsMotion && (!motionStreamActive || activeMotionService != preferredService)) {
                    val previousService = activeMotionService
                    if (motionStreamActive && previousService != null && previousService != preferredService) {
                        val stopOldPacket = RtBuddyCodec.encodeSetReportInterval(
                            service = previousService,
                            intervalMicros = 0L,
                            seq = nextSeq++
                        )
                        sendSafely(stopOldPacket, "Failed to stop 6-DOF motion stream")
                    }
                    val startPacket = RtBuddyCodec.encodeSetReportInterval(
                        service = preferredService,
                        intervalMicros = MOTION_INTERVAL_MICROS,
                        seq = nextSeq++
                    )
                    if (sendSafely(startPacket, "Failed to start 6-DOF motion stream")) {
                        motionStreamActive = true
                        activeMotionService = preferredService
                    }
                } else if (!wantsMotion && motionStreamActive) {
                    val stopService = activeMotionService ?: preferredService
                    val stopPacket = RtBuddyCodec.encodeSetReportInterval(
                        service = stopService,
                        intervalMicros = 0L,
                        seq = nextSeq++
                    )
                    sendSafely(stopPacket, "Failed to stop 6-DOF motion stream")
                    motionStreamActive = false
                    activeMotionService = null
                    detector.reset()
                    postureMonitor.resetTimer()
                }

                if (needsCameraConfigSync) {
                    val trigger = _uiState.value.cameraStemTrigger
                    val synced = try {
                        val ok = transport.updateRawGestureSubscription(
                            owner = CAMERA_REMOTE_GESTURE_OWNER,
                            single = trigger == CameraStemTrigger.SINGLE,
                            double = trigger == CameraStemTrigger.DOUBLE,
                            triple = false,
                            long = false
                        )
                        if (!ok) {
                            _uiState.update {
                                it.copy(statusMessage = "Failed to configure stem camera trigger: AirPods rejected packet")
                            }
                        }
                        ok
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        _uiState.update {
                            it.copy(
                                statusMessage = "Failed to configure stem camera trigger: ${t.message ?: "transport error"}"
                            )
                        }
                        false
                    }
                    if (synced) {
                        needsCameraConfigSync = false
                        cameraSubscriptionRegistered = trigger != CameraStemTrigger.OFF
                    }
                }
            }

            phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.BLE_NEARBY -> {
                motionStreamActive = false
                activeMotionService = null
                if (_uiState.value.cameraStemTrigger != CameraStemTrigger.OFF || cameraSubscriptionRegistered) {
                    needsCameraConfigSync = true
                }
                detector.reset()
                postureMonitor.resetTimer()
                _uiState.update { it.copy(latestReading = null) }
            }

            else -> {
                // Transient RECONNECTING / HANDSHAKING / CONNECTING_* states pause streaming cleanly.
                motionStreamActive = false
                if (_uiState.value.cameraStemTrigger != CameraStemTrigger.OFF || cameraSubscriptionRegistered) {
                    needsCameraConfigSync = true
                }
            }
        }

        _uiState.update { current ->
            current.copy(
                connectionPhase = phase,
                isAirPodsReady = isReady,
                isMotionStreaming = motionStreamActive,
                postureState = postureMonitor.state.value
            )
        }
    }

    private suspend fun sendSafely(packet: ByteArray, errorPrefix: String): Boolean {
        return try {
            val ok = transport.sendPacket(packet)
            if (!ok) {
                _uiState.update { it.copy(statusMessage = "$errorPrefix: AirPods rejected packet") }
            }
            ok
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update { it.copy(statusMessage = "$errorPrefix: ${t.message ?: "transport error"}") }
            false
        }
    }

    private fun handleEventSafely(event: AacpEvent) {
        try {
            when (event) {
                is AacpEvent.RtBuddyReceived -> {
                    val buddyEvent = event.event
                    if (buddyEvent is RtBuddyEvent.MotionReading) {
                        handleMotionReading(buddyEvent)
                    }
                }

                is AacpEvent.StemPress -> handleStemPress(event.event.type)

                else -> Unit
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(statusMessage = "Gesture subsystem isolated error: ${t.message ?: "unknown error"}")
            }
        }
    }

    private fun handleMotionReading(reading: RtBuddyEvent.MotionReading) {
        val current = _uiState.value
        val gestureFeatureOn = current.callGesturesEnabled || current.notificationGesturesEnabled
        val detectedGesture = if (gestureFeatureOn) {
            runCatching { detector.feed(reading) }.getOrNull()
        } else {
            null
        }

        val postureTriggered = runCatching {
            postureMonitor.feed(reading, current.postureConfig)
        }.getOrDefault(false)

        _uiState.update {
            it.copy(
                latestReading = reading,
                postureState = postureMonitor.state.value,
                lastDetectedGesture = detectedGesture ?: it.lastDetectedGesture,
                lastGestureElapsedMs = if (detectedGesture != null) {
                    reading.receivedAtElapsedMs
                } else {
                    it.lastGestureElapsedMs
                }
            )
        }

        if (detectedGesture != null) {
            dispatchHeadGestureSafely(detectedGesture, bypassEnabledGuard = false)
        }

        if (postureTriggered) {
            try {
                postureAlertBridge.notifySlouch(postureMonitor.state.value)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(statusMessage = "Posture alert failed: ${t.message ?: "notification error"}")
                }
            }
        }
    }

    private fun dispatchHeadGestureSafely(gesture: HeadGesture, bypassEnabledGuard: Boolean) {
        val current = _uiState.value
        val callEnabled = bypassEnabledGuard || current.callGesturesEnabled
        val notifEnabled = bypassEnabledGuard || current.notificationGesturesEnabled

        var handledByCall = false
        if (callEnabled) {
            handledByCall = try {
                callGestureCoordinator.onHeadGesture(gesture, enabled = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(statusMessage = "Call gesture failed: ${t.message ?: "telecom error"}")
                }
                false
            }
        }

        if (!handledByCall && notifEnabled) {
            try {
                notificationBridge.onHeadGesture(gesture)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update {
                    it.copy(statusMessage = "Notification gesture failed: ${t.message ?: "listener error"}")
                }
            }
        }
    }

    private fun handleStemPress(pressType: StemPressType) {
        val current = _uiState.value
        val matches = when (current.cameraStemTrigger) {
            CameraStemTrigger.OFF -> false
            CameraStemTrigger.SINGLE -> pressType == StemPressType.SINGLE
            CameraStemTrigger.DOUBLE -> pressType == StemPressType.DOUBLE
        }
        if (!matches) return

        try {
            if (!cameraShutterBridge.isAccessibilityActive()) {
                _uiState.update {
                    it.copy(statusMessage = "Camera Accessibility Service is off — enable it to fire shutter")
                }
                return
            }
            cameraShutterBridge.triggerShutter(current.calibratedPoints)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            _uiState.update {
                it.copy(statusMessage = "Camera remote error: ${t.message ?: "accessibility error"}")
            }
        }
    }

    private fun wantsMotionStream(state: GesturesUiState): Boolean =
        state.callGesturesEnabled || state.notificationGesturesEnabled || state.postureConfig.enabled

    companion object {
        const val MOTION_INTERVAL_MICROS: Long = 20_000L
        const val TEST_SHUTTER_CAMERA_WAIT_MS: Long = 5_000L
        const val TEST_SHUTTER_POLL_MS: Long = 250L
        const val TEST_SHUTTER_SETTLE_MS: Long = 1_000L
        const val CAMERA_REMOTE_GESTURE_OWNER: String = "camera_remote"
    }
}
