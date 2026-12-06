package com.fenix.apods.extras.gestures

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.protocol.rtbuddy.RtBuddyEvent
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val GestureReadyGreen = Color(0xFF30D158)
private val GestureWarningAmber = Color(0xFFFF9F0A)
private val GestureAccentBlue = Color(0xFF0A84FF)
private val GestureAlertRed = Color(0xFFFF453A)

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
    val lifecycleOwner = LocalLifecycleOwner.current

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
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Head Gestures & Posture") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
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
                    postureThreshold = uiState.postureConfig.tiltThresholdUnits,
                    lastDetectedGesture = uiState.lastDetectedGesture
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
                        if (enabled && !hasAllPhonePermissions(context)) {
                            requestPhonePermissionsSafely()
                        } else {
                            coordinator.setCallGesturesEnabled(enabled)
                        }
                    },
                    onToggleNotificationGestures = coordinator::setNotificationGesturesEnabled,
                    onSimulateGesture = coordinator::simulateHeadGesture
                )
            }

            item(key = "gestures_posture_monitor", contentType = "posture_monitor") {
                PostureMonitorCard(
                    config = uiState.postureConfig,
                    state = uiState.postureState,
                    isAirPodsReady = uiState.isAirPodsReady,
                    onToggleEnabled = coordinator::setPostureEnabled,
                    onCalibrate = coordinator::calibratePosture,
                    onConfigChange = { next -> coordinator.updatePostureConfig { next } }
                )
            }

            item(key = "gestures_permissions_status", contentType = "permissions") {
                GesturesPermissionsCard(
                    phonePermissionsGranted = phonePermissionsGranted,
                    listenerConnected = listenerConnected,
                    listenerGranted = listenerGranted,
                    onRequestPhonePermissions = ::requestPhonePermissionsSafely,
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
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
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
    lastDetectedGesture: HeadGesture?
) {
    val (statusLabel, statusTint) = when {
        isMotionStreaming && reading != null -> "50 Hz · Live 6-DOF" to GestureReadyGreen
        isMotionStreaming -> "50 Hz · Waiting IMU" to GestureWarningAmber
        isAirPodsReady -> "Standby (Enable a Feature)" to GestureAccentBlue
        else -> "AirPods Disconnected" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                    color = statusTint.copy(alpha = 0.14f)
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
                            style = MaterialTheme.typography.labelMedium,
                            color = statusTint
                        )
                    }
                }

                if (lastDetectedGesture != null) {
                    Surface(
                        shape = CircleShape,
                        color = GestureAccentBlue.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (lastDetectedGesture == HeadGesture.NOD_YES) "Nod · Yes" else "Shake · No",
                            style = MaterialTheme.typography.labelSmall,
                            color = GestureAccentBlue,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                TiltHorizonGauge(
                    relativePitch = postureState.currentRelativeTilt,
                    roll = reading?.orientation2?.toInt() ?: 0,
                    thresholdUnits = postureThreshold,
                    isSlouching = postureState.isSlouching,
                    accentColor = GestureAccentBlue,
                    alertColor = GestureAlertRed,
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.size(120.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TelemetryRow("Pitch (Δ)", postureState.currentRelativeTilt.toString())
                    TelemetryRow("Yaw / Roll", "${reading?.orientation3 ?: 0} / ${reading?.orientation2 ?: 0}")
                    TelemetryRow("Vert Accel", "${reading?.vertAccel ?: 0}")
                    TelemetryRow("Horiz Accel", "${reading?.horizAccel ?: 0}")
                }
            }
        }
    }
}

@Composable
private fun TiltHorizonGauge(
    relativePitch: Int,
    roll: Int,
    thresholdUnits: Int,
    isSlouching: Boolean,
    accentColor: Color,
    alertColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier
) {
    val gaugeTint = if (isSlouching) alertColor else accentColor
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f) }

    Box(
        modifier = modifier.drawWithCache {
            val radius = size.minDimension * 0.44f
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val normPitch = (relativePitch.toFloat() / thresholdUnits.coerceAtLeast(1).toFloat())
                .coerceIn(-1.4f, 1.4f)
            val normYawRoll = (roll.toFloat() / 8_000f).coerceIn(-0.45f, 0.45f)
            val rollRad = normYawRoll * 0.6f
            val cosR = cos(rollRad)
            val sinR = sin(rollRad)
            val horizonHalf = radius * 0.78f
            val pitchOffsetY = normPitch * (radius * 0.48f)

            val p1 = Offset(
                x = center.x - horizonHalf * cosR,
                y = center.y + pitchOffsetY - horizonHalf * sinR
            )
            val p2 = Offset(
                x = center.x + horizonHalf * cosR,
                y = center.y + pitchOffsetY + horizonHalf * sinR
            )

            onDrawBehind {
                drawCircle(
                    color = trackColor,
                    radius = radius,
                    center = center,
                    style = Stroke(width = 2.dp.toPx())
                )
                drawLine(
                    color = trackColor,
                    start = Offset(center.x - radius * 0.85f, center.y),
                    end = Offset(center.x + radius * 0.85f, center.y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = dashEffect
                )
                drawLine(
                    color = gaugeTint,
                    start = p1,
                    end = p2,
                    strokeWidth = 3.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = gaugeTint.copy(alpha = 0.22f),
                    radius = 10.dp.toPx(),
                    center = Offset(center.x, center.y + pitchOffsetY)
                )
                drawCircle(
                    color = gaugeTint,
                    radius = 4.5.dp.toPx(),
                    center = Offset(center.x, center.y + pitchOffsetY)
                )
            }
        }
    )
}

