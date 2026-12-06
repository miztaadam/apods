package com.fenix.apods.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.audio.ProfileDriverTier
import com.fenix.apods.engine.store.EarDetectionPolicy
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.AirPodsVectorArt
import com.fenix.apods.ui.components.BatteryRingsCard
import com.fenix.apods.ui.components.ListeningModeBar
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.BondedDeviceItem
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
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
        item(key = "header", contentType = "header") {
            PodsHeaderCard(
                targetName = snapshot.targetName,
                targetMac = snapshot.targetMac,
                phase = snapshot.connectionPhase,
                bleRssiDbm = snapshot.bleRssiDbm,
                tier = snapshot.profileDriverTier,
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
                Card(
                    onClick = onOpenOnboarding,
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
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
                                text = "Finish ColorOS 17 setup",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Text(
                                text = "Grant permissions, Companion pairing & overlay popup",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                            )
                        }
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

        item(key = "hero_art", contentType = "hero") {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                AirPodsVectorArt(
                    lidOpen = snapshot.lidOpen,
                    leftPlacement = snapshot.leftPlacement,
                    rightPlacement = snapshot.rightPlacement,
                    caseChargeStatus = snapshot.caseBattery?.status,
                    connectionPhase = snapshot.connectionPhase,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
        }

        item(key = "battery_rings", contentType = "battery") {
            BatteryRingsCard(
                leftBattery = snapshot.leftBattery,
                rightBattery = snapshot.rightBattery,
                caseBattery = snapshot.caseBattery,
                leftPlacement = snapshot.leftPlacement,
                rightPlacement = snapshot.rightPlacement,
                lidOpen = snapshot.lidOpen
            )
        }

        item(key = "listening_modes", contentType = "listening_modes") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Listening Mode",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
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
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Adaptive Noise Control",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = if (snapshot.listeningMode == ListeningMode.ADAPTIVE) {
                                    "Adjusts noise filtering dynamically"
                                } else {
                                    "Applies when Adaptive mode is active"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "${uiState.adaptiveStrengthSlider}%",
                            style = MaterialTheme.typography.titleMedium.tabular(),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Slider(
                        value = uiState.adaptiveStrengthSlider.toFloat(),
                        onValueChange = { onAdaptiveStrengthChanged(it.roundToInt()) },
                        valueRange = 0f..100f,
                        enabled = isReady
                    )
                }
            }
        }

        item(key = "quick_toggles", contentType = "toggles") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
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
                    Column(modifier = Modifier.padding(vertical = 10.dp)) {
                        Text(
                            text = "Automatic Ear Detection",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            EarDetectionPolicy.entries.forEach { policy ->
                                FilterChip(
                                    selected = uiState.stemAndSettings.earDetectionPolicy == policy,
                                    onClick = { onEarDetectionPolicyChanged(policy) },
                                    label = {
                                        Text(
                                            text = earPolicyLabel(policy),
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PodsHeaderCard(
    targetName: String,
    targetMac: String?,
    phase: ConnectionPhase,
    bleRssiDbm: Int?,
    tier: ProfileDriverTier,
    bondedDevices: List<BondedDeviceItem>,
    isBusy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onSelectBondedDevice: (BondedDeviceItem) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val statusColor = when (phase) {
        ConnectionPhase.READY -> ApodsColors.ReadyGreen
        ConnectionPhase.BLE_NEARBY -> ApodsColors.AccentBlue
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> ApodsColors.WarningAmber
        ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusLabel = when (phase) {
        ConnectionPhase.READY -> "Ready"
        ConnectionPhase.BLE_NEARBY -> "Nearby (BLE)"
        ConnectionPhase.CONNECTING_AUDIO -> "Connecting Audio…"
        ConnectionPhase.CONNECTING_AACP -> "Opening AACP…"
        ConnectionPhase.HANDSHAKING -> "Handshaking…"
        ConnectionPhase.RECONNECTING -> "Reconnecting…"
        ConnectionPhase.DISCONNECTED -> "Disconnected"
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Box {
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = targetName,
                                style = MaterialTheme.typography.headlineSmall
                            )
                            if (bondedDevices.size > 1) {
                                FilledTonalButton(
                                    onClick = { menuExpanded = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Text("Switch", style = MaterialTheme.typography.labelMedium)
                                    Icon(
                                        imageVector = Icons.Rounded.ArrowDropDown,
                                        contentDescription = "Select bonded AirPods"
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
                                        if (device.mac.equals(targetMac, ignoreCase = true)) {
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = statusColor.copy(alpha = 0.16f)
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
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = statusColor
                                )
                            }
                        }
                        if (bleRssiDbm != null) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = "$bleRssiDbm dBm",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        if (phase == ConnectionPhase.READY) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = tierShortLabel(tier),
                                    style = MaterialTheme.typography.labelSmall,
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
                        enabled = !isBusy
                    ) {
                        Text("Disconnect")
                    }
                } else {
                    Button(
                        onClick = onConnect,
                        enabled = !isBusy
                    ) {
                        if (isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(if (isBusy) "Working" else "Connect")
                    }
                }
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
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text = title, style = MaterialTheme.typography.titleSmall)
                if (badge != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.GraphicEq,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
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
