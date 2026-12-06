package com.fenix.apods.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.EarPlacement
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.apodsSemanticAmber

private class BudRenderCache(
    val alpha: Float,
    val dir: Float,
    val stemTopLeft: Offset,
    val stemSize: Size,
    val stemCorner: CornerRadius,
    val stemBrush: Brush,
    val stemRimStart: Offset,
    val stemRimEnd: Offset,
    val capTopLeft: Offset,
    val capSize: Size,
    val capCorner: CornerRadius,
    val capBrush: Brush,
    val tipCenter: Offset,
    val tipTopLeft: Offset,
    val tipSize: Size,
    val tipBrush: Brush,
    val boreTopLeft: Offset,
    val boreSize: Size,
    val headCenter: Offset,
    val headRadius: Float,
    val headBrush: Brush,
    val ventTopLeft: Offset,
    val ventSize: Size,
    val ventCorner: CornerRadius,
    val ventRimStart: Offset,
    val ventRimEnd: Offset,
    val sensorCenter: Offset,
    val sensorRadius: Float,
    val shadowCenter: Offset,
    val shadowRadius: Float,
    val shadowBrush: Brush
)

private class CaseRenderCache(
    val left: Float,
    val top: Float,
    val caseW: Float,
    val caseH: Float,
    val corner: CornerRadius,
    val bodyBrush: Brush,
    val lidBrush: Brush,
    val hingeTopLeft: Offset,
    val hingeSize: Size,
    val hingeCorner: CornerRadius,
    val hingeBrush: Brush,
    val cavityTopLeft: Offset,
    val cavitySize: Size,
    val cavityCorner: CornerRadius,
    val leftWellTopLeft: Offset,
    val rightWellTopLeft: Offset,
    val wellSize: Size,
    val seamStart: Offset,
    val seamEnd: Offset,
    val ledCenter: Offset,
    val ledRadius: Float,
    val ledGlowRadius: Float,
    val ledGlowBrush: Brush,
    val shadowCenter: Offset,
    val shadowRadius: Float,
    val shadowBrush: Brush
)

