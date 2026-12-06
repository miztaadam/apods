package com.fenix.apods.extras.findmy

import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.ReadOnlyComposable
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.protocol.model.EarPlacement
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val FindMyImmediateGreen = Color(0xFF30D158)
private val FindMyNearBlue: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
private val FindMyFarAmber = Color(0xFFFF9F0A)
private val FindMyDangerRed = Color(0xFFFF453A)
private val CardCornerShape: Shape
    @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.extraLarge

// Hoisted outside composition, drawWithCache, and onDrawBehind for zero per-frame allocations.
private val RadarRingFractions = floatArrayOf(0.52f, 0.75f, 0.98f)

private val LOCATION_PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FindMyScreen(
    coordinator: FindMyCoordinator,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by coordinator.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val zoneId = remember { ZoneId.systemDefault() }
    val timeFormatter = remember {
        DateTimeFormatter.ofPattern("MMM d · HH:mm:ss", Locale.getDefault())
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var showLocationRationale by remember { mutableStateOf(false) }
    var showLocationPermanentDenial by remember { mutableStateOf(false) }
    var pendingCaptureAfterGrant by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    coordinator.refreshLocationPermission()
                    coordinator.setRadarActive(true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    coordinator.refreshLocationPermission()
                }
                Lifecycle.Event.ON_STOP -> {
                    coordinator.setRadarActive(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            coordinator.setRadarActive(false)
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        coordinator.refreshLocationPermission()
        val granted = results.values.any { it } || hasForegroundLocationPermission(context)
        if (granted) {
            if (pendingCaptureAfterGrant) {
                pendingCaptureAfterGrant = false
                scope.launch {
                    coordinator.captureLocationNow()
                }
            }
        } else {
            pendingCaptureAfterGrant = false
            val activity = context.findActivity()
            val shouldExplain = activity != null && LOCATION_PERMISSIONS.any { perm ->
                ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
            if (!shouldExplain) {
                showLocationPermanentDenial = true
            }
        }
    }

    fun requestLocationPermission(captureAfterGrant: Boolean) {
        if (hasForegroundLocationPermission(context)) {
            coordinator.refreshLocationPermission()
            if (captureAfterGrant) {
                scope.launch { coordinator.captureLocationNow() }
            }
            return
        }
        pendingCaptureAfterGrant = captureAfterGrant
        val activity = context.findActivity()
        val shouldExplain = activity != null && LOCATION_PERMISSIONS.any { perm ->
            ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
        }
        if (shouldExplain) {
            showLocationRationale = true
        } else {
            locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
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
                        text = "Find My AirPods",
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
                item(key = "findmy_status_banner", contentType = "banner") {
                    FindMyStatusBanner(
                        message = uiState.statusMessage.orEmpty(),
                        onDismiss = coordinator::clearStatusMessage
                    )
                }
            }

            item(key = "findmy_radar_hero", contentType = "radar_hero") {
                ProximityRadarCard(
                    targetName = uiState.targetName,
                    proximity = uiState.proximity,
                    rawRssiDbm = uiState.rawRssiDbm,
                    bleRadarHighPriority = uiState.bleRadarHighPriority,
                    reducedMotion = reducedMotion
                )
            }

            item(key = "findmy_ping_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Per-Bud Sound Ping",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "findmy_ping_controls", contentType = "ping_controls") {
                BudPingControlsCard(
                    isAudioConnected = uiState.isAudioConnected,
                    leftPlacement = uiState.leftPlacement,
                    rightPlacement = uiState.rightPlacement,
                    isPinging = uiState.isPinging,
                    activePingTarget = uiState.activePingTarget,
                    reducedMotion = reducedMotion,
                    onPlayPing = { target ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch {
                            coordinator.playPing(target)
                        }
                    },
                    onStopPing = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.stopPing()
                    }
                )
            }

            item(key = "findmy_drop_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Last-Known Drop Pin",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "findmy_drop_location", contentType = "drop_location") {
                LastKnownDropLocationCard(
                    dropLocation = uiState.dropLocation,
                    hasLocationPermission = uiState.hasLocationPermission,
                    timeFormatter = timeFormatter,
                    zoneId = zoneId,
                    reducedMotion = reducedMotion,
                    onRequestLocationPermission = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        requestLocationPermission(captureAfterGrant = true)
                    },
                    onCaptureNow = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (uiState.hasLocationPermission) {
                            scope.launch { coordinator.captureLocationNow() }
                        } else {
                            requestLocationPermission(captureAfterGrant = true)
                        }
                    },
                    onOpenMaps = { drop ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val label = Uri.encode(drop.deviceName.ifBlank { "AirPods Pro 3" })
                        val geoUri =
                            "geo:${drop.latitude},${drop.longitude}?q=${drop.latitude},${drop.longitude}($label)"
                                .toUri()
                        val activity = context.findActivity()
                        val intent = Intent(Intent.ACTION_VIEW, geoUri).apply {
                            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { (activity ?: context).startActivity(intent) }.onFailure {
                            coordinator.setStatusMessage("No maps app installed to open coordinates")
                        }
                    },
                    onClearPin = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.clearDropPin()
                    }
                )
            }
        }
    }

    val blockedTarget = uiState.blockedInEarPrompt
    if (blockedTarget != null) {
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val dangerRed = if (isDark) FindMyDangerRed else Color(0xFFC62828)
        val budLabel = when (blockedTarget) {
            PingTarget.LEFT -> "Left AirPod"
            PingTarget.RIGHT -> "Right AirPod"
            PingTarget.BOTH -> "Both AirPods"
        }
        AlertDialog(
            onDismissRequest = coordinator::dismissInEarPrompt,
            icon = {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = dangerRed
                )
            },
            title = { Text("Eardrum Safety Warning") },
            text = {
                Text(
                    "$budLabel is currently detected in your ear. Playing a high-pitched Find My chime directly into your ear can be uncomfortable or loud. Remove it first, or confirm to play anyway."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            coordinator.confirmInEarOverridePing()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = dangerRed)
                ) {
                    Text("Play Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = coordinator::dismissInEarPrompt) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showLocationRationale) {
        AlertDialog(
            onDismissRequest = {
                pendingCaptureAfterGrant = false
                showLocationRationale = false
            },
            title = { Text("Location for last-known drop pin") },
            text = {
                Text(
                    "Apods uses foreground location only when connected AirPods disconnect or when you tap Pin Location so you can retrace where they were last worn. No background tracking is used."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLocationRationale = false
                        locationPermissionLauncher.launch(LOCATION_PERMISSIONS)
                    }
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingCaptureAfterGrant = false
                        showLocationRationale = false
                    }
                ) {
                    Text("Not now")
                }
            }
        )
    }

    if (showLocationPermanentDenial) {
        AlertDialog(
            onDismissRequest = { showLocationPermanentDenial = false },
            title = { Text("Enable Location in App Settings") },
            text = {
                Text(
                    "Location permission was denied permanently. Allow foreground Location in App Info to save your AirPods' last-known drop coordinates."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showLocationPermanentDenial = false
                        val activity = context.findActivity()
                        val intent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        ).apply {
                            if (activity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { (activity ?: context).startActivity(intent) }
                    }
                ) {
                    Text("App Settings")
                }
            },
            dismissButton = {
                TextButton(onClick = { showLocationPermanentDenial = false }) {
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
private fun FindMyStatusBanner(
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
            contentColor = MaterialTheme.colorScheme.onSurface,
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
private fun ProximityRadarCard(
    targetName: String,
    proximity: ProximityEstimate,
    rawRssiDbm: Int?,
    bleRadarHighPriority: Boolean,
    reducedMotion: Boolean
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val immediateGreen = if (isDark) FindMyImmediateGreen else Color(0xFF157A34)
    val nearBlue = FindMyNearBlue
    val farAmber = if (isDark) FindMyFarAmber else Color(0xFFB25E00)

    val (bandLabel, bandColor, bandGuidance) = when (proximity.band) {
        ProximityBand.IMMEDIATE -> Triple(
            "IMMEDIATE",
            immediateGreen,
            "Right here · Signal is very strong"
        )
        ProximityBand.NEAR -> Triple(
            "NEAR",
            nearBlue,
            "Nearby · Move slowly to peak signal"
        )
        ProximityBand.FAR -> Triple(
            "FAR",
            farAmber,
            "Weak signal · Walk toward stronger dBm"
        )
        ProximityBand.UNKNOWN -> Triple(
            "SEARCHING",
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Scanning for nearby AirPods Bluetooth beacons"
        )
    }

    val pulseProgressState: State<Float>? = if (!reducedMotion && bleRadarHighPriority) {
        val transition = rememberInfiniteTransition(label = "findmy_radar_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radar_wave"
        )
    } else {
        null
    }

    val strengthState: State<Float> = animateFloatAsState(
        targetValue = proximity.normalizedStrength,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = 0.85f, stiffness = 300f)
        },
        label = "radar_strength"
    )

    val smoothedText = proximity.smoothedDbm?.let { "${it.roundToInt()} dBm" } ?: "— dBm"
    val rawText = rawRssiDbm?.let { "$it dBm" } ?: "—"

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = bandColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, bandColor.copy(alpha = 0.28f)),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(bandColor, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = bandLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = bandColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.weight(1f))

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = if (bleRadarHighPriority) nearBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (bleRadarHighPriority) "High-Rate BLE" else "Standby BLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            RadarConcentricView(
                bandColor = bandColor,
                ringTrackColor = MaterialTheme.colorScheme.outlineVariant,
                pulseProgressState = pulseProgressState,
                strengthState = strengthState,
                modifier = Modifier.size(228.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                    border = BorderStroke(1.dp, bandColor.copy(alpha = 0.40f)),
                    modifier = Modifier.size(106.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Headphones,
                            contentDescription = null,
                            tint = bandColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = smoothedText,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Surface(
                            shape = CircleShape,
                            color = bandColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = bandLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.08.em
                                ),
                                color = bandColor,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = targetName,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = bandGuidance,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RadarStatPill(
                    label = "Smoothed",
                    value = smoothedText,
                    accentColor = bandColor,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                RadarStatPill(
                    label = "Latest BLE",
                    value = rawText,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                RadarStatPill(
                    label = "Signal",
                    value = "${(proximity.normalizedStrength * 100f).roundToInt()}%",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun RadarConcentricView(
    bandColor: Color,
    ringTrackColor: Color,
    pulseProgressState: State<Float>?,
    strengthState: State<Float>,
    modifier: Modifier = Modifier,
    centerContent: @Composable () -> Unit
) {
    val axisDash = remember { PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f) }

    Box(
        modifier = modifier.drawWithCache {
            val maxRadius = size.minDimension * 0.47f
            if (size.width <= 0f || size.height <= 0f || maxRadius <= 0f) {
                return@drawWithCache onDrawBehind {}
            }
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val innerCoreRadius = maxRadius * 0.50f
            val innerRingStroke = Stroke(width = 1.25.dp.toPx())
            val outerRingStroke = Stroke(width = 1.75.dp.toPx())
            val waveStroke = Stroke(width = 2.dp.toPx())
            val axisStrokePx = 1.dp.toPx()

            val glowBrush = Brush.radialGradient(
                colors = listOf(
                    bandColor.copy(alpha = 0.28f),
                    bandColor.copy(alpha = 0.11f),
                    bandColor.copy(alpha = 0.03f),
                    Color.Transparent
                ),
                center = center,
                radius = maxRadius
            )
            val sweepBrush = Brush.sweepGradient(
                colors = listOf(
                    Color.Transparent,
                    Color.Transparent,
                    bandColor.copy(alpha = 0.06f),
                    bandColor.copy(alpha = 0.28f)
                ),
                center = center
            )
            val axisColor = ringTrackColor.copy(alpha = 0.38f)
            val trackColor = ringTrackColor.copy(alpha = 0.72f)
            val activeRingColor = bandColor.copy(alpha = 0.78f)

            onDrawBehind {
                drawCircle(
                    brush = glowBrush,
                    radius = maxRadius,
                    center = center
                )

                val pulse = pulseProgressState?.value
                if (pulse != null) {
                    rotate(degrees = pulse * 360f, pivot = center) {
                        drawCircle(
                            brush = sweepBrush,
                            radius = maxRadius * 0.98f,
                            center = center
                        )
                    }
                }

                // Studio crosshair guidelines
                drawLine(
                    color = axisColor,
                    start = Offset(center.x - maxRadius * 0.98f, center.y),
                    end = Offset(center.x + maxRadius * 0.98f, center.y),
                    strokeWidth = axisStrokePx,
                    pathEffect = axisDash
                )
                drawLine(
                    color = axisColor,
                    start = Offset(center.x, center.y - maxRadius * 0.98f),
                    end = Offset(center.x, center.y + maxRadius * 0.98f),
                    strokeWidth = axisStrokePx,
                    pathEffect = axisDash
                )

                for (i in RadarRingFractions.indices) {
                    val fraction = RadarRingFractions[i]
                    drawCircle(
                        color = trackColor,
                        radius = maxRadius * fraction,
                        center = center,
                        style = if (i == RadarRingFractions.lastIndex) outerRingStroke else innerRingStroke
                    )
                }

                val strength = strengthState.value.coerceIn(0f, 1f)
                if (strength > 0.01f) {
                    val activeRadius = innerCoreRadius + (maxRadius - innerCoreRadius) * strength
                    drawCircle(
                        color = bandColor.copy(alpha = 0.12f + 0.16f * strength),
                        radius = activeRadius,
                        center = center
                    )
                    drawCircle(
                        color = activeRingColor,
                        radius = activeRadius,
                        center = center,
                        style = waveStroke
                    )
                }

                if (pulse != null) {
                    val waveRadius = innerCoreRadius + (maxRadius - innerCoreRadius) * pulse
                    val waveAlpha = (1f - pulse).coerceIn(0f, 1f) * 0.55f
                    drawCircle(
                        color = bandColor.copy(alpha = waveAlpha),
                        radius = waveRadius,
                        center = center,
                        style = waveStroke
                    )
                }
            }
        },
        contentAlignment = Alignment.Center
    ) {
        centerContent()
    }
}

@Composable
private fun RadarStatPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    accentColor: Color? = null
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            (accentColor ?: MaterialTheme.colorScheme.outlineVariant).copy(
                alpha = if (accentColor != null) 0.28f else 0.42f
            )
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = label.uppercase(Locale.ROOT),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.08.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = accentColor ?: MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun BudPingControlsCard(
    isAudioConnected: Boolean,
    leftPlacement: EarPlacement,
    rightPlacement: EarPlacement,
    isPinging: Boolean,
    activePingTarget: PingTarget?,
    reducedMotion: Boolean,
    onPlayPing: (PingTarget) -> Unit,
    onStopPing: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nearBlue = FindMyNearBlue
    val dangerRed = if (isDark) FindMyDangerRed else Color(0xFFC62828)

    val stopInteraction = remember { MutableInteractionSource() }
    val isStopPressed by stopInteraction.collectIsPressedAsState()
    val stopScaleState = animateFloatAsState(
        targetValue = if (isStopPressed) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "stopPingScale"
    )

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = nearBlue,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Per-Bud Sound Ping",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (isPinging && activePingTarget != null) {
                    val targetLabel = when (activePingTarget) {
                        PingTarget.LEFT -> "Left"
                        PingTarget.RIGHT -> "Right"
                        PingTarget.BOTH -> "Both"
                    }
                    Surface(
                        shape = CircleShape,
                        color = nearBlue.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, nearBlue.copy(alpha = 0.30f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = nearBlue,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Ringing $targetLabel",
                                style = MaterialTheme.typography.labelSmall,
                                color = nearBlue,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (isAudioConnected) {
                    "Isolated 2.2–3.4 kHz stereo sweep. Buds currently in-ear are safety-blocked unless confirmed."
                } else {
                    "Connect AirPods over Bluetooth to play isolated Left, Right, or Both sound chimes."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PlacementChip(
                    side = "Left",
                    placement = leftPlacement,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                PlacementChip(
                    side = "Right",
                    placement = rightPlacement,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            val leftInEar = leftPlacement == EarPlacement.IN_EAR
            val rightInEar = rightPlacement == EarPlacement.IN_EAR

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max)
                        .padding(5.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    PingTargetPill(
                        label = "Left",
                        selected = isPinging && activePingTarget == PingTarget.LEFT,
                        safetyGuarded = leftInEar,
                        enabled = isAudioConnected,
                        reducedMotion = reducedMotion,
                        onClick = { onPlayPing(PingTarget.LEFT) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    PingTargetPill(
                        label = "Right",
                        selected = isPinging && activePingTarget == PingTarget.RIGHT,
                        safetyGuarded = rightInEar,
                        enabled = isAudioConnected,
                        reducedMotion = reducedMotion,
                        onClick = { onPlayPing(PingTarget.RIGHT) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    PingTargetPill(
                        label = "Both",
                        selected = isPinging && activePingTarget == PingTarget.BOTH,
                        safetyGuarded = leftInEar || rightInEar,
                        enabled = isAudioConnected,
                        reducedMotion = reducedMotion,
                        onClick = { onPlayPing(PingTarget.BOTH) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }

            if (isPinging) {
                Spacer(modifier = Modifier.height(12.dp))
                Button(
                    onClick = onStopPing,
                    interactionSource = stopInteraction,
                    shape = MaterialTheme.shapes.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = dangerRed,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .graphicsLayer {
                            val s = stopScaleState.value
                            scaleX = s
                            scaleY = s
                        }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Stop Sound")
                }
            }
        }
    }
}

@Composable
private fun PlacementChip(
    side: String,
    placement: EarPlacement,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val dangerRed = if (isDark) FindMyDangerRed else Color(0xFFC62828)
    val immediateGreen = if (isDark) FindMyImmediateGreen else Color(0xFF157A34)
    val farAmber = if (isDark) FindMyFarAmber else Color(0xFFB25E00)

    val (label, tint) = when (placement) {
        EarPlacement.IN_EAR -> "In Ear (Guarded)" to dangerRed
        EarPlacement.OUT_OF_EAR -> "Out of Ear" to immediateGreen
        EarPlacement.IN_CASE -> "In Case" to farAmber
    }
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = tint.copy(alpha = 0.11f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.26f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = side,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PingTargetPill(
    label: String,
    selected: Boolean,
    safetyGuarded: Boolean,
    enabled: Boolean,
    reducedMotion: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nearBlue = FindMyNearBlue
    val dangerRed = if (isDark) FindMyDangerRed else Color(0xFFC62828)
    val immediateGreen = if (isDark) FindMyImmediateGreen else Color(0xFF157A34)

    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "pingPillScale_$label"
    )

    val containerColor = when {
        selected -> nearBlue
        !enabled -> MaterialTheme.colorScheme.surfaceContainer
        safetyGuarded -> dangerRed.copy(alpha = 0.12f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val contentColor = when {
        selected -> Color.White
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        safetyGuarded -> dangerRed
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        selected -> BorderStroke(1.dp, nearBlue)
        !enabled -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
        safetyGuarded -> BorderStroke(1.dp, dangerRed.copy(alpha = 0.38f))
        else -> BorderStroke(1.dp, immediateGreen.copy(alpha = 0.28f))
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier
            .heightIn(min = 52.dp)
            .graphicsLayer {
                val s = scaleState.value
                scaleX = s
                scaleY = s
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = when {
                    selected -> Icons.Rounded.NotificationsActive
                    safetyGuarded -> Icons.Rounded.WarningAmber
                    else -> Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LastKnownDropLocationCard(
    dropLocation: DropLocation?,
    hasLocationPermission: Boolean,
    timeFormatter: DateTimeFormatter,
    zoneId: ZoneId,
    reducedMotion: Boolean,
    onRequestLocationPermission: () -> Unit,
    onCaptureNow: () -> Unit,
    onOpenMaps: (DropLocation) -> Unit,
    onClearPin: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val nearBlue = FindMyNearBlue
    val primaryInteraction = remember { MutableInteractionSource() }
    val isPrimaryPressed by primaryInteraction.collectIsPressedAsState()
    val primaryScaleState = animateFloatAsState(
        targetValue = if (isPrimaryPressed) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "dropPrimaryScale"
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = nearBlue.copy(alpha = 0.14f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.LocationOn,
                                contentDescription = null,
                                tint = nearBlue,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("Last-Known Drop Location", style = MaterialTheme.typography.titleMedium)
                }

                if (dropLocation != null) {
                    IconButton(onClick = onClearPin) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear drop location",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (dropLocation != null) {
                val formattedTime = remember(dropLocation.timestampEpochMs, timeFormatter, zoneId) {
                    timeFormatter.format(
                        Instant.ofEpochMilli(dropLocation.timestampEpochMs).atZone(zoneId)
                    )
                }
                val coordsText = remember(dropLocation.latitude, dropLocation.longitude) {
                    String.format(
                        Locale.US,
                        "%.5f, %.5f",
                        dropLocation.latitude,
                        dropLocation.longitude
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "${dropLocation.deviceName} · $formattedTime",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        )
                    ) {
                        Text(
                            text = coordsText,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = nearBlue.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, nearBlue.copy(alpha = 0.28f))
                    ) {
                        val safeAccuracyMeters = dropLocation.accuracyMeters
                            .takeIf { it.isFinite() && it >= 0f }
                            ?.roundToInt() ?: 0
                        Text(
                            text = "±$safeAccuracyMeters m",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = nearBlue,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onOpenMaps(dropLocation) },
                        interactionSource = primaryInteraction,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 46.dp)
                            .graphicsLayer {
                                val s = primaryScaleState.value
                                scaleX = s
                                scaleY = s
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Map,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Open in Maps")
                    }
                    OutlinedButton(
                        onClick = onCaptureNow,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .heightIn(min = 46.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MyLocation,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Update Pin")
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (hasLocationPermission) {
                        "No drop location recorded yet. Apods automatically pins GPS coordinates when connected AirPods disconnect."
                    } else {
                        "Grant foreground Location access so Apods can save where your AirPods were last disconnected."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))
                if (hasLocationPermission) {
                    FilledTonalButton(
                        onClick = onCaptureNow,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 46.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MyLocation,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Pin Current Location")
                    }
                } else {
                    Button(
                        onClick = onRequestLocationPermission,
                        interactionSource = primaryInteraction,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .graphicsLayer {
                                val s = primaryScaleState.value
                                scaleX = s
                                scaleY = s
                            }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocationOn,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Allow Location Access")
                    }
                }
            }
        }
    }
}

private fun hasForegroundLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun isReducedMotionEnabled(context: Context): Boolean = try {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    )
    scale <= 0f
} catch (_: Throwable) {
    false
}
