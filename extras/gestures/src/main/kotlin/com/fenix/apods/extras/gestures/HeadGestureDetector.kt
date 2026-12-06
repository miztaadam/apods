package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlin.math.abs
import kotlin.math.sqrt

/** Deliberate head gestures recognized from the 6-DOF `RTBuddy` IMU motion stream. */
enum class HeadGesture {
    NOD_YES,
    SHAKE_NO
}

/**
 * Oscillatory head gesture classifier for AirPods `MotionReading` telemetry.
 *
 * Each reading carries the head orientation as a quaternion (see [HeadOrientation]). Within the
 * last [windowMs], every reading is compared with the first one in the window and split into:
 * - turn: rotation about the vertical, which a head shake swings back and forth;
 * - nod: rotation about a horizontal axis, which a nod swings back and forth.
 *
 * A gesture needs at least [minReversals] swings of at least [angleThresholdDegrees] either side of
 * the middle on its own axis, with that axis moving [dominanceRatio] times more than the other one.
 * A [cooldownMs] lockout follows, so one nod or shake fires once, and a single head turn or a
 * single look down never fires. This does not depend on how the earbud sits in the ear.
 */
class HeadGestureDetector(
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val minReversals: Int = DEFAULT_MIN_REVERSALS,
    private val angleThresholdDegrees: Double = DEFAULT_ANGLE_THRESHOLD_DEGREES,
    private val dominanceRatio: Double = DEFAULT_DOMINANCE_RATIO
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
        val start = window.first().headOrientation()
        val up = start.upVector()
        val turn = DoubleArray(window.size)
        val horizontal = Array(window.size) { DoubleArray(3) }
        var widest = DoubleArray(3)
        var widestNorm = 0.0
        window.forEachIndexed { i, reading ->
            val v = rotationVectorDegrees(start, reading.headOrientation())
            val turnDegrees = v[0] * up[0] + v[1] * up[1] + v[2] * up[2]
            turn[i] = turnDegrees
            val h = doubleArrayOf(
                v[0] - turnDegrees * up[0],
                v[1] - turnDegrees * up[1],
                v[2] - turnDegrees * up[2]
            )
            horizontal[i] = h
            val norm = sqrt(h[0] * h[0] + h[1] * h[1] + h[2] * h[2])
            if (norm > widestNorm) {
                widestNorm = norm
                widest = h
            }
        }
        // Measure the nod along the direction the head swung furthest, keeping its sign.
        val nod = DoubleArray(window.size) { i ->
            if (widestNorm == 0.0) {
                0.0
            } else {
                val h = horizontal[i]
                (h[0] * widest[0] + h[1] * widest[1] + h[2] * widest[2]) / widestNorm
            }
        }

        val nodStats = analyzeSeries(nod, angleThresholdDegrees)
        val turnStats = analyzeSeries(turn, angleThresholdDegrees)
        val nodReady = nodStats.reversals >= minReversals && nodStats.span >= turnStats.span * dominanceRatio
        val shakeReady = turnStats.reversals >= minReversals && turnStats.span >= nodStats.span * dominanceRatio

        return when {
            nodReady && !shakeReady -> HeadGesture.NOD_YES
            shakeReady && !nodReady -> HeadGesture.SHAKE_NO
            else -> null
        }
    }

    private fun analyzeSeries(values: DoubleArray, halfThreshold: Double): AxisStats {
        if (values.isEmpty()) return AxisStats(span = 0.0, reversals = 0)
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
        val span: Double,
        val reversals: Int
    )

    companion object {
        const val DEFAULT_WINDOW_MS: Long = 1_500L
        const val DEFAULT_COOLDOWN_MS: Long = 1_500L
        const val DEFAULT_MIN_REVERSALS: Int = 2
        const val DEFAULT_ANGLE_THRESHOLD_DEGREES: Double = 4.0
        const val DEFAULT_DOMINANCE_RATIO: Double = 1.5
    }
}
