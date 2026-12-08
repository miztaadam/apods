package com.fenix.apods.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.AutoConnectTraceEntry
import com.fenix.apods.engine.transport.PacketDirection
import com.fenix.apods.engine.transport.PacketLogEntry
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.components.ApodsSegmentedControl
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.apodsSemanticGreen
import com.fenix.apods.ui.theme.tabular
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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
    autoConnectTrace: List<AutoConnectTraceEntry> = emptyList(),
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
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                ),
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
                            if (clipboard != null) {
                                val payload = buildDiagnosticsDump(snapshot, filteredPackets, autoConnectTrace)
                                clipboard.setPrimaryClip(ClipData.newPlainText("Apods Diagnostics", payload))
                                Toast.makeText(context, "Copied ${filteredPackets.size} packets", Toast.LENGTH_SHORT).show()
                            }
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
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item(key = "diag_summary", contentType = "summary") {
                ApodsCard(shape = MaterialTheme.shapes.large) {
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
                ApodsSegmentedControl(
                    options = PacketFilter.entries,
                    selected = filter,
                    labelFor = { it.label },
                    onSelect = { filter = it }
                )
            }

            if (filteredPackets.isEmpty()) {
                item(key = "diag_empty", contentType = "empty") {
                    ApodsCard(shape = MaterialTheme.shapes.large) {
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
                    key = { idx, entry ->
                        val ordinal = filteredPackets.size - 1 - idx
                        "${entry.timestampElapsedMs}_${entry.direction}_${entry.rawHex.hashCode()}_$ordinal"
                    },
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
    val rxGreen = apodsSemanticGreen()
    val badgeColor = if (isTx) MaterialTheme.colorScheme.primary else rxGreen
    ApodsCard(shape = MaterialTheme.shapes.medium) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = badgeColor.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.34f))
                    ) {
                        Text(
                            text = entry.direction.name,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = entry.opcodeHex,
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = "${entry.timestampElapsedMs} ms",
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = entry.rawHex.chunked(2).joinToString(" "),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

internal fun buildDiagnosticsDump(
    snapshot: ApodsSnapshot,
    packets: List<PacketLogEntry>,
    autoConnectTrace: List<AutoConnectTraceEntry> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault()
): String =
    buildString {
        appendLine("Apods Diagnostics")
        appendLine("Phase=${snapshot.connectionPhase} Driver=${snapshot.profileDriverTier} MAC=${snapshot.targetMac} RSSI=${snapshot.bleRssiDbm}")
        appendLine("Mode=${snapshot.listeningMode} Pending=${snapshot.pendingListeningMode}")
        appendLine(
            "Lid=${if (snapshot.lidOpen) "open" else "closed"} HandoffHold=${snapshot.isHandoffSuppressed} " +
                "BLE last seen=${snapshot.bleLastSeenElapsedMs ?: "never"}"
        )
        appendLine("--- Lid & auto-connect (${autoConnectTrace.size}, oldest first) ---")
        for (entry in autoConnectTrace) {
            val time = Instant.ofEpochMilli(entry.wallClockMs).atZone(zone).toLocalTime().format(TRACE_TIME_FORMAT)
            appendLine("$time ${entry.message}")
        }
        appendLine("--- Packets (${packets.size}) ---")
        for (pkt in packets) {
            appendLine("${pkt.timestampElapsedMs} [${pkt.direction}] op=${pkt.opcodeHex} ${pkt.rawHex}")
        }
    }

private val TRACE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
