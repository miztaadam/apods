package com.fenix.apods.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.system.PhoneSkinCopy
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.AirPodsVectorArt
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.components.ApodsSectionLabel
import com.fenix.apods.ui.components.ApodsSegmentedControl
import com.fenix.apods.ui.components.ApodsStudioSlider
import com.fenix.apods.ui.components.BatteryRingsStrip
import com.fenix.apods.ui.components.ListeningModeBar
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.components.apodsDeviceGlowColor
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.apodsSemanticAmber
import com.fenix.apods.ui.theme.apodsSemanticCyan
import com.fenix.apods.ui.theme.apodsSemanticGreen
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.BondedDeviceItem
import kotlin.math.roundToInt

@Composable
fun PodsScreen(
    uiState: ApodsUiState,
    inlineSlots: Map<ExtraSlotId, ExtraInlineSlot>,
    setupComplete: Boolean,
    contentPadding: PaddingValues,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSelectBondedDevice: (BondedDeviceItem) -> Unit,
    onSelectListeningMode: (ListeningMode) -> Unit,
    onAdaptiveStrengthChanged: (Int) -> Unit,
    onConversationAwarenessChanged: (Boolean) -> Unit,
    onPersonalizedVolumeChanged: (Boolean) -> Unit,
    onOneBudAncChanged: (Boolean) -> Unit,
    onEarDetectionPolicyChanged: (EarDetectionPolicy) -> Unit,
    onDismissError: () -> Unit,
    onDismissNotice: () -> Unit,
    onOpenOnboarding: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snapshot = uiState.snapshot
    val isReady = snapshot.connectionPhase == ConnectionPhase.READY
    val isBusy = uiState.isConnectInProgress ||
        snapshot.connectionPhase == ConnectionPhase.CONNECTING_AUDIO ||
        snapshot.connectionPhase == ConnectionPhase.CONNECTING_AACP ||
        snapshot.connectionPhase == ConnectionPhase.HANDSHAKING ||
        snapshot.connectionPhase == ConnectionPhase.RECONNECTING

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "hero_stage", contentType = "hero_stage") {
            UnifiedHeroStageCard(
                snapshot = snapshot,
                bondedDevices = uiState.bondedDevices,
                isBusy = isBusy,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onSelectBondedDevice = onSelectBondedDevice
            )
        }

        if (!uiState.errorBanner.isNullOrBlank()) {
            item(key = "error_banner", contentType = "banner") {
                StatusBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissError
                )
            }
        }

        if (!uiState.statusNotice.isNullOrBlank()) {
            item(key = "status_notice", contentType = "banner") {
                StatusBanner(
                    message = uiState.statusNotice,
                    isError = false,
                    onDismiss = onDismissNotice
                )
            }
        }

        if (!setupComplete) {
            item(key = "setup_callout", contentType = "callout") {
                ApodsCard(
                    onClick = onOpenOnboarding,
                    shape = MaterialTheme.shapes.large,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    borderBrush = Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                        )
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = PhoneSkinCopy.current.setupBannerTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Grant permissions, Companion pairing & overlay popup",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = "Open setup",
                            tint = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }

        val handoffSlot = inlineSlots[ExtraSlotId.PEER_HANDOFF_STATUS]
        if (handoffSlot != null) {
            item(key = "peer_handoff_slot", contentType = "extra_slot") {
                handoffSlot.content()
            }
        }

        item(key = "listening_modes", contentType = "listening_modes") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ApodsSectionLabel(text = "Listening Mode")
                ListeningModeBar(
                    currentMode = snapshot.listeningMode,
                    pendingMode = uiState.pendingListeningMode,
                    allowOffMode = snapshot.allowOffMode,
                    enabled = isReady,
                    onSelectMode = onSelectListeningMode
                )
            }
        }

        item(key = "adaptive_slider", contentType = "slider_card") {
            ApodsCard {
                ApodsStudioSlider(
                    title = "Adaptive Noise Control",
                    subtitle = if (snapshot.listeningMode == ListeningMode.ADAPTIVE) {
                        "Adjusts noise filtering dynamically"
                    } else {
                        "Applies when Adaptive mode is active"
                    },
                    value = uiState.adaptiveStrengthSlider.toFloat(),
                    valueText = "${uiState.adaptiveStrengthSlider}%",
                    onValueChange = { onAdaptiveStrengthChanged(it.roundToInt()) },
                    enabled = isReady,
                    modifier = Modifier.padding(16.dp)
                )
            }
        }

        item(key = "smart_audio_header", contentType = "section_label") {
            ApodsSectionLabel(text = "Smart Audio & Sensors")
        }

        item(key = "quick_toggles", contentType = "toggles") {
            ApodsCard {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    val isDuckingActive = snapshot.conversationAwarenessEnabled &&
                        snapshot.conversationSpeakingLevel in 1..2
                    ToggleRow(
                        title = "Conversational Awareness",
                        subtitle = if (isDuckingActive) {
                            "Speaking detected · Ducking media volume"
                        } else {
                            "Lowers media & boosts voices when you speak"
                        },
                        checked = snapshot.conversationAwarenessEnabled,
                        enabled = isReady,
                        badge = if (isDuckingActive) "Ducking" else null,
                        onCheckedChange = onConversationAwarenessChanged
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        title = "Personalized Volume",
                        subtitle = "Adapts media volume to your environment",
                        checked = snapshot.personalizedVolume,
                        enabled = isReady,
                        onCheckedChange = onPersonalizedVolumeChanged
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToggleRow(
                        title = "Noise Control with One AirPod",
                        subtitle = "Allow ANC when only one bud is worn",
                        checked = snapshot.oneBudAnc,
                        enabled = isReady,
                        onCheckedChange = onOneBudAncChanged
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(modifier = Modifier.padding(top = 12.dp, bottom = 6.dp)) {
                        Text(
                            text = "Automatic Ear Detection",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        ApodsSegmentedControl(
                            options = EarDetectionPolicy.entries,
                            selected = uiState.stemAndSettings.earDetectionPolicy,
                            labelFor = ::earPolicyLabel,
                            onSelect = onEarDetectionPolicyChanged
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnifiedHeroStageCard(
    snapshot: ApodsSnapshot,
    bondedDevices: List<BondedDeviceItem>,
    isBusy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSelectBondedDevice: (BondedDeviceItem) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val isDark = LocalApodsDarkTheme.current
    val semanticGreen = apodsSemanticGreen()
    val semanticAmber = apodsSemanticAmber()
    val phase = snapshot.connectionPhase
    val bleRssiDbm = snapshot.bleRssiDbm
    val reducedMotion = LocalReducedMotion.current
    val statusColor by animateColorAsState(
        targetValue = when (phase) {
            ConnectionPhase.READY -> semanticGreen
            ConnectionPhase.BLE_NEARBY -> MaterialTheme.colorScheme.primary
            ConnectionPhase.CONNECTING_AUDIO,
            ConnectionPhase.CONNECTING_AACP,
            ConnectionPhase.HANDSHAKING,
            ConnectionPhase.RECONNECTING -> semanticAmber
            ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = ApodsMotion.colorFade(reducedMotion),
        label = "statusColor"
    )
    val glowColor = apodsDeviceGlowColor(phase)
    val statusLabel = when (phase) {
        ConnectionPhase.READY -> "Ready · ${tierShortLabel(snapshot.profileDriverTier)}"
        ConnectionPhase.BLE_NEARBY -> if (bleRssiDbm != null) "Nearby · $bleRssiDbm dBm" else "Nearby"
        ConnectionPhase.CONNECTING_AUDIO -> "Connecting Audio…"
        ConnectionPhase.CONNECTING_AACP -> "Opening AACP…"
        ConnectionPhase.HANDSHAKING -> "Handshaking…"
        ConnectionPhase.RECONNECTING -> "Reconnecting…"
        ConnectionPhase.DISCONNECTED -> "Standby"
    }
    val dividerColor = MaterialTheme.colorScheme.outlineVariant

    ApodsCard(shape = MaterialTheme.shapes.extraLarge) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawWithCache {
                    if (size.width <= 0f || size.height <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val studioWash = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = if (isDark) 0.14f else 0.08f),
                            Color.Transparent
                        ),
                        center = Offset(size.width * 0.5f, size.height * 0.34f),
                        radius = (size.width * 0.68f).coerceAtLeast(1f)
                    )
                    onDrawBehind {
                        drawRect(brush = studioWash)
                    }
                }
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Hero Top Control Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Box {
                            val canSwitchDevice = bondedDevices.size > 1
                            Row(
                                modifier = if (canSwitchDevice) {
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .clip(MaterialTheme.shapes.small)
                                        .clickable { menuExpanded = true }
                                        .padding(end = 4.dp)
                                } else {
                                    Modifier
                                },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = snapshot.targetName,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (canSwitchDevice) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.KeyboardArrowDown,
                                            contentDescription = "Select bonded AirPods",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier
                                                .padding(4.dp)
                                                .size(18.dp)
                                        )
                                    }
                                }
                            }
                            DropdownMenu(
                                expanded = menuExpanded,
                                onDismissRequest = { menuExpanded = false }
                            ) {
                                bondedDevices.forEach { device ->
                                    DropdownMenuItem(
                                        text = { Text("${device.name} (${device.mac.takeLast(5)})") },
                                        leadingIcon = {
                                            if (device.mac.equals(snapshot.targetMac, ignoreCase = true)) {
                                                Icon(Icons.Rounded.CheckCircle, contentDescription = null)
                                            } else {
                                                Icon(Icons.Rounded.Bluetooth, contentDescription = null)
                                            }
                                        },
                                        onClick = {
                                            menuExpanded = false
                                            onSelectBondedDevice(device)
                                        }
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = statusColor.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, statusColor.copy(alpha = 0.34f)),
                                modifier = Modifier.align(Alignment.CenterVertically)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Surface(
                                        modifier = Modifier.size(7.dp),
                                        shape = CircleShape,
                                        color = statusColor
                                    ) {}
                                    Spacer(modifier = Modifier.width(6.dp))
                                    // The new state rolls up into the pill, which resizes to fit it.
                                    AnimatedContent(
                                        targetState = statusLabel,
                                        transitionSpec = {
                                            if (reducedMotion) {
                                                fadeIn(tween(90)) togetherWith fadeOut(tween(90))
                                            } else {
                                                (fadeIn(tween(220, delayMillis = 60)) + slideInVertically { it / 2 }) togetherWith
                                                    (fadeOut(tween(120)) + slideOutVertically { -it / 2 }) using
                                                    SizeTransform(clip = false)
                                            }
                                        },
                                        label = "statusLabel"
                                    ) { label ->
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium.tabular(),
                                            fontWeight = FontWeight.SemiBold,
                                            color = statusColor
                                        )
                                    }
                                }
                            }
                            if (phase == ConnectionPhase.READY && bleRssiDbm != null) {
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.align(Alignment.CenterVertically)
                                ) {
                                    Text(
                                        text = "$bleRssiDbm dBm",
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.width(12.dp))
                    if (phase == ConnectionPhase.READY) {
                        OutlinedButton(
                            onClick = onDisconnect,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text(
                                text = "Disconnect",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    } else {
                        Button(
                            onClick = onConnect,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            if (isBusy) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }
                            Text(
                                text = if (isBusy) "Working" else "Connect",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // Sculpted 3D Hardware Artwork
                AirPodsVectorArt(
                    lidOpen = snapshot.lidOpen,
                    leftPlacement = snapshot.leftPlacement,
                    rightPlacement = snapshot.rightPlacement,
                    caseChargeStatus = snapshot.caseBattery?.status,
                    connectionPhase = phase,
                    height = 148.dp,
                    modifier = Modifier.padding(vertical = 4.dp)
                )

                // Hairline gradient divider
                Spacer(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .height(1.dp)
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    dividerColor,
                                    Color.Transparent
                                )
                            )
                        )
                )

                // Inline 3-Column Battery Rings
                BatteryRingsStrip(
                    leftBattery = snapshot.leftBattery,
                    rightBattery = snapshot.rightBattery,
                    caseBattery = snapshot.caseBattery,
                    caseIsLastKnown = snapshot.caseBatteryIsLastKnown,
                    leftPlacement = snapshot.leftPlacement,
                    rightPlacement = snapshot.rightPlacement,
                    lidOpen = snapshot.lidOpen,
                    ringSize = 68.dp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    badge: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (badge != null) {
                    val duckingColor = apodsSemanticCyan()
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = duckingColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, duckingColor.copy(alpha = 0.40f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = duckingColor,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = duckingColor
                            )
                        }
                    }
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

private fun earPolicyLabel(policy: EarDetectionPolicy): String = when (policy) {
    EarDetectionPolicy.PAUSE_ON_SINGLE_REMOVAL -> "Pause on 1"
    EarDetectionPolicy.PAUSE_ON_BOTH_REMOVED -> "Pause on both"
    EarDetectionPolicy.DISABLED -> "Off"
}

private fun tierShortLabel(tier: ProfileDriverTier): String = when (tier) {
    ProfileDriverTier.DIRECT_CDM -> "CDM"
    ProfileDriverTier.DIRECT_A2DP -> "A2DP"
    ProfileDriverTier.SHIZUKU -> "Shizuku"
    ProfileDriverTier.USER_PROMPT_FALLBACK -> "Manual"
}
