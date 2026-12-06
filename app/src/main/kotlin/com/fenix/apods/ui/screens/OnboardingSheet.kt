package com.fenix.apods.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.extras.gestures.ApodsNotificationListener
import com.fenix.apods.extras.gestures.CameraRemoteAccessibilityService
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.apodsSemanticGreen
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush
import com.fenix.apods.ui.theme.tabular
import rikka.shizuku.Shizuku

@Immutable
data class SetupChecklistStatus(
    val bluetoothGranted: Boolean,
    val cdmAssociated: Boolean,
    val notificationsGranted: Boolean,
    val overlayGranted: Boolean,
    val batteryUnrestricted: Boolean,
    val shizukuRunning: Boolean,
    val shizukuAuthorized: Boolean,
    val notificationListenerGranted: Boolean,
    val cameraAccessibilityEnabled: Boolean
) {
    val coreComplete: Boolean
        get() = bluetoothGranted && notificationsGranted && cdmAssociated
}

fun readSetupChecklistStatus(context: Context): SetupChecklistStatus {
    val btConnect = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED
    val btScan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
        PackageManager.PERMISSION_GRANTED
    val notifications = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    val overlay = Settings.canDrawOverlays(context)
    val powerManager = context.getSystemService(PowerManager::class.java)
    val batteryOk = powerManager?.isIgnoringBatteryOptimizations(context.packageName) == true
    val engine = ApodsEngine.getInstance(context)
    val cdmOk = engine.hasCdmAssociation()
    val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    val shizukuAuthorized = shizukuRunning && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    return SetupChecklistStatus(
        bluetoothGranted = btConnect && btScan,
        cdmAssociated = cdmOk,
        notificationsGranted = notifications,
        overlayGranted = overlay,
        batteryUnrestricted = batteryOk,
        shizukuRunning = shizukuRunning,
        shizukuAuthorized = shizukuAuthorized,
        notificationListenerGranted = ApodsNotificationListener.isPermissionGranted(context),
        cameraAccessibilityEnabled = CameraRemoteAccessibilityService.isAccessibilityEnabled(context)
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OnboardingSheet(
    targetMac: String?,
    onRequestBluetooth: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestCdmAssociation: () -> Unit,
    onDismiss: () -> Unit,
    refreshSignal: Int = 0
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reducedMotion = LocalReducedMotion.current
    var refreshTick by remember { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        val shizukuListener = Shizuku.OnRequestPermissionResultListener { requestCode, _ ->
            if (requestCode == SHIZUKU_REQ_CODE) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        }
    }

    val status = remember(refreshTick, refreshSignal, context) { readSetupChecklistStatus(context) }
    val completedCore = listOf(
        status.bluetoothGranted,
        status.cdmAssociated,
        status.notificationsGranted
    ).count { it }
    val animatedProgress by animateFloatAsState(
        targetValue = completedCore / 3f,
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "onboardingCoreProgress"
    )
    val semanticGreen = apodsSemanticGreen()
    val progressColor = if (completedCore == 3) semanticGreen else MaterialTheme.colorScheme.primary
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "ColorOS 17 Reliability Checklist",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Grant these once so Apods stays alive in the background, pops up on lid open, and auto-connects cleanly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = progressColor.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, progressColor.copy(alpha = 0.34f))
            ) {
                Text(
                    text = "$completedCore / 3 core permissions ready",
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = progressColor,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }

            LinearProgressIndicator(
                progress = { animatedProgress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = progressColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp,
                drawStopIndicator = {}
            )

            Spacer(modifier = Modifier.height(2.dp))

            ChecklistRow(
                title = "Bluetooth Scan & Connect",
                subtitle = "Required for BLE Continuity ads and AACP L2CAP",
                done = status.bluetoothGranted,
                actionLabel = "Grant",
                onAction = {
                    if (status.bluetoothGranted) {
                        openAppDetails(context)
                    } else {
                        onRequestBluetooth()
                    }
                }
            )
            ChecklistRow(
                title = "Companion Device Presence",
                subtitle = if (targetMac.isNullOrBlank()) {
                    "Associates your AirPods with ColorOS wake-up"
                } else {
                    "Binds $targetMac for OS-managed background wake"
                },
                done = status.cdmAssociated,
                actionLabel = "Pair CDM",
                onAction = {
                    onRequestCdmAssociation()
                    refreshTick++
                }
            )
            ChecklistRow(
                title = "Live Notification",
                subtitle = "1-tap ANC / Transparency / Adaptive shade controls",
                done = status.notificationsGranted,
                actionLabel = "Allow",
                onAction = {
                    if (status.notificationsGranted) {
                        openAppDetails(context)
                    } else {
                        onRequestNotifications()
                    }
                }
            )
            ChecklistRow(
                title = "Case-Open Floating Popup",
                subtitle = "SYSTEM_ALERT_WINDOW overlay (falls back to heads-up alert if off)",
                done = status.overlayGranted,
                actionLabel = "Enable",
                onAction = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        "package:${context.packageName}".toUri()
                    )
                    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { context.startActivity(intent) }
                }
            )
            ChecklistRow(
                title = "Battery Unrestricted (ColorOS)",
                subtitle = "Also enable 'Allow background activity' in App battery management",
                done = status.batteryUnrestricted,
                actionLabel = "Open",
                onAction = { openBatteryOptimizationSettings(context) }
            )
            ChecklistRow(
                title = "Shizuku Privileged HFP (Optional)",
                subtitle = when {
                    status.shizukuAuthorized -> "Active & authorized for full A2DP+HFP control"
                    status.shizukuRunning -> "Shizuku running — tap Authorize"
                    else -> "Optional: Direct A2DP + CDM already work without Shizuku"
                },
                done = status.shizukuAuthorized,
                actionLabel = if (status.shizukuRunning) "Authorize" else "App Info",
                onAction = {
                    if (status.shizukuRunning && !status.shizukuAuthorized) {
                        runCatching { Shizuku.requestPermission(SHIZUKU_REQ_CODE) }
                    } else {
                        openAppDetails(context)
                    }
                }
            )
            ChecklistRow(
                title = "Notification & Media Listener (Optional)",
                subtitle = "For notification head gestures & active media tracking (ColorOS: allow restricted settings in App Info ⋮)",
                done = status.notificationListenerGranted,
                actionLabel = "Settings",
                onAction = {
                    runCatching {
                        context.startActivity(
                            ApodsNotificationListener.createNotificationListenerSettingsIntent(context)
                        )
                    }
                }
            )
            ChecklistRow(
                title = "Camera Remote Accessibility (Optional)",
                subtitle = "For AirPods stem-press camera shutter trigger (ColorOS: allow restricted settings in App Info ⋮)",
                done = status.cameraAccessibilityEnabled,
                actionLabel = "Settings",
                onAction = {
                    runCatching {
                        context.startActivity(
                            CameraRemoteAccessibilityService.createAccessibilitySettingsIntent(context)
                        )
                    }
                }
            )

            Spacer(modifier = Modifier.height(4.dp))
            Button(
                onClick = onDismiss,
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Done")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ChecklistRow(
    title: String,
    subtitle: String,
    done: Boolean,
    actionLabel: String,
    onAction: () -> Unit
) {
    val semanticGreen = apodsSemanticGreen()
    val borderBrush = if (done) {
        Brush.verticalGradient(
            colors = listOf(
                semanticGreen.copy(alpha = 0.40f),
                semanticGreen.copy(alpha = 0.14f)
            )
        )
    } else {
        rememberSpecularBorderBrush()
    }

    ApodsCard(
        shape = MaterialTheme.shapes.large,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        borderBrush = borderBrush
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (done) semanticGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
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
            if (done) {
                OutlinedButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text("Review")
                }
            } else {
                FilledTonalButton(
                    onClick = onAction,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}

fun openBatteryOptimizationSettings(context: Context) {
    // Open App Info directly so ColorOS 'Battery usage -> Allow background activity' & Unrestricted
    // settings are immediately accessible without Play-flagged REQUEST_IGNORE_BATTERY_OPTIMIZATIONS.
    val detailsIntent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "package:${context.packageName}".toUri()
    )
    if (context !is Activity) detailsIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val opened = runCatching { context.startActivity(detailsIntent) }.isSuccess
    if (!opened) {
        val listIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        if (context !is Activity) listIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(listIntent) }
    }
}

fun openAppDetails(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        "package:${context.packageName}".toUri()
    )
    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private const val SHIZUKU_REQ_CODE = 9402
