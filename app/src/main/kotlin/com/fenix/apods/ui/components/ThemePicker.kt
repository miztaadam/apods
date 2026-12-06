package com.fenix.apods.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fenix.apods.ui.theme.ApodsAppearance
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.ApodsThemeStore
import com.fenix.apods.ui.theme.ApodsThemeStyle
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalApodsThemeStyle
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.preview
import com.fenix.apods.ui.theme.rememberApodsAppearance

/** Settings card that lets the user pick one of the app's themes. The choice applies at once. */
@Composable
fun ThemePickerCard(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val current = LocalApodsThemeStyle.current
    val appearance = rememberApodsAppearance()
    // Preview each theme in the mode it would open in. Midnight forces dark on the screen, so while
    // it is selected work the mode out from the choice and the phone instead.
    val previewDark = if (current.alwaysDark) {
        appearance.isDark(isSystemInDarkTheme())
    } else {
        LocalApodsDarkTheme.current
    }
    ApodsCard(modifier = modifier) {
        Column(modifier = Modifier.padding(vertical = 16.dp)) {
            Text(
                text = "Theme",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Text(
                text = current.tagline,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))
            // The tiles share the card's width, so every theme is in view on any phone.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ApodsThemeStyle.entries.forEach { style ->
                    ThemeTile(
                        style = style,
                        selected = style == current,
                        dark = previewDark || style.alwaysDark,
                        onSelect = { ApodsThemeStore.setStyle(context, style) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(modifier = Modifier.height(18.dp))
            Text(
                text = "Mode",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Text(
                text = when {
                    current.alwaysDark -> "${current.displayName} is always dark"
                    appearance == ApodsAppearance.SYSTEM -> "Follows your phone’s light or dark setting"
                    else -> "Always ${appearance.displayName.lowercase()}, whatever your phone is set to"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            Spacer(modifier = Modifier.height(10.dp))
            ApodsSegmentedControl(
                options = ApodsAppearance.entries,
                selected = appearance,
                labelFor = { it.displayName },
                onSelect = { ApodsThemeStore.setAppearance(context, it) },
                enabled = !current.alwaysDark,
                modifier = Modifier.padding(horizontal = 16.dp)
            )
        }
    }
}

@Composable
private fun ThemeTile(
    style: ApodsThemeStyle,
    selected: Boolean,
    dark: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val preview = remember(style, dark, context) { style.preview(context, dark) }
    val haptic = LocalHapticFeedback.current
    val ringColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
        label = "themeTileRing"
    )
    // The tile dips slightly under the finger, like the other buttons in the app.
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isPressed) ApodsMotion.PRESS_SCALE else 1f,
        animationSpec = ApodsMotion.pressSpring(LocalReducedMotion.current),
        label = "themeTileScale"
    )
    val tileShape = RoundedCornerShape(16.dp)
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(tileShape)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = {
                    if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onSelect()
                }
            )
            .padding(vertical = 4.dp, horizontal = 1.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .border(BorderStroke(if (selected) 2.dp else 1.dp, ringColor), tileShape)
                .padding(4.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(preview.background)
        ) {
            // A tiny card with an accent dot and bar, drawn in the theme's own colours.
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(6.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(preview.surface)
                    .padding(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(preview.primary)
                )
                Spacer(modifier = Modifier.height(5.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(preview.secondary)
                )
                Spacer(modifier = Modifier.height(3.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.6f)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(preview.primary.copy(alpha = 0.45f))
                )
            }
            if (selected) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(preview.primary)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = preview.background,
                        modifier = Modifier.size(12.dp)
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        // Names shrink to fit narrow tiles rather than being cut off.
        BasicText(
            text = style.displayName,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                textAlign = TextAlign.Center
            ),
            color = { if (selected) onSurface else onSurfaceVariant },
            maxLines = 1,
            softWrap = false,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp, stepSize = 0.5.sp)
        )
    }
}
