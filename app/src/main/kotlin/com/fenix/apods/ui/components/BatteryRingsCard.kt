package com.fenix.apods.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.apodsSemanticAmber
import com.fenix.apods.ui.theme.apodsSemanticGreen
import com.fenix.apods.ui.theme.tabular
import kotlin.math.roundToInt

/**
 * 3-column animated 1% battery rings wrapped in a specular-bordered studio card
 * (used by CasePopupOverlay and QsDialogActivity).
 */
@Composable
fun BatteryRingsCard(
    leftBattery: BatteryReading?,
    rightBattery: BatteryReading?,
    caseBattery: BatteryReading?,
    leftPlacement: EarPlacement,
    rightPlacement: EarPlacement,
    lidOpen: Boolean,
    modifier: Modifier = Modifier,
    ringSize: Dp = 72.dp,
    caseIsLastKnown: Boolean = false
) {
    ApodsCard(modifier = modifier.fillMaxWidth()) {
        BatteryRingsStrip(
            leftBattery = leftBattery,
            rightBattery = rightBattery,
            caseBattery = caseBattery,
            leftPlacement = leftPlacement,
            rightPlacement = rightPlacement,
            lidOpen = lidOpen,
            ringSize = ringSize,
            caseIsLastKnown = caseIsLastKnown,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp)
        )
    }
}

/**
 * Transparent 3-column battery ring strip embedded cleanly inside the unified Hero Hardware Stage.
 */
@Composable
fun BatteryRingsStrip(
    leftBattery: BatteryReading?,
    rightBattery: BatteryReading?,
    caseBattery: BatteryReading?,
    leftPlacement: EarPlacement,
    rightPlacement: EarPlacement,
    lidOpen: Boolean,
    modifier: Modifier = Modifier,
    ringSize: Dp = 68.dp,
    caseIsLastKnown: Boolean = false
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.Top
    ) {
        BatteryRingGauge(
            label = "Left",
            reading = leftBattery,
            badge = budBadge(leftBattery, leftPlacement),
            isHighlightedBadge = leftPlacement == EarPlacement.IN_EAR,
            ringSize = ringSize,
            modifier = Modifier.weight(1f)
        )
        BatteryRingGauge(
            label = "Right",
            reading = rightBattery,
            badge = budBadge(rightBattery, rightPlacement),
            isHighlightedBadge = rightPlacement == EarPlacement.IN_EAR,
            ringSize = ringSize,
            modifier = Modifier.weight(1f)
        )
        BatteryRingGauge(
            label = "Case",
            reading = caseBattery,
            badge = when {
                lidOpen -> "Lid Open"
                caseIsLastKnown -> "Last known"
                else -> "Closed"
            },
            isHighlightedBadge = lidOpen,
            ringSize = ringSize,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun BatteryRingGauge(
    label: String,
    reading: BatteryReading?,
    badge: String,
    ringSize: Dp,
    modifier: Modifier = Modifier,
    isHighlightedBadge: Boolean = false
) {
    val level = reading?.level?.coerceIn(0, 100)
    val isCharging = reading?.status == ChargeStatus.CHARGING
    val targetFraction = (level ?: 0) / 100f
    val reducedMotion = LocalReducedMotion.current
    // The ring fills from empty when it first appears, then eases between readings. With reduced
    // motion it starts at the reading and jumps to new ones.
    val animatedFraction = remember { Animatable(if (reducedMotion) targetFraction else 0f) }
    LaunchedEffect(targetFraction, reducedMotion) {
        if (reducedMotion) {
            animatedFraction.snapTo(targetFraction)
        } else {
            animatedFraction.animateTo(targetFraction, tween(durationMillis = 900, easing = RingFillEasing))
        }
    }
    val semanticGreen = apodsSemanticGreen()
    val semanticAmber = apodsSemanticAmber()
    val ringColor = when {
        level == null -> MaterialTheme.colorScheme.outline
        isCharging -> semanticGreen
        level <= 10 -> ApodsColors.ErrorRed
        level <= 25 -> semanticAmber
        else -> semanticGreen
    }
    val ringHighlight = when {
        level == null -> MaterialTheme.colorScheme.outline
        isCharging -> MaterialTheme.colorScheme.secondary
        level <= 10 -> Color(0xFFFF7870)
        level <= 25 -> Color(0xFFFFCA5A)
        else -> Color(0xFF6EF090)
    }
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val valueText = if (level != null) "$level%" else "—"

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "$label battery $valueText, $badge"
        },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(ringSize)
                .drawWithCache {
                    val strokePx = 6.dp.toPx()
                    if (size.width <= strokePx || size.height <= strokePx) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val glowStrokePx = strokePx * 1.9f
                    val trackStroke = Stroke(width = strokePx, cap = StrokeCap.Round)
                    val glowStroke = Stroke(width = glowStrokePx, cap = StrokeCap.Round)
                    val inset = strokePx * 0.5f
                    val arcTopLeft = Offset(inset, inset)
                    val arcSize = Size(
                        width = size.width - strokePx,
                        height = size.height - strokePx
                    )
                    val ringBrush = Brush.linearGradient(
                        colors = listOf(ringHighlight, ringColor),
                        start = Offset.Zero,
                        end = Offset(size.width, size.height)
                    )
                    val glowColor = ringColor.copy(alpha = 0.16f)
                    onDrawBehind {
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = arcTopLeft,
                            size = arcSize,
                            style = trackStroke
                        )
                        val progress = animatedFraction.value.coerceIn(0f, 1f)
                        if (level != null && progress > 0f) {
                            val sweep = 360f * progress
                            drawArc(
                                color = glowColor,
                                startAngle = -90f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = glowStroke
                            )
                            drawArc(
                                brush = ringBrush,
                                startAngle = -90f,
                                sweepAngle = sweep,
                                useCenter = false,
                                topLeft = arcTopLeft,
                                size = arcSize,
                                style = trackStroke
                            )
                        }
                    }
                },
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    // The number counts along with the ring.
                    text = if (level != null) "${(animatedFraction.value * 100f).roundToInt()}%" else valueText,
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isCharging) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = "Charging",
                        tint = semanticGreen,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(7.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = if (isHighlightedBadge) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.15f)
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            border = if (isHighlightedBadge) {
                BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
            } else {
                null
            }
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = if (isHighlightedBadge) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }
    }
}

private fun placementLabel(placement: EarPlacement): String = when (placement) {
    EarPlacement.IN_EAR -> "In Ear"
    EarPlacement.OUT_OF_EAR -> "Out"
    EarPlacement.IN_CASE -> "In Case"
}

/**
 * A bud's badge: where it is, unless the case is holding its charge below full (Optimized Battery
 * Charging), which otherwise looks like a bud that simply stopped charging.
 */
internal fun budBadge(reading: BatteryReading?, placement: EarPlacement): String =
    if (reading?.status == ChargeStatus.HELD) "Held at ${reading.level}%" else placementLabel(placement)

private val RingFillEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)
