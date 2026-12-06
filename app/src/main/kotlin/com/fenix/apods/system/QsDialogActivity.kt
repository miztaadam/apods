package com.fenix.apods.system

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.MainActivity
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.ui.components.BatteryRingsCard
import com.fenix.apods.ui.components.ListeningModeBar
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.ApodsTheme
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

        setContent {
            ApodsTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val snapshot = uiState.snapshot
                val isReady = snapshot.connectionPhase == ConnectionPhase.READY

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.45f))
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
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.background,
                        tonalElevation = 6.dp
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = snapshot.targetName,
                                        style = MaterialTheme.typography.titleLarge
                                    )
                                    Text(
                                        text = snapshot.connectionPhase.name.replace('_', ' '),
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
                                    style = MaterialTheme.typography.bodyMedium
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
                                        enabled = !uiState.isConnectInProgress,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Connect")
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
