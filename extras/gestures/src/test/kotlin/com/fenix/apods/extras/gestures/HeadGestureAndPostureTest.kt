package com.fenix.apods.extras.gestures

import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.aacp.AacpEvent
import com.fenix.apods.protocol.aacp.AacpPacketCodec
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.protocol.model.PodSide
import com.fenix.apods.protocol.model.StemPressEvent
import com.fenix.apods.protocol.model.StemPressType
import com.fenix.apods.protocol.rtbuddy.RtBuddyCodec
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import com.fenix.apods.protocol.rtbuddy.proto.SensorDataWX
import com.fenix.apods.protocol.rtbuddy.proto.SensorServiceType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@OptIn(ExperimentalCoroutinesApi::class)
class HeadGestureAndPostureTest {

    private fun testMetadata(version3: String = "9A123"): DeviceMetadata = DeviceMetadata(
        name = "AirPods Pro 3",
        modelNumber = "A3063",
        manufacturer = "Apple",
        serialNumber = "SERIAL001",
        firmwareVersion1 = version3,
        firmwareVersion2 = version3,
        hardwareRevision = "1.0",
        updaterId = "0",
        leftSerialNumber = "LEFT001",
        rightSerialNumber = "RIGHT001",
        version3 = version3
    )

    private fun motion(
        pitch: Int = 0,
        roll: Int = 0,
        yaw: Int = 0,
        horizAccel: Int = 0,
        vertAccel: Int = 0,
        tMs: Long = 0L
    ): RtBuddyEvent.MotionReading = RtBuddyEvent.MotionReading(
        orientation1 = pitch.toShort(),
        orientation2 = roll.toShort(),
        orientation3 = yaw.toShort(),
        horizAccel = horizAccel.toShort(),
        vertAccel = vertAccel.toShort(),
        receivedAtElapsedMs = tMs
    )

    /**
     * A reading whose orientation quaternion is [degrees] of rotation about the axis (ax, ay, az).
     * Level is the identity orientation, whose "up" is the z axis: rotating about x nods the head,
     * rotating about z turns it.
     */
    private fun rotated(ax: Double, ay: Double, az: Double, degrees: Double, tMs: Long): RtBuddyEvent.MotionReading {
        val norm = kotlin.math.sqrt(ax * ax + ay * ay + az * az)
        val s = sin(degrees * PI / 360.0) * 32767.0 / norm
        return RtBuddyEvent.MotionReading(
            orientation1 = (ax * s).roundToInt().toShort(),
            orientation2 = (ay * s).roundToInt().toShort(),
            orientation3 = (az * s).roundToInt().toShort(),
            horizAccel = 0,
            vertAccel = 0,
            receivedAtElapsedMs = tMs
        )
    }

    private fun nodAngle(degrees: Double, tMs: Long) = rotated(1.0, 0.0, 0.0, degrees, tMs)
    private fun turnAngle(degrees: Double, tMs: Long) = rotated(0.0, 0.0, 1.0, degrees, tMs)

    /** A reading whose orientation quaternion is [degrees] of rotation about the x axis from level. */
    private fun tilted(degrees: Double, tMs: Long = 0L): RtBuddyEvent.MotionReading =
        motion(pitch = (sin(degrees * PI / 360.0) * 32767.0).roundToInt(), tMs = tMs)

    private class FakeCallActionBridge(
        var permissionsGranted: Boolean = true,
        var ringing: Boolean = false
    ) : CallActionBridge {
        var acceptCalls = 0
        var endCalls = 0
        var monitoringStartCalls = 0
        var monitoringStopCalls = 0
        var isMonitoringActive = false
        val cues = mutableListOf<Boolean>()
        var throwOnAction: Throwable? = null

        override fun hasPhonePermissions(): Boolean = permissionsGranted

        override fun startMonitoringCallState() {
            throwOnAction?.let { throw it }
            monitoringStartCalls++
            isMonitoringActive = true
        }

        override fun stopMonitoringCallState() {
            monitoringStopCalls++
            isMonitoringActive = false
        }

        override fun isRinging(): Boolean {
            throwOnAction?.let { throw it }
            return ringing
        }

        override fun acceptRingingCall(): Boolean {
            throwOnAction?.let { throw it }
            acceptCalls++
            return true
        }

        override fun endCall(): Boolean {
            throwOnAction?.let { throw it }
            endCalls++
            return true
        }

        override fun playConfirmationCue(accepted: Boolean) {
            cues += accepted
        }
    }

    private class FakeNotificationGestureBridge : NotificationGestureBridge {
        val handledGestures = mutableListOf<HeadGesture>()
        var returnValue = true
        var throwOnGesture: Throwable? = null

        override fun onHeadGesture(gesture: HeadGesture): Boolean {
            throwOnGesture?.let { throw it }
            handledGestures += gesture
            return returnValue
        }
    }

    private class FakePostureAlertBridge : PostureAlertBridge {
        val alerts = mutableListOf<PostureState>()
        var throwOnAlert: Throwable? = null

        override fun notifySlouch(state: PostureState) {
            throwOnAlert?.let { throw it }
            alerts += state
        }
    }

    private class FakeCameraShutterBridge(
        var active: Boolean = true
    ) : CameraShutterBridge {
        val triggeredWith = mutableListOf<Map<String, CalibratedPoint>>()
        var returnValue = true
        var throwOnTrigger: Throwable? = null
        var cameraLaunchSucceeds = true
        var cameraLaunches = 0
        var cameraInForeground = false

        override fun isAccessibilityActive(): Boolean = active

        override fun triggerShutter(calibratedPoints: Map<String, CalibratedPoint>): Boolean {
            throwOnTrigger?.let { throw it }
            triggeredWith += calibratedPoints.toMap()
            return returnValue
        }

        override fun launchCamera(): Boolean {
            cameraLaunches++
            return cameraLaunchSucceeds
        }

        override fun isCameraInForeground(): Boolean = cameraInForeground
    }