@Composable
private fun TelemetryRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface
        )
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
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("6-DOF Head Gestures", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(6.dp))

            GestureToggleRow(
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            GestureToggleRow(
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
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Text(
                text = "Live Gesture Test Pad",
                style = MaterialTheme.typography.labelLarge
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = lastDetectedGesture?.let {
                    "Last gesture: ${if (it == HeadGesture.NOD_YES) "Nod (Accept)" else "Shake (Decline)"}"
                } ?: "Trigger simulated nod/shake to verify call or notification hooks.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { onSimulateGesture(HeadGesture.NOD_YES) },
                    modifier = Modifier.weight(1f)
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
                    modifier = Modifier.weight(1f)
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
private fun PostureMonitorCard(
    config: PostureConfig,
    state: PostureState,
    isAirPodsReady: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onCalibrate: () -> Unit,
    onConfigChange: (PostureConfig) -> Unit
) {
    var tiltDraft by remember(config.tiltThresholdUnits) {
        mutableFloatStateOf(config.tiltThresholdUnits.toFloat())
    }
    var durationSecDraft by remember(config.sustainedDurationMs) {
        mutableFloatStateOf((config.sustainedDurationMs / 1_000L).toFloat())
    }
    var cooldownMinDraft by remember(config.alertCooldownMs) {
        mutableFloatStateOf((config.alertCooldownMs / 60_000L).toFloat())
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Neck Posture Monitor", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = if (state.isSlouching) {
                            "Tilted ${abs(state.currentRelativeTilt)} units (${state.slouchElapsedMs / 1_000L}s)"
                        } else {
                            "Baseline pitch ${state.calibratedBaselinePitch} · Upright"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (state.isSlouching) GestureWarningAmber else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            if (config.enabled) {
                Spacer(modifier = Modifier.height(10.dp))
                val progress = if (config.sustainedDurationMs > 0L) {
                    (state.slouchElapsedMs.toFloat() / config.sustainedDurationMs.toFloat()).coerceIn(0f, 1f)
                } else {
                    0f
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = onCalibrate,
                enabled = isAirPodsReady || state.calibratedBaselinePitch != 0 || config.enabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Calibrate Upright Baseline")
            }

            Spacer(modifier = Modifier.height(12.dp))
            SliderHeader(
                label = "Tilt Threshold",
                valueText = "${tiltDraft.roundToInt()} units"
            )
            Slider(
                value = tiltDraft,
                onValueChange = { tiltDraft = it },
                onValueChangeFinished = {
                    onConfigChange(config.copy(tiltThresholdUnits = tiltDraft.roundToInt()))
                },
                valueRange = 1000f..6000f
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
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Permissions & ColorOS Access", style = MaterialTheme.typography.titleMedium)

            PermissionStatusRow(
                title = "Phone Call Control",
                subtitle = if (phonePermissionsGranted) {
                    "READ_PHONE_STATE & ANSWER_PHONE_CALLS granted"
                } else {
                    "Needed to answer/decline ringing calls by nodding or shaking"
                },
                granted = phonePermissionsGranted,
                actionLabel = "Grant",
                onAction = onRequestPhonePermissions
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            PermissionStatusRow(
                title = "Notification & Media Listener",
                subtitle = when {
                    listenerConnected -> "Connected · Active media & alert tracking live"
                    listenerGranted -> "Granted · Waiting for system binder"
                    else -> "Powers MediaSession tracking and notification head gestures"
                },
                granted = listenerGranted,
                actionLabel = "Settings",
                onAction = onOpenNotificationListenerSettings
            )

            if (!listenerGranted) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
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
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = onOpenRestrictedAppInfo,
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
private fun GestureToggleRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun SliderHeader(label: String, valueText: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodySmall)
        Text(
            text = valueText,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.primary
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
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = if (granted) GestureReadyGreen else GestureWarningAmber,
                modifier = Modifier.size(20.dp)
            )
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
            OutlinedButton(onClick = onAction) {
                Text("Review")
            }
        } else {
            FilledTonalButton(onClick = onAction) {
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
