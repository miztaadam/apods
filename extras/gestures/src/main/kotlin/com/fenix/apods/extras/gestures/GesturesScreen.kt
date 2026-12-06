package com.fenix.apods.extras.gestures

import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.ReadOnlyComposable
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val GestureReadyGreen = Color(0xFF30D158)
private val GestureWarningAmber = Color(0xFFFF9F0A)
private val GestureAccentBlue: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
private val GestureAlertRed = Color(0xFFFF453A)
private val CardCornerShape: Shape
    @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.extraLarge

private val PHONE_PERMISSIONS = arrayOf(
    Manifest.permission.READ_PHONE_STATE,
    Manifest.permission.ANSWER_PHONE_CALLS
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GesturesScreen(
    coordinator: GesturesCoordinator,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by coordinator.uiState.collectAsStateWithLifecycle()
    val listenerConnected by ApodsNotificationListener.isListenerConnected.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var resumeTick by remember { mutableIntStateOf(0) }
    var showPhoneRationale by remember { mutableStateOf(false) }
    var showPhonePermanentDenial by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
                coordinator.refreshCallMonitoring()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val phonePermissionsGranted = remember(context, resumeTick) {
        hasAllPhonePermissions(context)
    }
    val listenerGranted = remember(context, resumeTick, listenerConnected) {
        listenerConnected || ApodsNotificationListener.isPermissionGranted(context)
    }

    val phonePermissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        resumeTick++
        val allGranted = PHONE_PERMISSIONS.all { perm ->
            results[perm] == true ||
                ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
        }
        if (allGranted) {
            coordinator.setCallGesturesEnabled(true)
        } else {
            val activity = context.findActivity()
            val shouldExplain = activity != null && PHONE_PERMISSIONS.any { perm ->
                ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
            if (!shouldExplain) {
                showPhonePermanentDenial = true
            }
        }
    }

    fun requestPhonePermissionsSafely() {
        if (hasAllPhonePermissions(context)) {
            coordinator.setCallGesturesEnabled(true)
            return
        }
        val activity = context.findActivity()
        val shouldExplain = activity != null && PHONE_PERMISSIONS.any { perm ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }
        if (shouldExplain) {
            showPhoneRationale = true
        } else {
            phonePermissionsLauncher.launch(PHONE_PERMISSIONS)
        }
    }

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Head Gestures & Posture",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    StudioBackButton(onClick = onBack)
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                ),
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "gestures_status_banner", contentType = "banner") {
                    GesturesStatusBanner(
                        message = uiState.statusMessage.orEmpty(),
                        onDismiss = coordinator::clearStatusMessage
                    )
                }
            }

            item(key = "gestures_telemetry_hero", contentType = "hero") {
                MotionTelemetryHeroCard(
                    isAirPodsReady = uiState.isAirPodsReady,
                    isMotionStreaming = uiState.isMotionStreaming,
                    reading = uiState.latestReading,
                    postureState = uiState.postureState,
                    postureThreshold = uiState.postureConfig.tiltThresholdDegrees,
                    lastDetectedGesture = uiState.lastDetectedGesture,
                    reducedMotion = reducedMotion
                )
            }

            item(key = "gestures_controls_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Head Gesture Controls",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "gestures_head_controls", contentType = "head_gestures") {
                HeadGesturesCard(
                    callGesturesEnabled = uiState.callGesturesEnabled,
                    notificationGesturesEnabled = uiState.notificationGesturesEnabled,
                    phonePermissionsGranted = phonePermissionsGranted,
                    listenerGranted = listenerGranted,
                    lastDetectedGesture = uiState.lastDetectedGesture,
                    onToggleCallGestures = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (enabled && !hasAllPhonePermissions(context)) {
                            requestPhonePermissionsSafely()
                        } else {
                            coordinator.setCallGesturesEnabled(enabled)
                        }
                    },
                    onToggleNotificationGestures = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setNotificationGesturesEnabled(enabled)
                    },
                    onSimulateGesture = { gesture ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.simulateHeadGesture(gesture)
                    }
                )
            }

            item(key = "gestures_posture_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Neck Posture Monitor",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "gestures_posture_monitor", contentType = "posture_monitor") {
                PostureMonitorCard(
                    config = uiState.postureConfig,
                    state = uiState.postureState,
                    isAirPodsReady = uiState.isAirPodsReady,
                    reducedMotion = reducedMotion,
                    onToggleEnabled = { enabled ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setPostureEnabled(enabled)
                    },
                    onCalibrate = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.calibratePosture()
                    },
                    onConfigChange = { next -> coordinator.updatePostureConfig { next } }
                )
            }

            item(key = "gestures_permissions_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Permissions & System Access",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "gestures_permissions_status", contentType = "permissions") {
                GesturesPermissionsCard(
                    phonePermissionsGranted = phonePermissionsGranted,
                    listenerConnected = listenerConnected,
                    listenerGranted = listenerGranted,
                    onRequestPhonePermissions = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        requestPhonePermissionsSafely()
                    },
                    onOpenNotificationListenerSettings = {
                        runCatching {
                            context.startActivity(
                                ApodsNotificationListener.createNotificationListenerSettingsIntent(context)
                            )
                        }
                    },
                    onOpenRestrictedAppInfo = {
                        runCatching {
                            context.startActivity(
                                ApodsNotificationListener.createAppDetailsIntent(context)
                            )
                        }
                    }
                )
            }
        }
    }

    if (showPhoneRationale) {
        AlertDialog(
            onDismissRequest = { showPhoneRationale = false },
            title = { Text("Phone permissions for head gestures") },
            text = {
                Text(
                    "Apods uses Read Phone State and Answer Phone Calls only while a call is ringing so nodding accepts and shaking your head declines."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPhoneRationale = false
                        phonePermissionsLauncher.launch(PHONE_PERMISSIONS)
                    }
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPhoneRationale = false }) {
                    Text("Not now")
                }
            }
        )
    }

    if (showPhonePermanentDenial) {
        AlertDialog(
            onDismissRequest = { showPhonePermanentDenial = false },
            title = { Text("Enable Phone permissions in Settings") },
            text = {
                Text(
                    "Phone permissions were denied permanently. Enable Phone access in App Info to answer or decline ringing calls with head gestures."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPhonePermanentDenial = false
                        runCatching {
                            context.startActivity(
                                ApodsNotificationListener.createAppDetailsIntent(context)
                            )
                        }
                    }
                ) {
                    Text("App Info")
                }
            },
            dismissButton = {
                TextButton(onClick = { showPhonePermanentDenial = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun StudioBackButton(onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.padding(start = 4.dp)
    ) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            ),
            modifier = Modifier.size(38.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun StudioSectionHeader(
    title: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = title.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.labelSmall.copy(
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.10.em
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        modifier = modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun studioCardBorder(): BorderStroke {
    val topColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    val bottomColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    return remember(topColor, bottomColor) {
        BorderStroke(
            width = 1.dp,
            brush = Brush.verticalGradient(listOf(topColor, bottomColor))
        )
    }
}

@Composable
private fun GesturesStatusBanner(
    message: String,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = message.isNotBlank(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
private fun MotionTelemetryHeroCard(
    isAirPodsReady: Boolean,
    isMotionStreaming: Boolean,
    reading: RtBuddyEvent.MotionReading?,
    postureState: PostureState,
    postureThreshold: Int,
    lastDetectedGesture: HeadGesture?,
    reducedMotion: Boolean
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val readyGreen = if (isDark) GestureReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) GestureWarningAmber else Color(0xFFB25E00)
    val accentCyan = GestureAccentBlue
    val alertRed = if (isDark) GestureAlertRed else Color(0xFFC62828)

    val (statusLabel, statusTint) = when {
        isMotionStreaming && reading != null -> "Live · 50 Hz" to readyGreen
        isMotionStreaming -> "Waiting for motion" to warningAmber
        isAirPodsReady -> "Standby" to accentCyan
        else -> "Disconnected" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val safeThreshold = postureThreshold.coerceAtLeast(1).toFloat()
    val pitchRatio = postureState.currentTiltDegrees.toFloat() / safeThreshold
    val (zoneLabel, zoneTint) = when {
        postureState.calibratedBaseline == null -> "Not calibrated" to warningAmber
        postureState.isSlouching || pitchRatio >= 1.0f -> "Slouch" to alertRed
        pitchRatio >= 0.65f -> "Caution" to warningAmber
        else -> "Upright" to readyGreen
    }

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = statusTint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, statusTint.copy(alpha = 0.28f)),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Sensors,
                            contentDescription = null,
                            tint = statusTint,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = statusTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                if (lastDetectedGesture != null) {
                    Surface(
                        shape = CircleShape,
                        color = accentCyan.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, accentCyan.copy(alpha = 0.28f))
                    ) {
                        Text(
                            text = if (lastDetectedGesture == HeadGesture.NOD_YES) "Nod · Yes" else "Shake · No",
                            style = MaterialTheme.typography.labelSmall,
                            color = accentCyan,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                } else {
                    Surface(
                        shape = CircleShape,
                        color = zoneTint.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, zoneTint.copy(alpha = 0.28f))
                    ) {
                        Text(
                            text = zoneLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = zoneTint,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    TiltHorizonGauge(
                        relativePitch = postureState.currentTiltDegrees,
                        turnDegrees = postureState.currentTurnDegrees,
                        thresholdDegrees = postureThreshold,
                        isSlouching = postureState.isSlouching,
                        reducedMotion = reducedMotion,
                        trackColor = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.size(134.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Text(
                            text = "${postureState.currentTiltDegrees}° / $postureThreshold°",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = zoneTint,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryRow(
                        label = "Tilt",
                        value = "${postureState.currentTiltDegrees}°",
                        accentColor = zoneTint
                    )
                    TelemetryRow(
                        label = "Turn",
                        value = formatTurn(postureState.currentTurnDegrees)
                    )
                    TelemetryRow(
                        label = "Limit",
                        value = "$postureThreshold°"
                    )
                    TelemetryRow(
                        label = "Sensor",
                        value = if (isMotionStreaming) "50 Hz" else "Off"
                    )
                }
            }
        }
    }
}

private const val MAX_GAUGE_TURN_DEGREES = 45f

/** "0°", "12° L" or "30° R" for a signed turn with left positive. */
internal fun formatTurn(turnDegrees: Int): String = when {
    turnDegrees > 0 -> "${turnDegrees}° L"
    turnDegrees < 0 -> "${-turnDegrees}° R"
    else -> "0°"
}

@Composable
private fun TiltHorizonGauge(
    relativePitch: Int,
    turnDegrees: Int,
    thresholdDegrees: Int,
    isSlouching: Boolean,
    reducedMotion: Boolean,
    trackColor: Color,
    modifier: Modifier = Modifier
) {
    val safeThreshold = thresholdDegrees.coerceAtLeast(1).toFloat()
    val targetPitchNorm = (relativePitch.toFloat() / safeThreshold).coerceIn(-1.45f, 1.45f)
    // A left turn moves the reticle left; 45 degrees reaches the edge.
    val targetYawNorm = (-turnDegrees.toFloat() / MAX_GAUGE_TURN_DEGREES).coerceIn(-1f, 1f)

    val gaugeAnimSpec = remember(reducedMotion) {
        if (reducedMotion) {
            snap<Float>()
        } else {
            spring(dampingRatio = 0.85f, stiffness = 320f)
        }
    }
    val pitchNormState: State<Float> = animateFloatAsState(
        targetValue = targetPitchNorm,
        animationSpec = gaugeAnimSpec,
        label = "horizonPitch"
    )
    val yawNormState: State<Float> = animateFloatAsState(
        targetValue = targetYawNorm,
        animationSpec = gaugeAnimSpec,
        label = "horizonYaw"
    )

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val readyGreen = if (isDark) GestureReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) GestureWarningAmber else Color(0xFFB25E00)
    val alertRed = if (isDark) GestureAlertRed else Color(0xFFC62828)

    val absRatio = abs(targetPitchNorm)
    val zoneLevel = when {
        isSlouching || absRatio >= 1.0f -> 2
        absRatio >= 0.65f -> 1
        else -> 0
    }
    val activeZoneColor = when (zoneLevel) {
        2 -> alertRed
        1 -> warningAmber
        else -> readyGreen
    }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f) }

    Box(
        modifier = modifier.drawWithCache {
            val outerRadius = size.minDimension * 0.46f
            if (size.width <= 0f || size.height <= 0f || outerRadius <= 0f) {
                return@drawWithCache onDrawBehind {}
            }
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val arcRadius = size.minDimension * 0.425f
            val innerRadius = size.minDimension * 0.32f
            val arcTopLeft = Offset(center.x - arcRadius, center.y - arcRadius)
            val arcSize = Size(arcRadius * 2f, arcRadius * 2f)

            val outerStroke = Stroke(width = 1.5.dp.toPx())
            val zoneArcStroke = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round)
            val horizonStrokeWidth = 3.dp.toPx()
            val guideStrokePx = 1.dp.toPx()

            val ambientGlowBrush = Brush.radialGradient(
                colors = listOf(
                    activeZoneColor.copy(alpha = 0.24f),
                    activeZoneColor.copy(alpha = 0.06f),
                    Color.Transparent
                ),
                center = center,
                radius = outerRadius
            )

            val pitchTravel = innerRadius * 0.88f
            val thresholdYOffset = (1.0f / 1.45f) * pitchTravel
            val horizonHalf = innerRadius * 0.82f
            val yawTravel = innerRadius * 0.66f

            val greenAlpha = if (zoneLevel == 0) 0.95f else 0.28f
            val amberAlpha = if (zoneLevel == 1) 0.95f else 0.28f
            val redAlpha = if (zoneLevel == 2) 0.95f else 0.28f

            val greenArcColor = readyGreen.copy(alpha = greenAlpha)
            val amberArcColor = warningAmber.copy(alpha = amberAlpha)
            val redArcColor = alertRed.copy(alpha = redAlpha)
            val trackRingColor = trackColor.copy(alpha = 0.55f)
            val thresholdRailColor = alertRed.copy(alpha = 0.32f)
            val neutralRailColor = trackColor.copy(alpha = 0.65f)
            val reticleHaloColor = activeZoneColor.copy(alpha = 0.26f)
            val reticleCoreHighlight = Color.White.copy(alpha = 0.92f)
            val haloRadiusPx = 10.dp.toPx()
            val dotRadiusPx = 4.5.dp.toPx()
            val corePinPx = 1.75.dp.toPx()
            val arcPipRadiusPx = 3.5.dp.toPx()

            onDrawBehind {
                drawCircle(
                    brush = ambientGlowBrush,
                    radius = outerRadius,
                    center = center
                )

                // Outer precision bezel
                drawCircle(
                    color = trackRingColor,
                    radius = outerRadius,
                    center = center,
                    style = outerStroke
                )

                // Top 156° Pitch Severity Arc: Red (Slouch) -> Amber (Caution) -> Emerald (Upright)
                drawArc(
                    color = redArcColor,
                    startAngle = 192f,
                    sweepAngle = 22f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = zoneArcStroke
                )
                drawArc(
                    color = amberArcColor,
                    startAngle = 219f,
                    sweepAngle = 22f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = zoneArcStroke
                )
                drawArc(
                    color = greenArcColor,
                    startAngle = 246f,
                    sweepAngle = 48f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = zoneArcStroke
                )
                drawArc(
                    color = amberArcColor,
                    startAngle = 299f,
                    sweepAngle = 22f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = zoneArcStroke
                )
                drawArc(
                    color = redArcColor,
                    startAngle = 326f,
                    sweepAngle = 22f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = zoneArcStroke
                )

                // Neutral upright center reference & slouch threshold rails
                drawLine(
                    color = neutralRailColor,
                    start = Offset(center.x - innerRadius, center.y),
                    end = Offset(center.x + innerRadius, center.y),
                    strokeWidth = guideStrokePx,
                    pathEffect = dashEffect
                )
                drawLine(
                    color = neutralRailColor,
                    start = Offset(center.x, center.y - innerRadius * 0.72f),
                    end = Offset(center.x, center.y + innerRadius * 0.72f),
                    strokeWidth = guideStrokePx,
                    pathEffect = dashEffect
                )
                drawLine(
                    color = thresholdRailColor,
                    start = Offset(center.x - innerRadius * 0.72f, center.y - thresholdYOffset),
                    end = Offset(center.x + innerRadius * 0.72f, center.y - thresholdYOffset),
                    strokeWidth = guideStrokePx,
                    pathEffect = dashEffect
                )
                drawLine(
                    color = thresholdRailColor,
                    start = Offset(center.x - innerRadius * 0.72f, center.y + thresholdYOffset),
                    end = Offset(center.x + innerRadius * 0.72f, center.y + thresholdYOffset),
                    strokeWidth = guideStrokePx,
                    pathEffect = dashEffect
                )

                // Dynamic horizon bar & yaw/pitch attitude reticle (0 heap allocations)
                val pNorm = pitchNormState.value
                val yNorm = yawNormState.value
                // The horizon stays level: a side lean has no reliable direction without knowing
                // which way the face points, so only tilt and turn move the dial.
                val cosR = 1f
                val sinR = 0f
                val pitchOffsetY = (pNorm / 1.45f) * pitchTravel
                val yawOffsetX = yNorm * yawTravel
                val horizonCenterY = center.y + pitchOffsetY

                val p1 = Offset(
                    x = center.x - horizonHalf * cosR,
                    y = horizonCenterY - horizonHalf * sinR
                )
                val p2 = Offset(
                    x = center.x + horizonHalf * cosR,
                    y = horizonCenterY + horizonHalf * sinR
                )
                drawLine(
                    color = activeZoneColor,
                    start = p1,
                    end = p2,
                    strokeWidth = horizonStrokeWidth,
                    cap = StrokeCap.Round
                )

                // Top arc severity pip tracking pitch deflection
                val arcAngleRad = Math.toRadians((270f + (pNorm / 1.45f) * 76f).toDouble()).toFloat()
                val pipCenter = Offset(
                    x = center.x + arcRadius * cos(arcAngleRad),
                    y = center.y + arcRadius * sin(arcAngleRad)
                )
                drawCircle(
                    color = activeZoneColor,
                    radius = arcPipRadiusPx,
                    center = pipCenter
                )

                val reticleCenter = Offset(center.x + yawOffsetX, horizonCenterY)
                drawCircle(
                    color = reticleHaloColor,
                    radius = haloRadiusPx,
                    center = reticleCenter
                )
                drawCircle(
                    color = activeZoneColor,
                    radius = dotRadiusPx,
                    center = reticleCenter
                )
                drawCircle(
                    color = reticleCoreHighlight,
                    radius = corePinPx,
                    center = reticleCenter
                )
            }
        }
    )
}

@Composable
private fun TelemetryRow(
    label: String,
    value: String,
    accentColor: Color? = null
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 6.dp)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = accentColor ?: MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun HeadGesturesCard(
    callGesturesEnabled: Boolean,
    notificationGesturesEnabled: Boolean,
    phonePermissionsGranted: Boolean,
    listenerGranted: Boolean,
    lastDetectedGesture: HeadGesture?,
    onToggleCallGestures: (Boolean) -> Unit,
    onToggleNotificationGestures: (Boolean) -> Unit,
    onSimulateGesture: (HeadGesture) -> Unit
) {
    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "6-DOF Head Gestures",
                style = MaterialTheme.typography.titleMedium
            )

            GestureToggleSubCard(
                icon = Icons.Rounded.Call,
                title = "Answer / Decline Ringing Calls",
                subtitle = if (phonePermissionsGranted) {
                    "Nod twice to answer · Shake twice to decline"
                } else {
                    "Requires Phone permissions (tap switch to grant)"
                },
                checked = callGesturesEnabled,
                onCheckedChange = onToggleCallGestures
            )

            GestureToggleSubCard(
                icon = Icons.Rounded.NotificationsActive,
                title = "Act on Priority Notifications",
                subtitle = if (listenerGranted) {
                    "Nod runs primary action · Shake dismisses alert"
                } else {
                    "Requires Notification Access below to read/dismiss alerts"
                },
                checked = notificationGesturesEnabled,
                onCheckedChange = onToggleNotificationGestures
            )

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 2.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
            )

            Text(
                text = "LIVE GESTURE TEST PAD",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )
            Text(
                text = lastDetectedGesture?.let {
                    "Last gesture: ${if (it == HeadGesture.NOD_YES) "Nod (Accept)" else "Shake (Decline)"}"
                } ?: "Trigger simulated nod/shake to verify call or notification hooks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onSimulateGesture(HeadGesture.NOD_YES) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ThumbUp,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test Nod")
                }
                OutlinedButton(
                    onClick = { onSimulateGesture(HeadGesture.SHAKE_NO) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ThumbDown,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Test Shake")
                }
            }
        }
    }
}

