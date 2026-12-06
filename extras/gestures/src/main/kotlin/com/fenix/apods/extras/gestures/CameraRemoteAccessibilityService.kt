package com.fenix.apods.extras.gestures

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.provider.MediaStore
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Stem-press gesture mapping for Smart Hybrid Camera Remote (`ControlId.RAW_GESTURES_CONFIG`). */
enum class CameraStemTrigger(val label: String) {
    OFF("Off"),
    SINGLE("Single Press"),
    DOUBLE("Double Press")
}

/** Testable camera shutter execution bridge isolating [GesturesCoordinator] from Accessibility IPC. */
interface CameraShutterBridge {
    fun isAccessibilityActive(): Boolean
    fun triggerShutter(calibratedPoints: Map<String, CalibratedPoint>): Boolean

    /** Opens the default camera app; false when no camera app could be started. */
    fun launchCamera(): Boolean

    /** True when the window in front belongs to an app Android lists as a camera. */
    fun isCameraInForeground(): Boolean
}

/** Android [CameraRemoteAccessibilityService] implementation of [CameraShutterBridge]. */
class AndroidCameraShutterBridge(context: Context) : CameraShutterBridge {
    private val appContext = context.applicationContext

    override fun isAccessibilityActive(): Boolean =
        CameraRemoteAccessibilityService.isServiceConnected.value ||
            CameraRemoteAccessibilityService.isAccessibilityEnabled(appContext)

    override fun triggerShutter(calibratedPoints: Map<String, CalibratedPoint>): Boolean =
        CameraRemoteAccessibilityService.triggerShutter(calibratedPoints)

