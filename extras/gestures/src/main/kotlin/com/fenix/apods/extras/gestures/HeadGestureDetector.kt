package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlin.math.abs

/** Deliberate head gestures recognized from the 6-DOF `RTBuddy` IMU motion stream. */
enum class HeadGesture {
    NOD_YES,
    SHAKE_NO
}

/**
 * Pure-Kotlin 6-DOF oscillatory head gesture classifier for AirPods `MotionReading` telemetry.
 *
 * Requires at least [minReversals] significant direction reversals within [windowMs] on the
 * primary gesture axis (vertical/pitch for [HeadGesture.NOD_YES], horizontal/yaw for
 * [HeadGesture.SHAKE_NO]) while dominating the orthogonal axis by [dominanceRatio], followed by a
 * [cooldownMs] lockout so a single nod or shake never fires twice and a single head turn never
 * false-triggers.
 */
class HeadGestureDetector(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val minReversals: Int = DEFAULT_MIN_REVERSALS,
    private val accelAmplitudeThreshold: Int = DEFAULT_ACCEL_THRESHOLD,
    private val angleAmplitudeThreshold: Int = DEFAULT_ANGLE_THRESHOLD,
    private val dominanceRatio: Float = DEFAULT_DOMINANCE_RATIO
) {
    private val window = ArrayDeque<RtBuddyEvent.MotionReading>()
    private var cooldownUntilElapsedMs: Long = Long.MIN_VALUE
    private var lastSampleElapsedMs: Long = Long.MIN_VALUE

    fun feed(sample: RtBuddyEvent.MotionReading): HeadGesture? {
        val now = sample.receivedAtElapsedMs
        if (lastSampleElapsedMs != Long.MIN_VALUE && now < lastSampleElapsedMs) {
            // Non-monotonic timestamp reset from a new test/session stream.
            reset()
        }
        lastSampleElapsedMs = now

        if (now < cooldownUntilElapsedMs) {
            return null
        }

        window.addLast(sample)
        val cutoff = now - windowMs
        while (window.isNotEmpty() && window.first().receivedAtElapsedMs < cutoff) {
            window.removeFirst()
        }

        if (window.size < minReversals + 2) {
            return null
        }

        val detected = classifyWindow() ?: return null
        window.clear()
        cooldownUntilElapsedMs = now + cooldownMs
        return detected
    }

    fun reset() {
        window.clear()
        cooldownUntilElapsedMs = Long.MIN_VALUE
        lastSampleElapsedMs = Long.MIN_VALUE
    }

    private fun classifyWindow(): HeadGesture? {
        val vertStats = analyzeSeries(window.map { it.vertAccel.toInt() }, accelAmplitudeThreshold)
        val horizStats = analyzeSeries(window.map { it.horizAccel.toInt() }, accelAmplitudeThreshold)
        val pitchStats = analyzeSeries(window.map { it.orientation1.toInt() }, angleAmplitudeThreshold)
        val yawStats = analyzeSeries(window.map { it.orientation3.toInt() }, angleAmplitudeThreshold)

        val minAccelSpan = accelAmplitudeThreshold * 2
        val minAngleSpan = angleAmplitudeThreshold * 2

        val vertDominatesAccel = vertStats.span >= horizStats.span * dominanceRatio
        val horizDominatesAccel = horizStats.span >= vertStats.span * dominanceRatio
        val pitchDominatesAngle = pitchStats.span >= yawStats.span * dominanceRatio
        val yawDominatesAngle = yawStats.span >= pitchStats.span * dominanceRatio

        val vertNodReady = vertStats.reversals >= minReversals &&
            vertStats.span >= minAccelSpan &&
            vertDominatesAccel
        val pitchNodReady = pitchStats.reversals >= minReversals &&
            pitchStats.span >= minAngleSpan &&
            pitchDominatesAngle

        val horizShakeReady = horizStats.reversals >= minReversals &&
            horizStats.span >= minAccelSpan &&
            horizDominatesAccel
        val yawShakeReady = yawStats.reversals >= minReversals &&
            yawStats.span >= minAngleSpan &&
            yawDominatesAngle

        val nodTriggered = (vertNodReady || pitchNodReady) &&
            !horizShakeReady &&
            !yawShakeReady &&
            (horizStats.span < minAccelSpan || vertDominatesAccel) &&
            (yawStats.span < minAngleSpan || pitchDominatesAngle)

        val shakeTriggered = (horizShakeReady || yawShakeReady) &&
            !vertNodReady &&
            !pitchNodReady &&
            (vertStats.span < minAccelSpan || horizDominatesAccel) &&
            (pitchStats.span < minAngleSpan || yawDominatesAngle)

        return when {
            nodTriggered && !shakeTriggered -> HeadGesture.NOD_YES
            shakeTriggered && !nodTriggered -> HeadGesture.SHAKE_NO
            else -> null
        }
    }

    private fun analyzeSeries(values: List<Int>, halfThreshold: Int): AxisStats {
        if (values.isEmpty()) return AxisStats(span = 0, reversals = 0)
        var minVal = values[0]
        var maxVal = values[0]
        for (i in 1 until values.size) {
            val v = values[i]
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }
        val span = maxVal - minVal
        if (span < halfThreshold * 2) {
            return AxisStats(span = span, reversals = 0)
        }

        val center = (minVal + maxVal) / 2.0
        val upperCutoff = center + halfThreshold
        val lowerCutoff = center - halfThreshold
        val startVal = values[0]

        var state = 0 // 0 = initial, +1 = last extremum was peak, -1 = last extremum was trough
        var reversals = 0

        for (i in 1 until values.size) {
            val v = values[i]
            when (state) {
                0 -> {
                    if (abs(v - startVal) >= halfThreshold) {
                        if (v >= upperCutoff) {
                            state = 1
                        } else if (v <= lowerCutoff) {
                            state = -1
                        }
                    }
                }

                1 -> {
                    if (v <= lowerCutoff) {
                        state = -1
                        reversals++
                    }
                }

                -1 -> {
                    if (v >= upperCutoff) {
                        state = 1
                        reversals++
                    }
                }
            }
        }
        return AxisStats(span = span, reversals = reversals)
    }

    private data class AxisStats(
        val span: Int,
        val reversals: Int
    )

    companion object {
        const val DEFAULT_WINDOW_MS: Long = 1_500L
        const val DEFAULT_COOLDOWN_MS: Long = 1_500L
        const val DEFAULT_MIN_REVERSALS: Int = 2
        const val DEFAULT_ACCEL_THRESHOLD: Int = 250
        const val DEFAULT_ANGLE_THRESHOLD: Int = 1_000
        const val DEFAULT_DOMINANCE_RATIO: Float = 1.5f
    }
}
