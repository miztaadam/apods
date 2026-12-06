package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Head orientation from a 0x17 motion report.
 *
 * The report's three orientation fields are the vector part (x, y, z) of a unit quaternion,
 * each scaled by 32767. The scalar part is left out and is never negative. This was checked on
 * AirPods Pro 3: the "up" direction worked out from these fields matches the gravity vector that
 * the same report carries, to within about 3 degrees.
 */
data class HeadOrientation(val x: Short, val y: Short, val z: Short) {

    /** The world "up" direction seen from the earbud, as a unit vector. */
    internal fun upVector(): DoubleArray {
        var qx = x / QUATERNION_SCALE
        var qy = y / QUATERNION_SCALE
        var qz = z / QUATERNION_SCALE
        val vectorNormSquared = qx * qx + qy * qy + qz * qz
        val qw: Double
        if (vectorNormSquared > 1.0) {
            // Rounding can push the vector part just past unit length: renormalise it.
            val norm = sqrt(vectorNormSquared)
            qx /= norm
            qy /= norm
            qz /= norm
            qw = 0.0
        } else {
            qw = sqrt(1.0 - vectorNormSquared)
        }
        return doubleArrayOf(
            2.0 * (qx * qz - qw * qy),
            2.0 * (qy * qz + qw * qx),
            1.0 - 2.0 * (qx * qx + qy * qy)
        )
    }

    private companion object {
        const val QUATERNION_SCALE = 32767.0
    }
}

fun RtBuddyEvent.MotionReading.headOrientation(): HeadOrientation =
    HeadOrientation(orientation1, orientation2, orientation3)

/**
 * How far the head has tilted between two orientations, in degrees (0 to 180).
 *
 * This is the angle between the two "up" directions, so turning the head left or right does not
 * count, while tilting it forward, back or to the side does.
 */
fun tiltDegreesBetween(from: HeadOrientation, to: HeadOrientation): Double {
    val a = from.upVector()
    val b = to.upVector()
    val dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    val norms = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]) * sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
    if (norms == 0.0) return 0.0
    return acos((dot / norms).coerceIn(-1.0, 1.0)) * 180.0 / PI
}
