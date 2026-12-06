package com.fenix.apods.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.ExtraToolDestination
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState

@Composable
fun ToolsScreen(
    uiState: ApodsUiState,
    packetCount: Int,
    registeredTools: Map<ExtraSlotId, ExtraToolDestination>,
    contentPadding: PaddingValues,
    onRenameAirPods: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenExtraTool: (ExtraToolDestination) -> Unit,
    onDismissError: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snapshot = uiState.snapshot
    val isReady = snapshot.connectionPhase == ConnectionPhase.READY
    var renameText by rememberSaveable(snapshot.targetName) { mutableStateOf(snapshot.targetName) }
    val orderedExtras = remember(registeredTools) {
        listOf(
            ExtraSlotId.HEART_RATE,
            ExtraSlotId.LIVE_TRANSLATION,
            ExtraSlotId.FIND_MY,
            ExtraSlotId.GESTURES_POSTURE,
            ExtraSlotId.CAMERA_REMOTE
        ).mapNotNull { registeredTools[it] }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!uiState.errorBanner.isNullOrBlank()) {
            item(key = "tools_error", contentType = "banner") {
                StatusBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissError
                )
            }
        }
        if (!uiState.statusNotice.isNullOrBlank()) {
            item(key = "tools_notice", contentType = "banner") {
                StatusBanner(
                    message = uiState.statusNotice,
                    isError = false,
                    onDismiss = onDismissNotice
                )
            }
        }

        if (orderedExtras.isNotEmpty()) {
            items(
                items = orderedExtras,
                key = { it.id.name },
                contentType = { "extra_tool_card" }
            ) { tool ->
                Card(
                    onClick = { onOpenExtraTool(tool) },
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = tool.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = tool.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = tool.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Open ${tool.title}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item(key = "diagnostics_entry", contentType = "action_card") {
            Card(
                onClick = onOpenDiagnostics,
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live AACP & BLE Diagnostics",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "$packetCount / 256 buffered packets · TX/RX hex inspector",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Open diagnostics",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "rename_card", contentType = "rename") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.DriveFileRenameOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Rename AirPods", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Writes UTF-8 device name over AACP (0x1A). Android's Bluetooth cache may update after toggling Bluetooth.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text("Device Name") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onRenameAirPods(renameText) },
                        enabled = isReady && renameText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Apply Name")
                    }
                }
            }
        }

        item(key = "device_info_card", contentType = "device_info") {
            DeviceInfoCard(
                metadata = snapshot.metadata,
                targetMac = snapshot.targetMac,
                onOpenDiagnostics = onOpenDiagnostics
            )
        }
    }
}

@Composable
private fun DeviceInfoCard(
    metadata: DeviceMetadata?,
    targetMac: String?,
    onOpenDiagnostics: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Device Info & Firmware", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(modifier = Modifier.height(10.dp))
            if (metadata == null) {
                Text(
                    text = "Connect AirPods over AACP to inspect model number, serials, and firmware versions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!targetMac.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    MetadataRow("Bluetooth MAC", targetMac)
                }
            } else {
                val rows = listOf(
                    "Name" to metadata.name,
                    "Model" to metadata.modelNumber,
                    "Manufacturer" to metadata.manufacturer,
                    "Serial Number" to metadata.serialNumber,
                    "Left Serial" to metadata.leftSerialNumber,
                    "Right Serial" to metadata.rightSerialNumber,
                    "Firmware 1" to metadata.firmwareVersion1,
                    "Firmware 2" to metadata.firmwareVersion2,
                    "Hardware Rev" to metadata.hardwareRevision,
                    "Updater ID" to metadata.updaterId,
                    "Version 3" to metadata.version3,
                    "Bluetooth MAC" to targetMac.orEmpty()
                ).filter { it.second.isNotBlank() }

                rows.forEachIndexed { idx, (label, value) ->
                    MetadataRow(label = label, value = value)
                    if (idx < rows.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(vertical = 6.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onOpenDiagnostics,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Packet Log")
            }
        }
    }
}

@Composable
private fun MetadataRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.tabular(),
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
