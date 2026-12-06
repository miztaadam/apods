package com.fenix.apods.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalReducedMotion

/**
 * Crisp clean-room vector-style Compose artwork depicting AirPods Pro 3 buds and charging case.
 * Reads animated state exclusively in the Draw phase via [Modifier.drawWithCache].
 */
@Composable
fun AirPodsVectorArt(
    lidOpen: Boolean,
    leftPlacement: EarPlacement,
    rightPlacement: EarPlacement,
    caseChargeStatus: ChargeStatus?,
    connectionPhase: ConnectionPhase,
    modifier: Modifier = Modifier,
    height: Dp = 156.dp
) {
    val reducedMotion = LocalReducedMotion.current
    val lidProgress: State<Float> = animateFloatAsState(
        targetValue = if (lidOpen) 1f else 0f,
        animationSpec = ApodsMotion.sheetSpring(reducedMotion),
        label = "lidOpenProgress"
    )
    val leftActive = connectionPhase == ConnectionPhase.READY || leftPlacement != EarPlacement.IN_CASE
    val rightActive = connectionPhase == ConnectionPhase.READY || rightPlacement != EarPlacement.IN_CASE
    val accentGlow = when (connectionPhase) {
        ConnectionPhase.READY -> ApodsColors.ReadyGreen
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> ApodsColors.WarningAmber
        ConnectionPhase.BLE_NEARBY -> ApodsColors.AccentBlue
        ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val ledColor = when {
        caseChargeStatus == ChargeStatus.CHARGING -> ApodsColors.WarningAmber
        connectionPhase == ConnectionPhase.READY -> ApodsColors.ReadyGreen
        connectionPhase == ConnectionPhase.BLE_NEARBY -> Color.White
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    }
    val surfaceColor = MaterialTheme.colorScheme.surfaceVariant
    val outlineColor = MaterialTheme.colorScheme.outline

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription = "AirPods Pro 3 artwork, lid ${if (lidOpen) "open" else "closed"}"
            }
            .drawWithCache {
                val stemStroke = Stroke(width = size.minDimension * 0.015f, cap = StrokeCap.Round)
                val ambientGlowBrush = Brush.radialGradient(
                    colors = listOf(accentGlow.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.5f, size.height * 0.48f),
                    radius = size.minDimension * 0.85f
                )
                val leftStemPath = Path()
                val rightStemPath = Path()

                onDrawBehind {
                    drawRect(brush = ambientGlowBrush)
                    val cx = size.width * 0.5f
                    val cy = size.height * 0.52f
                    val unit = size.minDimension

                    // Left & Right earbuds flanking the charging case
                    drawBud(
                        centerX = cx - unit * 0.58f,
                        topY = cy - unit * 0.34f,
                        unit = unit,
                        isLeft = true,
                        isActive = leftActive,
                        inEar = leftPlacement == EarPlacement.IN_EAR,
                        stemPath = leftStemPath,
                        outlineColor = outlineColor
                    )
                    drawBud(
                        centerX = cx + unit * 0.58f,
                        topY = cy - unit * 0.34f,
                        unit = unit,
                        isLeft = false,
                        isActive = rightActive,
                        inEar = rightPlacement == EarPlacement.IN_EAR,
                        stemPath = rightStemPath,
                        outlineColor = outlineColor
                    )

                    // Charging case in center with animated lid opening
                    drawChargingCase(
                        centerX = cx,
                        centerY = cy + unit * 0.05f,
                        unit = unit,
                        openFraction = lidProgress.value,
                        ledColor = ledColor,
                        interiorColor = surfaceColor,
                        outlineColor = outlineColor,
                        seamStroke = stemStroke
                    )
                }
            }
    )
}