    private class FakeGesturesTransport(
        initialSnapshot: ApodsSnapshot = ApodsSnapshot(
            connectionPhase = ConnectionPhase.READY,
            metadata = DeviceMetadata(
                name = "AirPods Pro 3",
                modelNumber = "A3063",
                manufacturer = "Apple",
                serialNumber = "SERIAL001",
                firmwareVersion1 = "9A123",
                firmwareVersion2 = "9A123",
                hardwareRevision = "1.0",
                updaterId = "0",
                leftSerialNumber = "LEFT001",
                rightSerialNumber = "RIGHT001",
                version3 = "9A123"
            )
        )
    ) : GesturesTransport {
        private val _snapshot = MutableStateFlow(initialSnapshot)
        override val snapshot: StateFlow<ApodsSnapshot> = _snapshot.asStateFlow()

        private val _events = MutableSharedFlow<AacpEvent>(extraBufferCapacity = 64)
        override val events: SharedFlow<AacpEvent> = _events.asSharedFlow()

        val sentPackets = mutableListOf<ByteArray>()
        var throwOnSend: Throwable? = null
        var sendReturnValue: Boolean = true

        fun updateSnapshot(transform: (ApodsSnapshot) -> ApodsSnapshot) {
            _snapshot.value = transform(_snapshot.value)
        }

        suspend fun emitEvent(event: AacpEvent) {
            _events.emit(event)
        }

        override suspend fun sendPacket(raw: ByteArray): Boolean {
            throwOnSend?.let { throw it }
            sentPackets += raw.copyOf()
            return sendReturnValue
        }
    }

    private class InMemoryGesturesSettingsStore : GesturesSettingsStore {
        override var callGesturesEnabled: Boolean = false
        override var notificationGesturesEnabled: Boolean = false
        override var postureConfig: PostureConfig = PostureConfig()
        override var calibratedBaseline: HeadOrientation? = null
        override var cameraStemTrigger: CameraStemTrigger = CameraStemTrigger.OFF
        private val points = LinkedHashMap<String, CalibratedPoint>()

        override fun loadCalibratedPoints(): Map<String, CalibratedPoint> = points.toMap()

        override fun saveCalibratedPoint(point: CalibratedPoint) {
            points[point.packageName] = point
        }

        override fun removeCalibratedPoint(packageName: String) {
            points.remove(packageName)
        }
    }

    @Test
    fun testNodSequenceEmitsAcceptAndShakeSequenceEmitsDeclineAndSingleTurnDoesNotFalseTrigger() {
        val detector = HeadGestureDetector()

        // 1) Single head turn (glance right & hold, then return once) must NEVER trigger
        val singleTurn = listOf(
            turnAngle(0.0, tMs = 100L),
            turnAngle(20.0, tMs = 200L),
            turnAngle(40.0, tMs = 350L),
            turnAngle(20.0, tMs = 500L),
            turnAngle(0.0, tMs = 650L)
        )
        for (sample in singleTurn) {
            assertNull("Single head turn must not trigger", detector.feed(sample))
        }

        detector.reset()

        // 2) Equal nod and turn (ambiguous diagonal jitter) must NOT trigger
        val ambiguous = listOf(
            rotated(1.0, 0.0, 1.0, 0.0, tMs = 1000L),
            rotated(1.0, 0.0, 1.0, 14.0, tMs = 1150L),
            rotated(1.0, 0.0, 1.0, -14.0, tMs = 1300L),
            rotated(1.0, 0.0, 1.0, 14.0, tMs = 1450L)
        )
        for (sample in ambiguous) {
            assertNull("Equal orthogonal axes must not trigger", detector.feed(sample))
        }

        detector.reset()

        // 3) Deliberate repeated nod emits NOD_YES once and obeys 1500ms cooldown
        val nodSequence = listOf(
            nodAngle(2.0, tMs = 2_000L),
            nodAngle(12.0, tMs = 2_200L),
            nodAngle(-10.0, tMs = 2_400L),
            nodAngle(12.0, tMs = 2_600L)
        )
        val nodResults = nodSequence.mapNotNull { detector.feed(it) }
        assertEquals(listOf(HeadGesture.NOD_YES), nodResults)

        // Trailing oscillations inside 1500ms cooldown must NOT double-trigger
        val trailingDuringCooldown = listOf(
            nodAngle(-10.0, tMs = 2_900L),
            nodAngle(12.0, tMs = 3_200L),
            nodAngle(-10.0, tMs = 3_500L),
            nodAngle(12.0, tMs = 3_900L)
        )
        for (sample in trailingDuringCooldown) {
            assertNull("Cooldown must suppress repeat firing", detector.feed(sample))
        }

        // 4) After cooldown (> 2600 + 1500 = 4100ms), deliberate head shake emits SHAKE_NO
        val shakeSequence = listOf(
            turnAngle(0.0, tMs = 4_200L),
            turnAngle(15.0, tMs = 4_400L),
            turnAngle(-15.0, tMs = 4_600L),
            turnAngle(15.0, tMs = 4_800L)
        )
        val shakeResults = shakeSequence.mapNotNull { detector.feed(it) }
        assertEquals(listOf(HeadGesture.SHAKE_NO), shakeResults)

        // A shake while the head is tilted is still a shake: the turn is measured about "up".
        detector.reset()
        // Orientation = turn about the vertical (z) applied after a 30 degree tilt about x:
        // q = (cos t/2, 0, 0, sin t/2) * (cos 15, sin 15, 0, 0).
        val tiltedTurn = { tMs: Long, turnDegrees: Double ->
            val a0 = kotlin.math.cos(turnDegrees * PI / 360.0)
            val a3 = sin(turnDegrees * PI / 360.0)
            val b0 = kotlin.math.cos(15.0 * PI / 180.0)
            val b1 = sin(15.0 * PI / 180.0)
            RtBuddyEvent.MotionReading(
                orientation1 = (a0 * b1 * 32767.0).roundToInt().toShort(),
                orientation2 = (a3 * b1 * 32767.0).roundToInt().toShort(),
                orientation3 = (a3 * b0 * 32767.0).roundToInt().toShort(),
                horizAccel = 0,
                vertAccel = 0,
                receivedAtElapsedMs = tMs
            )
        }
        val tiltedShake = listOf(
            tiltedTurn(6_500L, 0.0),
            tiltedTurn(6_700L, 15.0),
            tiltedTurn(6_900L, -15.0),
            tiltedTurn(7_100L, 15.0)
        )
        assertEquals(listOf(HeadGesture.SHAKE_NO), tiltedShake.mapNotNull { detector.feed(it) })

        // 5) CallGestureCoordinator routes NOD_YES -> accept and SHAKE_NO -> decline only when ringing & permitted
        val bridge = FakeCallActionBridge(permissionsGranted = true, ringing = true)
        val callCoordinator = CallGestureCoordinator(bridge)

        assertTrue(callCoordinator.onHeadGesture(HeadGesture.NOD_YES, enabled = true))
        assertEquals(1, bridge.acceptCalls)
        assertEquals(0, bridge.endCalls)
        assertEquals(listOf(true), bridge.cues)

        assertTrue(callCoordinator.onHeadGesture(HeadGesture.SHAKE_NO, enabled = true))
        assertEquals(1, bridge.acceptCalls)
        assertEquals(1, bridge.endCalls)
        assertEquals(listOf(true, false), bridge.cues)

        // Missing permissions or not ringing -> no-op
        bridge.permissionsGranted = false
        assertFalse(callCoordinator.onHeadGesture(HeadGesture.NOD_YES, enabled = true))
        bridge.permissionsGranted = true
        bridge.ringing = false
        assertFalse(callCoordinator.onHeadGesture(HeadGesture.SHAKE_NO, enabled = true))
        assertEquals(1, bridge.acceptCalls)
        assertEquals(1, bridge.endCalls)
    }