@Composable
private fun GestureToggleSubCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val activeBorder = if (checked) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.42f)
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, activeBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = if (checked) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = if (checked) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = checked, onCheckedChange = onCheckedChange)
        }
    }
}

@Composable
private fun PostureMonitorCard(
    config: PostureConfig,
    state: PostureState,
    isAirPodsReady: Boolean,
    reducedMotion: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onCalibrate: () -> Unit,
    onConfigChange: (PostureConfig) -> Unit
) {
    var tiltDraft by remember(config.tiltThresholdDegrees) {
        mutableFloatStateOf(
            config.tiltThresholdDegrees.toFloat().coerceIn(
                PostureConfig.MIN_TILT_THRESHOLD_DEGREES.toFloat(),
                PostureConfig.MAX_TILT_THRESHOLD_DEGREES.toFloat()
            )
        )
    }
    var durationSecDraft by remember(config.sustainedDurationMs) {
        mutableFloatStateOf((config.sustainedDurationMs / 1_000L).toFloat().coerceIn(5f, 120f))
    }
    var cooldownMinDraft by remember(config.alertCooldownMs) {
        mutableFloatStateOf((config.alertCooldownMs / 60_000L).toFloat().coerceIn(1f, 10f))
    }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val readyGreen = if (isDark) GestureReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) GestureWarningAmber else Color(0xFFB25E00)

    val calibrateEnabled = isAirPodsReady || state.calibratedBaseline != null || config.enabled
    val calibrateInteraction = remember { MutableInteractionSource() }
    val isCalibratePressed by calibrateInteraction.collectIsPressedAsState()
    val calibrateScaleState = animateFloatAsState(
        targetValue = if (isCalibratePressed && calibrateEnabled) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "calibrateButtonScale"
    )

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Neck Posture Monitor", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when {
                            state.calibratedBaseline == null ->
                                "Not calibrated · sit upright and tap Calibrate"
                            state.isSlouching ->
                                "Tilted ${state.currentTiltDegrees}° (${state.slouchElapsedMs / 1_000L}s)"
                            else -> "Upright · ${state.currentTiltDegrees}° from baseline"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (state.isSlouching) warningAmber else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            if (config.enabled) {
                Spacer(modifier = Modifier.height(12.dp))
                val progress = if (config.sustainedDurationMs > 0L) {
                    (state.slouchElapsedMs.toFloat() / config.sustainedDurationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { progress },
                    color = if (state.isSlouching) warningAmber else readyGreen,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onCalibrate,
                enabled = calibrateEnabled,
                interactionSource = calibrateInteraction,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .graphicsLayer {
                        val s = calibrateScaleState.value
                        scaleX = s
                        scaleY = s
                    }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Calibrate Upright Baseline")
            }

            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "POSTURE THRESHOLDS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )
            Spacer(modifier = Modifier.height(8.dp))

            SliderHeader(
                label = "Tilt Threshold",
                valueText = "${tiltDraft.roundToInt()}°"
            )
            Slider(
                value = tiltDraft,
                onValueChange = { tiltDraft = it },
                onValueChangeFinished = {
                    onConfigChange(config.copy(tiltThresholdDegrees = tiltDraft.roundToInt()))
                },
                valueRange = PostureConfig.MIN_TILT_THRESHOLD_DEGREES.toFloat()..
                    PostureConfig.MAX_TILT_THRESHOLD_DEGREES.toFloat()
            )

            SliderHeader(
                label = "Sustained Duration",
                valueText = "${durationSecDraft.roundToInt()}s"
            )
            Slider(
                value = durationSecDraft,
                onValueChange = { durationSecDraft = it },
                onValueChangeFinished = {
                    onConfigChange(config.copy(sustainedDurationMs = durationSecDraft.roundToInt() * 1_000L))
                },
                valueRange = 5f..120f
            )

            SliderHeader(
                label = "Alert Cooldown",
                valueText = "${cooldownMinDraft.roundToInt()} min"
            )
            Slider(
                value = cooldownMinDraft,
                onValueChange = { cooldownMinDraft = it },
                onValueChangeFinished = {
                    onConfigChange(config.copy(alertCooldownMs = cooldownMinDraft.roundToInt() * 60_000L))
                },
                valueRange = 1f..10f
            )
        }
    }
}

