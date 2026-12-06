package com.fenix.apods.extras.findmy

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
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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
private val FindMyNearBlue = Color(0xFF0A84FF)
private val FindMyFarAmber = Color(0xFFFF9F0A)
private val FindMyDangerRed = Color(0xFFFF453A)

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
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val zoneId = remember { ZoneId.systemDefault() }
    val timeFormatter = remember {
        DateTimeFormatter.ofPattern("MMM d · HH:mm:ss", Locale.getDefault())
    }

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
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Find My AirPods") },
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

            item(key = "findmy_ping_controls", contentType = "ping_controls") {
                BudPingControlsCard(
                    isAudioConnected = uiState.isAudioConnected,
                    leftPlacement = uiState.leftPlacement,
                    rightPlacement = uiState.rightPlacement,
                    isPinging = uiState.isPinging,
                    activePingTarget = uiState.activePingTarget,
                    onPlayPing = { target ->
                        scope.launch {
                            coordinator.playPing(target)
                        }
                    },
                    onStopPing = coordinator::stopPing
                )
            }

            item(key = "findmy_drop_location", contentType = "drop_location") {
                LastKnownDropLocationCard(
                    dropLocation = uiState.dropLocation,
                    hasLocationPermission = uiState.hasLocationPermission,
                    timeFormatter = timeFormatter,
                    zoneId = zoneId,
                    onRequestLocationPermission = { requestLocationPermission(captureAfterGrant = true) },
                    onCaptureNow = {
                        if (uiState.hasLocationPermission) {
                            scope.launch { coordinator.captureLocationNow() }
                        } else {
                            requestLocationPermission(captureAfterGrant = true)
                        }
                    },
                    onOpenMaps = { drop ->
                        val label = Uri.encode(drop.deviceName.ifBlank { "AirPods Pro 3" })
                        val geoUri =
                            "geo:${drop.latitude},${drop.longitude}?q=${drop.latitude},${drop.longitude}($label)"
                                .toUri()
                        val intent = Intent(Intent.ACTION_VIEW, geoUri)
                        runCatching { context.startActivity(intent) }.onFailure {
                            coordinator.setStatusMessage("No maps app installed to open coordinates")
                        }
                    },
                    onClearPin = coordinator::clearDropPin
                )
            }
        }
    }

    val blockedTarget = uiState.blockedInEarPrompt
    if (blockedTarget != null) {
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
                    tint = FindMyDangerRed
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
                    colors = ButtonDefaults.textButtonColors(contentColor = FindMyDangerRed)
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
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                            )
                        }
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
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            contentColor = MaterialTheme.colorScheme.onSurface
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
    val (bandLabel, bandColor, bandGuidance) = when (proximity.band) {
        ProximityBand.IMMEDIATE -> Triple(
            "IMMEDIATE",
            FindMyImmediateGreen,
            "Right here · Signal is very strong"
        )
        ProximityBand.NEAR -> Triple(
            "NEAR",
            FindMyNearBlue,
            "Nearby · Move slowly to peak signal"
        )
        ProximityBand.FAR -> Triple(
            "FAR",
            FindMyFarAmber,
            "Weak signal · Walk toward stronger dBm"
        )
        ProximityBand.UNKNOWN -> Triple(
            "SEARCHING",
            MaterialTheme.colorScheme.onSurfaceVariant,
            "Listening for Apple Continuity BLE beacons"
        )
    }

    val pulseProgressState: State<Float>? = if (!reducedMotion && bleRadarHighPriority) {
        val transition = rememberInfiniteTransition(label = "findmy_radar_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "radar_wave"
        )
    } else {
        null
    }

    val strengthState: State<Float> = animateFloatAsState(
        targetValue = proximity.normalizedStrength,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 300f),
        label = "radar_strength"
    )

    val smoothedText = proximity.smoothedDbm?.let { "${it.roundToInt()} dBm" } ?: "— dBm"
    val rawText = rawRssiDbm?.let { "$it dBm" } ?: "—"

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = bandColor.copy(alpha = 0.14f)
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
                            color = bandColor
                        )
                    }
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = if (bleRadarHighPriority) FindMyNearBlue else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        Text(
                            text = if (bleRadarHighPriority) "High-Rate BLE" else "Standby BLE",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
                modifier = Modifier.size(210.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Rounded.Headphones,
                        contentDescription = null,
                        tint = bandColor,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = smoothedText,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = targetName,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = bandGuidance,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                RadarStatPill(
                    label = "Smoothed",
                    value = smoothedText,
                    modifier = Modifier.weight(1f)
                )
                RadarStatPill(
                    label = "Latest BLE",
                    value = rawText,
                    modifier = Modifier.weight(1f)
                )
                RadarStatPill(
                    label = "Signal",
                    value = "${(proximity.normalizedStrength * 100f).roundToInt()}%",
                    modifier = Modifier.weight(1f)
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
    Box(
        modifier = modifier.drawWithCache {
            val center = Offset(size.width * 0.5f, size.height * 0.5f)
            val maxRadius = size.minDimension * 0.47f
            val innerCoreRadius = maxRadius * 0.40f
            val ringStroke = Stroke(width = 1.5.dp.toPx())
            val waveStroke = Stroke(width = 2.dp.toPx())
            val ringFractions = floatArrayOf(0.46f, 0.72f, 0.98f)
            val glowBrush = Brush.radialGradient(
                colors = listOf(
                    bandColor.copy(alpha = 0.24f),
                    bandColor.copy(alpha = 0.06f),
                    Color.Transparent
                ),
                center = center,
                radius = maxRadius
            )

            onDrawBehind {
                drawCircle(
                    brush = glowBrush,
                    radius = maxRadius,
                    center = center
                )

                for (fraction in ringFractions) {
                    drawCircle(
                        color = ringTrackColor,
                        radius = maxRadius * fraction,
                        center = center,
                        style = ringStroke
                    )
                }

                val strength = strengthState.value.coerceIn(0f, 1f)
                if (strength > 0.01f) {
                    val activeRadius = innerCoreRadius + (maxRadius - innerCoreRadius) * strength
                    drawCircle(
                        color = bandColor.copy(alpha = 0.14f + 0.16f * strength),
                        radius = activeRadius,
                        center = center
                    )
                    drawCircle(
                        color = bandColor.copy(alpha = 0.75f),
                        radius = activeRadius,
                        center = center,
                        style = waveStroke
                    )
                }

                val pulse = pulseProgressState?.value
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
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface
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
    onPlayPing: (PingTarget) -> Unit,
    onStopPing: () -> Unit
) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Per-Bud Sound Ping", style = MaterialTheme.typography.titleMedium)
                }

                if (isPinging && activePingTarget != null) {
                    Surface(
                        shape = CircleShape,
                        color = FindMyNearBlue.copy(alpha = 0.14f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = FindMyNearBlue,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "Ringing ${activePingTarget.name}",
                                style = MaterialTheme.typography.labelSmall,
                                color = FindMyNearBlue
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isAudioConnected) {
                    "Isolated 2.2–3.4 kHz stereo sweep. Buds currently in-ear are safety-blocked unless confirmed."
                } else {
                    "Connect AirPods over Bluetooth to play isolated Left, Right, or Both sound chimes."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PlacementChip(
                    side = "Left",
                    placement = leftPlacement,
                    modifier = Modifier.weight(1f)
                )
                PlacementChip(
                    side = "Right",
                    placement = rightPlacement,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PingTargetButton(
                    label = "Ping Left",
                    selected = isPinging && activePingTarget == PingTarget.LEFT,
                    enabled = isAudioConnected,
                    onClick = { onPlayPing(PingTarget.LEFT) },
                    modifier = Modifier.weight(1f)
                )
                PingTargetButton(
                    label = "Ping Right",
                    selected = isPinging && activePingTarget == PingTarget.RIGHT,
                    enabled = isAudioConnected,
                    onClick = { onPlayPing(PingTarget.RIGHT) },
                    modifier = Modifier.weight(1f)
                )
                PingTargetButton(
                    label = "Ping Both",
                    selected = isPinging && activePingTarget == PingTarget.BOTH,
                    enabled = isAudioConnected,
                    onClick = { onPlayPing(PingTarget.BOTH) },
                    modifier = Modifier.weight(1f)
                )
            }

            if (isPinging) {
                Spacer(modifier = Modifier.height(10.dp))
                Button(
                    onClick = onStopPing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = FindMyDangerRed,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.fillMaxWidth()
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
    val (label, tint) = when (placement) {
        EarPlacement.IN_EAR -> "In Ear (Guarded)" to FindMyDangerRed
        EarPlacement.OUT_OF_EAR -> "Out of Ear" to FindMyImmediateGreen
        EarPlacement.IN_CASE -> "In Case" to FindMyFarAmber
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = tint.copy(alpha = 0.12f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = side,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = tint
            )
        }
    }
}

@Composable
private fun PingTargetButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (selected) {
        Button(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.NotificationsActive,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(label, maxLines = 1)
        }
    } else {
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
        ) {
            Text(label, maxLines = 1)
        }
    }
}

@Composable
private fun LastKnownDropLocationCard(
    dropLocation: DropLocation?,
    hasLocationPermission: Boolean,
    timeFormatter: DateTimeFormatter,
    zoneId: ZoneId,
    onRequestLocationPermission: () -> Unit,
    onCaptureNow: () -> Unit,
    onOpenMaps: (DropLocation) -> Unit,
    onClearPin: () -> Unit
) {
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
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

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "${dropLocation.deviceName} · $formattedTime",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = coordsText,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        shape = CircleShape,
                        color = FindMyNearBlue.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "±${dropLocation.accuracyMeters.roundToInt()} m",
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = FindMyNearBlue,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onOpenMaps(dropLocation) },
                        modifier = Modifier.weight(1f)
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
                        modifier = Modifier.weight(1f)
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
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (hasLocationPermission) {
                        "No drop location recorded yet. Apods automatically pins GPS coordinates when connected AirPods disconnect."
                    } else {
                        "Grant foreground Location access so Apods can save where your AirPods were last disconnected."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))
                if (hasLocationPermission) {
                    FilledTonalButton(
                        onClick = onCaptureNow,
                        modifier = Modifier.fillMaxWidth()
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
                        modifier = Modifier.fillMaxWidth()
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