    @Test
    fun testDetectorFindsEveryNodAndShakeInARealAirPodsPro3RecordingAndNothingElse() {
        // 43 s from AirPods Pro 3 at 50 Hz: still, nod twice, shake twice, slow turn left and back,
        // look down and back up, then a faster nod and a faster shake.
        val stream = requireNotNull(javaClass.classLoader?.getResourceAsStream("imu/airpods-pro3-nod-shake.csv"))
        val readings = stream.bufferedReader().readLines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { line ->
                val f = line.split(',').map { it.trim().toInt() }
                RtBuddyEvent.MotionReading(
                    orientation1 = f[1].toShort(),
                    orientation2 = f[2].toShort(),
                    orientation3 = f[3].toShort(),
                    horizAccel = f[4].toShort(),
                    vertAccel = f[5].toShort(),
                    receivedAtElapsedMs = f[0].toLong()
                )
            }
        assertTrue(readings.size > 2_000)

        val detector = HeadGestureDetector()
        val detected = readings.mapNotNull { reading -> detector.feed(reading)?.let { it to reading.receivedAtElapsedMs } }

        assertEquals(
            listOf(HeadGesture.NOD_YES, HeadGesture.SHAKE_NO, HeadGesture.NOD_YES, HeadGesture.SHAKE_NO),
            detected.map { it.first }
        )
        val times = detected.map { it.second }
        assertTrue("first nod at ${times[0]}", times[0] in 10_000L..13_000L)
        assertTrue("first shake at ${times[1]}", times[1] in 13_500L..16_500L)
        assertTrue("fast nod at ${times[2]}", times[2] in 34_500L..37_000L)
        assertTrue("fast shake at ${times[3]}", times[3] in 36_500L..39_500L)
    }

    @Test
    fun testPostureMonitorAlertsOnlyAfterSustainedThresholdDurationAndRespectsCooldown() {
        val monitor = PostureMonitor()
        val config = PostureConfig(
            enabled = true,
            tiltThresholdDegrees = 20,
            sustainedDurationMs = 30_000L,
            alertCooldownMs = 300_000L
        )
        monitor.calibrate(tilted(5.0).headOrientation())
        assertEquals(tilted(5.0).headOrientation(), monitor.state.value.calibratedBaseline)

        // 19 degrees from the baseline -> not slouching
        assertFalse(monitor.feed(tilted(24.0, tMs = 1_000L), config))
        assertFalse(monitor.state.value.isSlouching)
        assertEquals(19, monitor.state.value.currentTiltDegrees)
        assertEquals(0L, monitor.state.value.slouchElapsedMs)

        // Slouch starts at t = 10_000 (21 degrees >= threshold)
        assertFalse(monitor.feed(tilted(26.0, tMs = 10_000L), config))
        assertTrue(monitor.state.value.isSlouching)
        assertEquals(21, monitor.state.value.currentTiltDegrees)
        assertFalse(monitor.feed(tilted(30.0, tMs = 24_999L), config))
        assertEquals(14_999L, monitor.state.value.slouchElapsedMs)

        // User straightens up at t = 25_000 -> slouch timer MUST reset immediately!
        assertFalse(monitor.feed(tilted(7.0, tMs = 25_000L), config))
        assertFalse(monitor.state.value.isSlouching)
        assertEquals(0L, monitor.state.value.slouchElapsedMs)

        // Tilting the other way counts too. Must wait the full 30_000ms from 26_000 (until 56_000)
        assertFalse(monitor.feed(tilted(-20.0, tMs = 26_000L), config))
        assertFalse(monitor.feed(tilted(-22.0, tMs = 55_999L), config))
        assertTrue(monitor.feed(tilted(-22.0, tMs = 56_000L), config))
        assertEquals(56_000L, monitor.state.value.lastAlertElapsedMs)

        // Within 300_000ms cooldown -> never fires again even after sustained slouch
        assertFalse(monitor.feed(tilted(-22.0, tMs = 57_000L), config))
        assertFalse(monitor.feed(tilted(6.0, tMs = 200_000L), config))
        assertFalse(monitor.feed(tilted(40.0, tMs = 300_000L), config))
        assertFalse(monitor.feed(tilted(40.0, tMs = 355_999L), config))

        // At t = 356_000ms (cooldown = 300_000ms elapsed AND sustained 56_000ms >= 30_000ms) -> fires!
        assertTrue(monitor.feed(tilted(40.0, tMs = 356_000L), config))
        assertEquals(356_000L, monitor.state.value.lastAlertElapsedMs)

        // Disabled config never alerts and resets timer
        assertFalse(monitor.feed(tilted(60.0, tMs = 700_000L), config.copy(enabled = false)))
        assertFalse(monitor.state.value.isSlouching)
        assertEquals(0L, monitor.state.value.slouchElapsedMs)
    }

