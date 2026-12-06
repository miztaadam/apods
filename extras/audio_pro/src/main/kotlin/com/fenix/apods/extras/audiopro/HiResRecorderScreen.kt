package com.fenix.apods.extras.audiopro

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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import java.util.Locale

private val RecorderActiveRed = Color(0xFFFF453A)
private val RecorderReadyGreen = Color(0xFF30D158)

/**
 * Inline 64 kHz AAC-ELD Hi-Res Mic Recorder card embedded on `AudioScreen`.
 */
@Composable
fun HiResRecorderCard(
    recorder: WavRecorder,
    modifier: Modifier = Modifier
) {
    val uiState by recorder.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isActionBusy by remember { mutableStateOf(false) }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        HiResRecorderContent(
            uiState = uiState,
            isActionBusy = isActionBusy,
            onToggleRecord = {
                if (isActionBusy) return@HiResRecorderContent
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
            onTogglePlayback = recorder::togglePlayback,
            onShare = { rec ->
                runCatching {
                    context.startActivity(WavRecorder.createShareIntent(context, rec))
                }
            },
            onDelete = recorder::deleteRecording,
            onDismissStatus = recorder::clearStatusMessage,
            modifier = Modifier.padding(16.dp)
        )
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
    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("64 kHz Hi-Res Recorder") },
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
            )
        ) {
            item(key = "hi_res_recorder_card") {
                HiResRecorderCard(recorder = recorder)
            }
        }
    }
}

@Composable
private fun HiResRecorderContent(
    uiState: WavRecorderUiState,
    isActionBusy: Boolean,
    onToggleRecord: () -> Unit,
    onTogglePlayback: (SavedRecording) -> Unit,
    onShare: (SavedRecording) -> Unit,
    onDelete: (SavedRecording) -> Unit,
    onDismissStatus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val (statusLabel, statusTint) = when {
        uiState.isRecording -> "Recording 64 kHz" to RecorderActiveRed
        uiState.isAirPodsReady -> "A2DP Intact" to RecorderReadyGreen
        else -> "Standby" to MaterialTheme.colorScheme.onSurfaceVariant
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text("64 kHz Hi-Res Mic Recorder", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "AAC-ELD (0x58) · No 16 kHz HFP fallback",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = statusTint.copy(alpha = 0.14f)
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusTint,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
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
                    .padding(top = 10.dp),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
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

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                WaveformMeter(
                    bars = uiState.waveformBars,
                    activeColor = if (uiState.isRecording) RecorderActiveRed else MaterialTheme.colorScheme.primary,
                    idleColor = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                )
                Text(
                    text = formatElapsedTimer(uiState.elapsedMs),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum"
                    ),
                    color = if (uiState.isRecording) RecorderActiveRed else MaterialTheme.colorScheme.onSurface
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onToggleRecord,
            enabled = !isActionBusy && (uiState.isAirPodsReady || uiState.isRecording),
            colors = if (uiState.isRecording) {
                ButtonDefaults.buttonColors(
                    containerColor = RecorderActiveRed,
                    contentColor = Color.White
                )
            } else {
                ButtonDefaults.buttonColors()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = if (uiState.isRecording) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (uiState.isRecording) "Stop & Save 64 kHz WAV" else "Record 64 kHz WAV"
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Saved Recordings",
                style = MaterialTheme.typography.labelLarge
            )
            Text(
                text = "${uiState.recordings.size}",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (uiState.recordings.isEmpty()) {
            Text(
                text = "No WAV clips yet. Connect AirPods Pro 3 and tap Record to capture 64 kHz mono PCM.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                uiState.recordings.forEach { rec ->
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

@Composable
private fun WaveformMeter(
    bars: List<Float>,
    activeColor: Color,
    idleColor: Color,
    modifier: Modifier = Modifier
) {
    val slotCount = 32
    Box(
        modifier = modifier.drawWithCache {
            val slotWidth = size.width / slotCount.toFloat()
            val barWidth = (slotWidth * 0.56f).coerceAtLeast(2.dp.toPx())
            val corner = CornerRadius(barWidth * 0.5f, barWidth * 0.5f)
            val maxHeight = size.height
            val minHeight = 4.dp.toPx().coerceAtMost(maxHeight)

            onDrawBehind {
                for (i in 0 until slotCount) {
                    val sampleIdx = i - (slotCount - bars.size)
                    val level = if (sampleIdx in bars.indices) bars[sampleIdx].coerceIn(0f, 1f) else 0f
                    val barHeight = (minHeight + (maxHeight - minHeight) * level).coerceIn(minHeight, maxHeight)
                    val x = i * slotWidth + (slotWidth - barWidth) * 0.5f
                    val y = (maxHeight - barHeight) * 0.5f
                    drawRoundRect(
                        color = if (level > 0.01f) activeColor else idleColor,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barHeight),
                        cornerRadius = corner
                    )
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
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onTogglePlay) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                    contentDescription = if (isPlaying) "Stop playback" else "Play recording",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = recording.fileName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatElapsedTimer(recording.durationMs)} · ${formatByteSize(recording.sizeBytes)} · 64 kHz WAV",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onShare) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "Share ${recording.fileName}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete ${recording.fileName}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun formatElapsedTimer(elapsedMs: Long): String {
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
