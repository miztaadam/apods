package com.fenix.apods.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.State
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush
import com.fenix.apods.ui.theme.sectionLabel
import com.fenix.apods.ui.theme.tabular
import java.util.Locale

/**
 * Obsidian Acoustic Studio card container with subtle specular top-to-bottom edge highlight
 * and optional spring-animated tactile press feedback + haptic tick.
 */
@Composable
fun ApodsCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = MaterialTheme.colorScheme.surface,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    borderBrush: Brush = rememberSpecularBorderBrush(),
    shadowElevation: Dp = 0.dp,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val border = BorderStroke(1.dp, borderBrush)
    val enteringModifier = modifier.apodsEntrance()
    if (onClick != null) {
        val reducedMotion = LocalReducedMotion.current
        val haptic = LocalHapticFeedback.current
        val interactionSource = remember { MutableInteractionSource() }
        val isPressed by interactionSource.collectIsPressedAsState()
        val scale = animateFloatAsState(
            targetValue = if (isPressed && enabled) 0.975f else 1f,
            animationSpec = ApodsMotion.pressSpring(reducedMotion),
            label = "apodsCardScale"
        )
        Surface(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                onClick()
            },
            enabled = enabled,
            interactionSource = interactionSource,
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            shadowElevation = shadowElevation,
            modifier = enteringModifier.graphicsLayer {
                val s = scale.value
                scaleX = s
                scaleY = s
            }
        ) {
            Column(content = content)
        }
    } else {
        Surface(
            modifier = enteringModifier,
            shape = shape,
            color = containerColor,
            contentColor = contentColor,
            border = border,
            shadowElevation = shadowElevation
        ) {
            Column(content = content)
        }
    }
}

/**
 * Editorial screen header with tight negative tracking and optional status badge on the right.
 */
@Composable
fun ApodsScreenHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = modifier
            .apodsEntrance()
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (trailing != null) {
            Spacer(modifier = Modifier.width(12.dp))
            trailing()
        }
    }
}

/**
 * Uppercase tracked micro-header used to separate studio sections.
 */
@Composable
fun ApodsSectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text.uppercase(Locale.ROOT),
        style = MaterialTheme.typography.sectionLabel,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
        modifier = modifier
            .apodsEntrance()
            .padding(start = 6.dp, top = 4.dp, bottom = 2.dp)
    )
}

/**
 * Apple-style sliding-pill segmented control reading its animated slide offset exclusively inside
 * [Modifier.drawWithCache] so there is zero per-frame recomposition.
 */
@Composable
fun <T> ApodsSegmentedControl(
    options: List<T>,
    selected: T,
    labelFor: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    if (options.isEmpty()) return

    val reducedMotion = LocalReducedMotion.current
    val isDark = LocalApodsDarkTheme.current
    val haptic = LocalHapticFeedback.current
    val selectedIndex = options.indexOf(selected).coerceAtLeast(0)
    val animatedSlide: State<Float> = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "segmentedSlide"
    )
    val trackColor = if (isDark) {
        ApodsColors.DarkBackground.copy(alpha = 0.85f)
    } else {
        ApodsColors.LightSurfaceElevated
    }
    val pillFill = if (isDark) ApodsColors.DarkSurfaceContainerHigh else Color.White
    val pillBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 0.45f else 0.16f)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = trackColor,
        border = BorderStroke(1.dp, rememberSpecularBorderBrush())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp)
                .height(IntrinsicSize.Max)
                .drawWithCache {
                    val corner = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                    val stroke = Stroke(width = 1.dp.toPx())
                    onDrawBehind {
                        if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
                        val count = options.size.coerceAtLeast(1)
                        val segWidth = size.width / count
                        val clamped = animatedSlide.value.coerceIn(0f, (count - 1).toFloat())
                        val visualIndex = if (layoutDirection == LayoutDirection.Rtl) {
                            (count - 1) - clamped
                        } else {
                            clamped
                        }
                        val left = visualIndex * segWidth
                        drawRoundRect(
                            color = pillFill,
                            topLeft = Offset(left, 0f),
                            size = Size(segWidth, size.height),
                            cornerRadius = corner
                        )
                        drawRoundRect(
                            color = pillBorderColor,
                            topLeft = Offset(left, 0f),
                            size = Size(segWidth, size.height),
                            cornerRadius = corner,
                            style = stroke
                        )
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            options.forEach { option ->
                val isSelected = option == selected
                val interactionSource = remember { MutableInteractionSource() }
                val isPressed by interactionSource.collectIsPressedAsState()
                val pressScale = animateFloatAsState(
                    targetValue = if (isPressed && enabled) ApodsMotion.PRESS_SCALE else 1f,
                    animationSpec = ApodsMotion.pressSpring(reducedMotion),
                    label = "segmentScale_${labelFor(option)}"
                )
                val textColor by animateColorAsState(
                    targetValue = when {
                        isSelected && enabled -> if (isDark) Color.White else MaterialTheme.colorScheme.primary
                        isSelected -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        enabled -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 140),
                    label = "segmentText_${labelFor(option)}"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .heightIn(min = 48.dp)
                        .graphicsLayer {
                            val s = pressScale.value
                            scaleX = s
                            scaleY = s
                        }
                        .clip(MaterialTheme.shapes.small)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            enabled = enabled,
                            role = Role.RadioButton
                        ) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(option)
                        }
                        .semantics {
                            this.selected = isSelected
                        }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = labelFor(option),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        color = textColor,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun apodsStudioSliderColors(
    accentColor: Color = MaterialTheme.colorScheme.primary
): SliderColors {
    val isDark = LocalApodsDarkTheme.current
    return SliderDefaults.colors(
        thumbColor = if (isDark) Color.White else accentColor,
        activeTrackColor = accentColor,
        inactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        disabledThumbColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
        disabledActiveTrackColor = accentColor.copy(alpha = 0.32f),
        disabledInactiveTrackColor = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.55f)
    )
}

/**
 * Refined studio slider row with title, optional subtitle, and tabular value pill badge.
 */
@Composable
fun ApodsStudioSlider(
    title: String,
    value: Float,
    valueText: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..100f,
    enabled: Boolean = true,
    accentColor: Color = MaterialTheme.colorScheme.primary
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (!subtitle.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = if (enabled) {
                    accentColor.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                border = BorderStroke(
                    1.dp,
                    if (enabled) accentColor.copy(alpha = 0.35f) else MaterialTheme.colorScheme.outlineVariant
                )
            ) {
                Text(
                    text = valueText,
                    style = MaterialTheme.typography.labelMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = if (enabled) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        val safeRange = if (valueRange.start <= valueRange.endInclusive) valueRange else 0f..100f
        val safeValue = if (value.isFinite()) {
            value.coerceIn(safeRange.start, safeRange.endInclusive)
        } else {
            safeRange.start
        }
        Slider(
            value = safeValue,
            onValueChange = onValueChange,
            valueRange = safeRange,
            enabled = enabled,
            colors = apodsStudioSliderColors(accentColor)
        )
    }
}