    @Test
    fun testPostureTiltIsMeasuredInDegreesFromRealAirPodsPro3Readings() {
        // Orientation quaternions captured from AirPods Pro 3 while the wearer looked ahead,
        // down at a phone, then turned the head right.
        fun captured(x: Int, y: Int, z: Int, tMs: Long) = RtBuddyEvent.MotionReading(
            orientation1 = x.toShort(),
            orientation2 = y.toShort(),
            orientation3 = z.toShort(),
            horizAccel = 0,
            vertAccel = 0,
            receivedAtElapsedMs = tMs
        )
        val ahead = captured(-26001, 6226, 9265, 0L)
        val lookingDown = captured(-28107, -4474, 876, 1_000L)
        val turnedRight = captured(-15259, 23346, -5051, 2_000L)

        assertEquals(45, tiltDegreesBetween(ahead.headOrientation(), lookingDown.headOrientation()).roundToInt())
        // Turning the head is not a tilt: only the small natural lean during the turn shows up.
        assertEquals(8, tiltDegreesBetween(ahead.headOrientation(), turnedRight.headOrientation()).roundToInt())

        val monitor = PostureMonitor(initialBaseline = ahead.headOrientation())
        val config = PostureConfig(enabled = true, tiltThresholdDegrees = 20, sustainedDurationMs = 0L)
        assertFalse(monitor.feed(turnedRight, config))
        assertFalse(monitor.state.value.isSlouching)
        assertTrue(monitor.feed(lookingDown, config))
        assertEquals(45, monitor.state.value.currentTiltDegrees)
    }

    @Test
    fun testTurnDegreesAreSignedWithLeftPositiveAndIgnoreTilt() {
        fun orientation(x: Int, y: Int, z: Int) = HeadOrientation(x.toShort(), y.toShort(), z.toShort())
        val level = orientation(0, 0, 0)
        assertEquals(30, turnDegreesBetween(level, turnAngle(30.0, 0L).headOrientation()).roundToInt())
        assertEquals(-25, turnDegreesBetween(level, turnAngle(-25.0, 0L).headOrientation()).roundToInt())
        assertEquals(0, turnDegreesBetween(level, nodAngle(40.0, 0L).headOrientation()).roundToInt())

        // Real AirPods Pro 3 readings: looking ahead, then turned left, then right.
        val ahead = orientation(-26001, 6226, 9265)
        assertEquals(97, turnDegreesBetween(ahead, orientation(-20541, -15477, 19550)).roundToInt())
        assertEquals(-89, turnDegreesBetween(ahead, orientation(-15259, 23346, -5051)).roundToInt())
        // Looking straight down from ahead is a tilt, not a turn.
        val lookingDown = turnDegreesBetween(orientation(-25959, 6205, 9276), orientation(-27043, -1720, -269))
        assertTrue("look down read as a ${lookingDown} degree turn", kotlin.math.abs(lookingDown) < 6.0)

        assertEquals("0°", formatTurn(0))
        assertEquals("12° L", formatTurn(12))
        assertEquals("30° R", formatTurn(-30))
    }

    @Test
    fun testPostureStateReportsTurnFromTheCalibratedBaseline() {
        val monitor = PostureMonitor()
        val config = PostureConfig(enabled = false)
        monitor.feed(turnAngle(30.0, tMs = 500L), config)
        assertEquals(0, monitor.state.value.currentTurnDegrees)

        monitor.calibrate(HeadOrientation(0, 0, 0))
        monitor.feed(turnAngle(30.0, tMs = 1_000L), config)
        assertEquals(30, monitor.state.value.currentTurnDegrees)
        assertEquals(0, monitor.state.value.currentTiltDegrees)

        monitor.feed(turnAngle(-40.0, tMs = 1_500L), config.copy(enabled = true))
        assertEquals(-40, monitor.state.value.currentTurnDegrees)
        assertFalse(monitor.state.value.isSlouching)
    }

    @Test
    fun testPostureMonitorNeverAlertsBeforeCalibration() {
        val monitor = PostureMonitor()
        val config = PostureConfig(enabled = true, tiltThresholdDegrees = 20, sustainedDurationMs = 0L)
        assertNull(monitor.state.value.calibratedBaseline)
        assertFalse(monitor.feed(tilted(80.0, tMs = 1_000L), config))
        assertFalse(monitor.state.value.isSlouching)
        assertEquals(0, monitor.state.value.currentTiltDegrees)
    }

