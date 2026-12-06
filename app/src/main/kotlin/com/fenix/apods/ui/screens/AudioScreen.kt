package com.fenix.apods.ui.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.Spatializer
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.components.ApodsScreenHeader
import com.fenix.apods.ui.components.ApodsSectionLabel
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.components.apodsStudioSliderColors
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.apodsSemanticCyan
import com.fenix.apods.ui.theme.apodsSemanticGreen
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.CustomEqPreset
import kotlin.math.roundToInt

private val ACCOMMODATION_BAND_LABELS = listOf(
    "250 Hz", "500 Hz", "1 kHz", "2 kHz", "3 kHz", "4 kHz", "6 kHz", "8 kHz"
)

private val ACCOMMODATION_AXIS_LABELS = listOf(
    "250", "500", "1k", "2k", "3k", "4k", "6k", "8k"
)

private val EqGridFractions = floatArrayOf(0.25f, 0.50f, 0.75f)

private data class SpatializerStatus(
    val isAvailable: Boolean = false,
    val isEnabled: Boolean = false,
    val isHeadTrackerAvailable: Boolean = false
)

@Composable
fun AudioScreen(
    uiState: ApodsUiState,
    inlineSlots: Map<ExtraSlotId, ExtraInlineSlot>,
    contentPadding: PaddingValues,
    onCustomEqEnabledChanged: (Boolean) -> Unit,
    onApplyCustomEqPreset: (CustomEqPreset) -> Unit,
    onCustomEqBandsChanged: (low: Int, mid: Int, high: Int) -> Unit,
    onAccommodationTogglesChanged: (mediaEnabled: Boolean, phoneEnabled: Boolean) -> Unit,
    onAccommodationBandChanged: (index: Int, value: Float) -> Unit,
    onResetAccommodationFlat: () -> Unit,
    onApplyAccommodation: () -> Unit,
    onDismissError: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isReady = uiState.snapshot.connectionPhase == ConnectionPhase.READY
    val eq = uiState.customEqDraft
    val acc = uiState.accommodationDraft
    val context = LocalContext.current
    val spatializerStatus = rememberSpatializerStatus(context)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "audio_header", contentType = "screen_header") {
            ApodsScreenHeader(
                title = "Audio",
                subtitle = if (isReady) "Hardware DSP connected" else "Connect AirPods to apply DSP",
                trailing = {
                    val readyGreen = apodsSemanticGreen()
                    val pillColor = if (isReady) readyGreen else MaterialTheme.colorScheme.onSurfaceVariant
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = pillColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, pillColor.copy(alpha = 0.30f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(pillColor)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isReady) "DSP Ready" else "Standby",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = pillColor
                            )
                        }
                    }
                }
            )
        }

        if (!uiState.errorBanner.isNullOrBlank()) {
            item(key = "audio_error", contentType = "banner") {
                StatusBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissError
                )
            }
        }
        if (!uiState.statusNotice.isNullOrBlank()) {
            item(key = "audio_notice", contentType = "banner") {
                StatusBanner(
                    message = uiState.statusNotice,
                    isError = false,
                    onDismiss = onDismissNotice
                )
            }
        }

        item(key = "eq_section_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Acoustic Console")
        }

        item(key = "custom_eq", contentType = "custom_eq") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("3-Band EQ", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = phoneEqStatus(eq.enabled, uiState.phoneEqAttachedSessions),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = eq.enabled,
                            onCheckedChange = onCustomEqEnabledChanged
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    ThreeBandEqVisualizer(
                        low = eq.low,
                        mid = eq.mid,
                        high = eq.high,
                        enabled = eq.enabled
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CustomEqPreset.entries.forEach { preset ->
                            val selected = eq.enabled &&
                                eq.low == preset.low &&
                                eq.mid == preset.mid &&
                                eq.high == preset.high
                            FilterChip(
                                selected = selected,
                                onClick = { onApplyCustomEqPreset(preset) },
                                shape = RoundedCornerShape(999.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                ),
                                label = {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    )
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    val eqAccent = MaterialTheme.colorScheme.primary
                    LabeledIntSlider(
                        label = "Low",
                        value = eq.low,
                        enabled = eq.enabled,
                        accentColor = eqAccent,
                        onValueChange = { onCustomEqBandsChanged(it, eq.mid, eq.high) }
                    )
                    LabeledIntSlider(
                        label = "Mid",
                        value = eq.mid,
                        enabled = eq.enabled,
                        accentColor = eqAccent,
                        onValueChange = { onCustomEqBandsChanged(eq.low, it, eq.high) }
                    )
                    LabeledIntSlider(
                        label = "High",
                        value = eq.high,
                        enabled = eq.enabled,
                        accentColor = eqAccent,
                        onValueChange = { onCustomEqBandsChanged(eq.low, eq.mid, it) }
                    )
                }
            }
        }

        item(key = "headphone_accommodation", contentType = "accommodation") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "8-Band Headphone Accommodation",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Precision audiogram profile for Media & Calls",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    EightBandAudiogramVisualizer(bands = acc.eq)

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Apply to Media",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        )
                        Switch(
                            checked = acc.mediaEnabled,
                            onCheckedChange = { media ->
                                onAccommodationTogglesChanged(media, acc.phoneEnabled)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Apply to Phone Calls",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        )
                        Switch(
                            checked = acc.phoneEnabled,
                            onCheckedChange = { phone ->
                                onAccommodationTogglesChanged(acc.mediaEnabled, phone)
                            }
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    val sliderColors = apodsStudioSliderColors(apodsSemanticCyan())
                    for (index in 0 until HeadphoneAccommodation.BAND_COUNT) {
                        val rawBand = acc.eq.getOrElse(index) { 50f }
                        val bandValue = if (rawBand.isFinite()) rawBand.coerceIn(0f, 100f) else 50f
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ACCOMMODATION_BAND_LABELS[index],
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(60.dp)
                            )
                            Slider(
                                value = bandValue,
                                onValueChange = { onAccommodationBandChanged(index, it) },
                                valueRange = 0f..100f,
                                colors = sliderColors,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.widthIn(min = 42.dp)
                            ) {
                                Text(
                                    text = "${bandValue.roundToInt()}",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onResetAccommodationFlat,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Reset Flat")
                        }
                        Button(
                            onClick = onApplyAccommodation,
                            enabled = isReady,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save & Apply")
                        }
                    }
                }
            }
        }

        item(key = "spatializer_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Spatial & Capture")
        }

        item(key = "spatializer", contentType = "spatializer") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                        ) {
                            Text("Android Spatializer", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when {
                                    !spatializerStatus.isAvailable -> "Unavailable on current device audio route"
                                    spatializerStatus.isEnabled -> "Enabled in Android Audio framework"
                                    else -> "Available in Bluetooth device sound settings"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val readyGreen = apodsSemanticGreen()
                        val statusColor = if (spatializerStatus.isEnabled) {
                            readyGreen
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (spatializerStatus.isEnabled) {
                                readyGreen.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = BorderStroke(
                                1.dp,
                                if (spatializerStatus.isEnabled) {
                                    readyGreen.copy(alpha = 0.35f)
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            )
                        ) {
                            Text(
                                text = when {
                                    !spatializerStatus.isAvailable -> "Unavailable"
                                    spatializerStatus.isEnabled -> "Enabled"
                                    else -> "Off"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = statusColor,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    if (spatializerStatus.isHeadTrackerAvailable) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "OS Head-Tracking hardware reported available",
                            style = MaterialTheme.typography.bodySmall,
                            color = apodsSemanticCyan()
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
                                if (context !is Activity) {
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }
                        },
                        shape = RoundedCornerShape(999.dp)
                    ) {
                        Text("Open Bluetooth Audio Settings")
                    }
                }
            }
        }

        val recorderSlot = inlineSlots[ExtraSlotId.HI_RES_RECORDER]
        if (recorderSlot != null) {
            item(key = "hi_res_recorder_slot", contentType = "extra_slot") {
                recorderSlot.content()
            }
        }
    }
}

@Composable
private fun ThreeBandEqVisualizer(
    low: Int,
    mid: Int,
    high: Int,
    enabled: Boolean
) {
    val reducedMotion = LocalReducedMotion.current
    val isDark = LocalApodsDarkTheme.current
    val lowAnim: State<Float> = animateFloatAsState(
        targetValue = (low / 100f).coerceIn(0f, 1f),
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "eqCurveLow"
    )
    val midAnim: State<Float> = animateFloatAsState(
        targetValue = (mid / 100f).coerceIn(0f, 1f),
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "eqCurveMid"
    )
    val highAnim: State<Float> = animateFloatAsState(
        targetValue = (high / 100f).coerceIn(0f, 1f),
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "eqCurveHigh"
    )

    val curveAlpha = if (enabled) 1f else 0.35f
    val curveAccent = MaterialTheme.colorScheme.primary
    val canvasBg = if (isDark) ApodsColors.DarkBackground.copy(alpha = 0.85f) else ApodsColors.LightSurfaceElevated
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = if (isDark) 0.45f else 0.65f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(canvasBg)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(top = 8.dp, bottom = 8.dp)
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
                .drawWithCache {
                    if (size.width <= 0f || size.height <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val curvePath = Path()
                    val fillPath = Path()
                    val padY = 14.dp.toPx()
                    val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                    val lineStroke = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                    val gridWidth = 1.dp.toPx()
                    val verticalGridColor = gridColor.copy(alpha = gridColor.alpha * 0.6f)
                    val glowRadius = 8.dp.toPx()
                    val dotRadius = 4.dp.toPx()
                    val innerDotRadius = 1.8.dp.toPx()
                    val lineColor = curveAccent.copy(alpha = curveAlpha)
                    val glowColor = curveAccent.copy(alpha = 0.28f * curveAlpha)
                    val innerDotColor = Color.White.copy(alpha = curveAlpha)
                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            curveAccent.copy(alpha = 0.34f * curveAlpha),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height
                    )

                    onDrawBehind {
                        val w = size.width
                        val h = size.height
                        for (i in EqGridFractions.indices) {
                            val gy = padY + usableH * EqGridFractions[i]
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, gy),
                                end = Offset(w, gy),
                                strokeWidth = gridWidth
                            )
                        }
                        val x1 = w * 0.18f
                        val x2 = w * 0.50f
                        val x3 = w * 0.82f
                        drawEqVerticalGuide(x1, h, verticalGridColor, gridWidth)
                        drawEqVerticalGuide(x2, h, verticalGridColor, gridWidth)
                        drawEqVerticalGuide(x3, h, verticalGridColor, gridWidth)

                        val y1 = padY + usableH * (1f - lowAnim.value)
                        val y2 = padY + usableH * (1f - midAnim.value)
                        val y3 = padY + usableH * (1f - highAnim.value)

                        curvePath.rewind()
                        curvePath.moveTo(0f, y1)
                        curvePath.lineTo(x1, y1)
                        val mid12 = (x1 + x2) * 0.5f
                        curvePath.cubicTo(mid12, y1, mid12, y2, x2, y2)
                        val mid23 = (x2 + x3) * 0.5f
                        curvePath.cubicTo(mid23, y2, mid23, y3, x3, y3)
                        curvePath.lineTo(w, y3)

                        fillPath.rewind()
                        fillPath.addPath(curvePath)
                        fillPath.lineTo(w, h)
                        fillPath.lineTo(0f, h)
                        fillPath.close()

                        drawPath(path = fillPath, brush = fillBrush)
                        drawPath(path = curvePath, color = lineColor, style = lineStroke)

                        drawEqControlDot(x1, y1, glowColor, glowRadius, lineColor, dotRadius, innerDotColor, innerDotRadius)
                        drawEqControlDot(x2, y2, glowColor, glowRadius, lineColor, dotRadius, innerDotColor, innerDotRadius)
                        drawEqControlDot(x3, y3, glowColor, glowRadius, lineColor, dotRadius, innerDotColor, innerDotRadius)
                    }
                }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            Text(
                text = "LOW",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "MID",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "HIGH",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EightBandAudiogramVisualizer(bands: FloatArray) {
    val isDark = LocalApodsDarkTheme.current
    val lineColor = apodsSemanticCyan()
    val canvasBg = if (isDark) ApodsColors.DarkBackground.copy(alpha = 0.85f) else ApodsColors.LightSurfaceElevated
    val gridColor = MaterialTheme.colorScheme.outline.copy(alpha = if (isDark) 0.45f else 0.65f)
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(canvasBg)
            .border(1.dp, borderColor, RoundedCornerShape(16.dp))
            .padding(top = 8.dp, bottom = 8.dp)
    ) {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(112.dp)
                .drawWithCache {
                    if (size.width <= 0f || size.height <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val curvePath = Path()
                    val fillPath = Path()
                    val padX = 16.dp.toPx()
                    val padY = 14.dp.toPx()
                    val usableW = (size.width - padX * 2f).coerceAtLeast(1f)
                    val usableH = (size.height - padY * 2f).coerceAtLeast(1f)
                    val lineStroke = Stroke(
                        width = 2.5.dp.toPx(),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                    val gridWidth = 1.dp.toPx()
                    val verticalGridColor = gridColor.copy(alpha = gridColor.alpha * 0.55f)
                    val glowRadius = 7.dp.toPx()
                    val dotRadius = 3.5.dp.toPx()
                    val innerRadius = 1.6.dp.toPx()
                    val glowColor = lineColor.copy(alpha = 0.28f)
                    val fillBrush = Brush.verticalGradient(
                        colors = listOf(
                            lineColor.copy(alpha = 0.28f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height
                    )

                    onDrawBehind {
                        val w = size.width
                        val h = size.height
                        val count = minOf(bands.size, HeadphoneAccommodation.BAND_COUNT)
                        if (count <= 0) return@onDrawBehind

                        for (i in EqGridFractions.indices) {
                            val gy = padY + usableH * EqGridFractions[i]
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, gy),
                                end = Offset(w, gy),
                                strokeWidth = gridWidth
                            )
                        }
                        val denom = (count - 1).coerceAtLeast(1).toFloat()
                        for (i in 0 until count) {
                            val gx = padX + usableW * (i / denom)
                            drawLine(
                                color = verticalGridColor,
                                start = Offset(gx, 0f),
                                end = Offset(gx, h),
                                strokeWidth = gridWidth
                            )
                        }

                        fun normalizedBand(idx: Int): Float {
                            val raw = bands[idx]
                            return if (raw.isFinite()) (raw / 100f).coerceIn(0f, 1f) else 0.5f
                        }

                        curvePath.rewind()
                        val firstY = padY + usableH * (1f - normalizedBand(0))
                        curvePath.moveTo(0f, firstY)
                        curvePath.lineTo(padX, firstY)
                        var prevX = padX
                        var prevY = firstY
                        for (i in 1 until count) {
                            val currX = padX + usableW * (i / denom)
                            val currY = padY + usableH * (1f - normalizedBand(i))
                            val midX = (prevX + currX) * 0.5f
                            curvePath.cubicTo(midX, prevY, midX, currY, currX, currY)
                            prevX = currX
                            prevY = currY
                        }
                        curvePath.lineTo(w, prevY)

                        fillPath.rewind()
                        fillPath.addPath(curvePath)
                        fillPath.lineTo(w, h)
                        fillPath.lineTo(0f, h)
                        fillPath.close()

                        drawPath(path = fillPath, brush = fillBrush)
                        drawPath(path = curvePath, color = lineColor, style = lineStroke)

                        for (i in 0 until count) {
                            val px = padX + usableW * (i / denom)
                            val py = padY + usableH * (1f - normalizedBand(i))
                            val pt = Offset(px, py)
                            drawCircle(color = glowColor, radius = glowRadius, center = pt)
                            drawCircle(color = lineColor, radius = dotRadius, center = pt)
                            drawCircle(color = Color.White, radius = innerRadius, center = pt)
                        }
                    }
                }
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            ACCOMMODATION_AXIS_LABELS.forEach { freq ->
                Text(
                    text = freq,
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun LabeledIntSlider(
    label: String,
    value: Int,
    enabled: Boolean,
    accentColor: Color,
    onValueChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.width(46.dp)
        )
        Slider(
            value = value.coerceIn(0, 100).toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 0f..100f,
            enabled = enabled,
            colors = apodsStudioSliderColors(accentColor),
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(min = 42.dp)
        ) {
            Text(
                text = "$value",
                style = MaterialTheme.typography.labelSmall.tabular(),
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

private fun DrawScope.drawEqVerticalGuide(
    x: Float,
    height: Float,
    color: Color,
    strokeWidth: Float
) {
    drawLine(
        color = color,
        start = Offset(x, 0f),
        end = Offset(x, height),
        strokeWidth = strokeWidth
    )
}

private fun DrawScope.drawEqControlDot(
    x: Float,
    y: Float,
    glowColor: Color,
    glowRadius: Float,
    lineColor: Color,
    dotRadius: Float,
    innerDotColor: Color,
    innerDotRadius: Float
) {
    val center = Offset(x, y)
    drawCircle(color = glowColor, radius = glowRadius, center = center)
    drawCircle(color = lineColor, radius = dotRadius, center = center)
    drawCircle(color = innerDotColor, radius = innerDotRadius, center = center)
}

@Composable
private fun rememberSpatializerStatus(context: Context): SpatializerStatus {
    val audioManager = remember(context) {
        context.getSystemService(AudioManager::class.java)
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    fun readStatus(): SpatializerStatus {
        val sp = runCatching { audioManager?.spatializer }.getOrNull() ?: return SpatializerStatus()
        return SpatializerStatus(
            isAvailable = runCatching { sp.isAvailable }.getOrDefault(false),
            isEnabled = runCatching { sp.isEnabled }.getOrDefault(false),
            isHeadTrackerAvailable = runCatching { sp.isHeadTrackerAvailable }.getOrDefault(false)
        )
    }

    var status by remember(audioManager) { mutableStateOf(readStatus()) }

    DisposableEffect(audioManager, context, lifecycleOwner) {
        val sp = runCatching { audioManager?.spatializer }.getOrNull()
        val listener = if (sp != null) {
            object : Spatializer.OnSpatializerStateChangedListener {
                override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                    status = status.copy(
                        isEnabled = enabled,
                        isHeadTrackerAvailable = runCatching { spat.isHeadTrackerAvailable }.getOrDefault(false)
                    )
                }

                override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                    status = status.copy(
                        isAvailable = available,
                        isHeadTrackerAvailable = runCatching { spat.isHeadTrackerAvailable }.getOrDefault(false)
                    )
                }
            }
        } else {
            null
        }
        if (sp != null && listener != null) {
            runCatching {
                sp.addOnSpatializerStateChangedListener(context.mainExecutor, listener)
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                status = readStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            if (sp != null && listener != null) {
                runCatching { sp.removeOnSpatializerStateChangedListener(listener) }
            }
        }
    }

    return status
}

/** Status line for the phone-side EQ card. */
internal fun phoneEqStatus(enabled: Boolean, attachedSessions: Int): String = when {
    !enabled -> "Applied on this phone to music apps"
    attachedSessions == 0 -> "On. Starts when a music app plays"
    attachedSessions == 1 -> "On for 1 music app"
    else -> "On for $attachedSessions music apps"
}
