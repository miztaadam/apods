package com.fenix.apods.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.PacketDirection
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.tabular

private enum class PacketFilter(val label: String) {
    ALL("All"),
    TX("TX"),
    RX("RX")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(
    snapshot: ApodsSnapshot,
    packets: List<PacketLogEntry>,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var filter by remember { mutableStateOf(PacketFilter.ALL) }
    val filteredPackets = remember(packets, filter) {
        val base = when (filter) {
            PacketFilter.ALL -> packets
            PacketFilter.TX -> packets.filter { it.direction == PacketDirection.TX }
            PacketFilter.RX -> packets.filter { it.direction == PacketDirection.RX }
        }
        base.asReversed()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("AACP & BLE Diagnostics") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val payload = buildDiagnosticsDump(snapshot, filteredPackets)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Apods Diagnostics", payload))
                            Toast.makeText(context, "Copied ${filteredPackets.size} packets", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "Copy packet log"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 16.dp
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "diag_summary", contentType = "summary") {
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Phase: ${snapshot.connectionPhase.name} · Driver: ${snapshot.profileDriverTier.name}",
                            style = MaterialTheme.typography.labelLarge
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "MAC: ${snapshot.targetMac ?: "None"} · RSSI: ${snapshot.bleRssiDbm?.let { "$it dBm" } ?: "—"} · Ring: ${packets.size}/256",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item(key = "diag_filters", contentType = "filters") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PacketFilter.entries.forEach { option ->
                        FilterChip(
                            selected = filter == option,
                            onClick = { filter = option },
                            label = { Text(option.label) }
                        )
                    }
                }
            }

            if (filteredPackets.isEmpty()) {
                item(key = "diag_empty", contentType = "empty") {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Text(
                            text = "No AACP packets captured yet. Connect AirPods to inspect live TX/RX traffic.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = filteredPackets,
                    key = { idx, item -> "${item.timestampElapsedMs}_${item.direction}_${item.opcodeHex}_$idx" },
                    contentType = { _, _ -> "packet_row" }
                ) { _, entry ->
                    PacketRow(entry)
                }
            }
        }
    }
}

@Composable
private fun PacketRow(entry: PacketLogEntry) {
    val isTx = entry.direction == PacketDirection.TX
    val badgeColor = if (isTx) ApodsColors.AccentBlue else ApodsColors.ReadyGreen
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = entry.direction.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = entry.opcodeHex,
                        style = MaterialTheme.typography.labelMedium.tabular()
                    )
                }
                Text(
                    text = "${entry.timestampElapsedMs} ms",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = entry.rawHex.chunked(2).joinToString(" "),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun buildDiagnosticsDump(snapshot: ApodsSnapshot, packets: List<PacketLogEntry>): String =
    buildString {
        appendLine("Apods Diagnostics")
        appendLine("Phase=${snapshot.connectionPhase} Driver=${snapshot.profileDriverTier} MAC=${snapshot.targetMac} RSSI=${snapshot.bleRssiDbm}")
        appendLine("Mode=${snapshot.listeningMode} Pending=${snapshot.pendingListeningMode}")
        appendLine("--- Packets (${packets.size}) ---")
        for (pkt in packets) {
            appendLine("${pkt.timestampElapsedMs} [${pkt.direction}] op=${pkt.opcodeHex} ${pkt.rawHex}")
        }
    }
