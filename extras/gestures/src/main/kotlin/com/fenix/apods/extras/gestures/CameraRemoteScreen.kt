package com.fenix.apods.extras.gestures

import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.ReadOnlyComposable
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.MediaStore
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import kotlin.math.roundToInt

private val CameraViolet = Color(0xFFBF5AF2)
private val CameraReadyGreen = Color(0xFF30D158)
private val CameraWarningAmber = Color(0xFFFF9F0A)
private val CardCornerShape: Shape
    @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.extraLarge

internal val PRESET_CAMERA_PACKAGES = listOf(
    "com.oplus.camera" to "ColorOS Camera",
    "com.sec.android.app.camera" to "Samsung Camera",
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
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reducedMotion = remember(context) { isCameraReducedMotionEnabled(context) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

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

    var selectedPackage by rememberSaveable { mutableStateOf(preferredCameraPackage(defaultCameraPackage(context))) }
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

    val formattedCoords = remember(crosshairX, crosshairY) {
        String.format(Locale.US, "(%.2f, %.2f)", crosshairX, crosshairY)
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
                        text = "Camera Shutter Remote",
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
                item(key = "camera_status_banner", contentType = "banner") {
                    AnimatedVisibility(
                        visible = !uiState.statusMessage.isNullOrBlank(),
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
                ViewfinderHeroCard(
                    isAirPodsReady = uiState.isAirPodsReady,
                    accessibilityEnabled = accessibilityEnabled,
                    serviceConnected = serviceConnected,
                    selectedTrigger = uiState.cameraStemTrigger,
                    crosshairX = crosshairX,
                    crosshairY = crosshairY,
                    formattedCoords = formattedCoords,
                    reducedMotion = reducedMotion,
                    onSelectTrigger = { trigger ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setCameraStemTrigger(trigger)
                    },
                    onTestShutter = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.triggerTestCameraShutter()
                    }
                )
            }

            item(key = "camera_accessibility_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Accessibility Engine",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "camera_accessibility_status", contentType = "accessibility_status") {
                CameraAccessibilityCard(
                    accessibilityEnabled = accessibilityEnabled,
                    serviceConnected = serviceConnected,
                    onOpenAccessibilitySettings = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        runCatching {
                            context.startActivity(
                                CameraRemoteAccessibilityService.createAccessibilitySettingsIntent(context)
                            )
                        }
                    },
                    onOpenAppInfo = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        runCatching {
                            context.startActivity(
                                ApodsNotificationListener.createAppDetailsIntent(context)
                            )
                        }
                    },
                    onCopyAdbCommand = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val component = ComponentName(
                            context,
                            CameraRemoteAccessibilityService::class.java
                        ).flattenToString()
                        runCatching {
                            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(
                                ClipData.newPlainText(
                                    "Apods adb command",
                                    cameraRemoteAdbEnableCommand(component)
                                )
                            )
                            Toast.makeText(context, "adb command copied", Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            item(key = "camera_calibration_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Viewfinder Calibration",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "camera_crosshair_calibration", contentType = "crosshair") {
                val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                val violetAccent = if (isDark) CameraViolet else Color(0xFF8822C4)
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
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = violetAccent.copy(alpha = 0.14f),
                                    modifier = Modifier.size(34.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.MyLocation,
                                            contentDescription = null,
                                            tint = violetAccent,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "1-Tap Crosshair Calibration",
                                    style = MaterialTheme.typography.titleMedium
                                )
                            }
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
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedPackage = pkg
                                    },
                                    colors = cameraVioletChipColors(violetAccent),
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
                                    onClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        selectedPackage = pkg
                                    },
                                    colors = cameraVioletChipColors(violetAccent),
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
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth()
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        CrosshairCalibrationPad(
                            normalizedX = crosshairX,
                            normalizedY = crosshairY,
                            formattedCoords = formattedCoords,
                            accentColor = violetAccent,
                            gridColor = MaterialTheme.colorScheme.outlineVariant,
                            onTapCoordinates = { nx, ny ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                crosshairX = nx
                                crosshairY = ny
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.78f)
                        )

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "X ${(crosshairX * 100f).roundToInt()}% · Y ${(crosshairY * 100f).roundToInt()}%",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = violetAccent
                            )
                            TextButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    crosshairX = 0.50f
                                    crosshairY = 0.85f
                                }
                            ) {
                                Text("Bottom Center")
                            }
                        }

                        Button(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                coordinator.saveCalibratedPoint(
                                    CalibratedPoint(
                                        packageName = selectedPackage,
                                        normalizedX = crosshairX,
                                        normalizedY = crosshairY
                                    )
                                )
                            },
                            enabled = selectedPackage.isNotBlank(),
                            shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = violetAccent,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Text("Save Crosshair Target")
                        }
                    }
                }
            }

            if (savedPointsList.isNotEmpty()) {
                item(key = "camera_saved_header", contentType = "section_header") {
                    StudioSectionHeader(
                        title = "Saved Crosshair Fallbacks",
                        trailing = "${savedPointsList.size}",
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }

                items(
                    items = savedPointsList,
                    key = { it.packageName },
                    contentType = { "calibrated_point" }
                ) { point ->
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val violetAccent = if (isDark) CameraViolet else Color(0xFF8822C4)
                    val normalizedPair = remember(point.normalizedX, point.normalizedY) {
                        String.format(Locale.US, "%.2f, %.2f", point.normalizedX, point.normalizedY)
                    }
                    Card(
                        shape = CardCornerShape,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = studioCardBorder()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = point.packageName,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Surface(
                                    shape = CircleShape,
                                    color = violetAccent.copy(alpha = 0.12f),
                                    border = BorderStroke(1.dp, violetAccent.copy(alpha = 0.28f))
                                ) {
                                    Text(
                                        text = "${(point.normalizedX * 100f).roundToInt()}% × ${(point.normalizedY * 100f).roundToInt()}% · ($normalizedPair)",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = violetAccent,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    coordinator.removeCalibratedPoint(point.packageName)
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove ${point.packageName}",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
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
    modifier: Modifier = Modifier,
    trailing: String? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title.uppercase(Locale.ROOT),
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.10.em
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
        )
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )
        }
    }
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
private fun cameraVioletChipColors(violetAccent: Color) = FilterChipDefaults.filterChipColors(
    selectedContainerColor = violetAccent.copy(alpha = 0.18f),
    selectedLabelColor = violetAccent,
    selectedLeadingIconColor = violetAccent
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ViewfinderHeroCard(
    isAirPodsReady: Boolean,
    accessibilityEnabled: Boolean,
    serviceConnected: Boolean,
    selectedTrigger: CameraStemTrigger,
    crosshairX: Float,
    crosshairY: Float,
    formattedCoords: String,
    reducedMotion: Boolean,
    onSelectTrigger: (CameraStemTrigger) -> Unit,
    onTestShutter: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val violetAccent = if (isDark) CameraViolet else Color(0xFF8822C4)
    val readyGreen = if (isDark) CameraReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) CameraWarningAmber else Color(0xFFB25E00)

    val (statusLabel, statusTint) = when {
        isAirPodsReady && selectedTrigger != CameraStemTrigger.OFF && serviceConnected ->
            "Shutter Armed" to violetAccent
        isAirPodsReady && selectedTrigger != CameraStemTrigger.OFF && accessibilityEnabled ->
            "Binding Shutter" to readyGreen
        !accessibilityEnabled && selectedTrigger != CameraStemTrigger.OFF ->
            "Accessibility Needed" to warningAmber
        isAirPodsReady ->
            "Standby · Stem Off" to violetAccent
        else ->
            "AirPods Disconnected" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val testInteraction = remember { MutableInteractionSource() }
    val isTestPressed by testInteraction.collectIsPressedAsState()
    val testScaleState = animateFloatAsState(
        targetValue = if (isTestPressed && accessibilityEnabled) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "shutterTestScale"
    )

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawWithCache {
                    val glowRadius = size.minDimension * 0.85f
                    if (size.width <= 0f || size.height <= 0f || glowRadius <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val cornerGlow = Brush.radialGradient(
                        colors = listOf(
                            violetAccent.copy(alpha = 0.16f),
                            violetAccent.copy(alpha = 0.04f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.85f, size.height * 0.12f),
                        radius = glowRadius
                    )
                    val bracketLen = 14.dp.toPx()
                    val bracketInset = 12.dp.toPx()
                    val bracketStrokeWidth = 1.5.dp.toPx()
                    val bracketColor = violetAccent.copy(alpha = 0.30f)

                    onDrawBehind {
                        drawRect(brush = cornerGlow)
                        val w = size.width
                        val h = size.height
                        // Subtle top-left & top-right viewfinder framing brackets
                        drawLine(
                            color = bracketColor,
                            start = Offset(bracketInset, bracketInset),
                            end = Offset(bracketInset + bracketLen, bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(bracketInset, bracketInset),
                            end = Offset(bracketInset, bracketInset + bracketLen),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(w - bracketInset - bracketLen, bracketInset),
                            end = Offset(w - bracketInset, bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(w - bracketInset, bracketInset),
                            end = Offset(w - bracketInset, bracketInset + bracketLen),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(bracketInset, h - bracketInset),
                            end = Offset(bracketInset + bracketLen, h - bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(bracketInset, h - bracketInset - bracketLen),
                            end = Offset(bracketInset, h - bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(w - bracketInset - bracketLen, h - bracketInset),
                            end = Offset(w - bracketInset, h - bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = bracketColor,
                            start = Offset(w - bracketInset, h - bracketInset - bracketLen),
                            end = Offset(w - bracketInset, h - bracketInset),
                            strokeWidth = bracketStrokeWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = statusTint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, statusTint.copy(alpha = 0.30f)),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(statusTint, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = statusTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                CrosshairPreviewBadge(
                    normalizedX = crosshairX,
                    normalizedY = crosshairY,
                    formattedCoords = formattedCoords
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = CircleShape,
                    color = violetAccent.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, violetAccent.copy(alpha = 0.32f)),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = null,
                            tint = violetAccent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Stem-Press Shutter Trigger",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = if (isAirPodsReady) {
                            "Uses AirPods Pro 3 stem presses to capture photos hands-free in any camera app."
                        } else {
                            "Connect AirPods Pro 3 to arm stem-press shutter events."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CameraStemTrigger.entries.forEach { trigger ->
                    FilterChip(
                        selected = selectedTrigger == trigger,
                        onClick = { onSelectTrigger(trigger) },
                        colors = cameraVioletChipColors(violetAccent),
                        label = { Text(trigger.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onTestShutter,
                enabled = accessibilityEnabled,
                interactionSource = testInteraction,
                shape = MaterialTheme.shapes.medium,
                colors = ButtonDefaults.buttonColors(
                    containerColor = violetAccent,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .graphicsLayer {
                        val s = testScaleState.value
                        scaleX = s
                        scaleY = s
                    }
            ) {
                Icon(
                    imageVector = Icons.Rounded.CameraAlt,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Open Camera & Test Shutter")
            }
        }
    }
}

@Composable
private fun CrosshairPreviewBadge(
    normalizedX: Float,
    normalizedY: Float,
    formattedCoords: String
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val violetAccent = if (isDark) CameraViolet else Color(0xFF8822C4)
    Surface(
        shape = CircleShape,
        color = violetAccent.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, violetAccent.copy(alpha = 0.34f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(14.dp, 18.dp)
                    .drawWithCache {
                        if (size.width <= 0f || size.height <= 0f) {
                            return@drawWithCache onDrawBehind {}
                        }
                        val frameStroke = Stroke(width = 1.2.dp.toPx())
                        val corner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                        val safeX = if (normalizedX.isFinite()) normalizedX.coerceIn(0.1f, 0.9f) else 0.5f
                        val safeY = if (normalizedY.isFinite()) normalizedY.coerceIn(0.1f, 0.9f) else 0.5f
                        val target = Offset(
                            x = safeX * size.width,
                            y = safeY * size.height
                        )
                        val dotRadius = 2.4.dp.toPx()
                        val frameColor = violetAccent.copy(alpha = 0.65f)
                        onDrawBehind {
                            drawRoundRect(
                                color = frameColor,
                                topLeft = Offset.Zero,
                                size = size,
                                cornerRadius = corner,
                                style = frameStroke
                            )
                            drawCircle(
                                color = violetAccent,
                                radius = dotRadius,
                                center = target
                            )
                        }
                    }
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = formattedCoords,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = violetAccent
            )
        }
    }
}

@Composable
private fun CameraAccessibilityCard(
    accessibilityEnabled: Boolean,
    serviceConnected: Boolean,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenAppInfo: () -> Unit,
    onCopyAdbCommand: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val readyGreen = if (isDark) CameraReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) CameraWarningAmber else Color(0xFFB25E00)
    val statusTint = if (accessibilityEnabled) readyGreen else warningAmber
    val stepPillLabel = when {
        serviceConnected -> "Step 2/2 · Accessibility Active"
        accessibilityEnabled -> "Step 2/2 · Enabled, Binding Service"
        else -> "Step 1/2 · Turn On Camera Remote Service"
    }

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = statusTint.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, statusTint.copy(alpha = 0.28f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (accessibilityEnabled) {
                            Icons.Rounded.CheckCircle
                        } else {
                            Icons.Rounded.WarningAmber
                        },
                        contentDescription = null,
                        tint = statusTint,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stepPillLabel,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = statusTint
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = "Camera Accessibility Service",
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(modifier = Modifier.height(2.dp))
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
                Button(
                    onClick = onOpenAccessibilitySettings,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(if (accessibilityEnabled) "Review" else "Enable")
                }
            }

            if (!accessibilityEnabled) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, warningAmber.copy(alpha = 0.30f))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Turn on the Camera Remote service",
                            style = MaterialTheme.typography.labelLarge
                        )
                        AccessibilityStepRow(
                            step = "1",
                            text = "Tap Enable above → ${accessibilityAppsListLabel(Build.MANUFACTURER.orEmpty())} → " +
                                "Apods Camera Shutter Remote → turn it on"
                        )
                        AccessibilityStepRow(
                            step = "2",
                            text = "Switch greyed out? On Android 13–16: Open App Info → ⋮ → Allow restricted settings, then repeat step 1"
                        )
                        AccessibilityStepRow(
                            step = "3",
                            text = "No ⋮ menu or no Allow restricted settings? Copy the adb command below and run it from a computer with USB or wireless debugging"
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenAppInfo,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Open App Info")
                            }
                            OutlinedButton(
                                onClick = onCopyAdbCommand,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Copy adb command")
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            Text(
                text = "MATCHER PRIORITY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AccessibilityStepRow(step = "1", text = "ColorOS & OnePlus shutter IDs")
                AccessibilityStepRow(step = "2", text = "Any camera's shutter button (Samsung, Pixel & more)")
                AccessibilityStepRow(step = "3", text = "Saved 1-tap crosshair coordinates")
            }
        }
    }
}

@Composable
private fun AccessibilityStepRow(
    step: String,
    text: String
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val violetAccent = if (isDark) CameraViolet else Color(0xFF8822C4)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = CircleShape,
            color = violetAccent.copy(alpha = 0.14f),
            modifier = Modifier.size(20.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = step,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = violetAccent
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun CrosshairCalibrationPad(
    normalizedX: Float,
    normalizedY: Float,
    formattedCoords: String,
    accentColor: Color,
    gridColor: Color,
    onTapCoordinates: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f) }
    val currentOnTap by rememberUpdatedState(onTapCoordinates)

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.30f)),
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
                            if (nx.isFinite() && ny.isFinite()) {
                                currentOnTap(nx, ny)
                            }
                        }
                    }
                }
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    if (w <= 0f || h <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val safeX = if (normalizedX.isFinite()) normalizedX.coerceIn(0f, 1f) else 0.5f
                    val safeY = if (normalizedY.isFinite()) normalizedY.coerceIn(0f, 1f) else 0.5f
                    val target = Offset(
                        x = safeX * w,
                        y = safeY * h
                    )
                    val reticleRadius = 18.dp.toPx().coerceAtLeast(1f)
                    val haloRadius = (reticleRadius * 1.8f).coerceAtLeast(1f)
                    val reticleGlow = Brush.radialGradient(
                        colors = listOf(
                            accentColor.copy(alpha = 0.32f),
                            accentColor.copy(alpha = 0.08f),
                            Color.Transparent
                        ),
                        center = target,
                        radius = haloRadius
                    )
                    val gridStrokePx = 1.dp.toPx()
                    val reticleStroke = Stroke(width = 2.dp.toPx())
                    val bracketLen = 14.dp.toPx()
                    val inset = 12.dp.toPx()
                    val bracketColor = accentColor.copy(alpha = 0.45f)
                    val gridTint = gridColor.copy(alpha = 0.50f)

                    onDrawBehind {
                        // Rule-of-thirds viewfinder grid
                        drawLine(
                            color = gridTint,
                            start = Offset(w / 3f, 0f),
                            end = Offset(w / 3f, h),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridTint,
                            start = Offset(2f * w / 3f, 0f),
                            end = Offset(2f * w / 3f, h),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridTint,
                            start = Offset(0f, h / 3f),
                            end = Offset(w, h / 3f),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashEffect
                        )
                        drawLine(
                            color = gridTint,
                            start = Offset(0f, 2f * h / 3f),
                            end = Offset(w, 2f * h / 3f),
                            strokeWidth = gridStrokePx,
                            pathEffect = dashEffect
                        )

                        // Viewfinder corner framing marks
                        drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(inset, inset), Offset(inset, inset + bracketLen), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(w - inset - bracketLen, inset), Offset(w - inset, inset), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(w - inset, inset), Offset(w - inset, inset + bracketLen), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(inset, h - inset), Offset(inset + bracketLen, h - inset), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(inset, h - inset - bracketLen), Offset(inset, h - inset), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(w - inset - bracketLen, h - inset), Offset(w - inset, h - inset), reticleStroke.width, StrokeCap.Round)
                        drawLine(bracketColor, Offset(w - inset, h - inset - bracketLen), Offset(w - inset, h - inset), reticleStroke.width, StrokeCap.Round)

                        // Crosshair reticle
                        drawCircle(
                            brush = reticleGlow,
                            radius = haloRadius,
                            center = target
                        )
                        drawCircle(
                            color = accentColor,
                            radius = reticleRadius,
                            center = target,
                            style = reticleStroke
                        )
                        drawLine(
                            color = accentColor,
                            start = Offset(target.x - reticleRadius * 1.45f, target.y),
                            end = Offset(target.x + reticleRadius * 1.45f, target.y),
                            strokeWidth = reticleStroke.width,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = accentColor,
                            start = Offset(target.x, target.y - reticleRadius * 1.45f),
                            end = Offset(target.x, target.y + reticleRadius * 1.45f),
                            strokeWidth = reticleStroke.width,
                            cap = StrokeCap.Round
                        )
                        drawCircle(
                            color = accentColor,
                            radius = 4.dp.toPx(),
                            center = target
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.90f),
                            radius = 1.6.dp.toPx(),
                            center = target
                        )
                    }
                }
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                Text(
                    text = formattedCoords,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = accentColor,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun isCameraReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    ) <= 0f
} catch (_: Throwable) {
    false
}

/** Package of the app that opens for [MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA], if any. */
private fun defaultCameraPackage(context: Context): String? = runCatching {
    context.packageManager.resolveActivity(
        Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
    )?.activityInfo?.packageName
}.getOrNull()
