package com.fenix.apods.extras.gestures

import java.util.Locale

/**
 * One-line adb command that turns the Camera Remote service on from a computer, for phones such as
 * ColorOS 17 that block sideloaded apps from accessibility and hide "Allow restricted settings".
 * It appends [serviceComponent] to the enabled list, so services that are already on stay on.
 * No double quotes inside: Windows PowerShell 5.1 strips them from native command arguments.
 */
fun cameraRemoteAdbEnableCommand(serviceComponent: String): String =
    "adb shell 'v=\$(settings get secure enabled_accessibility_services); " +
        "case \$v in null) v=;; esac; " +
        "settings put secure enabled_accessibility_services \${v:+\$v:}$serviceComponent; " +
        "settings put secure accessibility_enabled 1'"

/**
 * What Accessibility settings calls its list of third-party services: One UI says "Installed apps",
 * while ColorOS and stock Android say "Downloaded apps".
 */
fun accessibilityAppsListLabel(manufacturer: String): String =
    if (manufacturer.trim().equals("samsung", ignoreCase = true)) "Installed apps" else "Downloaded apps"

/** Lightweight accessibility node snapshot consumed by [CameraShutterMatcher]. */
data class ShutterNodeCandidate(
    val viewIdResourceName: String?,
    val contentDescription: String?,
    val text: String?,
    val className: String?,
    val clickable: Boolean,
    val boundsCenterX: Float,
    val boundsCenterY: Float,
    val visibleToUser: Boolean = true,
    val enabled: Boolean = true
)

/** Normalized `(0..1, 0..1)` 1-tap crosshair coordinates saved per camera package. */
data class CalibratedPoint(
    val packageName: String,
    val normalizedX: Float,
    val normalizedY: Float
)

/** Resolved shutter action target returned by [CameraShutterMatcher.findTarget]. */
sealed interface ShutterTarget {
    data class NodeIndex(val index: Int) : ShutterTarget
    data class TapPoint(val x: Float, val y: Float) : ShutterTarget
    data object None : ShutterTarget
}

/**
 * Pure-Kotlin 3-tier hybrid shutter matcher:
 * 1. Exact ColorOS / Oplus / OnePlus / Oppo camera shutter resource IDs.
 * 2. Generic clickable shutter heuristics, only in apps Android lists as cameras (excluding switch/flip/settings/flash).
 * 3. Saved 1-tap crosshair [CalibratedPoint] mapped to screen pixels for `dispatchGesture`.
 * Any other app gets [ShutterTarget.None], so a stem press never taps buttons outside a camera.
 */
object CameraShutterMatcher {

    private val COLOROS_CAMERA_PACKAGES = setOf(
        "com.oplus.camera",
        "com.oneplus.camera",
        "com.oppo.camera",
        "com.coloros.camera"
    )

    private val COLOROS_SHUTTER_ID_TOKENS = listOf(
        "shutter_button",
        "camera_shutter",
        "video_shutter",
        "btn_shutter"
    )

    private val GENERIC_POSITIVE_KEYWORDS = listOf(
        "shutter",
        "capture",
        "take photo",
        "take_photo",
        "take a photo",
        "takephoto",
        "take picture",
        "record video",
        "record_video",
        "start recording",
        "stop recording",
        "btn_capture",
        "camera_button",
        "photo_button",
        "video_button"
    )

    private val GENERIC_EXCLUDED_KEYWORDS = listOf(
        "switch camera",
        "switch_camera",
        "camera_switch",
        "flip",
        "settings",
        "setting",
        "flash"
    )

