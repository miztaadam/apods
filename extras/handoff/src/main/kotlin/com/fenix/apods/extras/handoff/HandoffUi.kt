package com.fenix.apods.extras.handoff

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HandoffOnlineGreen = Color(0xFF30D158)
private val HandoffAccentBlue = Color(0xFF0A84FF)
private val HandoffAmber = Color(0xFFFF9F0A)

/**
 * Compact status & quick action pill shown inline at the top of `PodsScreen` (`ExtraSlotId.PEER_HANDOFF_STATUS`).
 */
@Composable
fun PeerHandoffStatusPill(
    coordinator: HandoffCoordinator,
    modifier: Modifier = Modifier
) {
    val state by coordinator.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val primaryPeer = state.peers.firstOrNull()
    val onlinePeer = state.peers.firstOrNull { state.peerStatuses[it.deviceId]?.isOnline == true }
    val activeHolderPeer = state.peers.firstOrNull { state.peerStatuses[it.deviceId]?.holdsAudio == true }
    val activePeerPresence = (activeHolderPeer ?: onlinePeer ?: primaryPeer)?.let { state.peerStatuses[it.deviceId] }

    val dotColor = when {
        state.peers.isEmpty() -> HandoffAccentBlue
        onlinePeer != null -> HandoffOnlineGreen
        else -> HandoffAmber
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
            "Dual-OPPO Auto-Handoff"
    }

    val subline = when {
        state.canUndo ->
            "Tap Move Back to pull audio immediately"
        activePeerPresence?.inVoiceCall == true ->
            "Peer in voice call · media auto-grab paused"
        state.peers.isEmpty() ->
            "Pair CPH2841 ↔ CPH2913 in Settings"
        !state.statusMessage.isNullOrBlank() ->
            state.statusMessage.orEmpty()
        state.handoffEnabled ->
            "Auto-switches on >1.5s media or incoming call"
        else ->
            "Auto-handoff paused · manual Move Here ready"
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    modifier = Modifier.size(9.dp),
                    shape = CircleShape,
                    color = dotColor
                ) {}
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activePeerPresence?.inVoiceCall == true) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                imageVector = Icons.Rounded.PhoneInTalk,
                                contentDescription = "Peer in call",
                                tint = HandoffAmber,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Text(
                        text = subline,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (state.canUndo) {
                FilledTonalButton(
                    onClick = { scope.launch { coordinator.undoLastHandoff() } },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Move Back", style = MaterialTheme.typography.labelMedium)
                }
            } else if (!state.localHoldsAudio && state.peers.isNotEmpty()) {
                FilledTonalButton(
                    onClick = { scope.launch { coordinator.grabManually() } },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Move Here", style = MaterialTheme.typography.labelMedium)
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
    val scope = rememberCoroutineScope()

    var localNameDraft by remember(state.localDeviceName) { mutableStateOf(state.localDeviceName) }
    var advertiseIpDraft by remember(state.advertiseIp) { mutableStateOf(state.advertiseIp) }
    var importUriDraft by remember { mutableStateOf("") }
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

    val hasOnlinePeer = state.peerStatuses.values.any { it.isOnline }
    val badgeColor = when {
        hasOnlinePeer -> HandoffOnlineGreen
        state.peers.isNotEmpty() -> HandoffAmber
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val badgeText = when {
        hasOnlinePeer -> "Peer Online"
        state.peers.isNotEmpty() -> "Paired"
        else -> "Unpaired"
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Devices,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Dual-OPPO Auto-Handoff",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                Surface(
                    shape = CircleShape,
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "HMAC-SHA256 authenticated LAN & Tailscale handoff (${PeerPairingStore.HANDOFF_PORT}) between CPH2841 & CPH2913.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Seamless Media & Call Handoff",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Grabs after 1.5s unmuted media or 0ms on calls; active calls never interrupted",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.handoffEnabled,
                    onCheckedChange = coordinator::setHandoffEnabled
                )
            }

            if (!state.localHoldsAudio || state.canUndo) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { scope.launch { coordinator.grabManually() } },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SwapHoriz,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Move Here")
                    }
                    if (state.canUndo) {
                        OutlinedButton(
                            onClick = { scope.launch { coordinator.undoLastHandoff() } },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Undo,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Move Back")
                        }
                    }
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Text("This Device Identity", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = localNameDraft,
                    onValueChange = { localNameDraft = it },
                    singleLine = true,
                    label = { Text("Device Label") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        coordinator.setLocalDeviceName(localNameDraft)
                        scope.launch {
                            coordinator.refreshPairingUri()
                        }
                    }
                ) {
                    Text("Save")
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
                    label = { Text("Tailscale / LAN IP for QR") },
                    placeholder = { Text("100.x.y.z or LAN IP") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        coordinator.setCustomAdvertiseIp(advertiseIpDraft)
                        scope.launch {
                            coordinator.refreshPairingUri()
                        }
                    }
                ) {
                    Text("Apply")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        showQrCode = !showQrCode
                        if (showQrCode) {
                            scope.launch { coordinator.refreshPairingUri() }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (showQrCode) "Hide QR" else "Show QR")
                }
                OutlinedButton(
                    onClick = {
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
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy URI")
                }
            }

            if (showQrCode) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val bmp = qrBitmap
                    if (bmp != null) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White)
                                .padding(10.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Peer pairing QR code",
                                modifier = Modifier.size(190.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "ID: ${state.localDeviceId.take(8)}…",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(
                            onClick = { scope.launch { coordinator.rotatePairingSecret() } }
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

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Text("Pair Second Phone", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = importUriDraft,
                    onValueChange = { importUriDraft = it },
                    singleLine = true,
                    label = { Text("Paste apods-pair://v1?...") },
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val raw = importUriDraft.trim()
                        if (raw.isEmpty()) return@Button
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                coordinator.importPairingUri(raw)
                            }
                            if (res.isSuccess) {
                                importUriDraft = ""
                            }
                        }
                    },
                    enabled = importUriDraft.isNotBlank()
                ) {
                    Text("Pair")
                }
            }

            if (state.peers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text("Paired Peers", style = MaterialTheme.typography.labelLarge)
                Spacer(modifier = Modifier.height(6.dp))
                state.peers.forEach { peer ->
                    val presence = state.peerStatuses[peer.deviceId]
                    PeerRow(
                        peer = peer,
                        presence = presence,
                        onSaveEndpoint = { newEndpoint ->
                            scope.launch { coordinator.updatePeerTailscaleIp(peer.deviceId, newEndpoint) }
                        },
                        onRemove = {
                            scope.launch { coordinator.removePeer(peer.deviceId) }
                        }
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Text("Ignored Short-Clip Apps", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Audio from these package names will never auto-grab AirPods.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = ignoredPkgDraft,
                    onValueChange = { ignoredPkgDraft = it },
                    singleLine = true,
                    label = { Text("Package name (e.g. com.instagram.android)") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    onClick = {
                        val pkg = ignoredPkgDraft.trim()
                        if (pkg.isNotEmpty()) {
                            coordinator.addIgnoredPackage(pkg)
                            ignoredPkgDraft = ""
                        }
                    },
                    enabled = ignoredPkgDraft.isNotBlank()
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add ignored package")
                }
            }

            val suggestions = remember(state.ignoredPackages) {
                SHORT_CLIP_PRESETS.filter { (_, pkg) -> pkg !in state.ignoredPackages }
            }
            if (suggestions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    suggestions.forEach { (label, pkg) ->
                        OutlinedButton(
                            onClick = { coordinator.addIgnoredPackage(pkg) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("+ $label", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            if (state.ignoredPackages.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    state.ignoredPackages.sorted().forEach { pkg ->
                        InputChip(
                            selected = true,
                            onClick = { coordinator.removeIgnoredPackage(pkg) },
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
            if (!displayStatus.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = displayStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun PeerRow(
    peer: PairedPeer,
    presence: PeerPresence?,
    onSaveEndpoint: (String) -> Unit,
    onRemove: () -> Unit
) {
    val initialEndpoint = remember(peer) {
        peer.tailscaleIp.ifBlank { peer.lanHost }
    }
    var endpointDraft by remember(peer.deviceId, initialEndpoint) {
        mutableStateOf(initialEndpoint)
    }
    val online = presence?.isOnline == true

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        modifier = Modifier.size(8.dp),
                        shape = CircleShape,
                        color = if (online) HandoffOnlineGreen else HandoffAmber
                    ) {}
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(peer.displayName, style = MaterialTheme.typography.titleSmall)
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
                IconButton(onClick = onRemove) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Remove ${peer.displayName}"
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = endpointDraft,
                    onValueChange = { endpointDraft = it },
                    singleLine = true,
                    label = { Text("Tailscale / LAN IP") },
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(onClick = { onSaveEndpoint(endpointDraft) }) {
                    Text("Save IP")
                }
            }
        }
    }
}

private val SHORT_CLIP_PRESETS = listOf(
    "TikTok" to "com.zhiliaoapp.musically",
    "Instagram" to "com.instagram.android",
    "X / Twitter" to "com.twitter.android"
)
