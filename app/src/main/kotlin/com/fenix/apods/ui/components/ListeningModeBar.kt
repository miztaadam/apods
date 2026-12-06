package com.fenix.apods.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.NoiseControlOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush

/**
 * ACK-verified segmented Listening Mode bar with a continuous spring-animated sliding thumb.
 *
 * Never pretends a mode change succeeded before hardware echo: tapping enters a pending visual
 * state (spinner + pulsing accent border) on the target segment while the sliding thumb remains
 * on the confirmed hardware mode until ACK confirmation arrives.
 */
@Composable
fun ListeningModeBar(
    currentMode: ListeningMode,
    pendingMode: ListeningMode?,
    allowOffMode: Boolean,
    enabled: Boolean,
    onSelectMode: (ListeningMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val modes = remember(allowOffMode) {
        if (allowOffMode) {
            listOf(
                ListeningMode.OFF,
                ListeningMode.TRANSPARENCY,
                ListeningMode.ADAPTIVE,
                ListeningMode.ANC
            )
        } else {
            listOf(
                ListeningMode.TRANSPARENCY,
                ListeningMode.ADAPTIVE,
                ListeningMode.ANC
            )
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val haptic = LocalHapticFeedback.current
    val rawConfirmedIndex = modes.indexOf(currentMode)
    val hasConfirmedThumb = rawConfirmedIndex >= 0
    val confirmedIndex = rawConfirmedIndex.coerceAtLeast(0)
    val animatedThumbIndex: State<Float> = animateFloatAsState(
        targetValue = confirmedIndex.toFloat(),
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "listeningModeThumbSlide"
    )

    val pendingIndex = if (pendingMode != null && pendingMode != currentMode) {
        modes.indexOf(pendingMode)
    } else {
        -1
    }
    val pendingPulseAlpha: State<Float> = if (pendingIndex >= 0 && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "pendingModePulse")
        transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 700, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "pendingPulseAlpha"
        )
    } else {
        remember { mutableFloatStateOf(0.85f) }
    }

    val activeThumbColor = if (enabled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val pendingFillColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    val pendingStrokeColor = MaterialTheme.colorScheme.primary

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, rememberSpecularBorderBrush())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp)
                .height(IntrinsicSize.Max)
                .drawWithCache {
                    val gapPx = 4.dp.toPx()
                    val corner = CornerRadius(17.dp.toPx(), 17.dp.toPx())
                    val pendingStroke = Stroke(width = 1.5.dp.toPx())
                    val specularThumbHighlight = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.24f),
                            Color.Transparent
                        )
                    )
                    onDrawBehind {
                        val count = modes.size.coerceAtLeast(1)
                        val itemW = (size.width - gapPx * (count - 1)) / count
                        if (itemW <= 0f || size.height <= 0f) return@onDrawBehind
                        val isRtl = layoutDirection == LayoutDirection.Rtl

                        // Subtle pending target pill while awaiting hardware ACK
                        if (pendingIndex in 0 until count) {
                            val visualPending = if (isRtl) (count - 1) - pendingIndex else pendingIndex
                            val pLeft = visualPending * (itemW + gapPx)
                            val pulse = pendingPulseAlpha.value
                            drawRoundRect(
                                color = pendingFillColor.copy(alpha = pendingFillColor.alpha * pulse),
                                topLeft = Offset(pLeft, 0f),
                                size = Size(itemW, size.height),
                                cornerRadius = corner
                            )
                            drawRoundRect(
                                color = pendingStrokeColor.copy(alpha = pulse),
                                topLeft = Offset(pLeft, 0f),
                                size = Size(itemW, size.height),
                                cornerRadius = corner,
                                style = pendingStroke
                            )
                        }

                        // Confirmed active sliding thumb (omitted if hardware mode is hidden, e.g. OFF when disabled)
                        if (hasConfirmedThumb) {
                            val clampedThumb = animatedThumbIndex.value.coerceIn(0f, (count - 1).toFloat())
                            val visualThumb = if (isRtl) (count - 1) - clampedThumb else clampedThumb
                            val thumbLeft = visualThumb * (itemW + gapPx)
                            drawRoundRect(
                                color = activeThumbColor,
                                topLeft = Offset(thumbLeft, 0f),
                                size = Size(itemW, size.height),
                                cornerRadius = corner
                            )
                            if (enabled) {
                                drawRoundRect(
                                    brush = specularThumbHighlight,
                                    topLeft = Offset(thumbLeft, 0f),
                                    size = Size(itemW, size.height),
                                    cornerRadius = corner
                                )
                            }
                        }
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEach { mode ->
                val isConfirmed = currentMode == mode
                val isPending = pendingMode == mode
                val interactionSource = remember { MutableInteractionSource() }
                val isPressed by interactionSource.collectIsPressedAsState()
                val scale = animateFloatAsState(
                    targetValue = if (isPressed && enabled) ApodsMotion.PRESS_SCALE else 1f,
                    animationSpec = ApodsMotion.pressSpring(reducedMotion),
                    label = "pillScale_${mode.name}"
                )
                val contentColor by animateColorAsState(
                    targetValue = when {
                        isConfirmed && enabled -> MaterialTheme.colorScheme.onPrimary
                        isConfirmed -> MaterialTheme.colorScheme.onSurface
                        isPending -> MaterialTheme.colorScheme.onPrimaryContainer
                        enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 150),
                    label = "pillContentColor_${mode.name}"
                )
                val displayText = if (allowOffMode && mode == ListeningMode.TRANSPARENCY) {
                    "Transp."
                } else {
                    modeLabel(mode)
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 58.dp)
                        .graphicsLayer {
                            val s = scale.value
                            scaleX = s
                            scaleY = s
                        }
                        .clip(RoundedCornerShape(17.dp))
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = enabled
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectMode(mode)
                        }
                        .semantics {
                            role = Role.RadioButton
                            selected = isConfirmed
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        if (isPending) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = if (isConfirmed && enabled) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                }
                            )
                        } else {
                            Icon(
                                imageVector = modeIcon(mode),
                                contentDescription = null,
                                tint = contentColor,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = displayText,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                            fontWeight = if (isConfirmed) FontWeight.SemiBold else FontWeight.Medium,
                            color = contentColor,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

fun modeLabel(mode: ListeningMode): String = when (mode) {
    ListeningMode.OFF -> "Off"
    ListeningMode.ANC -> "ANC"
    ListeningMode.TRANSPARENCY -> "Transparency"
    ListeningMode.ADAPTIVE -> "Adaptive"
}

private fun modeIcon(mode: ListeningMode): ImageVector = when (mode) {
    ListeningMode.OFF -> Icons.AutoMirrored.Rounded.VolumeOff
    ListeningMode.ANC -> Icons.Rounded.NoiseControlOff
    ListeningMode.TRANSPARENCY -> Icons.Rounded.Hearing
    ListeningMode.ADAPTIVE -> Icons.Rounded.AutoAwesome
}
