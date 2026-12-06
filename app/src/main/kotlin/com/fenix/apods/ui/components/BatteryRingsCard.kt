package com.fenix.apods.ui.components

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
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
import com.fenix.apods.ui.theme.tabular

/**
 * 3-column animated 1% battery rings for Left bud, Right bud, and Charging Case with charging
 * indicator and placement badges.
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
    ringSize: Dp = 72.dp
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.Top
        ) {
            BatteryRingGauge(
                label = "Left",
                reading = leftBattery,
                badge = placementLabel(leftPlacement),
                ringSize = ringSize,
                modifier = Modifier.weight(1f)
            )
            BatteryRingGauge(
                label = "Right",
                reading = rightBattery,
                badge = placementLabel(rightPlacement),
                ringSize = ringSize,
                modifier = Modifier.weight(1f)
            )
            BatteryRingGauge(
                label = "Case",
                reading = caseBattery,
                badge = if (lidOpen) "Lid Open" else "Closed",
                ringSize = ringSize,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
fun BatteryRingGauge(
    label: String,
    reading: BatteryReading?,
    badge: String,
    ringSize: Dp,
    modifier: Modifier = Modifier
) {
    val level = reading?.level?.coerceIn(0, 100)
    val isCharging = reading?.status == ChargeStatus.CHARGING
    val targetFraction = (level ?: 0) / 100f
    val reducedMotion = LocalReducedMotion.current
    val animatedFraction: State<Float> = animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = ApodsMotion.standardSpring(reducedMotion),
        label = "batteryRing_$label"
    )
    val ringColor = when {
        level == null -> MaterialTheme.colorScheme.outline
        isCharging -> ApodsColors.ReadyGreen
        level <= 10 -> ApodsColors.ErrorRed
        level <= 25 -> ApodsColors.WarningAmber
        else -> ApodsColors.ReadyGreen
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
                    val trackStroke = Stroke(width = strokePx, cap = StrokeCap.Round)
                    onDrawBehind {
                        val inset = strokePx * 0.5f
                        val arcSize = size.copy(
                            width = size.width - strokePx,
                            height = size.height - strokePx
                        )
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
                            size = arcSize,
                            style = trackStroke
                        )
                        val progress = animatedFraction.value
                        if (level != null && progress > 0f) {
                            drawArc(
                                color = ringColor,
                                startAngle = -90f,
                                sweepAngle = 360f * progress,
                                useCenter = false,
                                topLeft = androidx.compose.ui.geometry.Offset(inset, inset),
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
                    text = valueText,
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (isCharging) {
                    Icon(
                        imageVector = Icons.Rounded.Bolt,
                        contentDescription = "Charging",
                        tint = ApodsColors.ReadyGreen,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(4.dp))
        Surface(
            shape = RoundedCornerShape(8.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh
        ) {
            Text(
                text = badge,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
