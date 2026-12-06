package com.fenix.apods.extras.audiopro

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

private val RecorderActiveRed = Color(0xFFFF453A)
private val RecorderCyanGlow = Color(0xFF5AC8FA)
private val RecorderReadyGreen = Color(0xFF30D158)

private const val WAVEFORM_SLOT_COUNT = 32

/**
 * Inline 64 kHz Studio Mic Recorder card embedded on `AudioScreen`.
 */
@Composable
fun HiResRecorderCard(
    recorder: WavRecorder,
    modifier: Modifier = Modifier
) {
    val uiState by recorder.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val reducedMotion = remember(context) { isRecorderReducedMotionEnabled(context) }
    val scope = rememberCoroutineScope()
    var isActionBusy by remember { mutableStateOf(false) }

    val topEdgeColor = if (uiState.isRecording) {
        RecorderActiveRed.copy(alpha = 0.44f)
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    }
    val bottomEdgeColor = if (uiState.isRecording) {
        RecorderCyanGlow.copy(alpha = 0.28f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    }
    val borderBrush = remember(topEdgeColor, bottomEdgeColor) {
        Brush.verticalGradient(listOf(topEdgeColor, bottomEdgeColor))
    }

    val ambientAlphaState = animateFloatAsState(
        targetValue = when {
            uiState.isRecording -> 1f
            uiState.isAirPodsReady -> 0.4f
            else -> 0f
        },
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = 360),
        label = "recorderAmbientGlow"
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderBrush),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .recorderAmbientGlow(
                    isRecording = uiState.isRecording,
                    alphaState = ambientAlphaState
                )
        ) {
            HiResRecorderContent(
                uiState = uiState,
                isActionBusy = isActionBusy,
                reducedMotion = reducedMotion,
                onToggleRecord = {
                    if (isActionBusy) return@HiResRecorderContent
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    isActionBusy = true
                    scope.launch {
                        try {
                            if (uiState.isRecording) {
                                recorder.stopRecording()
                            } else {
                                recorder.startRecording()
                            }
                        } finally {
                            isActionBusy = false
                        }
                    }
                },
                onTogglePlayback = { rec ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    recorder.togglePlayback(rec)
                },
                onShare = { rec ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    runCatching {
                        context.startActivity(WavRecorder.createShareIntent(context, rec))
                    }
                },
                onDelete = { rec ->
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    recorder.deleteRecording(rec)
                },
                onDismissStatus = recorder::clearStatusMessage,
                modifier = Modifier.padding(18.dp)
            )
        }
    }
}