    fun findTarget(
        packageName: String,
        nodes: List<ShutterNodeCandidate>,
        calibratedPoints: Map<String, CalibratedPoint>,
        screenWidthPx: Int,
        screenHeightPx: Int,
        isCameraApp: Boolean
    ): ShutterTarget {
        val normalizedPackage = packageName.trim()
        val isStockCamera = normalizedPackage.lowercase(Locale.US) in COLOROS_CAMERA_PACKAGES

        // Priority 1: ColorOS / Oplus / OnePlus stock camera exact shutter resource IDs
        if (isStockCamera) {
            val clickableMatch = nodes.indexOfFirst { node ->
                node.visibleToUser && node.enabled && node.clickable &&
                    matchesColorOsShutterId(node.viewIdResourceName)
            }
            if (clickableMatch >= 0) {
                return ShutterTarget.NodeIndex(clickableMatch)
            }
            val anyIdMatch = nodes.indexOfFirst { node ->
                node.visibleToUser && node.enabled &&
                    matchesColorOsShutterId(node.viewIdResourceName)
            }
            if (anyIdMatch >= 0) {
                return ShutterTarget.NodeIndex(anyIdMatch)
            }
        }

        // Priority 2: Generic clickable shutter heuristics, only inside apps Android lists as cameras.
        // Elsewhere a "Take photo" or "Capture" button belongs to a chat, scanner or banking app.
        if (isStockCamera || isCameraApp) {
            val genericMatch = nodes.indexOfFirst { node ->
                matchesGenericShutter(node)
            }
            if (genericMatch >= 0) {
                return ShutterTarget.NodeIndex(genericMatch)
            }
        }

        // Priority 3: Saved 1-tap crosshair coordinate fallback (a calibrated package is an explicit opt-in)
        val calibrated = calibratedPoints[normalizedPackage]
            ?: calibratedPoints.entries.firstOrNull { it.key.equals(normalizedPackage, ignoreCase = true) }?.value
        if (calibrated != null &&
            screenWidthPx > 0 &&
            screenHeightPx > 0 &&
            calibrated.normalizedX.isFinite() &&
            calibrated.normalizedY.isFinite() &&
            calibrated.normalizedX in 0f..1f &&
            calibrated.normalizedY in 0f..1f
        ) {
            return ShutterTarget.TapPoint(
                x = calibrated.normalizedX * screenWidthPx.toFloat(),
                y = calibrated.normalizedY * screenHeightPx.toFloat()
            )
        }

        return ShutterTarget.None
    }

    private fun matchesColorOsShutterId(viewIdResourceName: String?): Boolean {
        val idEntry = extractResourceEntry(viewIdResourceName) ?: return false
        return COLOROS_SHUTTER_ID_TOKENS.any { token -> token in idEntry }
    }

    private fun matchesGenericShutter(node: ShutterNodeCandidate): Boolean {
        if (!node.clickable || !node.visibleToUser || !node.enabled) return false
        val idEntry = extractResourceEntry(node.viewIdResourceName).orEmpty()
        val description = node.contentDescription?.lowercase(Locale.US).orEmpty()
        val text = node.text?.lowercase(Locale.US).orEmpty()

        val excluded = GENERIC_EXCLUDED_KEYWORDS.any { keyword ->
            keyword in idEntry || keyword in description || keyword in text
        }
        if (excluded) return false

        return GENERIC_POSITIVE_KEYWORDS.any { keyword ->
            keyword in idEntry || keyword in description
        }
    }

    private fun extractResourceEntry(viewIdResourceName: String?): String? {
        if (viewIdResourceName.isNullOrBlank()) return null
        return viewIdResourceName.substringAfterLast('/').lowercase(Locale.US)
    }
}

private const val FALLBACK_CAMERA_PACKAGE = "com.oplus.camera"

/**
 * The camera the calibration picker starts on: the phone's own default camera app, or ColorOS
 * Camera when there is no single default ([resolvedPackage] is null, blank, or `android`, the
 * system chooser shown when several apps share the camera intent).
 */
fun preferredCameraPackage(resolvedPackage: String?): String {
    val pkg = resolvedPackage?.trim().orEmpty()
    return if (pkg.isEmpty() || pkg == "android") FALLBACK_CAMERA_PACKAGE else pkg
}
