package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.abs

/** Configuration controlling sustained neck-slouch posture reminders. */
data class PostureConfig(
    val enabled: Boolean = false,
    val tiltThresholdUnits: Int = 2500,
    val sustainedDurationMs: Long = 30_000L,
    val alertCooldownMs: Long = 300_000L
)

/** Live posture tracking state relative to the calibrated upright baseline pitch. */
data class PostureState(
    val calibratedBaselinePitch: Int = 0,
    val currentRelativeTilt: Int = 0,
    val isSlouching: Boolean = false,
    val slouchElapsedMs: Long = 0L,
    val lastAlertElapsedMs: Long? = null
)

/**
 * Tracks head pitch (`orientation1`) against a calibrated upright baseline.
 *
 * Returns `true` from [feed] ONLY when `|pitch - baseline| >= tiltThresholdUnits` continuously
 * for at least `sustainedDurationMs` AND at least `alertCooldownMs` has elapsed since the previous
 * alert. Straightening up resets the sustained slouch timer immediately.
 */
class PostureMonitor(
    initialBaselinePitch: Int = 0
) {
    private var slouchStartElapsedMs: Long? = null

    private val _state = MutableStateFlow(
        PostureState(calibratedBaselinePitch = initialBaselinePitch)
    )
    val state: StateFlow<PostureState> = _state.asStateFlow()

    fun calibrate(currentPitch: Int) {
        slouchStartElapsedMs = null
        _state.update { current ->
            current.copy(
                calibratedBaselinePitch = currentPitch,
                currentRelativeTilt = 0,
                isSlouching = false,
                slouchElapsedMs = 0L
            )
        }
    }

    fun feed(sample: RtBuddyEvent.MotionReading, config: PostureConfig): Boolean {
        val current = _state.value
        val pitch = sample.orientation1.toInt()
        val relativeTilt = pitch - current.calibratedBaselinePitch
        val now = sample.receivedAtElapsedMs

        if (!config.enabled) {
            slouchStartElapsedMs = null
            _state.value = current.copy(
                currentRelativeTilt = relativeTilt,
                isSlouching = false,
                slouchElapsedMs = 0L
            )
            return false
        }

        if (abs(relativeTilt) < config.tiltThresholdUnits) {
            slouchStartElapsedMs = null
            _state.value = current.copy(
                currentRelativeTilt = relativeTilt,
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
                currentRelativeTilt = relativeTilt,
                isSlouching = true,
                slouchElapsedMs = elapsedMs,
                lastAlertElapsedMs = now
            )
            true
        } else {
            _state.value = current.copy(
                currentRelativeTilt = relativeTilt,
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

    fun reset() {
        slouchStartElapsedMs = null
        _state.value = PostureState()
    }
}
