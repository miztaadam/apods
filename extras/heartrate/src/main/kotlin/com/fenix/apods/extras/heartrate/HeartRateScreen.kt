package com.fenix.apods.extras.heartrate

import androidx.compose.ui.graphics.Shape
import androidx.compose.runtime.ReadOnlyComposable
import android.content.Context
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.extras.heartrate.db.HeartRateSampleRecord
import com.fenix.apods.extras.heartrate.db.HeartRateSessionSummary
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

private val HeartRed = Color(0xFFFF375F)
private val ReadyGreen = Color(0xFF30D158)
private val WarningAmber = Color(0xFFFF9F0A)
private val CardCornerShape: Shape
    @Composable @ReadOnlyComposable get() = MaterialTheme.shapes.extraLarge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartRateScreen(
    controller: HeartRateController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val zoneId = remember { ZoneId.systemDefault() }
    val sessionFormatter = remember {
        DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.getDefault())
    }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

    var isActionBusy by remember { mutableStateOf(false) }
    var isSyncBusy by remember { mutableStateOf(false) }

    val healthConnectPermissionLauncher = rememberLauncherForActivityResult(
        contract = AndroidHealthConnectSync.createPermissionContract()
    ) { granted ->
        scope.launch {
            controller.refreshHealthConnectStatus()
            if (AndroidHealthConnectSync.WRITE_HEART_RATE_PERMISSION in granted && !isSyncBusy) {
                isSyncBusy = true
                try {
                    controller.syncToHealthConnect()
                } finally {
                    isSyncBusy = false
                }
            }
        }
    }

    LaunchedEffect(controller) {
        controller.refreshHealthConnectStatus()
    }

    DisposableEffect(lifecycleOwner, controller) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch {
                    controller.refreshHealthConnectStatus()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val isMonitoring = uiState.status == HeartRateStatus.WAITING_FOR_SENSOR ||
        uiState.status == HeartRateStatus.STREAMING
    val chronologicalSamples = remember(uiState.recentSamples) {
        uiState.recentSamples.asReversed()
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
                        text = "Heart Rate",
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
                item(key = "hr_status_banner", contentType = "banner") {
                    HeartRateStatusBanner(
                        message = uiState.statusMessage,
                        onDismiss = controller::clearStatusMessage
                    )
                }
            }

            item(key = "hr_live_hero", contentType = "hero") {
                LiveHeartRateHeroCard(
                    status = uiState.status,
                    currentBpm = uiState.currentBpm,
                    sessionMinBpm = uiState.sessionMinBpm,
                    sessionAvgBpm = uiState.sessionAvgBpm,
                    sessionMaxBpm = uiState.sessionMaxBpm,
                    samples = chronologicalSamples,
                    isAirPodsReady = uiState.isAirPodsReady,
                    isMonitoring = isMonitoring,
                    isBusy = isActionBusy,
                    reducedMotion = reducedMotion,
                    onToggleMonitoring = {
                        if (isActionBusy) return@LiveHeartRateHeroCard
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isActionBusy = true
                        scope.launch {
                            try {
                                if (isMonitoring) {
                                    controller.stopMonitoring()
                                } else {
                                    controller.startMonitoring()
                                }
                            } finally {
                                isActionBusy = false
                            }
                        }
                    }
                )
            }

            item(key = "hr_health_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Health Connect",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            item(key = "hr_health_connect", contentType = "health_connect") {
                HealthConnectCard(
                    available = uiState.healthConnectAvailable,
                    granted = uiState.healthConnectGranted,
                    unsyncedCount = uiState.unsyncedCount,
                    isBusy = isSyncBusy,
                    onGrantOrSync = {
                        if (isSyncBusy) return@HealthConnectCard
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        when {
                            !uiState.healthConnectAvailable -> {
                                runCatching {
                                    context.startActivity(
                                        AndroidHealthConnectSync.createManageHealthConnectIntent(context)
                                    )
                                }
                            }
                            !uiState.healthConnectGranted -> {
                                runCatching {
                                    healthConnectPermissionLauncher.launch(
                                        setOf(AndroidHealthConnectSync.WRITE_HEART_RATE_PERMISSION)
                                    )
                                }.onFailure {
                                    runCatching {
                                        context.startActivity(
                                            AndroidHealthConnectSync.createManageHealthConnectIntent(context)
                                        )
                                    }
                                }
                            }
                            else -> {
                                isSyncBusy = true
                                scope.launch {
                                    try {
                                        controller.syncToHealthConnect()
                                    } finally {
                                        isSyncBusy = false
                                    }
                                }
                            }
                        }
                    }
                )
            }

            item(key = "hr_sessions_header", contentType = "section_header") {
                StudioSectionHeader(
                    title = "Recent Sessions",
                    trailing = "${uiState.sessions.size}",
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (uiState.sessions.isEmpty()) {
                item(key = "hr_sessions_empty", contentType = "empty_state") {
                    Card(
                        shape = CardCornerShape,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = studioCardBorder()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                                    val heartAccent = if (isDark) HeartRed else Color(0xFFC91D42)
                                    Icon(
                                        imageVector = Icons.Rounded.MonitorHeart,
                                        contentDescription = null,
                                        tint = heartAccent.copy(alpha = 0.85f),
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "No heart rate sessions recorded yet",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Place both AirPods Pro 3 in your ears and start a spot check or workout session.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(
                    items = uiState.sessions,
                    key = { session -> session.sessionId },
                    contentType = { "hr_session" }
                ) { session ->
                    HeartRateSessionCard(
                        session = session,
                        formatter = sessionFormatter,
                        zoneId = zoneId
                    )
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
private fun HeartRateStatusBanner(
    message: String?,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = !message.isNullOrBlank(),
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
                    text = message.orEmpty(),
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
private fun LiveHeartRateHeroCard(
    status: HeartRateStatus,
    currentBpm: Int?,
    sessionMinBpm: Int?,
    sessionAvgBpm: Int?,
    sessionMaxBpm: Int?,
    samples: List<HeartRateSampleRecord>,
    isAirPodsReady: Boolean,
    isMonitoring: Boolean,
    isBusy: Boolean,
    reducedMotion: Boolean,
    onToggleMonitoring: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val heartAccent = if (isDark) HeartRed else Color(0xFFC91D42)
    val readyGreen = if (isDark) ReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) WarningAmber else Color(0xFFB25E00)

    val (statusLabel, statusTint) = when (status) {
        HeartRateStatus.STREAMING -> "Live Optical HRM" to heartAccent
        HeartRateStatus.WAITING_FOR_SENSOR -> "Waiting for Sensor" to warningAmber
        HeartRateStatus.IDLE -> "Ready" to readyGreen
        HeartRateStatus.DISCONNECTED -> "AirPods Disconnected" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    val buttonEnabled = !isBusy && (isAirPodsReady || isMonitoring)
    val buttonInteraction = remember { MutableInteractionSource() }
    val isButtonPressed by buttonInteraction.collectIsPressedAsState()
    val buttonScaleState = animateFloatAsState(
        targetValue = if (isButtonPressed && buttonEnabled) 0.97f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
        },
        label = "hrHeroButtonScale"
    )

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
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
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

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                    )
                ) {
                    Text(
                        text = "1 Hz · Optical",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                PulsingHeartBadge(
                    status = status,
                    bpm = currentBpm,
                    heartColor = heartAccent,
                    reducedMotion = reducedMotion
                )

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = currentBpm?.toString() ?: "—",
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 56.sp,
                                lineHeight = 60.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum",
                                letterSpacing = (-0.03).em
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.alignByBaseline()
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text(
                            text = "BPM",
                            style = MaterialTheme.typography.titleMedium.copy(
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.06.em
                            ),
                            color = heartAccent,
                            modifier = Modifier.alignByBaseline()
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = when (status) {
                            HeartRateStatus.STREAMING -> "Reading from AirPods optical sensor"
                            HeartRateStatus.WAITING_FOR_SENSOR -> "Keep earbuds snug in ear to lock pulse"
                            HeartRateStatus.IDLE -> "Tap Start for spot check or workout tracking"
                            HeartRateStatus.DISCONNECTED -> "Connect AirPods Pro 3 to measure"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            HeartRateSparkline(
                samples = samples,
                lineColor = heartAccent,
                gridColor = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SessionMetricPill(
                    label = "Min",
                    value = sessionMinBpm?.toString() ?: "—",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                SessionMetricPill(
                    label = "Avg",
                    value = sessionAvgBpm?.toString() ?: "—",
                    accentColor = if (sessionAvgBpm != null) heartAccent else null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                SessionMetricPill(
                    label = "Max",
                    value = sessionMaxBpm?.toString() ?: "—",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onToggleMonitoring,
                enabled = buttonEnabled,
                interactionSource = buttonInteraction,
                shape = MaterialTheme.shapes.medium,
                colors = if (isMonitoring) {
                    ButtonDefaults.buttonColors(
                        containerColor = heartAccent,
                        contentColor = Color.White
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .graphicsLayer {
                        val s = buttonScaleState.value
                        scaleX = s
                        scaleY = s
                    }
            ) {
                Icon(
                    imageVector = if (isMonitoring) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isMonitoring) {
                        "Stop & Save Session"
                    } else {
                        "Start Spot Check / Workout"
                    },
                    style = MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@Composable
private fun PulsingHeartBadge(
    status: HeartRateStatus,
    bpm: Int?,
    heartColor: Color,
    reducedMotion: Boolean
) {
    val shouldAnimate = !reducedMotion &&
        (status == HeartRateStatus.STREAMING || status == HeartRateStatus.WAITING_FOR_SENSOR)

    val pulseScaleState: State<Float>? = if (shouldAnimate) {
        val halfBeatMs = if (status == HeartRateStatus.STREAMING && bpm != null) {
            (30_000f / bpm.coerceIn(30, 240)).roundToInt().coerceIn(200, 900)
        } else {
            700
        }
        val transition = rememberInfiniteTransition(label = "heart_pulse")
        transition.animateFloat(
            initialValue = 0.94f,
            targetValue = if (status == HeartRateStatus.STREAMING) 1.16f else 1.06f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = halfBeatMs, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "heart_scale"
        )
    } else {
        null
    }

    val isStreaming = status == HeartRateStatus.STREAMING
    val glowAlphaBase = when {
        isStreaming -> 0.42f
        status == HeartRateStatus.WAITING_FOR_SENSOR -> 0.28f
        else -> 0.20f
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(76.dp)
            .drawWithCache {
                val maxRadius = size.minDimension * 0.5f
                if (size.width <= 0f || size.height <= 0f || maxRadius <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }
                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                val ambientGlowBrush = Brush.radialGradient(
                    colors = listOf(
                        heartColor.copy(alpha = glowAlphaBase),
                        heartColor.copy(alpha = glowAlphaBase * 0.35f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxRadius
                )
                onDrawBehind {
                    val pulseNormalized = ((pulseScaleState?.value ?: 1f) - 0.94f) / 0.22f
                    val haloRadius = maxRadius * (0.86f + 0.14f * pulseNormalized.coerceIn(0f, 1f))
                    drawCircle(
                        brush = ambientGlowBrush,
                        radius = haloRadius,
                        center = center
                    )
                }
            }
    ) {
        Surface(
            shape = CircleShape,
            color = heartColor.copy(alpha = 0.15f),
            border = BorderStroke(1.dp, heartColor.copy(alpha = 0.35f)),
            modifier = Modifier.size(58.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = "Heart Rate",
                    tint = heartColor,
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            val scale = pulseScaleState?.value ?: 1.0f
                            scaleX = scale
                            scaleY = scale
                        }
                )
            }
        }
    }
}

@Composable
private fun HeartRateSparkline(
    samples: List<HeartRateSampleRecord>,
    lineColor: Color,
    gridColor: Color,
    modifier: Modifier = Modifier
) {
    val linePath = remember { Path() }
    val fillPath = remember { Path() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        ),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 14.dp)
                .drawWithCache {
                    linePath.rewind()
                    fillPath.rewind()

                    val width = size.width
                    val height = size.height
                    if (width <= 0f || height <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val count = samples.size

                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            lineColor.copy(alpha = 0.36f),
                            lineColor.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = height
                    )
                    val glowStroke = Stroke(
                        width = 7.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                    val strokeStyle = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )

                    var lastPoint = Offset.Zero
                    var hasPoints = false

                    if (count > 0 && width > 0f && height > 0f) {
                        var minVal = Int.MAX_VALUE
                        var maxVal = Int.MIN_VALUE
                        for (i in 0 until count) {
                            val v = samples[i].bpm
                            if (v < minVal) minVal = v
                            if (v > maxVal) maxVal = v
                        }
                        val paddedMin = (minVal - 6).coerceAtLeast(30)
                        val paddedMax = (maxVal + 6).coerceAtMost(240)
                        val span = (paddedMax - paddedMin).coerceAtLeast(12).toFloat()

                        if (count == 1) {
                            val y = height * 0.5f
                            linePath.moveTo(0f, y)
                            linePath.lineTo(width, y)
                            lastPoint = Offset(width * 0.5f, y)
                            hasPoints = true
                        } else {
                            val stepX = width / (count - 1).toFloat()
                            var prevX = 0f
                            var prevY = 0f
                            for (i in 0 until count) {
                                val x = i * stepX
                                val norm = ((samples[i].bpm - paddedMin).toFloat() / span).coerceIn(0f, 1f)
                                val y = height - (norm * height)
                                if (i == 0) {
                                    linePath.moveTo(x, y)
                                    fillPath.moveTo(x, height)
                                    fillPath.lineTo(x, y)
                                } else {
                                    val midX = (prevX + x) * 0.5f
                                    linePath.cubicTo(midX, prevY, midX, y, x, y)
                                    fillPath.cubicTo(midX, prevY, midX, y, x, y)
                                }
                                prevX = x
                                prevY = y
                            }
                            fillPath.lineTo(prevX, height)
                            fillPath.close()
                            lastPoint = Offset(prevX, prevY)
                            hasPoints = true
                        }
                    }

                    val dotHaloRadius = 11.dp.toPx()
                    val dotHaloBrush = if (hasPoints) {
                        Brush.radialGradient(
                            colors = listOf(
                                lineColor.copy(alpha = 0.50f),
                                lineColor.copy(alpha = 0.14f),
                                Color.Transparent
                            ),
                            center = lastPoint,
                            radius = dotHaloRadius
                        )
                    } else {
                        null
                    }

                    onDrawBehind {
                        val midY = size.height * 0.5f
                        drawLine(
                            color = gridColor.copy(alpha = 0.55f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )

                        if (hasPoints) {
                            if (count > 1) {
                                drawPath(path = fillPath, brush = fillBrush)
                            }
                            drawPath(
                                path = linePath,
                                color = lineColor.copy(alpha = 0.22f),
                                style = glowStroke
                            )
                            drawPath(path = linePath, color = lineColor, style = strokeStyle)
                            if (dotHaloBrush != null) {
                                drawCircle(
                                    brush = dotHaloBrush,
                                    radius = dotHaloRadius,
                                    center = lastPoint
                                )
                            }
                            drawCircle(
                                color = lineColor,
                                radius = 4.dp.toPx(),
                                center = lastPoint
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = 0.90f),
                                radius = 1.75.dp.toPx(),
                                center = lastPoint
                            )
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            if (samples.isEmpty()) {
                Text(
                    text = "Live pulse waveform appears when samples arrive",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SessionMetricPill(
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
                .padding(horizontal = 10.dp, vertical = 10.dp),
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
                text = if (value == "—") "—" else "$value bpm",
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum"
                ),
                color = accentColor ?: MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun HealthConnectCard(
    available: Boolean,
    granted: Boolean,
    unsyncedCount: Int,
    isBusy: Boolean,
    onGrantOrSync: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val readyGreen = if (isDark) ReadyGreen else Color(0xFF157A34)
    val warningAmber = if (isDark) WarningAmber else Color(0xFFB25E00)
    val pendingAccent = if (isDark) MaterialTheme.colorScheme.primary else Color(0xFF006788)

    val (statusIcon, statusTint, statusText) = when {
        !available -> Triple(
            Icons.Rounded.WarningAmber,
            warningAmber,
            "Health Connect unavailable or update needed"
        )
        !granted -> Triple(
            Icons.Rounded.WarningAmber,
            warningAmber,
            "Write permission needed to sync BPM sessions"
        )
        else -> Triple(
            Icons.Rounded.CheckCircle,
            readyGreen,
            "Connected · Ready to sync heart rate data"
        )
    }

    val badgeTint = when {
        !available || !granted -> warningAmber
        unsyncedCount == 0 -> readyGreen
        else -> pendingAccent
    }

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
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
                        color = statusTint.copy(alpha = 0.14f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = statusIcon,
                                contentDescription = null,
                                tint = statusTint,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Health Connect Sync",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = badgeTint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, badgeTint.copy(alpha = 0.28f))
                ) {
                    Text(
                        text = if (unsyncedCount == 0) "Synced" else "$unsyncedCount pending",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = badgeTint,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(14.dp))

            val buttonLabel = when {
                !available -> "Open Health Connect"
                !granted -> if (unsyncedCount > 0) "Grant & Sync ($unsyncedCount)" else "Grant Permission"
                unsyncedCount > 0 -> "Sync $unsyncedCount Reading${if (unsyncedCount == 1) "" else "s"}"
                else -> "All Readings Synced"
            }

            FilledTonalButton(
                onClick = onGrantOrSync,
                enabled = !isBusy && (!available || !granted || unsyncedCount > 0),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Sync,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(buttonLabel)
            }
        }
    }
}

@Composable
private fun HeartRateSessionCard(
    session: HeartRateSessionSummary,
    formatter: DateTimeFormatter,
    zoneId: ZoneId
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val heartAccent = if (isDark) HeartRed else Color(0xFFC91D42)
    val startedLabel = remember(session.startedAtEpochMs, formatter, zoneId) {
        formatter.format(Instant.ofEpochMilli(session.startedAtEpochMs).atZone(zoneId))
    }
    val isActiveSession = session.endedAtEpochMs == null
    val durationLabel = remember(session.startedAtEpochMs, session.endedAtEpochMs) {
        val end = session.endedAtEpochMs
        if (end == null) {
            "Active"
        } else {
            val seconds = ((end - session.startedAtEpochMs).coerceAtLeast(0L) / 1_000L)
            if (seconds < 60L) {
                "${seconds}s"
            } else {
                val mins = seconds / 60L
                val rem = seconds % 60L
                "${mins}m ${rem}s"
            }
        }
    }

    Card(
        shape = CardCornerShape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = studioCardBorder()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = startedLabel,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Surface(
                    shape = CircleShape,
                    color = if (isActiveSession) {
                        heartAccent.copy(alpha = 0.14f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = BorderStroke(
                        1.dp,
                        if (isActiveSession) {
                            heartAccent.copy(alpha = 0.30f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        }
                    )
                ) {
                    Text(
                        text = "$durationLabel · ${session.sampleCount} samples",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (isActiveSession) heartAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SessionMetricPill(
                    label = "Min",
                    value = if (session.sampleCount > 0) session.minBpm.toString() else "—",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                SessionMetricPill(
                    label = "Avg",
                    value = if (session.sampleCount > 0) session.avgBpm.toString() else "—",
                    accentColor = if (session.sampleCount > 0) heartAccent else null,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                SessionMetricPill(
                    label = "Max",
                    value = if (session.sampleCount > 0) session.maxBpm.toString() else "—",
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }
        }
    }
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
