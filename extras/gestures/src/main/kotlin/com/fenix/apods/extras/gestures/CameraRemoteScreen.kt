package com.fenix.apods.extras.gestures

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

private val CameraReadyGreen = Color(0xFF30D158)
private val CameraWarningAmber = Color(0xFFFF9F0A)
private val CrosshairAccent = Color(0xFF0A84FF)

private val PRESET_CAMERA_PACKAGES = listOf(
    "com.oplus.camera" to "ColorOS Camera",
    "com.google.android.GoogleCamera" to "GCam / Pixel",
    "net.sourceforge.opencamera" to "OpenCamera",
    "com.instagram.android" to "Instagram",
    "com.snapchat.android" to "Snapchat"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CameraRemoteScreen(
    coordinator: GesturesCoordinator,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by coordinator.uiState.collectAsStateWithLifecycle()
    val serviceConnected by CameraRemoteAccessibilityService.isServiceConnected.collectAsStateWithLifecycle()
    val activePackage by CameraRemoteAccessibilityService.activeWindowPackage.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val accessibilityEnabled = remember(context, resumeTick, serviceConnected) {
        serviceConnected || CameraRemoteAccessibilityService.isAccessibilityEnabled(context)
    }

    var selectedPackage by rememberSaveable { mutableStateOf("com.oplus.camera") }
    val savedForSelected = uiState.calibratedPoints[selectedPackage]
    var crosshairX by remember(selectedPackage, savedForSelected) {
        mutableFloatStateOf(savedForSelected?.normalizedX ?: 0.50f)
    }
    var crosshairY by remember(selectedPackage, savedForSelected) {
        mutableFloatStateOf(savedForSelected?.normalizedY ?: 0.85f)
    }

    val savedPointsList = remember(uiState.calibratedPoints) {
        uiState.calibratedPoints.values.toList()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Camera Shutter Remote") },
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
                item(key = "camera_status_banner", contentType = "banner") {
                    AnimatedVisibility(
                        visible = !uiState.statusMessage.isNullOrBlank(),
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
                                    text = uiState.statusMessage.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = coordinator::clearStatusMessage) {
                                    Text("Dismiss")
                                }
                            }
                        }
                    }
                }
            }

            item(key = "camera_stem_selector", contentType = "stem_trigger") {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CameraAlt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Stem-Press Shutter Trigger (0x39)", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (uiState.isAirPodsReady) {
                                "Configures RAW_GESTURES_CONFIG (0x39) on AirPods Pro 3 to capture photos hands-free."
                            } else {
                                "Connect AirPods Pro 3 over AACP to arm stem-press shutter events."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            CameraStemTrigger.entries.forEach { trigger ->
                                FilterChip(
                                    selected = uiState.cameraStemTrigger == trigger,
                                    onClick = { coordinator.setCameraStemTrigger(trigger) },
                                    label = { Text(trigger.label) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedButton(
                            onClick = { coordinator.triggerTestCameraShutter() },
                            enabled = accessibilityEnabled,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Test Smart Shutter Now")
                        }
                    }
                }
            }

            item(key = "camera_accessibility_status", contentType = "accessibility_status") {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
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
                                    imageVector = if (accessibilityEnabled) {
                                        Icons.Rounded.CheckCircle
                                    } else {
                                        Icons.Rounded.WarningAmber
                                    },
                                    contentDescription = null,
                                    tint = if (accessibilityEnabled) CameraReadyGreen else CameraWarningAmber,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "Camera Accessibility Service",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(
                                        text = when {
                                            serviceConnected -> "Connected · Smart Hybrid Matcher armed"
                                            accessibilityEnabled -> "Enabled · Waiting for service bind"
                                            else -> "Enable to tap shutter IDs or crosshair targets"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Button(
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            CameraRemoteAccessibilityService.createAccessibilitySettingsIntent(context)
                                        )
                                    }
                                }
                            ) {
                                Text(if (accessibilityEnabled) "Review" else "Enable")
                            }
                        }

                        if (!accessibilityEnabled) {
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
                                        text = "If Accessibility is greyed out for sideloaded APKs, open App Info → ⋮ (top right) → Allow restricted settings.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    OutlinedButton(
                                        onClick = {
                                            runCatching {
                                                context.startActivity(
                                                    ApodsNotificationListener.createAppDetailsIntent(context)
                                                )
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Settings,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Open App Info")
                                    }
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "Matcher Priority: 1) ColorOS Shutter IDs → 2) Generic Clickable Capture Heuristics → 3) Saved 1-Tap Crosshair.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item(key = "camera_crosshair_calibration", contentType = "crosshair") {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.MyLocation,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("1-Tap Crosshair Calibration", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Pick a camera package and tap the viewfinder pad where its shutter button sits.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(10.dp))

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PRESET_CAMERA_PACKAGES.forEach { (pkg, label) ->
                                FilterChip(
                                    selected = selectedPackage == pkg,
                                    onClick = { selectedPackage = pkg },
                                    label = { Text(label) }
                                )
                            }
                            if (!activePackage.isNullOrBlank() &&
                                activePackage != context.packageName &&
                                PRESET_CAMERA_PACKAGES.none { it.first == activePackage }
                            ) {
                                val pkg = activePackage.orEmpty()
                                FilterChip(
                                    selected = selectedPackage == pkg,
                                    onClick = { selectedPackage = pkg },
                                    label = { Text("Last: ${pkg.substringAfterLast('.')}") }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = selectedPackage,
                            onValueChange = { selectedPackage = it },
                            singleLine = true,
                            label = { Text("Target Camera Package") },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        CrosshairCalibrationPad(
                            normalizedX = crosshairX,
                            normalizedY = crosshairY,
                            accentColor = CrosshairAccent,
                            gridColor = MaterialTheme.colorScheme.outlineVariant,
                            onTapCoordinates = { nx, ny ->
                                crosshairX = nx
                                crosshairY = ny
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.75f)
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "X ${(crosshairX * 100f).roundToInt()}% · Y ${(crosshairY * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(
                                onClick = {
                                    crosshairX = 0.50f
                                    crosshairY = 0.85f
                                }
                            ) {
                                Text("Bottom Center")
                            }
                        }

                        Button(
                            onClick = {
                                coordinator.saveCalibratedPoint(
                                    CalibratedPoint(
                                        packageName = selectedPackage,
                                        normalizedX = crosshairX,
                                        normalizedY = crosshairY
                                    )
                                )
                            },
                            enabled = selectedPackage.isNotBlank(),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Save Crosshair Target")
                        }
                    }
                }
            }

            if (savedPointsList.isNotEmpty()) {
                item(key = "camera_saved_header", contentType = "section_header") {
                    Text(
                        text = "Saved Crosshair Fallbacks",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                    )
                }

                items(
                    items = savedPointsList,
                    key = { it.packageName },
                    contentType = { "calibrated_point" }
                ) { point ->
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = point.packageName,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = "Tap at ${(point.normalizedX * 100f).roundToInt()}% × ${(point.normalizedY * 100f).roundToInt()}%",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { coordinator.removeCalibratedPoint(point.packageName) }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove ${point.packageName}"
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrosshairCalibrationPad(
    normalizedX: Float,
    normalizedY: Float,
    accentColor: Color,
    gridColor: Color,
    onTapCoordinates: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        if (size.width > 0 && size.height > 0) {
                            val nx = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val ny = (offset.y / size.height.toFloat()).coerceIn(0f, 1f)
                            onTapCoordinates(nx, ny)
                        }
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val target = Offset(
                        x = normalizedX.coerceIn(0f, 1f) * w,
                        y = normalizedY.coerceIn(0f, 1f) * h
                    )
                    val reticleRadius = 18.dp.toPx()

                    onDrawBehind {
                        // Rule-of-thirds viewfinder grid
                        drawLine(
                            color = gridColor,
                            start = Offset(w / 3f, 0f),
                            end = Offset(w / 3f, h),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridColor,
                            start = Offset(2f * w / 3f, 0f),
                            end = Offset(2f * w / 3f, h),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, h / 3f),
                            end = Offset(w, h / 3f),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, 2f * h / 3f),
                            end = Offset(w, 2f * h / 3f),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )

                        // Crosshair reticle
                        drawCircle(
                            color = accentColor.copy(alpha = 0.20f),
                            radius = reticleRadius * 1.35f,
                            center = target
                        )
                        drawCircle(
                            color = accentColor,
                            radius = reticleRadius,
                            center = target,
                            style = Stroke(width = 2.dp.toPx())
                        )
                        drawLine(
                            color = accentColor,
                            start = Offset(target.x - reticleRadius * 1.45f, target.y),
                            end = Offset(target.x + reticleRadius * 1.45f, target.y),
                            strokeWidth = 2.dp.toPx()
                        )
                        drawLine(
                            color = accentColor,
                            start = Offset(target.x, target.y - reticleRadius * 1.45f),
                            end = Offset(target.x, target.y + reticleRadius * 1.45f),
                            strokeWidth = 2.dp.toPx()
                        )
                        drawCircle(
                            color = accentColor,
                            radius = 4.dp.toPx(),
                            center = target
                        )
                    }
                }
        )
    }
}