    @Test
    fun testCameraShutterMatcherPrefersColorOsIdThenGenericDescriptionThenCalibratedPoint() {
        val calibrated = mapOf(
            "com.oplus.camera" to CalibratedPoint("com.oplus.camera", 0.5f, 0.85f),
            "com.google.android.GoogleCamera" to CalibratedPoint("com.google.android.GoogleCamera", 0.5f, 0.85f),
            "com.instagram.android" to CalibratedPoint("com.instagram.android", 0.5f, 0.85f)
        )

        // Priority 1: ColorOS / Oplus / OnePlus / Oppo exact shutter resource ID beats generic nodes and crosshair
        val colorOsNodes = listOf(
            ShutterNodeCandidate(
                viewIdResourceName = "com.oplus.camera:id/mode_button",
                contentDescription = "Capture mode",
                text = "Photo",
                className = "android.widget.Button",
                clickable = true,
                boundsCenterX = 200f,
                boundsCenterY = 1800f
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.oplus.camera:id/shutter_button",
                contentDescription = "Shutter",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f
            )
        )
        assertEquals(
            ShutterTarget.NodeIndex(1),
            CameraShutterMatcher.findTarget(
                packageName = "com.oplus.camera",
                nodes = colorOsNodes,
                calibratedPoints = calibrated,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = true
            )
        )

        // Priority 2: Generic third-party camera skips excluded/non-clickable buttons and picks clickable shutter
        val gcamNodes = listOf(
            ShutterNodeCandidate(
                viewIdResourceName = "com.google.android.GoogleCamera:id/camera_switch_button",
                contentDescription = "Switch camera",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 820f,
                boundsCenterY = 2050f
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.google.android.GoogleCamera:id/flash_button",
                contentDescription = "Flash",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 120f,
                boundsCenterY = 200f
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.google.android.GoogleCamera:id/settings_button",
                contentDescription = "Camera settings",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 960f,
                boundsCenterY = 200f
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.google.android.GoogleCamera:id/shutter_label",
                contentDescription = "Take photo",
                text = null,
                className = "android.view.View",
                clickable = false,
                boundsCenterX = 540f,
                boundsCenterY = 2050f
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.google.android.GoogleCamera:id/shutter_button",
                contentDescription = "Take photo",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f
            )
        )
        assertEquals(
            ShutterTarget.NodeIndex(4),
            CameraShutterMatcher.findTarget(
                packageName = "com.google.android.GoogleCamera",
                nodes = gcamNodes,
                calibratedPoints = calibrated,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = true
            )
        )

        // Priority 3: Calibrated 1-tap crosshair coordinates used when neither ID nor generic heuristics match.
        // A package the user calibrated counts as opted in even when Android does not list it as a camera app.
        val opaqueCustomNodes = listOf(
            ShutterNodeCandidate(
                viewIdResourceName = null,
                contentDescription = null,
                text = null,
                className = "android.view.SurfaceView",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 1200f
            )
        )
        assertEquals(
            ShutterTarget.TapPoint(540f, 2040f),
            CameraShutterMatcher.findTarget(
                packageName = "com.instagram.android",
                nodes = opaqueCustomNodes,
                calibratedPoints = calibrated,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = false
            )
        )

        // Fallback None when no match and no calibration exists
        assertEquals(
            ShutterTarget.None,
            CameraShutterMatcher.findTarget(
                packageName = "com.unknown.camera",
                nodes = opaqueCustomNodes,
                calibratedPoints = calibrated,
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = true
            )
        )
    }

    @Test
    fun testGesturesCoordinatorHandlesTransientReconnectAndIsolatesCallbackErrors() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeGesturesTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val store = InMemoryGesturesSettingsStore()
            val callBridge = FakeCallActionBridge(permissionsGranted = true, ringing = true)
            val notificationBridge = FakeNotificationGestureBridge()
            val postureAlertBridge = FakePostureAlertBridge()
            val cameraBridge = FakeCameraShutterBridge(active = true)

            val coordinator = GesturesCoordinator(
                transport = transport,
                settingsStore = store,
                callGestureCoordinator = CallGestureCoordinator(callBridge),
                notificationBridge = notificationBridge,
                postureAlertBridge = postureAlertBridge,
                cameraShutterBridge = cameraBridge,
                scope = backgroundScope
            )
            runCurrent()

            // Enable Call head gestures and Camera Remote single press while READY
            coordinator.setCallGesturesEnabled(true)
            coordinator.setCameraStemTrigger(CameraStemTrigger.SINGLE)
            runCurrent()

            assertTrue(coordinator.uiState.value.isMotionStreaming)
            assertTrue(
                transport.sentPackets.any {
                    it.contentEquals(
                        RtBuddyCodec.encodeSetReportInterval(SensorServiceType.DEVMOTION6, 20_000L, seq = 1)
                    )
                }
            )
            assertTrue(
                transport.sentPackets.any {
                    it.contentEquals(
                        AacpPacketCodec.encodeRawGesturesConfig(
                            single = true,
                            double = false,
                            triple = false,
                            long = false
                        )
                    )
                }
            )

            val packetCountBeforeReconnect = transport.sentPackets.size

