package com.fenix.apods.extras.gestures

import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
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

    /** The unit quaternion as (w, x, y, z). */
    internal fun quaternion(): DoubleArray {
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
        return doubleArrayOf(qw, qx, qy, qz)
    }

    /** The world "up" direction seen from the earbud, as a unit vector. */
    internal fun upVector(): DoubleArray {
        val (qw, qx, qy, qz) = quaternion()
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
/**
 * The rotation from [from] to [to] as a rotation vector in degrees (axis times angle), in the
 * earbud's own axes at [from].
 */
internal fun rotationVectorDegrees(from: HeadOrientation, to: HeadOrientation): DoubleArray {
    val a = from.quaternion()
    val b = to.quaternion()
    // conj(a) * b
    var w = a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]
    var x = a[0] * b[1] - a[1] * b[0] - a[2] * b[3] + a[3] * b[2]
    var y = a[0] * b[2] + a[1] * b[3] - a[2] * b[0] - a[3] * b[1]
    var z = a[0] * b[3] - a[1] * b[2] + a[2] * b[1] - a[3] * b[0]
    if (w < 0.0) {
        // q and -q are the same rotation: take the short way round.
        w = -w
        x = -x
        y = -y
        z = -z
    }
    val sinHalf = sqrt(x * x + y * y + z * z)
    if (sinHalf < 1e-12) return doubleArrayOf(0.0, 0.0, 0.0)
    val angleDegrees = 2.0 * atan2(sinHalf, w) * 180.0 / PI
    return doubleArrayOf(x / sinHalf * angleDegrees, y / sinHalf * angleDegrees, z / sinHalf * angleDegrees)
}

fun tiltDegreesBetween(from: HeadOrientation, to: HeadOrientation): Double {
    val a = from.upVector()
    val b = to.upVector()
    val dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    val norms = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2]) * sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
    if (norms == 0.0) return 0.0
    return acos((dot / norms).coerceIn(-1.0, 1.0)) * 180.0 / PI
}