/** Standalone screen variant wrapping [HiResRecorderCard] when opened directly. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HiResRecorderScreen(
    recorder: WavRecorder,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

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
                        text = "64 kHz Studio Recorder",
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                            ),
                            modifier = Modifier.size(36.dp)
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
            )
        ) {
            item(key = "hi_res_recorder_card", contentType = "recorder_card") {
                HiResRecorderCard(recorder = recorder)
            }
        }
    }
}

@Composable
private fun HiResRecorderContent(
    uiState: WavRecorderUiState,
    isActionBusy: Boolean,
    reducedMotion: Boolean,
    onToggleRecord: () -> Unit,
    onTogglePlayback: (SavedRecording) -> Unit,
    onShare: (SavedRecording) -> Unit,
    onDelete: (SavedRecording) -> Unit,
    onDismissStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val studioCyan = if (isDark) RecorderCyanGlow else MaterialTheme.colorScheme.secondary
    val readyGreen = if (isDark) RecorderReadyGreen else Color(0xFF1B8A3A)
    val activeRedText = if (isDark) RecorderActiveRed else Color(0xFFD70015)

    val (statusLabel, statusTint) = when {
        uiState.isRecording -> "Live · 64 kHz" to activeRedText
        uiState.isAirPodsReady -> "A2DP Intact" to readyGreen
        else -> "Standby" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "STUDIO CAPTURE",
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.10.em
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (uiState.isRecording) {
                        RecorderActiveRed.copy(alpha = 0.18f)
                    } else {
                        studioCyan.copy(alpha = 0.14f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (uiState.isRecording) {
                            RecorderActiveRed.copy(alpha = 0.42f)
                        } else {
                            studioCyan.copy(alpha = 0.32f)
                        }
                    ),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = if (uiState.isRecording) RecorderActiveRed else studioCyan,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "64 kHz Studio Mic Recorder",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Lossless mono PCM · Full stereo A2DP",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Surface(
                shape = CircleShape,
                color = statusTint.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, statusTint.copy(alpha = 0.30f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = statusTint,
                        modifier = Modifier.size(6.dp)
                    ) {}
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = statusTint
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = !uiState.statusMessage.isNullOrBlank(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = uiState.statusMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissStatus) {
                        Text("Dismiss")
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Studio telemetry & glowing live waveform deck
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
            border = BorderStroke(
                1.dp,
                if (uiState.isRecording) {
                    RecorderActiveRed.copy(alpha = 0.32f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                }
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (uiState.isRecording) {
                            RecorderActiveRed.copy(alpha = 0.16f)
                        } else {
                            studioCyan.copy(alpha = 0.12f)
                        }
                    ) {
                        Text(
                            text = "64 kHz · 16-bit WAV",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = if (uiState.isRecording) {
                                activeRedText
                            } else {
                                studioCyan
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }

                    Text(
                        text = "1,024 kbps · Mono",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    WaveformMeter(
                        bars = uiState.waveformBars,
                        currentLevel = uiState.currentLevel,
                        isRecording = uiState.isRecording,
                        reducedMotion = reducedMotion,
                        topColor = if (uiState.isRecording) RecorderCyanGlow else MaterialTheme.colorScheme.primary,
                        bottomColor = if (uiState.isRecording) RecorderActiveRed else RecorderCyanGlow,
                        glowColor = if (uiState.isRecording) RecorderActiveRed else RecorderCyanGlow,
                        idleColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp)
                    )

                    Text(
                        text = formatRecorderTimer(uiState.elapsedMs),
                        style = MaterialTheme.typography.headlineSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (uiState.isRecording) {
                            activeRedText
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = onToggleRecord,
            enabled = !isActionBusy && (uiState.isAirPodsReady || uiState.isRecording),
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            colors = if (uiState.isRecording) {
                ButtonDefaults.buttonColors(
                    containerColor = RecorderActiveRed,
                    contentColor = Color.White
                )
            } else {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
        ) {
            Icon(
                imageVector = if (uiState.isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (uiState.isRecording) "Stop & Save 64 kHz WAV" else "Record 64 kHz WAV",
                style = MaterialTheme.typography.labelLarge
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "SAVED RECORDINGS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Text(
                    text = "${uiState.recordings.size}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        if (uiState.recordings.isEmpty()) {
            Text(
                text = "No studio clips yet. Connect AirPods Pro 3 and tap Record to capture lossless 64 kHz WAV.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                uiState.recordings.forEach { rec ->
                    key(rec.id) {
                        SavedRecordingRow(
                            recording = rec,
                            isPlaying = uiState.playingFileId == rec.id,
                            onTogglePlay = { onTogglePlayback(rec) },
                            onShare = { onShare(rec) },
                            onDelete = { onDelete(rec) }
                        )
                    }
                }
            }
        }
    }
}

private fun Modifier.recorderAmbientGlow(
    isRecording: Boolean,
    alphaState: State<Float>
): Modifier = drawWithCache {
    val crimsonBrush = Brush.radialGradient(
        colors = listOf(RecorderActiveRed.copy(alpha = 0.16f), Color.Transparent),
        center = Offset(size.width * 0.86f, size.height * 0.08f),
        radius = (size.maxDimension * 0.72f).coerceAtLeast(1f)
    )
    val cyanBrush = Brush.radialGradient(
        colors = listOf(RecorderCyanGlow.copy(alpha = 0.11f), Color.Transparent),
        center = Offset(size.width * 0.14f, size.height * 0.18f),
        radius = (size.maxDimension * 0.65f).coerceAtLeast(1f)
    )
    onDrawBehind {
        val alpha = alphaState.value
        if (alpha > 0.005f) {
            drawRect(brush = cyanBrush, alpha = alpha)
            if (isRecording) {
                drawRect(brush = crimsonBrush, alpha = alpha)
            }
        }
    }
}

@Composable
private fun WaveformMeter(
    bars: List<Float>,
    currentLevel: Float,
    isRecording: Boolean,
    reducedMotion: Boolean,
    topColor: Color,
    bottomColor: Color,
    glowColor: Color,
    idleColor: Color,
    modifier: Modifier = Modifier
) {
    val targetBars = remember { FloatArray(WAVEFORM_SLOT_COUNT) }
    val smoothedBars = remember { FloatArray(WAVEFORM_SLOT_COUNT) }
    val frameTick = remember { mutableLongStateOf(0L) }

    SideEffect {
        var changed = false
        for (i in 0 until WAVEFORM_SLOT_COUNT) {
            val sampleIdx = i - (WAVEFORM_SLOT_COUNT - bars.size)
            val raw = when {
                !isRecording -> 0f
                sampleIdx in bars.indices -> bars[sampleIdx]
                i == WAVEFORM_SLOT_COUNT - 1 -> currentLevel
                else -> 0f
            }
            targetBars[i] = raw.coerceIn(0f, 1f)
            if (reducedMotion && smoothedBars[i] != targetBars[i]) {
                smoothedBars[i] = targetBars[i]
                changed = true
            }
        }
        if (reducedMotion && changed) {
            frameTick.longValue = frameTick.longValue + 1L
        }
    }

    LaunchedEffect(isRecording, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        while (isActive) {
            var anyMoving = false
            withFrameNanos {
                for (i in 0 until WAVEFORM_SLOT_COUNT) {
                    val diff = targetBars[i] - smoothedBars[i]
                    if (abs(diff) > 0.002f) {
                        smoothedBars[i] = smoothedBars[i] + diff * 0.28f
                        anyMoving = true
                    } else if (smoothedBars[i] != targetBars[i]) {
                        smoothedBars[i] = targetBars[i]
                        anyMoving = true
                    }
                }
                if (anyMoving) {
                    frameTick.longValue = frameTick.longValue + 1L
                }
            }
            if (!isRecording && !anyMoving) {
                break
            }
        }
    }

    Box(
        modifier = modifier.drawWithCache {
            if (size.width <= 0f || size.height <= 0f) {
                return@drawWithCache onDrawBehind {}
            }
            val slotWidth = size.width / WAVEFORM_SLOT_COUNT.toFloat()
            val barWidth = (slotWidth * 0.56f).coerceAtLeast(2.dp.toPx())
            val glowWidth = barWidth * 1.55f
            val corner = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)
            val glowCorner = CornerRadius(glowWidth * 0.5f, glowWidth * 0.5f)
            val maxHeight = size.height
            val minHeight = 4.dp.toPx().coerceAtMost(maxHeight)
            val activeBrush = Brush.verticalGradient(listOf(topColor, bottomColor))
            val haloColor = glowColor.copy(alpha = 0.24f)
            val glowVerticalPad = 3.dp.toPx()

            onDrawBehind {
                // Subscribe draw phase to smoothed frame updates without recomposing.
                if (frameTick.longValue < 0L) return@onDrawBehind

                for (i in 0 until WAVEFORM_SLOT_COUNT) {
                    val level = smoothedBars[i].coerceIn(0f, 1f)
                    val barHeight = (minHeight + (maxHeight - minHeight) * level)
                        .coerceIn(minHeight, maxHeight)
                    val x = i * slotWidth + (slotWidth - barWidth) * 0.5f
                    val y = (maxHeight - barHeight) * 0.5f
                    if (level > 0.03f) {
                        val glowHeight = (barHeight + glowVerticalPad).coerceAtMost(maxHeight)
                        val glowX = x - (glowWidth - barWidth) * 0.5f
                        val glowY = (maxHeight - glowHeight) * 0.5f
                        drawRoundRect(
                            color = haloColor,
                            topLeft = Offset(glowX, glowY),
                            size = Size(glowWidth, glowHeight),
                            cornerRadius = glowCorner
                        )
                        drawRoundRect(
                            brush = activeBrush,
                            topLeft = Offset(x, y),
                            size = Size(barWidth, barHeight),
                            cornerRadius = corner
                        )
                    } else {
                        drawRoundRect(
                            color = idleColor,
                            topLeft = Offset(x, y),
                            size = Size(barWidth, barHeight),
                            cornerRadius = corner
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun SavedRecordingRow(
    recording: SavedRecording,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val playingAccent = if (isDark) RecorderCyanGlow else MaterialTheme.colorScheme.primary

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (isPlaying) {
                playingAccent.copy(alpha = 0.42f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.32f)
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onTogglePlay) {
                Surface(
                    shape = CircleShape,
                    color = if (isPlaying) {
                        playingAccent.copy(alpha = 0.20f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = if (isPlaying) "Stop playback" else "Play recording",
                            tint = if (isPlaying) playingAccent else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 4.dp)
            ) {
                Text(
                    text = recording.fileName,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${formatShortDuration(recording.durationMs)} · ${formatByteSize(recording.sizeBytes)} · 64 kHz WAV",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            RowIconPill(
                icon = Icons.Rounded.Share,
                contentDescription = "Share ${recording.fileName}",
                onClick = onShare
            )
            RowIconPill(
                icon = Icons.Rounded.DeleteOutline,
                contentDescription = "Delete ${recording.fileName}",
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun RowIconPill(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(34.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun formatRecorderTimer(elapsedMs: Long): String {
    val safeMs = elapsedMs.coerceAtLeast(0L)
    val totalSeconds = safeMs / 1_000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    val tenths = (safeMs % 1_000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}

private fun formatShortDuration(elapsedMs: Long): String {
    val totalSeconds = (elapsedMs / 1_000L).coerceAtLeast(0L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}

private fun formatByteSize(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
    bytes >= 1_024L -> String.format(Locale.US, "%d KB", bytes / 1_024L)
    else -> "$bytes B"
}

private fun isRecorderReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    ) <= 0f
} catch (_: Throwable) {
    false
}
