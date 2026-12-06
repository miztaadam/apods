package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.roundToInt

/** Configuration controlling sustained neck-slouch posture reminders. */
data class PostureConfig(
    val enabled: Boolean = false,
    val tiltThresholdDegrees: Int = DEFAULT_TILT_THRESHOLD_DEGREES,
    val sustainedDurationMs: Long = 30_000L,
    val alertCooldownMs: Long = 300_000L
) {
    companion object {
        const val DEFAULT_TILT_THRESHOLD_DEGREES = 20
        const val MIN_TILT_THRESHOLD_DEGREES = 5
        const val MAX_TILT_THRESHOLD_DEGREES = 45
    }
}

/** Live posture tracking state relative to the calibrated upright head orientation. */
data class PostureState(
    /** The upright orientation tilt is measured from, or null until the user calibrates. */
    val calibratedBaseline: HeadOrientation? = null,
    /** Degrees the head is tilted away from [calibratedBaseline]; 0 until calibrated. */
    val currentTiltDegrees: Int = 0,
    /** Degrees the head is turned from [calibratedBaseline], left positive; 0 until calibrated. */
    val currentTurnDegrees: Int = 0,
    val isSlouching: Boolean = false,
    val slouchElapsedMs: Long = 0L,
    val lastAlertElapsedMs: Long? = null
)

/**
 * Tracks how far the head tilts away from a calibrated upright orientation, in degrees.
 *
 * Returns `true` from [feed] ONLY when the tilt is at least `tiltThresholdDegrees` continuously
 * for at least `sustainedDurationMs` AND at least `alertCooldownMs` has elapsed since the previous
 * alert. Straightening up resets the sustained slouch timer immediately. Turning the head left or
 * right is not a tilt. Nothing alerts until a baseline has been calibrated.
 */
class PostureMonitor(
    initialBaseline: HeadOrientation? = null
) {
    private var slouchStartElapsedMs: Long? = null

    private val _state = MutableStateFlow(
        PostureState(calibratedBaseline = initialBaseline)
    )
    val state: StateFlow<PostureState> = _state.asStateFlow()

    fun calibrate(upright: HeadOrientation) {
        slouchStartElapsedMs = null
        _state.update { current ->
            current.copy(
                calibratedBaseline = upright,
                currentTiltDegrees = 0,
                currentTurnDegrees = 0,
                isSlouching = false,
                slouchElapsedMs = 0L
            )
        }
    }

    fun feed(sample: RtBuddyEvent.MotionReading, config: PostureConfig): Boolean {
        val current = _state.value
        val baseline = current.calibratedBaseline
        val tiltDegrees = if (baseline == null) {
            0
        } else {
            tiltDegreesBetween(baseline, sample.headOrientation()).roundToInt()
        }
        val turnDegrees = if (baseline == null) {
            0
        } else {
            turnDegreesBetween(baseline, sample.headOrientation()).roundToInt()
        }
        val now = sample.receivedAtElapsedMs

        if (!config.enabled || baseline == null) {
            slouchStartElapsedMs = null
            _state.value = current.copy(
                currentTiltDegrees = tiltDegrees,
                currentTurnDegrees = turnDegrees,
                isSlouching = false,
                slouchElapsedMs = 0L
            )
            return false
        }

        if (tiltDegrees < config.tiltThresholdDegrees) {
            slouchStartElapsedMs = null
            _state.value = current.copy(
                currentTiltDegrees = tiltDegrees,
                currentTurnDegrees = turnDegrees,
                isSlouching = false,
                slouchElapsedMs = 0L
            )
            return false
        }

        val startMs = slouchStartElapsedMs
        val activeStartMs = if (startMs == null || now < startMs) {
            slouchStartElapsedMs = now
            now
        } else {
            startMs
        }

        val elapsedMs = (now - activeStartMs).coerceAtLeast(0L)
        val sustained = elapsedMs >= config.sustainedDurationMs
        val lastAlert = current.lastAlertElapsedMs
        val cooldownElapsed = lastAlert == null ||
            (now >= lastAlert && (now - lastAlert) >= config.alertCooldownMs)

        return if (sustained && cooldownElapsed) {
            _state.value = current.copy(
                currentTiltDegrees = tiltDegrees,
                currentTurnDegrees = turnDegrees,
                isSlouching = true,
                slouchElapsedMs = elapsedMs,
                lastAlertElapsedMs = now
            )
            true
        } else {
            _state.value = current.copy(
                currentTiltDegrees = tiltDegrees,
                currentTurnDegrees = turnDegrees,
                isSlouching = true,
                slouchElapsedMs = elapsedMs
            )
            false
        }
    }

    fun resetTimer() {
        slouchStartElapsedMs = null
        _state.update { current ->
            current.copy(
                isSlouching = false,
                slouchElapsedMs = 0L
            )
        }
    }

    /** Clears live tracking but keeps the calibrated baseline. */
    fun reset() {
        slouchStartElapsedMs = null
        _state.update { current -> PostureState(calibratedBaseline = current.calibratedBaseline) }
    }
}