/**
 * 3D-shaded ceramic white AirPods Pro 3 artwork with sculpted charging case, studio aura,
 * contact shadows, and subtle in-ear hover motion read exclusively in the Draw phase.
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
    val isDark = LocalApodsDarkTheme.current
    val lidProgress: State<Float> = animateFloatAsState(
        targetValue = if (lidOpen) 1f else 0f,
        animationSpec = ApodsMotion.sheetSpring(reducedMotion),
        label = "lidOpenProgress"
    )
    val leftInEar = leftPlacement == EarPlacement.IN_EAR
    val rightInEar = rightPlacement == EarPlacement.IN_EAR
    val hoverPhase: State<Float> = if (!reducedMotion && (leftInEar || rightInEar)) {
        val transition = rememberInfiniteTransition(label = "inEarHover")
        transition.animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "inEarHoverY"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val leftActive = connectionPhase == ConnectionPhase.READY || leftPlacement != EarPlacement.IN_CASE
    val rightActive = connectionPhase == ConnectionPhase.READY || rightPlacement != EarPlacement.IN_CASE
    val accentGlow = apodsDeviceGlowColor(connectionPhase)
    // The lights use the theme's colours: its accent when connected, its second accent while the
    // case charges or the AirPods are only nearby.
    val ledTarget = when {
        caseChargeStatus == ChargeStatus.CHARGING -> MaterialTheme.colorScheme.secondary
        connectionPhase == ConnectionPhase.READY -> MaterialTheme.colorScheme.primary
        connectionPhase == ConnectionPhase.BLE_NEARBY -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    }
    val ledColor by animateColorAsState(
        targetValue = ledTarget,
        animationSpec = ApodsMotion.colorFade(reducedMotion),
        label = "caseLed"
    )
    val inEarRingColor by animateColorAsState(
        targetValue = if (connectionPhase == ConnectionPhase.READY) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.secondary
        },
        animationSpec = ApodsMotion.colorFade(reducedMotion),
        label = "inEarRing"
    )
    val budOutlineColor = if (isDark) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.30f)
    } else {
        Color(0xFF64748B).copy(alpha = 0.45f)
    }
    val caseOutlineColor = if (isDark) {
        MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    } else {
        Color(0xFF64748B).copy(alpha = 0.45f)
    }

    Spacer(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .semantics {
                contentDescription = "AirPods Pro 3 artwork, lid ${if (lidOpen) "open" else "closed"}"
            }
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }
                val cx = size.width * 0.5f
                val cy = size.height * 0.52f
                val unit = size.minDimension
                val hoverAmplitudePx = 2.dp.toPx()
                val outlineStroke = Stroke(width = (unit * 0.011f).coerceAtLeast(1.2f))
                val seamStroke = Stroke(width = (unit * 0.014f).coerceAtLeast(1.4f), cap = StrokeCap.Round)
                val rimStroke = Stroke(width = (unit * 0.008f).coerceAtLeast(1f), cap = StrokeCap.Round)
                val sensorRingStroke = Stroke(width = (unit * 0.014f).coerceAtLeast(1.5f))
                val shadowTint = if (isDark) Color.Black.copy(alpha = 0.48f) else Color(0xFF0F172A).copy(alpha = 0.16f)

                val backdropCenter = Offset(cx, cy)
                val backdropRadius = (unit * 0.50f).coerceAtLeast(1f)
                val lightStudioBackdropBrush = if (!isDark) {
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to Color(0xFFE6ECF5).copy(alpha = 0.55f),
                            0.62f to Color(0xFFE6ECF5).copy(alpha = 0.42f),
                            1.0f to Color.Transparent
                        ),
                        center = backdropCenter,
                        radius = backdropRadius
                    )
                } else {
                    null
                }

                val ambientGlowBrush = Brush.radialGradient(
                    colors = listOf(
                        accentGlow.copy(alpha = if (isDark) 0.24f else 0.16f),
                        accentGlow.copy(alpha = 0.05f),
                        Color.Transparent
                    ),
                    center = Offset(cx, cy),
                    radius = (unit * 0.92f).coerceAtLeast(1f)
                )

                val leftBudCache = buildBudCache(
                    centerX = cx - unit * 0.58f,
                    topY = cy - unit * 0.34f,
                    unit = unit,
                    isLeft = true,
                    isActive = leftActive,
                    shadowTint = shadowTint
                )
                val rightBudCache = buildBudCache(
                    centerX = cx + unit * 0.58f,
                    topY = cy - unit * 0.34f,
                    unit = unit,
                    isLeft = false,
                    isActive = rightActive,
                    shadowTint = shadowTint
                )
                val caseCache = buildCaseCache(
                    centerX = cx,
                    centerY = cy + unit * 0.05f,
                    unit = unit,
                    ledColor = ledColor,
                    shadowTint = shadowTint
                )

                onDrawBehind {
                    if (lightStudioBackdropBrush != null) {
                        scale(scaleX = 1.75f, scaleY = 1f, pivot = backdropCenter) {
                            drawCircle(
                                brush = lightStudioBackdropBrush,
                                radius = backdropRadius,
                                center = backdropCenter
                            )
                        }
                    }
                    drawRect(brush = ambientGlowBrush)

                    val hoverOffsetY = hoverAmplitudePx * hoverPhase.value
                    drawSculptedBud(
                        cache = leftBudCache,
                        hoverY = if (leftInEar) hoverOffsetY else 0f,
                        inEar = leftInEar,
                        inEarRingColor = inEarRingColor,
                        outlineColor = budOutlineColor,
                        outlineStroke = outlineStroke,
                        rimStroke = rimStroke,
                        sensorRingStroke = sensorRingStroke
                    )
                    drawSculptedBud(
                        cache = rightBudCache,
                        hoverY = if (rightInEar) hoverOffsetY else 0f,
                        inEar = rightInEar,
                        inEarRingColor = inEarRingColor,
                        outlineColor = budOutlineColor,
                        outlineStroke = outlineStroke,
                        rimStroke = rimStroke,
                        sensorRingStroke = sensorRingStroke
                    )

                    drawSculptedCase(
                        cache = caseCache,
                        openFraction = lidProgress.value,
                        ledColor = ledColor,
                        outlineColor = caseOutlineColor,
                        outlineStroke = outlineStroke,
                        seamStroke = seamStroke
                    )
                }
            }
    )
}

private fun buildBudCache(
    centerX: Float,
    topY: Float,
    unit: Float,
    isLeft: Boolean,
    isActive: Boolean,
    shadowTint: Color
): BudRenderCache {
    val alpha = if (isActive) 1f else 0.44f
    val dir = if (isLeft) -1f else 1f
    val headRadius = unit * 0.168f
    val headCenter = Offset(centerX, topY + headRadius)

    val stemWidth = unit * 0.088f
    val stemHeight = unit * 0.43f
    val stemLeft = centerX - (stemWidth * 0.5f) - dir * headRadius * 0.12f
    val stemTop = headCenter.y + headRadius * 0.40f
    val capWidth = stemWidth * 0.78f
    val capLeft = stemLeft + stemWidth * 0.11f
    val capHeight = unit * 0.036f
    val capTop = stemTop + stemHeight - capHeight * 1.15f

    val tipCenter = Offset(headCenter.x - dir * headRadius * 0.86f, headCenter.y - headRadius * 0.04f)
    val tipSize = Size(headRadius * 0.94f, headRadius * 0.90f)
    val tipTopLeft = Offset(tipCenter.x - tipSize.width * 0.54f, tipCenter.y - tipSize.height * 0.5f)
    val boreSize = Size(tipSize.width * 0.44f, tipSize.height * 0.52f)
    val boreTopLeft = Offset(
        tipCenter.x - dir * tipSize.width * 0.18f - boreSize.width * 0.5f,
        tipCenter.y - boreSize.height * 0.5f
    )

    val ventCenter = Offset(headCenter.x + dir * headRadius * 0.28f, headCenter.y - headRadius * 0.22f)
    val ventW = unit * 0.048f
    val ventH = unit * 0.094f
    val ventTopLeft = Offset(ventCenter.x - ventW * 0.5f, ventCenter.y - ventH * 0.5f)

    val sensorCenter = Offset(headCenter.x - dir * headRadius * 0.16f, headCenter.y + headRadius * 0.30f)
    val shadowCenter = Offset(stemLeft + stemWidth * 0.5f, stemTop + stemHeight + unit * 0.055f)
    val shadowRadius = stemWidth * 1.45f

    return BudRenderCache(
        alpha = alpha,
        dir = dir,
        stemTopLeft = Offset(stemLeft, stemTop),
        stemSize = Size(stemWidth, stemHeight),
        stemCorner = CornerRadius(stemWidth * 0.48f, stemWidth * 0.48f),
        stemBrush = Brush.horizontalGradient(
            colors = listOf(
                ApodsColors.PodCeramicShadow.copy(alpha = alpha),
                ApodsColors.PodCeramicHighlight.copy(alpha = alpha),
                ApodsColors.PodCeramicMid.copy(alpha = alpha),
                ApodsColors.PodCeramicShadow.copy(alpha = alpha)
            ),
            startX = stemLeft,
            endX = stemLeft + stemWidth
        ),
        stemRimStart = Offset(stemLeft + stemWidth * 0.26f, stemTop + unit * 0.04f),
        stemRimEnd = Offset(stemLeft + stemWidth * 0.26f, stemTop + stemHeight - unit * 0.07f),
        capTopLeft = Offset(capLeft, capTop),
        capSize = Size(capWidth, capHeight),
        capCorner = CornerRadius(unit * 0.018f, unit * 0.018f),
        capBrush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFF7B8797).copy(alpha = alpha),
                Color(0xFFE7EDF6).copy(alpha = alpha),
                Color(0xFF687383).copy(alpha = alpha)
            ),
            startX = capLeft,
            endX = capLeft + capWidth
        ),
        tipCenter = tipCenter,
        tipTopLeft = tipTopLeft,
        tipSize = tipSize,
        tipBrush = Brush.radialGradient(
            colors = listOf(
                Color(0xFFFFFFFF).copy(alpha = 0.94f * alpha),
                Color(0xFFDAE2EE).copy(alpha = 0.90f * alpha),
                Color(0xFFB8C4D5).copy(alpha = 0.88f * alpha)
            ),
            center = Offset(tipCenter.x, tipCenter.y - tipSize.height * 0.22f),
            radius = (headRadius * 0.82f).coerceAtLeast(1f)
        ),
        boreTopLeft = boreTopLeft,
        boreSize = boreSize,
        headCenter = headCenter,
        headRadius = headRadius,
        headBrush = Brush.radialGradient(
            colors = listOf(
                ApodsColors.PodCeramicHighlight.copy(alpha = alpha),
                ApodsColors.PodCeramicMid.copy(alpha = alpha),
                ApodsColors.PodCeramicShadow.copy(alpha = alpha)
            ),
            center = Offset(headCenter.x - dir * headRadius * 0.28f, headCenter.y - headRadius * 0.30f),
            radius = (headRadius * 1.48f).coerceAtLeast(1f)
        ),
        ventTopLeft = ventTopLeft,
        ventSize = Size(ventW, ventH),
        ventCorner = CornerRadius(ventW * 0.5f, ventW * 0.5f),
        ventRimStart = Offset(ventTopLeft.x + ventW * 0.22f, ventTopLeft.y + unit * 0.008f),
        ventRimEnd = Offset(ventTopLeft.x + ventW * 0.78f, ventTopLeft.y + unit * 0.008f),
        sensorCenter = sensorCenter,
        sensorRadius = unit * 0.024f,
        shadowCenter = shadowCenter,
        shadowRadius = shadowRadius,
        shadowBrush = Brush.radialGradient(
            colors = listOf(shadowTint.copy(alpha = shadowTint.alpha * alpha), Color.Transparent),
            center = shadowCenter,
            radius = shadowRadius.coerceAtLeast(1f)
        )
    )
}

private fun buildCaseCache(
    centerX: Float,
    centerY: Float,
    unit: Float,
    ledColor: Color,
    shadowTint: Color
): CaseRenderCache {
    val caseW = unit * 0.66f
    val caseH = unit * 0.55f
    val left = centerX - caseW * 0.5f
    val top = centerY - caseH * 0.5f
    val corner = CornerRadius(unit * 0.145f, unit * 0.145f)

    val hingeW = caseW * 0.44f
    val hingeLeft = centerX - hingeW * 0.5f
    val hingeTop = top + caseH * 0.255f
    val hingeH = unit * 0.042f

    val wellSize = Size(caseW * 0.24f, caseH * 0.12f)
    val ledCenter = Offset(centerX, top + caseH * 0.57f)
    val ledGlowRadius = unit * 0.095f
    val shadowCenter = Offset(centerX, top + caseH + unit * 0.048f)
    val shadowRadius = caseW * 0.56f

    return CaseRenderCache(
        left = left,
        top = top,
        caseW = caseW,
        caseH = caseH,
        corner = corner,
        bodyBrush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFFC9D2DF),
                Color(0xFFFDFEFF),
                Color(0xFFEDF2F8),
                Color(0xFFBFC9D7)
            ),
            startX = left,
            endX = left + caseW
        ),
        lidBrush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFFD0D9E6),
                Color(0xFFFFFFFF),
                Color(0xFFF2F6FB),
                Color(0xFFC4CEDC)
            ),
            startX = left,
            endX = left + caseW
        ),
        hingeTopLeft = Offset(hingeLeft, hingeTop),
        hingeSize = Size(hingeW, hingeH),
        hingeCorner = CornerRadius(unit * 0.02f, unit * 0.02f),
        hingeBrush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFF7B8697),
                Color(0xFFE3E9F2),
                Color(0xFF697485)
            ),
            startX = hingeLeft,
            endX = hingeLeft + hingeW
        ),
        cavityTopLeft = Offset(left + caseW * 0.09f, top + caseH * 0.23f),
        cavitySize = Size(caseW * 0.82f, caseH * 0.17f),
        cavityCorner = CornerRadius(unit * 0.065f, unit * 0.065f),
        leftWellTopLeft = Offset(left + caseW * 0.18f, top + caseH * 0.255f),
        rightWellTopLeft = Offset(left + caseW * 0.58f, top + caseH * 0.255f),
        wellSize = wellSize,
        seamStart = Offset(left + unit * 0.028f, top + caseH * 0.31f),
        seamEnd = Offset(left + caseW - unit * 0.028f, top + caseH * 0.31f),
        ledCenter = ledCenter,
        ledRadius = unit * 0.024f,
        ledGlowRadius = ledGlowRadius,
        ledGlowBrush = Brush.radialGradient(
            colors = listOf(
                ledColor.copy(alpha = 0.65f),
                ledColor.copy(alpha = 0.16f),
                Color.Transparent
            ),
            center = ledCenter,
            radius = ledGlowRadius.coerceAtLeast(1f)
        ),
        shadowCenter = shadowCenter,
        shadowRadius = shadowRadius,
        shadowBrush = Brush.radialGradient(
            colors = listOf(shadowTint, Color.Transparent),
            center = shadowCenter,
            radius = shadowRadius.coerceAtLeast(1f)
        )
    )
}

private fun DrawScope.drawSculptedBud(
    cache: BudRenderCache,
    hoverY: Float,
    inEar: Boolean,
    inEarRingColor: Color,
    outlineColor: Color,
    outlineStroke: Stroke,
    rimStroke: Stroke,
    sensorRingStroke: Stroke
) {
    // Contact shadow stays anchored on the studio surface while bud floats slightly
    scale(scaleX = 1f, scaleY = 0.28f, pivot = cache.shadowCenter) {
        drawCircle(
            brush = cache.shadowBrush,
            radius = cache.shadowRadius,
            center = cache.shadowCenter
        )
    }

    translate(left = 0f, top = hoverY) {
        // Sculpted 3D stem
        drawRoundRect(
            brush = cache.stemBrush,
            topLeft = cache.stemTopLeft,
            size = cache.stemSize,
            cornerRadius = cache.stemCorner
        )
        drawLine(
            color = Color.White.copy(alpha = 0.45f * cache.alpha),
            start = cache.stemRimStart,
            end = cache.stemRimEnd,
            strokeWidth = rimStroke.width,
            cap = StrokeCap.Round
        )

        // Metallic bottom contact cap
        drawRoundRect(
            brush = cache.capBrush,
            topLeft = cache.capTopLeft,
            size = cache.capSize,
            cornerRadius = cache.capCorner
        )

        // Silicone ear tip + acoustic bore
        rotate(degrees = cache.dir * 16f, pivot = cache.tipCenter) {
            drawOval(
                brush = cache.tipBrush,
                topLeft = cache.tipTopLeft,
                size = cache.tipSize
            )
            drawOval(
                color = Color(0xFF171C26).copy(alpha = 0.72f * cache.alpha),
                topLeft = cache.boreTopLeft,
                size = cache.boreSize
            )
        }

        // Sculpted spherical ceramic acoustic head
        drawCircle(
            brush = cache.headBrush,
            radius = cache.headRadius,
            center = cache.headCenter
        )
        drawCircle(
            color = outlineColor.copy(alpha = outlineColor.alpha * cache.alpha),
            radius = cache.headRadius,
            center = cache.headCenter,
            style = outlineStroke
        )

        // Recessed micro-mesh acoustic vent grille with highlight rim
        drawRoundRect(
            color = Color(0xFF141A24).copy(alpha = 0.88f * cache.alpha),
            topLeft = cache.ventTopLeft,
            size = cache.ventSize,
            cornerRadius = cache.ventCorner
        )
        drawLine(
            color = Color.White.copy(alpha = 0.32f * cache.alpha),
            start = cache.ventRimStart,
            end = cache.ventRimEnd,
            strokeWidth = rimStroke.width
        )

        // Glowing in-ear optical / capacitive indicator ring
        if (inEar) {
            if (inEarRingColor.luminance() > LIGHT_LED_LUMINANCE) {
                // A white or silver light would vanish on the white bud: give it a fine dark rim.
                drawCircle(
                    color = Color.Black.copy(alpha = 0.22f),
                    radius = cache.sensorRadius,
                    center = cache.sensorCenter,
                    style = Stroke(width = sensorRingStroke.width * 2.2f)
                )
            }
            drawCircle(
                color = inEarRingColor.copy(alpha = 0.26f),
                radius = cache.sensorRadius * 2.1f,
                center = cache.sensorCenter
            )
            drawCircle(
                color = inEarRingColor.copy(alpha = 0.95f),
                radius = cache.sensorRadius,
                center = cache.sensorCenter,
                style = sensorRingStroke
            )
        }
    }
}

private fun DrawScope.drawSculptedCase(
    cache: CaseRenderCache,
    openFraction: Float,
    ledColor: Color,
    outlineColor: Color,
    outlineStroke: Stroke,
    seamStroke: Stroke
) {
    // Contact shadow underneath charging case
    scale(scaleX = 1f, scaleY = 0.25f, pivot = cache.shadowCenter) {
        drawCircle(
            brush = cache.shadowBrush,
            radius = cache.shadowRadius,
            center = cache.shadowCenter
        )
    }

    // Lower charging case body
    val bodyTop = cache.top + cache.caseH * 0.28f
    val bodySize = Size(cache.caseW, cache.caseH * 0.72f)
    drawRoundRect(
        brush = cache.bodyBrush,
        topLeft = Offset(cache.left, bodyTop),
        size = bodySize,
        cornerRadius = cache.corner
    )
    drawRoundRect(
        color = outlineColor,
        topLeft = Offset(cache.left, bodyTop),
        size = bodySize,
        cornerRadius = cache.corner,
        style = outlineStroke
    )

    // Metallic rear hinge accent
    drawRoundRect(
        brush = cache.hingeBrush,
        topLeft = cache.hingeTopLeft,
        size = cache.hingeSize,
        cornerRadius = cache.hingeCorner
    )

    // Inner dark cavity & left/right bud wells when lid lifts
    val cavityAlpha = openFraction.coerceIn(0f, 1f)
    if (cavityAlpha > 0.03f) {
        drawRoundRect(
            color = ApodsColors.CaseInteriorDark.copy(alpha = cavityAlpha),
            topLeft = cache.cavityTopLeft,
            size = cache.cavitySize,
            cornerRadius = cache.cavityCorner
        )
        drawOval(
            color = Color(0xFF07090E).copy(alpha = cavityAlpha * 0.9f),
            topLeft = cache.leftWellTopLeft,
            size = cache.wellSize
        )
        drawOval(
            color = Color(0xFF07090E).copy(alpha = cavityAlpha * 0.9f),
            topLeft = cache.rightWellTopLeft,
            size = cache.wellSize
        )
    }

    // Animated lid shifting upward and tilting back with openFraction
    val lidOffsetY = -openFraction * cache.caseH * 0.24f
    val lidScaleY = (1f - openFraction * 0.22f).coerceAtLeast(0.6f)
    val lidH = cache.caseH * 0.34f * lidScaleY
    val lidTop = cache.top + lidOffsetY
    val lidSize = Size(cache.caseW, lidH)
    drawRoundRect(
        brush = cache.lidBrush,
        topLeft = Offset(cache.left, lidTop),
        size = lidSize,
        cornerRadius = cache.corner
    )
    drawRoundRect(
        color = outlineColor,
        topLeft = Offset(cache.left, lidTop),
        size = lidSize,
        cornerRadius = cache.corner,
        style = outlineStroke
    )

    // Crisp lid seam shadow when closed
    if (openFraction < 0.15f) {
        drawLine(
            color = Color(0xFF9AA5B7).copy(alpha = 0.65f * (1f - openFraction / 0.15f)),
            start = cache.seamStart,
            end = cache.seamEnd,
            strokeWidth = seamStroke.width
        )
    }

    // Luminous front status LED with soft radial glow halo
    drawCircle(
        brush = cache.ledGlowBrush,
        radius = cache.ledGlowRadius,
        center = cache.ledCenter
    )
    if (ledColor.luminance() > LIGHT_LED_LUMINANCE) {
        drawCircle(
            color = Color.Black.copy(alpha = 0.28f),
            radius = cache.ledRadius * 1.45f,
            center = cache.ledCenter
        )
    }
    drawCircle(
        color = ledColor,
        radius = cache.ledRadius,
        center = cache.ledCenter
    )
}

/** Lights brighter than this get a dark rim so they still read on white ceramic. */
private const val LIGHT_LED_LUMINANCE = 0.6f

/**
 * The colour of the glow around the AirPods: the theme's accent when connected and its second
 * accent when they are only nearby. Connecting stays amber, because it is a warning. Changes fade.
 */
@Composable
fun apodsDeviceGlowColor(phase: ConnectionPhase): Color {
    val target = when (phase) {
        ConnectionPhase.READY -> MaterialTheme.colorScheme.primary
        ConnectionPhase.BLE_NEARBY -> MaterialTheme.colorScheme.secondary
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> apodsSemanticAmber()
        ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val color by animateColorAsState(
        targetValue = target,
        animationSpec = ApodsMotion.colorFade(LocalReducedMotion.current),
        label = "deviceGlow"
    )
    return color
}