private fun DrawScope.drawBud(
    centerX: Float,
    topY: Float,
    unit: Float,
    isLeft: Boolean,
    isActive: Boolean,
    inEar: Boolean,
    stemPath: Path,
    outlineColor: Color
) {
    val alpha = if (isActive) 1f else 0.45f
    val bodyColor = ApodsColors.PodBodyLight.copy(alpha = alpha)
    val shadowColor = ApodsColors.PodBodyShadow.copy(alpha = alpha)
    val headRadius = unit * 0.165f
    val dir = if (isLeft) -1f else 1f
    val headCenter = Offset(centerX, topY + headRadius)

    // Stem
    val stemWidth = unit * 0.088f
    val stemHeight = unit * 0.42f
    val stemLeft = centerX - (stemWidth * 0.5f) - dir * headRadius * 0.12f
    val stemTop = headCenter.y + headRadius * 0.42f
    stemPath.rewind()
    stemPath.moveTo(stemLeft, stemTop)
    stemPath.lineTo(stemLeft + stemWidth, stemTop)
    stemPath.lineTo(stemLeft + stemWidth, stemTop + stemHeight)
    stemPath.lineTo(stemLeft, stemTop + stemHeight)
    stemPath.close()

    drawRoundRect(
        color = bodyColor,
        topLeft = Offset(stemLeft, stemTop),
        size = Size(stemWidth, stemHeight),
        cornerRadius = CornerRadius(stemWidth * 0.48f, stemWidth * 0.48f)
    )
    // Metallic contact ring at stem base
    drawRoundRect(
        color = shadowColor,
        topLeft = Offset(stemLeft + stemWidth * 0.12f, stemTop + stemHeight - unit * 0.045f),
        size = Size(stemWidth * 0.76f, unit * 0.032f),
        cornerRadius = CornerRadius(unit * 0.015f, unit * 0.015f)
    )

    // Silicone ear tip angled inward
    val tipCenter = Offset(headCenter.x - dir * headRadius * 0.85f, headCenter.y - headRadius * 0.05f)
    rotate(degrees = dir * 16f, pivot = tipCenter) {
        drawOval(
            color = shadowColor,
            topLeft = Offset(tipCenter.x - headRadius * 0.52f, tipCenter.y - headRadius * 0.44f),
            size = Size(headRadius * 0.92f, headRadius * 0.88f)
        )
    }

    // Main sculpted acoustic head
    drawCircle(
        color = bodyColor,
        radius = headRadius,
        center = headCenter
    )
    drawCircle(
        color = outlineColor.copy(alpha = 0.35f * alpha),
        radius = headRadius,
        center = headCenter,
        style = Stroke(width = 1.5f)
    )

    // Outer acoustic vent & in-ear sensor accent
    val ventOffset = Offset(headCenter.x + dir * headRadius * 0.25f, headCenter.y - headRadius * 0.22f)
    drawRoundRect(
        color = ApodsColors.CaseInteriorDark.copy(alpha = 0.85f * alpha),
        topLeft = Offset(ventOffset.x - unit * 0.024f, ventOffset.y - unit * 0.045f),
        size = Size(unit * 0.048f, unit * 0.09f),
        cornerRadius = CornerRadius(unit * 0.024f, unit * 0.024f)
    )
    if (inEar) {
        drawCircle(
            color = ApodsColors.AccentBlue.copy(alpha = 0.9f),
            radius = unit * 0.022f,
            center = Offset(headCenter.x - dir * headRadius * 0.15f, headCenter.y + headRadius * 0.3f)
        )
    }
}

private fun DrawScope.drawChargingCase(
    centerX: Float,
    centerY: Float,
    unit: Float,
    openFraction: Float,
    ledColor: Color,
    interiorColor: Color,
    outlineColor: Color,
    seamStroke: Stroke
) {
    val caseW = unit * 0.64f
    val caseH = unit * 0.54f
    val left = centerX - caseW * 0.5f
    val top = centerY - caseH * 0.5f
    val corner = CornerRadius(unit * 0.14f, unit * 0.14f)

    // Lower body
    drawRoundRect(
        color = ApodsColors.CaseBodyDark,
        topLeft = Offset(left, top + caseH * 0.28f),
        size = Size(caseW, caseH * 0.72f),
        cornerRadius = corner
    )
    drawRoundRect(
        color = outlineColor.copy(alpha = 0.3f),
        topLeft = Offset(left, top + caseH * 0.28f),
        size = Size(caseW, caseH * 0.72f),
        cornerRadius = corner,
        style = Stroke(width = 1.5f)
    )

    // Interior cavity visible when lid lifts
    if (openFraction > 0.04f) {
        drawRoundRect(
            color = interiorColor.copy(alpha = openFraction.coerceIn(0f, 1f)),
            topLeft = Offset(left + caseW * 0.1f, top + caseH * 0.24f),
            size = Size(caseW * 0.8f, caseH * 0.16f),
            cornerRadius = CornerRadius(unit * 0.06f, unit * 0.06f)
        )
    }

    // Animated lid (shifts upward and tilts back with openFraction)
    val lidOffsetY = -openFraction * caseH * 0.24f
    val lidScaleY = (1f - openFraction * 0.22f).coerceAtLeast(0.6f)
    val lidH = caseH * 0.34f * lidScaleY
    val lidTop = top + lidOffsetY
    drawRoundRect(
        color = ApodsColors.CaseBodyDark,
        topLeft = Offset(left, lidTop),
        size = Size(caseW, lidH),
        cornerRadius = CornerRadius(unit * 0.14f, unit * 0.14f)
    )
    drawRoundRect(
        color = outlineColor.copy(alpha = 0.3f),
        topLeft = Offset(left, lidTop),
        size = Size(caseW, lidH),
        cornerRadius = CornerRadius(unit * 0.14f, unit * 0.14f),
        style = Stroke(width = 1.5f)
    )

    // Lid seam line when closed
    if (openFraction < 0.15f) {
        val seamY = top + caseH * 0.31f
        drawLine(
            color = ApodsColors.PodBodyShadow,
            start = Offset(left + unit * 0.03f, seamY),
            end = Offset(left + caseW - unit * 0.03f, seamY),
            strokeWidth = seamStroke.width
        )
    }

    // Front status LED dot
    drawCircle(
        color = ledColor,
        radius = unit * 0.025f,
        center = Offset(centerX, top + caseH * 0.56f)
    )
}