    override fun launchCamera(): Boolean = runCatching {
        appContext.startActivity(
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)

    override fun isCameraInForeground(): Boolean =
        CameraRemoteAccessibilityService.isCameraInForeground(appContext)
}

/**
 * Accessibility service executing the Smart Hybrid Camera Shutter pipeline:
 * ColorOS exact IDs -> generic camera clickable shutter heuristics -> 1-tap crosshair `dispatchGesture`.
 */
class CameraRemoteAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        _isServiceConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString()?.trim()
        if (!pkg.isNullOrEmpty() && pkg != SYSTEM_UI_PACKAGE) {
            _activeWindowPackage.value = pkg
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) {
            activeInstance = null
            _isServiceConnected.value = false
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
            _isServiceConnected.value = false
        }
        super.onDestroy()
    }

    private fun performSmartShutter(calibratedPoints: Map<String, CalibratedPoint>): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val packageName = root?.packageName?.toString()?.trim()
            ?: _activeWindowPackage.value.orEmpty()

        val collected = if (root != null) {
            collectCandidates(root)
        } else {
            emptyList()
        }
        val (screenWidthPx, screenHeightPx) = readScreenBoundsPx()

        val target = CameraShutterMatcher.findTarget(
            packageName = packageName,
            nodes = collected.map { it.candidate },
            calibratedPoints = calibratedPoints,
            screenWidthPx = screenWidthPx,
            screenHeightPx = screenHeightPx,
            isCameraApp = isCameraPackage(this, packageName)
        )

        return when (target) {
            is ShutterTarget.NodeIndex -> {
                val entry = collected.getOrNull(target.index) ?: return false
                val clicked = clickNodeOrClickableParent(entry.node)
                if (clicked) {
                    true
                } else if (entry.hasNonEmptyBounds) {
                    dispatchTap(
                        x = entry.candidate.boundsCenterX,
                        y = entry.candidate.boundsCenterY,
                        screenWidthPx = screenWidthPx,
                        screenHeightPx = screenHeightPx
                    )
                } else {
                    false
                }
            }

            is ShutterTarget.TapPoint -> dispatchTap(
                x = target.x,
                y = target.y,
                screenWidthPx = screenWidthPx,
                screenHeightPx = screenHeightPx
            )

            ShutterTarget.None -> false
        }
    }

    private fun clickNodeOrClickableParent(startNode: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = startNode
        var depth = 0
        while (current != null && depth < MAX_PARENT_WALK_DEPTH) {
            if (current.isClickable && runCatching {
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)
            ) {
                return true
            }
            current = runCatching { current.parent }.getOrNull()
            depth++
        }
        return false
    }

    private fun dispatchTap(
        x: Float,
        y: Float,
        screenWidthPx: Int,
        screenHeightPx: Int
    ): Boolean {
        if (!x.isFinite() || !y.isFinite() || x < 0f || y < 0f) return false
        val clampedX = if (screenWidthPx > 0) {
            x.coerceIn(0f, (screenWidthPx - 1).coerceAtLeast(0).toFloat())
        } else {
            x
        }
        val clampedY = if (screenHeightPx > 0) {
            y.coerceIn(0f, (screenHeightPx - 1).coerceAtLeast(0).toFloat())
        } else {
            y
        }
        val path = Path().apply { moveTo(clampedX, clampedY) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS)
        val gesture = GestureDescription.Builder()
            .addStroke(stroke)
            .build()
        return runCatching {
            dispatchGesture(gesture, null, null)
        }.getOrDefault(false)
    }

    private fun collectCandidates(root: AccessibilityNodeInfo): List<CollectedNode> {
        val out = ArrayList<CollectedNode>(64)
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        val rect = Rect()

        while (queue.isNotEmpty() && out.size < MAX_TRAVERSED_NODES) {
            val node = queue.removeFirst()
            runCatching {
                node.getBoundsInScreen(rect)
                out.add(
                    CollectedNode(
                        node = node,
                        hasNonEmptyBounds = rect.width() > 0 && rect.height() > 0,
                        candidate = ShutterNodeCandidate(
                            viewIdResourceName = node.viewIdResourceName,
                            contentDescription = node.contentDescription?.toString(),
                            text = node.text?.toString(),
                            className = node.className?.toString(),
                            clickable = node.isClickable,
                            boundsCenterX = rect.exactCenterX(),
                            boundsCenterY = rect.exactCenterY(),
                            visibleToUser = node.isVisibleToUser,
                            enabled = node.isEnabled
                        )
                    )
                )
                val childCount = node.childCount
                for (i in 0 until childCount) {
                    if (out.size + queue.size >= MAX_TRAVERSED_NODES) break
                    node.getChild(i)?.let { queue.addLast(it) }
                }
            }
        }
        return out
    }

    private fun readScreenBoundsPx(): Pair<Int, Int> {
        val windowManager = getSystemService(WindowManager::class.java)
        val bounds = runCatching { windowManager?.currentWindowMetrics?.bounds }.getOrNull()
        if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
            return bounds.width() to bounds.height()
        }
        val metrics = resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private data class CollectedNode(
        val node: AccessibilityNodeInfo,
        val hasNonEmptyBounds: Boolean,
        val candidate: ShutterNodeCandidate
    )

    companion object {
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"
        private const val MAX_TRAVERSED_NODES = 512
        private const val MAX_PARENT_WALK_DEPTH = 4
        private const val TAP_DURATION_MS = 60L

        private val _isServiceConnected = MutableStateFlow(false)
        val isServiceConnected: StateFlow<Boolean> = _isServiceConnected.asStateFlow()

        private val _activeWindowPackage = MutableStateFlow<String?>(null)
        val activeWindowPackage: StateFlow<String?> = _activeWindowPackage.asStateFlow()

        @Volatile
        private var activeInstance: CameraRemoteAccessibilityService? = null

        /** Intents only camera apps answer; the manifest's `<queries>` makes their handlers visible. */
        private val CAMERA_INTENT_ACTIONS = listOf(
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA,
            MediaStore.ACTION_IMAGE_CAPTURE,
            MediaStore.INTENT_ACTION_VIDEO_CAMERA
        )

        fun triggerShutter(calibratedPoints: Map<String, CalibratedPoint>): Boolean {
            val instance = activeInstance ?: return false
            return runCatching { instance.performSmartShutter(calibratedPoints) }.getOrDefault(false)
        }

        /** True when [packageName] has an activity for a standard camera intent. */
        fun isCameraPackage(context: Context, packageName: String?): Boolean {
            val pkg = packageName?.trim().orEmpty()
            if (pkg.isEmpty()) return false
            val pm = context.packageManager
            return CAMERA_INTENT_ACTIONS.any { action ->
                runCatching {
                    pm.queryIntentActivities(Intent(action).setPackage(pkg), 0).isNotEmpty()
                }.getOrDefault(false)
            }
        }

        fun isCameraInForeground(context: Context): Boolean =
            isCameraPackage(context, _activeWindowPackage.value)

        fun isAccessibilityEnabled(context: Context): Boolean {
            val manager = context.getSystemService(AccessibilityManager::class.java) ?: return false
            val targetComponent = ComponentName(
                context.applicationContext,
                CameraRemoteAccessibilityService::class.java
            )
            return runCatching {
                val enabled = manager.getEnabledAccessibilityServiceList(
                    AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                )
                enabled.any { info ->
                    val resolve = info.resolveInfo?.serviceInfo ?: return@any false
                    resolve.packageName == targetComponent.packageName &&
                        resolve.name == targetComponent.className
                }
            }.getOrDefault(false)
        }

        fun createAccessibilitySettingsIntent(context: Context): Intent =
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
