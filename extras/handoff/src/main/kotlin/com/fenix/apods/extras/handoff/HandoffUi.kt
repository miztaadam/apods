package com.fenix.apods.extras.handoff

import androidx.compose.runtime.ReadOnlyComposable
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PhoneInTalk
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

private val HandoffOnlineGreen = Color(0xFF30D158)
private val HandoffAccentBlue: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.primary
private val HandoffCyan: Color
    @Composable @ReadOnlyComposable get() = MaterialTheme.colorScheme.secondary
private val HandoffAmber = Color(0xFFFF9F0A)

private sealed interface PeerPingState {
    data object Idle : PeerPingState
    data object Probing : PeerPingState
    data class Reachable(val rttMs: Long) : PeerPingState
    data class Unreachable(val reason: String) : PeerPingState
}

/**
 * Ultra-compact ambient presence bar shown inline at the top of `PodsScreen` (`ExtraSlotId.PEER_HANDOFF_STATUS`).
 */
@Composable
fun PeerHandoffStatusPill(
    coordinator: HandoffCoordinator,
    modifier: Modifier = Modifier
) {
    val state by coordinator.uiState.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val primaryPeer = state.peers.firstOrNull()
    val onlinePeer = state.peers.firstOrNull { state.peerStatuses[it.deviceId]?.isOnline == true }
    val activeHolderPeer = state.peers.firstOrNull { state.peerStatuses[it.deviceId]?.holdsAudio == true }
    val activePeerPresence = (activeHolderPeer ?: onlinePeer ?: primaryPeer)?.let { state.peerStatuses[it.deviceId] }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val onlineGreen = if (isDark) HandoffOnlineGreen else Color(0xFF157A34)
    val offlineAmber = if (isDark) HandoffAmber else Color(0xFFB25E00)
    val accentCyan = HandoffAccentBlue

    val dotColor = when {
        state.peers.isEmpty() -> accentCyan
        onlinePeer != null -> onlineGreen
        else -> offlineAmber
    }

    val headline = when {
        state.canUndo && !state.movedToPeerName.isNullOrBlank() ->
            "Moved to ${state.movedToPeerName}"
        activeHolderPeer != null ->
            "On ${activeHolderPeer.displayName}"
        state.localHoldsAudio && onlinePeer != null ->
            "Here · ${onlinePeer.displayName} Online"
        state.localHoldsAudio ->
            "Active on ${state.localDeviceName}"
        onlinePeer != null ->
            "${onlinePeer.displayName} · Online"
        primaryPeer != null ->
            "${primaryPeer.displayName} · Offline"
        else ->
            "Seamless Audio Handoff"
    }

    val subline = when {
        state.canUndo ->
            "Tap Move Back to pull audio immediately"
        activePeerPresence?.inVoiceCall == true ->
            "Peer in voice call · media auto-grab paused"
        state.peers.isEmpty() ->
            "Pair second phone in Settings"
        !state.statusMessage.isNullOrBlank() ->
            state.statusMessage.orEmpty()
        state.handoffEnabled ->
            "Auto-switches on >1.5s media or calls"
        else ->
            "Auto-handoff paused · Pull Here ready"
    }

    val topSpecular = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    val bottomBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val borderBrush = remember(topSpecular, bottomBorder) {
        Brush.verticalGradient(listOf(topSpecular, bottomBorder))
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderBrush),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(14.dp)
                        .drawWithCache {
                            val haloColor = dotColor.copy(alpha = 0.28f)
                            val haloRadius = size.minDimension * 0.5f
                            val coreRadius = 4.dp.toPx()
                            onDrawBehind {
                                drawCircle(color = haloColor, radius = haloRadius)
                                drawCircle(color = dotColor, radius = coreRadius)
                            }
                        }
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (activePeerPresence?.inVoiceCall == true) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.PhoneInTalk,
                                contentDescription = "Peer in call",
                                tint = offlineAmber,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    Text(
                        text = subline,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (state.canUndo) {
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch { coordinator.undoLastHandoff() }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Move Back", style = MaterialTheme.typography.labelMedium)
                }
            } else if (!state.localHoldsAudio && state.peers.isNotEmpty()) {
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch { coordinator.grabManually() }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("Pull Here", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * Full pairing, Tailscale IP, QR code generator, manual grab/undo, and per-app ignore settings
 * card embedded in `SettingsScreen` (`ExtraSlotId.PEER_HANDOFF_SETTINGS`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HandoffSettingsScreen(
    coordinator: HandoffCoordinator,
    modifier: Modifier = Modifier
) {
    val state by coordinator.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var localNameDraft by remember(state.localDeviceName) { mutableStateOf(state.localDeviceName) }
    var advertiseIpDraft by remember(state.advertiseIp) { mutableStateOf(state.advertiseIp) }
    var importUriDraft by remember { mutableStateOf("") }
    var isPairing by remember { mutableStateOf(false) }
    var ignoredPkgDraft by remember { mutableStateOf("") }
    var showQrCode by remember { mutableStateOf(false) }

    LaunchedEffect(coordinator) {
        coordinator.refreshPairingUri()
    }

    val qrBitmap by produceState<android.graphics.Bitmap?>(
        initialValue = null,
        key1 = state.pairingUri,
        key2 = showQrCode
    ) {
        value = if (showQrCode && state.pairingUri.isNotBlank()) {
            withContext(Dispatchers.Default) {
                generateQrBitmap(state.pairingUri, sizePx = 440)
            }
        } else {
            null
        }
    }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val onlineGreen = if (isDark) HandoffOnlineGreen else Color(0xFF157A34)
    val pairedAmber = if (isDark) HandoffAmber else Color(0xFFB25E00)
    val hasOnlinePeer = state.peerStatuses.values.any { it.isOnline }
    val badgeColor = when {
        hasOnlinePeer -> onlineGreen
        state.peers.isNotEmpty() -> pairedAmber
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeText = when {
        hasOnlinePeer -> "Peer Online"
        state.peers.isNotEmpty() -> "Paired"
        else -> "Unpaired"
    }

    val topSpecular = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    val bottomBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val borderBrush = remember(topSpecular, bottomBorder) {
        Brush.verticalGradient(listOf(topSpecular, bottomBorder))
    }

    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    )

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderBrush),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "CONTINUITY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                        ),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Devices,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Seamless Audio Handoff",
                        style = MaterialTheme.typography.titleMedium,
                        // Wraps rather than truncates: the status badge shares this row.
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = badgeColor.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.30f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = badgeColor,
                            modifier = Modifier.size(6.dp)
                        ) {}
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = badgeColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Encrypted LAN & Tailscale handoff across paired devices.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Text(
                        text = "Port ${PeerPairingStore.HANDOFF_PORT}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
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
                        text = "Seamless Media & Call Handoff",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium
                        )
                    )
                    Text(
                        text = "Grabs after 1.5 s unmuted media or 0 ms on calls; active calls protected",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.handoffEnabled,
                    onCheckedChange = coordinator::setHandoffEnabled
                )
            }

            if (!state.localHoldsAudio || state.canUndo) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch { coordinator.grabManually() }
                        },
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 44.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Pull Here", style = MaterialTheme.typography.labelLarge)
                    }
                    if (state.canUndo) {
                        OutlinedButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { coordinator.undoLastHandoff() }
                            },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 44.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Move Back", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )

            Text(
                text = "THIS DEVICE IDENTITY",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = localNameDraft,
                    onValueChange = { localNameDraft = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = textFieldColors,
                    label = { Text("Device Label") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setLocalDeviceName(localNameDraft)
                        scope.launch {
                            coordinator.refreshPairingUri()
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text("Save", style = MaterialTheme.typography.labelLarge)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = advertiseIpDraft,
                    onValueChange = { advertiseIpDraft = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = textFieldColors,
                    label = { Text("Tailscale / LAN IP for QR") },
                    placeholder = { Text("100.x.y.z or LAN IP") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setCustomAdvertiseIp(advertiseIpDraft)
                        scope.launch {
                            coordinator.refreshPairingUri()
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text("Apply", style = MaterialTheme.typography.labelLarge)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        showQrCode = !showQrCode
                        if (showQrCode) {
                            scope.launch { coordinator.refreshPairingUri() }
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showQrCode) "Hide QR" else "Show QR",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                OutlinedButton(
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        scope.launch {
                            coordinator.refreshPairingUri()
                            val uri = coordinator.uiState.value.pairingUri
                            if (uri.isNotBlank()) {
                                val clipboard = context.getSystemService(ClipboardManager::class.java)
                                val clip = ClipData.newPlainText("Apods Pairing URI", uri).apply {
                                    description.extras = PersistableBundle().apply {
                                        putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                                    }
                                }
                                clipboard?.setPrimaryClip(clip)
                                coordinator.setStatusMessage("Copied pairing URI (contains 256-bit HMAC key)")
                            }
                        }
                    },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy URI", style = MaterialTheme.typography.labelLarge)
                }
            }

            AnimatedVisibility(
                visible = showQrCode,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val bmp = qrBitmap
                        if (bmp != null) {
                            Surface(
                                shape = MaterialTheme.shapes.large,
                                color = Color.White,
                                border = BorderStroke(1.dp, Color(0xFFE3E8F0))
                            ) {
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = "Peer pairing QR code",
                                    modifier = Modifier
                                        .padding(12.dp)
                                        .size(190.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                            ) {
                                Text(
                                    text = "ID: ${state.localDeviceId.take(8)}…",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            TextButton(
                                onClick = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch { coordinator.rotatePairingSecret() }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Rotate Key")
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )

            Text(
                text = "PAIR SECOND PHONE",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = importUriDraft,
                    onValueChange = { importUriDraft = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = textFieldColors,
                    label = { Text("Paste apods-pair://v1?...") },
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val raw = importUriDraft.trim()
                        if (raw.isEmpty() || isPairing) return@Button
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        isPairing = true
                        scope.launch {
                            try {
                                val res = withContext(Dispatchers.IO) {
                                    coordinator.importPairingUri(raw)
                                }
                                if (res.isSuccess) {
                                    importUriDraft = ""
                                }
                            } finally {
                                isPairing = false
                            }
                        }
                    },
                    enabled = !isPairing && importUriDraft.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text("Pair", style = MaterialTheme.typography.labelLarge)
                }
            }

            if (state.peers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "PAIRED DEVICES",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.10.em
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))
                state.peers.forEach { peer ->
                    key(peer.deviceId) {
                        val presence = state.peerStatuses[peer.deviceId]
                        PeerRow(
                            peer = peer,
                            presence = presence,
                            onSaveEndpoint = { newEndpoint ->
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { coordinator.updatePeerTailscaleIp(peer.deviceId, newEndpoint) }
                            },
                            onPingTap = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            },
                            onRemove = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                scope.launch { coordinator.removePeer(peer.deviceId) }
                            }
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 14.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )

            Text(
                text = "IGNORED SHORT-CLIP APPS",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Audio from these package names will never auto-grab AirPods.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = ignoredPkgDraft,
                    onValueChange = { ignoredPkgDraft = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = textFieldColors,
                    label = { Text("Package name (e.g. com.instagram.android)") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        val pkg = ignoredPkgDraft.trim()
                        if (pkg.isNotEmpty()) {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            coordinator.addIgnoredPackage(pkg)
                            ignoredPkgDraft = ""
                        }
                    },
                    enabled = ignoredPkgDraft.isNotBlank(),
                    shape = CircleShape,
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add ignored package")
                }
            }

            val suggestions = remember(state.ignoredPackages) {
                SHORT_CLIP_PRESETS.filter { (_, pkg) -> pkg !in state.ignoredPackages }
            }
            if (suggestions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    suggestions.forEach { (label, pkg) ->
                        OutlinedButton(
                            onClick = { coordinator.addIgnoredPackage(pkg) },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text("+ $label", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (state.ignoredPackages.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    state.ignoredPackages.sorted().forEach { pkg ->
                        InputChip(
                            selected = true,
                            onClick = { coordinator.removeIgnoredPackage(pkg) },
                            shape = CircleShape,
                            label = { Text(pkg, style = MaterialTheme.typography.labelSmall) },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Remove $pkg",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        )
                    }
                }
            }

            val displayStatus = state.statusMessage
            AnimatedVisibility(
                visible = !displayStatus.isNullOrBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Text(
                    text = displayStatus.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isDark) MaterialTheme.colorScheme.primary else Color(0xFF006788),
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeerRow(
    peer: PairedPeer,
    presence: PeerPresence?,
    onSaveEndpoint: (String) -> Unit,
    onPingTap: () -> Unit,
    onRemove: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val initialEndpoint = remember(peer.tailscaleIp, peer.lanHost) {
        peer.tailscaleIp.ifBlank { peer.lanHost }
    }
    var endpointDraft by remember(peer.deviceId, initialEndpoint) {
        mutableStateOf(initialEndpoint)
    }
    var pingState by remember(peer.deviceId) { mutableStateOf<PeerPingState>(PeerPingState.Idle) }
    val online = presence?.isOnline == true
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cyanChipTint = HandoffCyan
    val greenChipTint = if (isDark) HandoffOnlineGreen else Color(0xFF157A34)
    val amberChipTint = if (isDark) HandoffAmber else Color(0xFFB25E00)
    val statusDotColor = if (online) greenChipTint else amberChipTint

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (online) {
                greenChipTint.copy(alpha = 0.28f)
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .drawWithCache {
                                val haloColor = statusDotColor.copy(alpha = 0.28f)
                                val haloRadius = size.minDimension * 0.5f
                                val coreRadius = 3.5.dp.toPx()
                                onDrawBehind {
                                    drawCircle(color = haloColor, radius = haloRadius)
                                    drawCircle(color = statusDotColor, radius = coreRadius)
                                }
                            }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = peer.displayName,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            // Phone names like "Find X9 Ultra (CPH2xxx)" need two lines
                            // beside the Ping and remove buttons.
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(if (online) "Online" else "Offline")
                                if (presence?.holdsAudio == true) append(" · Holding AirPods")
                                if (presence?.inVoiceCall == true) append(" · In Call")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            if (pingState == PeerPingState.Probing) return@FilledTonalButton
                            onPingTap()
                            val targetHost = endpointDraft.trim()
                                .ifBlank { presence?.activeAddress.orEmpty() }
                                .ifBlank { peer.tailscaleIp.ifBlank { peer.lanHost } }
                            if (targetHost.isBlank()) {
                                pingState = PeerPingState.Unreachable("No IP")
                                return@FilledTonalButton
                            }
                            pingState = PeerPingState.Probing
                            scope.launch {
                                pingState = probePeerTcp(targetHost, peer.port)
                            }
                        },
                        enabled = pingState != PeerPingState.Probing,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiTethering,
                            contentDescription = "Test ping ${peer.displayName}",
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = when (val p = pingState) {
                                PeerPingState.Idle -> "Ping"
                                PeerPingState.Probing -> "…"
                                is PeerPingState.Reachable -> "${p.rttMs} ms"
                                is PeerPingState.Unreachable -> p.reason
                            },
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            )
                        )
                    }

                    IconButton(onClick = onRemove) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Remove ${peer.displayName}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            val tailscaleAddr = peer.tailscaleIp
            val lanAddr = peer.lanHost
            val activeAddr = presence?.activeAddress.orEmpty()
            val showAnyTelemetry = tailscaleAddr.isNotBlank() ||
                lanAddr.isNotBlank() ||
                activeAddr.isNotBlank() ||
                pingState != PeerPingState.Idle

            if (showAnyTelemetry) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (tailscaleAddr.isNotBlank()) {
                        EndpointStatusChip(
                            label = "Tailscale · $tailscaleAddr:${peer.port}",
                            tint = cyanChipTint
                        )
                    }
                    if (lanAddr.isNotBlank()) {
                        EndpointStatusChip(
                            label = "LAN · $lanAddr:${peer.port}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (activeAddr.isNotBlank() && activeAddr != tailscaleAddr && activeAddr != lanAddr) {
                        EndpointStatusChip(
                            label = "Live · $activeAddr",
                            tint = greenChipTint
                        )
                    }
                    when (val p = pingState) {
                        is PeerPingState.Reachable -> EndpointStatusChip(
                            label = "Ping · ${p.rttMs} ms",
                            tint = greenChipTint
                        )
                        is PeerPingState.Unreachable -> EndpointStatusChip(
                            label = "Ping · ${p.reason}",
                            tint = amberChipTint
                        )
                        PeerPingState.Probing -> EndpointStatusChip(
                            label = "Pinging…",
                            tint = HandoffAccentBlue
                        )
                        PeerPingState.Idle -> Unit
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = endpointDraft,
                    onValueChange = { endpointDraft = it },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                    ),
                    label = { Text("Tailscale / LAN IP") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = { onSaveEndpoint(endpointDraft) },
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text("Save IP", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun EndpointStatusChip(
    label: String,
    tint: Color
) {
    Surface(
        shape = CircleShape,
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.28f))
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum"
            ),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

private suspend fun probePeerTcp(host: String, port: Int): PeerPingState = withContext(Dispatchers.IO) {
    val startedNs = System.nanoTime()
    try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), 1_500)
        }
        val rttMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
        PeerPingState.Reachable(rttMs)
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        PeerPingState.Unreachable("No reply")
    }
}

private val SHORT_CLIP_PRESETS = listOf(
    "TikTok" to "com.zhiliaoapp.musically",
    "Instagram" to "com.instagram.android",
    "X / Twitter" to "com.twitter.android"
)
