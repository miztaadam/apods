package com.fenix.apods.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalReducedMotion

/**
 * ACK-verified segmented Listening Mode pill bar.
 *
 * Never pretends a mode change succeeded before hardware echo: tapping enters a pending visual
 * state (spinner + accent border) on that pill while keeping the confirmed hardware mode clear.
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

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            modes.forEach { mode ->
                ListeningModePill(
                    mode = mode,
                    isConfirmed = currentMode == mode,
                    isPending = pendingMode == mode,
                    enabled = enabled,
                    onClick = { onSelectMode(mode) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ListeningModePill(
    mode: ListeningMode,
    isConfirmed: Boolean,
    isPending: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val reducedMotion = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (isPressed && enabled) ApodsMotion.PRESS_SCALE else 1f,
        animationSpec = ApodsMotion.pressSpring(reducedMotion),
        label = "pillScale_${mode.name}"
    )

    val containerColor = when {
        isConfirmed && enabled -> MaterialTheme.colorScheme.primary
        isConfirmed -> MaterialTheme.colorScheme.surfaceContainerHigh
        isPending -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = when {
        isConfirmed && enabled -> MaterialTheme.colorScheme.onPrimary
        isConfirmed -> MaterialTheme.colorScheme.onSurface
        isPending -> MaterialTheme.colorScheme.onPrimaryContainer
        enabled -> MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    val border = if (isPending) {
        BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
    } else {
        null
    }

    Surface(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier
            .heightIn(min = 58.dp)
            .graphicsLayer {
                val s = scale.value
                scaleX = s
                scaleY = s
            }
            .semantics {
                role = Role.RadioButton
                selected = isConfirmed
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (isPending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary
                )
            } else {
                Icon(
                    imageVector = modeIcon(mode),
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = modeLabel(mode),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

fun modeLabel(mode: ListeningMode): String = when (mode) {
    ListeningMode.OFF -> "Off"
    ListeningMode.ANC -> "ANC"
    ListeningMode.TRANSPARENCY -> "Transp."
    ListeningMode.ADAPTIVE -> "Adaptive"
}

private fun modeIcon(mode: ListeningMode): ImageVector = when (mode) {
    ListeningMode.OFF -> Icons.AutoMirrored.Rounded.VolumeOff
    ListeningMode.ANC -> Icons.Rounded.NoiseControlOff
    ListeningMode.TRANSPARENCY -> Icons.Rounded.Hearing
    ListeningMode.ADAPTIVE -> Icons.Rounded.AutoAwesome
}
