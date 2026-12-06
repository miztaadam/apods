package com.fenix.apods.system

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.MainActivity
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.ui.components.BatteryRingsCard
import com.fenix.apods.ui.components.ListeningModeBar
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush
import com.fenix.apods.viewmodel.ApodsViewModel

/**
 * Compact bottom-sheet activity launched from the Quick Settings Tile for instant listening mode
 * switching, 1% battery check, and Conversational Awareness toggle over any app.
 */
class QsDialogActivity : ComponentActivity() {

    private val viewModel: ApodsViewModel by viewModels {
        ApodsViewModel.factory(application)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false

        setContent {
            ApodsTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val snapshot = uiState.snapshot
                val isReady = snapshot.connectionPhase == ConnectionPhase.READY
                val isBusy = uiState.isConnectInProgress ||
                    snapshot.connectionPhase == ConnectionPhase.CONNECTING_AUDIO ||
                    snapshot.connectionPhase == ConnectionPhase.CONNECTING_AACP ||
                    snapshot.connectionPhase == ConnectionPhase.HANDSHAKING ||
                    snapshot.connectionPhase == ConnectionPhase.RECONNECTING
                val glowAccent = when (snapshot.connectionPhase) {
                    ConnectionPhase.READY -> ApodsColors.ReadyGreen
                    ConnectionPhase.BLE_NEARBY -> MaterialTheme.colorScheme.primary
                    ConnectionPhase.CONNECTING_AUDIO,
                    ConnectionPhase.CONNECTING_AACP,
                    ConnectionPhase.HANDSHAKING,
                    ConnectionPhase.RECONNECTING -> ApodsColors.WarningAmber
                    ConnectionPhase.DISCONNECTED -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val statusLabel = when (snapshot.connectionPhase) {
                    ConnectionPhase.READY -> "Connected · Ready"
                    ConnectionPhase.BLE_NEARBY -> "Detected nearby"
                    ConnectionPhase.CONNECTING_AUDIO -> "Connecting audio…"
                    ConnectionPhase.CONNECTING_AACP -> "Opening control channel…"
                    ConnectionPhase.HANDSHAKING -> "Handshaking…"
                    ConnectionPhase.RECONNECTING -> "Reconnecting…"
                    ConnectionPhase.DISCONNECTED -> "Standby"
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { finish() }
                        .safeDrawingPadding()
                        .padding(12.dp),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) { /* consume card clicks */ },
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, rememberSpecularBorderBrush()),
                        shadowElevation = 18.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawWithCache {
                                    if (size.width <= 0f || size.height <= 0f) {
                                        return@drawWithCache onDrawBehind {}
                                    }
                                    val wash = Brush.radialGradient(
                                        colors = listOf(glowAccent.copy(alpha = 0.13f), Color.Transparent),
                                        center = Offset(size.width * 0.5f, size.height * 0.20f),
                                        radius = (size.width * 0.72f).coerceAtLeast(1f)
                                    )
                                    onDrawBehind {
                                        drawRect(brush = wash)
                                    }
                                }
                        ) {
                            Column(
                                modifier = Modifier
                                    .verticalScroll(rememberScrollState())
                                    .padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    modifier = Modifier.size(width = 38.dp, height = 4.dp),
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.outline
                                ) {}

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = snapshot.targetName,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { finish() }) {
                                        Icon(Icons.Rounded.Close, contentDescription = "Close")
                                    }
                                }

                                if (!uiState.errorBanner.isNullOrBlank()) {
                                    StatusBanner(
                                        message = uiState.errorBanner,
                                        isError = true,
                                        onDismiss = viewModel::dismissErrorBanner
                                    )
                                }

                                BatteryRingsCard(
                                    leftBattery = snapshot.leftBattery,
                                    rightBattery = snapshot.rightBattery,
                                    caseBattery = snapshot.caseBattery,
                                    caseIsLastKnown = snapshot.caseBatteryIsLastKnown,
                                    leftPlacement = snapshot.leftPlacement,
                                    rightPlacement = snapshot.rightPlacement,
                                    lidOpen = snapshot.lidOpen,
                                    ringSize = 60.dp
                                )

                                ListeningModeBar(
                                    currentMode = snapshot.listeningMode,
                                    pendingMode = uiState.pendingListeningMode,
                                    allowOffMode = snapshot.allowOffMode,
                                    enabled = isReady,
                                    onSelectMode = viewModel::selectListeningMode
                                )

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Conversational Awareness",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 12.dp)
                                    )
                                    Switch(
                                        checked = snapshot.conversationAwarenessEnabled,
                                        onCheckedChange = viewModel::setConversationAwareness,
                                        enabled = isReady
                                    )
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (!isReady) {
                                        Button(
                                            onClick = viewModel::connect,
                                            enabled = !isBusy,
                                            shape = RoundedCornerShape(999.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            if (isBusy) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                            }
                                            Text(if (isBusy) "Connecting…" else "Connect")
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            startActivity(
                                                Intent(this@QsDialogActivity, MainActivity::class.java).apply {
                                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                                }
                                            )
                                            finish()
                                        },
                                        shape = RoundedCornerShape(999.dp),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Open Apods")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