@Composable
private fun GesturesPermissionsCard(
    phonePermissionsGranted: Boolean,
    listenerConnected: Boolean,
    listenerGranted: Boolean,
    onRequestPhonePermissions: () -> Unit,
    onOpenNotificationListenerSettings: () -> Unit,
    onOpenRestrictedAppInfo: () -> Unit
) {
    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Permissions & ColorOS Access", style = MaterialTheme.typography.titleMedium)

            PermissionStatusRow(
                title = "Phone Call Control",
                subtitle = if (phonePermissionsGranted) {
                    "Phone state & call control permissions granted"
                } else {
                    "Needed to answer or decline ringing calls by nodding or shaking"
                },
                granted = phonePermissionsGranted,
                actionLabel = "Grant",
                onAction = if (phonePermissionsGranted) {
                    onOpenRestrictedAppInfo
                } else {
                    onRequestPhonePermissions
                }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))

            PermissionStatusRow(
                title = "Notification & Media Listener",
                subtitle = when {
                    listenerConnected -> "Connected · Media & alert tracking live"
                    listenerGranted -> "Granted · Waiting for system service"
                    else -> "Powers active media detection and notification head gestures"
                },
                granted = listenerGranted,
                actionLabel = "Settings",
                onAction = onOpenNotificationListenerSettings
            )

            if (!listenerGranted) {
                val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val warningAmber = if (isDark) GestureWarningAmber else Color(0xFFB25E00)
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, warningAmber.copy(alpha = 0.30f))
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "ColorOS Restricted Settings Shortcut",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "If Notification Access appears greyed out for sideloaded APKs, open App Info → tap ⋮ (top right) → Allow restricted settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedButton(
                            onClick = onOpenRestrictedAppInfo,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Open App Info (Restricted Settings)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SliderHeader(label: String, valueText: String) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val valueAccent = MaterialTheme.colorScheme.primary
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.SemiBold,
                fontFeatureSettings = "tnum"
            ),
            color = valueAccent
        )
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val statusTint = if (granted) {
        if (isDark) GestureReadyGreen else Color(0xFF157A34)
    } else {
        if (isDark) GestureWarningAmber else Color(0xFFB25E00)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = CircleShape,
                color = statusTint.copy(alpha = 0.14f),
                modifier = Modifier.size(34.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = statusTint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (granted) {
            OutlinedButton(
                onClick = onAction,
                shape = MaterialTheme.shapes.small
            ) {
                Text("Review")
            }
        } else {
            FilledTonalButton(
                onClick = onAction,
                shape = MaterialTheme.shapes.small
            ) {
                Text(actionLabel)
            }
        }
    }
}

private fun hasAllPhonePermissions(context: Context): Boolean =
    PHONE_PERMISSIONS.all { perm ->
        ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun isReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    ) <= 0f
} catch (_: Throwable) {
    false
}
