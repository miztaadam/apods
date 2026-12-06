package com.fenix.apods.extras.heartrate

import android.content.Context
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeartRateScreen(
    controller: HeartRateController,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by controller.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val zoneId = remember { ZoneId.systemDefault() }
    val sessionFormatter = remember {
        DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.getDefault())
    }

    var isActionBusy by remember { mutableStateOf(false) }
    var isSyncBusy by remember { mutableStateOf(false) }

    val healthConnectPermissionLauncher = rememberLauncherForActivityResult(
        contract = AndroidHealthConnectSync.createPermissionContract()
    ) { granted ->
        scope.launch {
            controller.refreshHealthConnectStatus()
            if (AndroidHealthConnectSync.WRITE_HEART_RATE_PERMISSION in granted) {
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
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Heart Rate") },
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

            item(key = "hr_health_connect", contentType = "health_connect") {
                HealthConnectCard(
                    available = uiState.healthConnectAvailable,
                    granted = uiState.healthConnectGranted,
                    unsyncedCount = uiState.unsyncedCount,
                    isBusy = isSyncBusy,
                    onGrantOrSync = {
                        if (isSyncBusy) return@HealthConnectCard
                        when {
                            !uiState.healthConnectAvailable -> {
                                runCatching {
                                    context.startActivity(
                                        AndroidHealthConnectSync.createManageHealthConnectIntent(context)
                                    )
                                }
                            }
                            !uiState.healthConnectGranted -> {
                                healthConnectPermissionLauncher.launch(
                                    setOf(AndroidHealthConnectSync.WRITE_HEART_RATE_PERMISSION)
                                )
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, start = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recent Sessions",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "${uiState.sessions.size}",
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (uiState.sessions.isEmpty()) {
                item(key = "hr_sessions_empty", contentType = "empty_state") {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MonitorHeart,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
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
    val (statusLabel, statusTint) = when (status) {
        HeartRateStatus.STREAMING -> "Live Optical HRM" to HeartRed
        HeartRateStatus.WAITING_FOR_SENSOR -> "Waiting for Sensor" to WarningAmber
        HeartRateStatus.IDLE -> "Ready" to ReadyGreen
        HeartRateStatus.DISCONNECTED -> "AirPods Disconnected" to MaterialTheme.colorScheme.onSurfaceVariant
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
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(statusTint, CircleShape)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = statusTint
                        )
                    }
                }

                Text(
                    text = "1 Hz · RTBuddy",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                PulsingHeartBadge(
                    status = status,
                    bpm = currentBpm,
                    reducedMotion = reducedMotion
                )

                Column {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = currentBpm?.toString() ?: "—",
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontSize = 52.sp,
                                lineHeight = 56.sp,
                                fontWeight = FontWeight.Bold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "BPM",
                            style = MaterialTheme.typography.titleMedium,
                            color = HeartRed,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                    }
                    Text(
                        text = when (status) {
                            HeartRateStatus.STREAMING -> "Reading from AirPods optical sensor"
                            HeartRateStatus.WAITING_FOR_SENSOR -> "Keep earbuds snug in ear to lock pulse"
                            HeartRateStatus.IDLE -> "Tap Start for spot check or workout tracking"
                            HeartRateStatus.DISCONNECTED -> "Connect AirPods Pro 3 over AACP to measure"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            HeartRateSparkline(
                samples = samples,
                lineColor = HeartRed,
                gridColor = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(120.dp)
            )

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SessionMetricPill(
                    label = "Min",
                    value = sessionMinBpm?.toString() ?: "—",
                    modifier = Modifier.weight(1f)
                )
                SessionMetricPill(
                    label = "Avg",
                    value = sessionAvgBpm?.toString() ?: "—",
                    modifier = Modifier.weight(1f)
                )
                SessionMetricPill(
                    label = "Max",
                    value = sessionMaxBpm?.toString() ?: "—",
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = onToggleMonitoring,
                enabled = !isBusy && (isAirPodsReady || isMonitoring),
                colors = if (isMonitoring) {
                    ButtonDefaults.buttonColors(
                        containerColor = HeartRed,
                        contentColor = Color.White
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.fillMaxWidth()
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
                    }
                )
            }
        }
    }
}

@Composable
private fun PulsingHeartBadge(
    status: HeartRateStatus,
    bpm: Int?,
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

    Surface(
        shape = CircleShape,
        color = HeartRed.copy(alpha = 0.14f),
        modifier = Modifier.size(60.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.Favorite,
                contentDescription = "Heart Rate",
                tint = HeartRed,
                modifier = Modifier
                    .size(30.dp)
                    .graphicsLayer {
                        val scale = pulseScaleState?.value ?: 1.0f
                        scaleX = scale
                        scaleY = scale
                    }
            )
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
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 12.dp)
                .drawWithCache {
                    linePath.rewind()
                    fillPath.rewind()

                    val width = size.width
                    val height = size.height
                    val count = samples.size

                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            lineColor.copy(alpha = 0.30f),
                            lineColor.copy(alpha = 0.02f)
                        ),
                        startY = 0f,
                        endY = height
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
                                val norm = (samples[i].bpm - paddedMin).toFloat() / span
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

                    onDrawBehind {
                        val midY = size.height * 0.5f
                        drawLine(
                            color = gridColor,
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect
                        )

                        if (hasPoints) {
                            if (count > 1) {
                                drawPath(path = fillPath, brush = fillBrush)
                            }
                            drawPath(path = linePath, color = lineColor, style = strokeStyle)
                            drawCircle(
                                color = lineColor.copy(alpha = 0.28f),
                                radius = 7.dp.toPx(),
                                center = lastPoint
                            )
                            drawCircle(
                                color = lineColor,
                                radius = 3.5.dp.toPx(),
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
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = if (value == "—") "—" else "$value bpm",
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface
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
    val (statusIcon, statusTint, statusText) = when {
        !available -> Triple(
            Icons.Rounded.WarningAmber,
            WarningAmber,
            "Health Connect unavailable or update needed"
        )
        !granted -> Triple(
            Icons.Rounded.WarningAmber,
            WarningAmber,
            "Write permission needed to sync BPM sessions"
        )
        else -> Triple(
            Icons.Rounded.CheckCircle,
            ReadyGreen,
            "Connected · Ready to sync HeartRateRecord"
        )
    }

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = statusIcon,
                        contentDescription = null,
                        tint = statusTint,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Health Connect Sync",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Text(
                        text = if (unsyncedCount == 0) "Synced" else "$unsyncedCount pending",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(12.dp))

            val buttonLabel = when {
                !available -> "Open Health Connect"
                !granted -> if (unsyncedCount > 0) "Grant & Sync ($unsyncedCount)" else "Grant Permission"
                unsyncedCount > 0 -> "Sync $unsyncedCount Reading${if (unsyncedCount == 1) "" else "s"}"
                else -> "All Readings Synced"
            }

            FilledTonalButton(
                onClick = onGrantOrSync,
                enabled = !isBusy && (!available || !granted || unsyncedCount > 0),
                modifier = Modifier.fillMaxWidth()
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
    val startedLabel = remember(session.startedAtEpochMs, formatter, zoneId) {
        formatter.format(Instant.ofEpochMilli(session.startedAtEpochMs).atZone(zoneId))
    }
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
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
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
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "$durationLabel · ${session.sampleCount} samples",
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SessionMetricPill(
                    label = "Min",
                    value = if (session.sampleCount > 0) session.minBpm.toString() else "—",
                    modifier = Modifier.weight(1f)
                )
                SessionMetricPill(
                    label = "Avg",
                    value = if (session.sampleCount > 0) session.avgBpm.toString() else "—",
                    modifier = Modifier.weight(1f)
                )
                SessionMetricPill(
                    label = "Max",
                    value = if (session.sampleCount > 0) session.maxBpm.toString() else "—",
                    modifier = Modifier.weight(1f)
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
