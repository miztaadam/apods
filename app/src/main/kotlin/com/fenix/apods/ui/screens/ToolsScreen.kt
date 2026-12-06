package com.fenix.apods.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.DeviceMetadata
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.ExtraToolDestination
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.components.ApodsScreenHeader
import com.fenix.apods.ui.components.ApodsSectionLabel
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.ApodsColors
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

    val featuredTool = registeredTools[ExtraSlotId.LIVE_TRANSLATION]
    val gridRows = remember(registeredTools) {
        listOf(
            ExtraSlotId.HEART_RATE,
            ExtraSlotId.FIND_MY,
            ExtraSlotId.GESTURES_POSTURE,
            ExtraSlotId.CAMERA_REMOTE
        ).mapNotNull { registeredTools[it] }.chunked(2)
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "tools_header", contentType = "screen_header") {
            ApodsScreenHeader(
                title = "Tools",
                subtitle = "AirPods Pro 3 ecosystem & diagnostics"
            )
        }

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

        if (featuredTool != null || gridRows.isNotEmpty()) {
            item(key = "bento_label", contentType = "section_label") {
                ApodsSectionLabel(text = "Pro Capabilities")
            }
        }

        if (featuredTool != null) {
            item(key = "featured_translation", contentType = "featured_tool_card") {
                FeaturedExtraCard(
                    tool = featuredTool,
                    accent = extraToolAccent(featuredTool.id),
                    onClick = { onOpenExtraTool(featuredTool) }
                )
            }
        }

        if (gridRows.isNotEmpty()) {
            items(
                items = gridRows,
                key = { row -> row.joinToString("_") { it.id.name } },
                contentType = { "bento_row" }
            ) { rowTools ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowTools.forEach { tool ->
                        BentoToolCard(
                            tool = tool,
                            accent = extraToolAccent(tool.id),
                            onClick = { onOpenExtraTool(tool) },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                    if (rowTools.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        item(key = "inspector_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Inspector & Identity")
        }

        item(key = "diagnostics_entry", contentType = "action_card") {
            ApodsCard(onClick = onOpenDiagnostics) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SquircleIconBadge(
                        icon = Icons.Rounded.BugReport,
                        accent = MaterialTheme.colorScheme.primary,
                        size = 42.dp
                    )
                    Spacer(modifier = Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Live AACP & BLE Diagnostics",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "TX/RX packet stream inspector",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f))
                    ) {
                        Text(
                            text = "$packetCount / 256",
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Open diagnostics",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item(key = "rename_card", contentType = "rename") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SquircleIconBadge(
                            icon = Icons.Rounded.DriveFileRenameOutline,
                            accent = MaterialTheme.colorScheme.secondary,
                            size = 36.dp
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text("Rename AirPods", style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Updates the Bluetooth name stored on your AirPods. Toggle Bluetooth if Android keeps a cached name.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text("Device Name") },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Button(
                        onClick = { onRenameAirPods(renameText) },
                        enabled = isReady && renameText.isNotBlank(),
                        shape = RoundedCornerShape(999.dp),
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
private fun FeaturedExtraCard(
    tool: ExtraToolDestination,
    accent: Color,
    onClick: () -> Unit
) {
    ApodsCard(onClick = onClick) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawWithCache {
                    if (size.width <= 0f || size.height <= 0f) {
                        return@drawWithCache onDrawBehind {}
                    }
                    val wash = Brush.horizontalGradient(
                        colors = listOf(
                            accent.copy(alpha = 0.16f),
                            accent.copy(alpha = 0.04f),
                            Color.Transparent
                        )
                    )
                    onDrawBehind {
                        drawRect(brush = wash)
                    }
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SquircleIconBadge(
                    icon = tool.icon,
                    accent = accent,
                    size = 46.dp
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = tool.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = accent.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.36f))
                        ) {
                            Text(
                                text = "LIVE",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = accent,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = tool.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = "Open ${tool.title}",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun BentoToolCard(
    tool: ExtraToolDestination,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ApodsCard(
        onClick = onClick,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 15.dp, end = 15.dp, top = 15.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            SquircleIconBadge(
                icon = tool.icon,
                accent = accent,
                size = 42.dp
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = "Open ${tool.title}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Spacer(modifier = Modifier.weight(1f))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 15.dp, end = 15.dp, bottom = 15.dp)
        ) {
            Text(
                text = tool.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = tool.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SquircleIconBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    size: androidx.compose.ui.unit.Dp
) {
    val shape = MaterialTheme.shapes.medium
    Box(
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(accent.copy(alpha = 0.16f))
            .border(1.dp, accent.copy(alpha = 0.35f), shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(size * 0.52f)
        )
    }
}

@Composable
private fun DeviceInfoCard(
    metadata: DeviceMetadata?,
    targetMac: String?,
    onOpenDiagnostics: () -> Unit
) {
    ApodsCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SquircleIconBadge(
                    icon = Icons.Rounded.Info,
                    accent = MaterialTheme.colorScheme.primary,
                    size = 36.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text("Device Info & Firmware", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(modifier = Modifier.height(12.dp))
            if (metadata == null) {
                Text(
                    text = "Connect AirPods over AACP to inspect model number, serials, and firmware versions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!targetMac.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(10.dp))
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
                            modifier = Modifier.padding(vertical = 7.dp),
                            color = MaterialTheme.colorScheme.outlineVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = onOpenDiagnostics,
                shape = RoundedCornerShape(999.dp),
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
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.tabular(),
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
@ReadOnlyComposable
private fun extraToolAccent(id: ExtraSlotId): Color = when (id) {
    ExtraSlotId.HEART_RATE -> ApodsColors.HeartCrimson
    ExtraSlotId.LIVE_TRANSLATION -> ApodsColors.TranslateIndigo
    ExtraSlotId.FIND_MY -> ApodsColors.ReadyGreen
    ExtraSlotId.GESTURES_POSTURE -> ApodsColors.WarningAmber
    ExtraSlotId.CAMERA_REMOTE -> ApodsColors.CameraViolet
    else -> MaterialTheme.colorScheme.primary
}