            // Transient drop: READY -> RECONNECTING -> HANDSHAKING -> READY
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.RECONNECTING) }
            runCurrent()
            assertFalse(coordinator.uiState.value.isMotionStreaming)

            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.HANDSHAKING) }
            runCurrent()
            assertEquals(packetCountBeforeReconnect, transport.sentPackets.size)

            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()
            assertTrue(coordinator.uiState.value.isMotionStreaming)
            assertTrue(transport.sentPackets.size >= packetCountBeforeReconnect + 2)

            // Inject errors in all downstream callbacks: none may crash coordinator or break event loop
            callBridge.throwOnAction = SecurityException("Phone state revoked")
            notificationBridge.throwOnGesture = IllegalStateException("Listener unbound")
            postureAlertBridge.throwOnAlert = RuntimeException("Notification shaded error")
            cameraBridge.throwOnTrigger = IllegalStateException("Accessibility bridge dead")

            coordinator.setNotificationGesturesEnabled(true)
            coordinator.setPostureEnabled(true)
            coordinator.updatePostureConfig {
                it.copy(tiltThresholdDegrees = 5, sustainedDurationMs = 1_000L, alertCooldownMs = 1_000L)
            }
            runCurrent()

            // Emit nod sequence + sustained slouch + stem press while callbacks throw
            val tBase = 10_000L
            for ((idx, reading) in listOf(
                motion(pitch = 0, vertAccel = 0, tMs = tBase),
                motion(pitch = 2600, vertAccel = 700, tMs = tBase + 200L),
                motion(pitch = -2600, vertAccel = -700, tMs = tBase + 400L),
                motion(pitch = 2600, vertAccel = 700, tMs = tBase + 600L),
                motion(pitch = 2600, vertAccel = 0, tMs = tBase + 1_500L)
            ).withIndex()) {
                transport.emitEvent(AacpEvent.RtBuddyReceived(reading))
                if (idx == 3) {
                    transport.emitEvent(AacpEvent.StemPress(StemPressEvent(StemPressType.SINGLE, PodSide.RIGHT)))
                }
                runCurrent()
            }

            assertNotNull(coordinator.uiState.value.statusMessage)

            // Recover callbacks -> subsequent stem press and gesture still execute cleanly
            callBridge.throwOnAction = null
            notificationBridge.throwOnGesture = null
            postureAlertBridge.throwOnAlert = null
            cameraBridge.throwOnTrigger = null
            coordinator.clearStatusMessage()

            transport.emitEvent(AacpEvent.StemPress(StemPressEvent(StemPressType.SINGLE, PodSide.LEFT)))
            runCurrent()
            assertEquals(1, cameraBridge.triggeredWith.size)

            // Disconnecting stops motion stream cleanly
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            assertFalse(coordinator.uiState.value.isMotionStreaming)
            assertEquals(ConnectionPhase.DISCONNECTED, coordinator.uiState.value.connectionPhase)

            // Reconnect to READY, then verify transport send exception is isolated cleanly
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()
            transport.throwOnSend = IOException("L2CAP write broken")
            coordinator.setCameraStemTrigger(CameraStemTrigger.DOUBLE)
            runCurrent()
            assertNotNull(coordinator.uiState.value.statusMessage)
            transport.throwOnSend = null
            coordinator.clearStatusMessage()

            // Disable all motion features -> sends 0L stop interval
            val countBeforeDisable = transport.sentPackets.size
            coordinator.setCallGesturesEnabled(false)
            coordinator.setNotificationGesturesEnabled(false)
            coordinator.setPostureEnabled(false)
            runCurrent()

            val stopPackets = transport.sentPackets.drop(countBeforeDisable)
            assertTrue(
                "Disabling motion features while READY must send 0L stop interval",
                stopPackets.any { packet ->
                    if (packet.size <= 12) return@any false
                    val proto = SensorDataWX.parseFrom(packet.copyOfRange(12, packet.size))
                    val cfg = proto.serviceSettings.configuration.toByteArray()
                    proto.hasServiceSettings() &&
                        proto.serviceSettings.service == SensorServiceType.DEVMOTION6 &&
                        cfg.contentEquals(byteArrayOf(0x01, 0x00, 0x00, 0x00, 0x00))
                }
            )
            assertFalse(coordinator.uiState.value.isMotionStreaming)

            // Older firmware (< 8) falls back to SensorServiceType.ACTIVITY for 50 Hz motion
            val countBeforeFw7 = transport.sentPackets.size
            transport.updateSnapshot { it.copy(metadata = testMetadata(version3 = "7.2.1")) }
            coordinator.setPostureEnabled(true)
            runCurrent()
            val fw7Packets = transport.sentPackets.drop(countBeforeFw7)
            assertTrue(
                "Firmware < 8 must use ACTIVITY sensor service",
                fw7Packets.any { packet ->
                    if (packet.size <= 12) return@any false
                    val proto = SensorDataWX.parseFrom(packet.copyOfRange(12, packet.size))
                    val cfg = proto.serviceSettings.configuration.toByteArray()
                    proto.hasServiceSettings() &&
                        proto.serviceSettings.service == SensorServiceType.ACTIVITY &&
                        cfg.contentEquals(byteArrayOf(0x01, 0x20, 0x4E, 0x00, 0x00))
                }
            )
        }

    @Test
    fun testEnablingCallGesturesEagerlyRegistersAndDisablingOrTeardownUnregistersCallStateCallback() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeGesturesTransport()
            val store = InMemoryGesturesSettingsStore()
            val callBridge = FakeCallActionBridge(permissionsGranted = false, ringing = false)

            val coordinator = GesturesCoordinator(
                transport = transport,
                settingsStore = store,
                callGestureCoordinator = CallGestureCoordinator(callBridge),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = FakeCameraShutterBridge(),
                scope = backgroundScope
            )
            runCurrent()

            // Disabled at startup -> callback is not registered
            assertEquals(0, callBridge.monitoringStartCalls)
            assertFalse(callBridge.isMonitoringActive)

            // Enabling without permissions does not register yet
            coordinator.setCallGesturesEnabled(true)
            runCurrent()
            assertEquals(0, callBridge.monitoringStartCalls)
            assertFalse(callBridge.isMonitoringActive)

            // Granting permissions and refreshing eagerly registers before any motion sample arrives
            callBridge.permissionsGranted = true
            coordinator.refreshCallMonitoring()
            assertEquals(1, callBridge.monitoringStartCalls)
            assertTrue(callBridge.isMonitoringActive)

            // Disabling unregisters cleanly
            coordinator.setCallGesturesEnabled(false)
            assertEquals(1, callBridge.monitoringStopCalls)
            assertFalse(callBridge.isMonitoringActive)

            // Pre-enabled persisted preference registers eagerly on startup and unregisters on shutdown
            store.callGesturesEnabled = true
            val startupCoordinator = GesturesCoordinator(
                transport = transport,
                settingsStore = store,
                callGestureCoordinator = CallGestureCoordinator(callBridge),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = FakeCameraShutterBridge(),
                scope = backgroundScope
            )
            runCurrent()
            assertEquals(2, callBridge.monitoringStartCalls)
            assertTrue(callBridge.isMonitoringActive)

            startupCoordinator.shutdown()
            assertEquals(2, callBridge.monitoringStopCalls)
            assertFalse(callBridge.isMonitoringActive)
        }

    @Test
    fun testPlayToneSchedulesDelayedReleaseInsteadOfImmediateTeardown() {
        var released = false
        var startedDurationMs: Int? = null
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()

        playToneWithDelayedRelease(
            accepted = true,
            startTone = { _, durationMs ->
                startedDurationMs = durationMs
                true
            },
            releaseTone = { released = true },
            scheduleDelayed = { delayMs, block -> scheduled += delayMs to block }
        )

        assertEquals(85, startedDurationMs)
        assertFalse("ToneGenerator must NOT be released immediately after startTone", released)
        assertEquals(1, scheduled.size)
        assertEquals(185L, scheduled.single().first)

        // Executing scheduled release tears down the tone cleanly
        scheduled.single().second.invoke()
        assertTrue(released)

        // If startTone returns false, release happens immediately without scheduling
        var failedToneReleased = false
        val scheduledOnFail = mutableListOf<Pair<Long, () -> Unit>>()
        playToneWithDelayedRelease(
            accepted = false,
            startTone = { _, _ -> false },
            releaseTone = { failedToneReleased = true },
            scheduleDelayed = { delayMs, block -> scheduledOnFail += delayMs to block }
        )
        assertTrue(failedToneReleased)
        assertTrue(scheduledOnFail.isEmpty())
    }

    @Test
    fun testCalibratePostureRequiresLiveImuReadingAndUpdatesOnceReadingArrives() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeGesturesTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val store = InMemoryGesturesSettingsStore().apply {
                calibratedBaseline = HeadOrientation(150, 0, 0)
            }
            val coordinator = GesturesCoordinator(
                transport = transport,
                settingsStore = store,
                callGestureCoordinator = CallGestureCoordinator(FakeCallActionBridge(permissionsGranted = false, ringing = false)),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = FakeCameraShutterBridge(),
                scope = backgroundScope
            )
            runCurrent()

            // Before any IMU reading arrives, calibratePosture() must NOT overwrite baseline with 0.
            assertNull(coordinator.uiState.value.latestReading)
            coordinator.calibratePosture()
            assertEquals(HeadOrientation(150, 0, 0), store.calibratedBaseline)
            assertEquals(HeadOrientation(150, 0, 0), coordinator.uiState.value.postureState.calibratedBaseline)
            assertTrue(coordinator.uiState.value.statusMessage.orEmpty().contains("IMU", ignoreCase = true))

            // Once a live IMU reading arrives, calibratePosture() calibrates to its orientation.
            transport.emitEvent(AacpEvent.RtBuddyReceived(motion(pitch = 320, roll = -40, yaw = 75, tMs = 500L)))
            runCurrent()
            coordinator.calibratePosture()
            assertEquals(HeadOrientation(320, -40, 75), store.calibratedBaseline)
            assertEquals(HeadOrientation(320, -40, 75), coordinator.uiState.value.postureState.calibratedBaseline)
        }

    @Test
    fun testDisablingCameraTriggerWhileDisconnectedUnsubscribesOnReconnectAndLivePitchUpdatesWithoutPostureAlert() =
        runTest(StandardTestDispatcher()) {
            val transport = FakeGesturesTransport(
                initialSnapshot = ApodsSnapshot(
                    connectionPhase = ConnectionPhase.READY,
                    metadata = testMetadata(version3 = "9A123")
                )
            )
            val store = InMemoryGesturesSettingsStore().apply {
                calibratedBaseline = HeadOrientation(0, 0, 0)
            }
            val coordinator = GesturesCoordinator(
                transport = transport,
                settingsStore = store,
                callGestureCoordinator = CallGestureCoordinator(FakeCallActionBridge(permissionsGranted = true, ringing = false)),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = FakeCameraShutterBridge(),
                scope = backgroundScope
            )
            runCurrent()

            // Arm single press while READY, then disconnect, then turn OFF while disconnected.
            coordinator.setCameraStemTrigger(CameraStemTrigger.SINGLE)
            runCurrent()
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.DISCONNECTED) }
            runCurrent()
            coordinator.setCameraStemTrigger(CameraStemTrigger.OFF)
            runCurrent()

            val packetsBeforeReconnect = transport.sentPackets.size
            transport.updateSnapshot { it.copy(connectionPhase = ConnectionPhase.READY) }
            runCurrent()

            // Reconnecting MUST dispatch cleared RAW_GESTURES_CONFIG so stale subscription is unregistered.
            val reconnectPackets = transport.sentPackets.drop(packetsBeforeReconnect)
            assertTrue(
                "Disabling camera stem trigger while disconnected must sync OFF on reconnect",
                reconnectPackets.any {
                    it.contentEquals(
                        AacpPacketCodec.encodeRawGesturesConfig(
                            single = false,
                            double = false,
                            triple = false,
                            long = false
                        )
                    )
                }
            )

            // Live relative pitch updates even when posture alerts are disabled (e.g. only Call gestures enabled).
            coordinator.setCallGesturesEnabled(true)
            runCurrent()
            transport.emitEvent(AacpEvent.RtBuddyReceived(tilted(12.0, tMs = 1_000L)))
            runCurrent()
            assertEquals(12, coordinator.uiState.value.postureState.currentTiltDegrees)
            assertFalse(coordinator.uiState.value.postureState.isSlouching)

            // Non-finite calibrated coordinates must be ignored instead of saved.
            coordinator.saveCalibratedPoint(CalibratedPoint("com.oplus.camera", Float.NaN, 0.5f))
            coordinator.saveCalibratedPoint(CalibratedPoint("com.oplus.camera", 0.5f, Float.POSITIVE_INFINITY))
            assertTrue(coordinator.uiState.value.calibratedPoints.isEmpty())
        }

    @Test
    fun testCameraShutterMatcherSkipsHiddenOrDisabledNodesAndNotificationKeywordsUseWordBoundaries() {
        val nodes = listOf(
            ShutterNodeCandidate(
                viewIdResourceName = "com.coloros.camera:id/video_shutter",
                contentDescription = "Shutter",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f,
                visibleToUser = false,
                enabled = true
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.coloros.camera:id/shutter_button",
                contentDescription = "Shutter",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f,
                visibleToUser = true,
                enabled = false
            ),
            ShutterNodeCandidate(
                viewIdResourceName = "com.coloros.camera:id/camera_shutter",
                contentDescription = "Shutter",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f,
                visibleToUser = true,
                enabled = true
            )
        )
        assertEquals(
            ShutterTarget.NodeIndex(2),
            CameraShutterMatcher.findTarget(
                packageName = "com.coloros.camera",
                nodes = nodes,
                calibratedPoints = emptyMap(),
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = true
            )
        )

        // Word-boundary notification action matching must not misclassify substrings containing "no" or "ok".
        assertFalse(ApodsNotificationListener.hasNegativeActionKeyword("Acknowledge"))
        assertFalse(ApodsNotificationListener.hasNegativeActionKeyword("Snooze"))
        assertFalse(ApodsNotificationListener.hasNegativeActionKeyword("Download"))
        assertTrue(ApodsNotificationListener.hasNegativeActionKeyword("No thanks"))
        assertTrue(ApodsNotificationListener.hasNegativeActionKeyword("Decline"))
        assertFalse(ApodsNotificationListener.hasPositiveActionKeyword("Bookmark"))
        assertTrue(ApodsNotificationListener.hasPositiveActionKeyword("Mark as read"))
        assertTrue(ApodsNotificationListener.hasPositiveActionKeyword("OK"))
    }

    @Test
    fun testCameraShutterMatcherIgnoresShutterLookingButtonsOutsideCameraApps() {
        // A chat app's "Take photo" button looks exactly like a generic camera shutter.
        val chatNodes = listOf(
            ShutterNodeCandidate(
                viewIdResourceName = "com.example.chat:id/take_photo",
                contentDescription = "Take photo",
                text = null,
                className = "android.widget.ImageButton",
                clickable = true,
                boundsCenterX = 540f,
                boundsCenterY = 2050f
            )
        )

        // Not a camera app and not calibrated -> a stem press must not tap anything.
        assertEquals(
            ShutterTarget.None,
            CameraShutterMatcher.findTarget(
                packageName = "com.example.chat",
                nodes = chatNodes,
                calibratedPoints = emptyMap(),
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = false
            )
        )

        // The same button inside an app Android lists as a camera is a valid shutter.
        assertEquals(
            ShutterTarget.NodeIndex(0),
            CameraShutterMatcher.findTarget(
                packageName = "com.example.chat",
                nodes = chatNodes,
                calibratedPoints = emptyMap(),
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = true
            )
        )

        // A calibrated non-camera package only gets its saved crosshair, never the generic heuristic.
        assertEquals(
            ShutterTarget.TapPoint(540f, 1200f),
            CameraShutterMatcher.findTarget(
                packageName = "com.example.chat",
                nodes = chatNodes,
                calibratedPoints = mapOf(
                    "com.example.chat" to CalibratedPoint("com.example.chat", 0.5f, 0.5f)
                ),
                screenWidthPx = 1080,
                screenHeightPx = 2400,
                isCameraApp = false
            )
        )
    }

    @Test
    fun testAdbEnableCommandAppendsTheServiceWithoutDoubleQuotes() {
        val command = cameraRemoteAdbEnableCommand(
            "com.fenix.apods/com.fenix.apods.extras.gestures.CameraRemoteAccessibilityService"
        )
        assertEquals(
            "adb shell 'v=\$(settings get secure enabled_accessibility_services); " +
                "case \$v in null) v=;; esac; " +
                "settings put secure enabled_accessibility_services " +
                "\${v:+\$v:}com.fenix.apods/com.fenix.apods.extras.gestures.CameraRemoteAccessibilityService; " +
                "settings put secure accessibility_enabled 1'",
            command
        )
        assertFalse(command.contains('"'))
    }

    @Test
    fun testTestShutterOpensTheCameraAndFiresOnceItIsInFront() =
        runTest(StandardTestDispatcher()) {
            val cameraBridge = FakeCameraShutterBridge(active = true)
            val coordinator = GesturesCoordinator(
                transport = FakeGesturesTransport(),
                settingsStore = InMemoryGesturesSettingsStore(),
                callGestureCoordinator = CallGestureCoordinator(
                    FakeCallActionBridge(permissionsGranted = false, ringing = false)
                ),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = cameraBridge,
                scope = backgroundScope
            )
            runCurrent()

            coordinator.triggerTestCameraShutter()
            runCurrent()

            // The camera is opened first; nothing is tapped while Apods itself is still in front.
            assertEquals(1, cameraBridge.cameraLaunches)
            advanceTimeBy(1_000L)
            runCurrent()
            assertTrue(cameraBridge.triggeredWith.isEmpty())

            // Camera comes to the front -> the shutter fires once after the settle delay.
            cameraBridge.cameraInForeground = true
            advanceTimeBy(
                GesturesCoordinator.TEST_SHUTTER_POLL_MS + GesturesCoordinator.TEST_SHUTTER_SETTLE_MS + 1L
            )
            runCurrent()
            assertEquals(1, cameraBridge.triggeredWith.size)

            advanceTimeBy(GesturesCoordinator.TEST_SHUTTER_CAMERA_WAIT_MS)
            runCurrent()
            assertEquals(1, cameraBridge.triggeredWith.size)
        }

    @Test
    fun testTestShutterNeverFiresWhenTheCameraDoesNotOpen() =
        runTest(StandardTestDispatcher()) {
            val cameraBridge = FakeCameraShutterBridge(active = true)
            val coordinator = GesturesCoordinator(
                transport = FakeGesturesTransport(),
                settingsStore = InMemoryGesturesSettingsStore(),
                callGestureCoordinator = CallGestureCoordinator(
                    FakeCallActionBridge(permissionsGranted = false, ringing = false)
                ),
                notificationBridge = FakeNotificationGestureBridge(),
                postureAlertBridge = FakePostureAlertBridge(),
                cameraShutterBridge = cameraBridge,
                scope = backgroundScope
            )
            runCurrent()

            // Camera starts but never reaches the front -> give up without tapping.
            coordinator.triggerTestCameraShutter()
            advanceTimeBy(GesturesCoordinator.TEST_SHUTTER_CAMERA_WAIT_MS + 5_000L)
            runCurrent()
            assertTrue(cameraBridge.triggeredWith.isEmpty())
            assertNotNull(coordinator.uiState.value.statusMessage)

            // No camera app can be started at all -> no wait, no tap, a message instead.
            cameraBridge.cameraLaunchSucceeds = false
            cameraBridge.cameraInForeground = true
            coordinator.clearStatusMessage()
            coordinator.triggerTestCameraShutter()
            advanceTimeBy(GesturesCoordinator.TEST_SHUTTER_CAMERA_WAIT_MS + 5_000L)
            runCurrent()
            assertEquals(2, cameraBridge.cameraLaunches)
            assertTrue(cameraBridge.triggeredWith.isEmpty())
            assertNotNull(coordinator.uiState.value.statusMessage)

            // Accessibility off -> the camera is not even opened.
            cameraBridge.active = false
            coordinator.triggerTestCameraShutter()
            runCurrent()
            assertEquals(2, cameraBridge.cameraLaunches)
        }
}
