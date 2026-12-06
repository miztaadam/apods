package com.fenix.apods.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.components.modeLabel
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.MicModeOption
import com.fenix.apods.viewmodel.StemHoldDuration
import com.fenix.apods.viewmodel.StemPressSpeed
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    uiState: ApodsUiState,
    inlineSlots: Map<ExtraSlotId, ExtraInlineSlot>,
    contentPadding: PaddingValues,
    onSetListeningModeCycle: (Set<ListeningMode>) -> Unit,
    onSetPressSpeed: (StemPressSpeed) -> Unit,
    onSetHoldDuration: (StemHoldDuration) -> Unit,
    onSetSwipeVolumeEnabled: (Boolean) -> Unit,
    onSetSwipeVolumeSpeed: (StemPressSpeed) -> Unit,
    onSetCallControls: (mutePressTwice: Boolean, endPressTwice: Boolean) -> Unit,
    onSetMicMode: (MicModeOption) -> Unit,
    onSetSleepDetection: (Boolean) -> Unit,
    onSetPpe: (enabled: Boolean, capLevel: Int) -> Unit,
    onPpeCapChanged: (Int) -> Unit,
    onSetDynamicEndOfCharge: (Boolean) -> Unit,
    onSetAllowOffMode: (Boolean) -> Unit,
    onChimeVolumeChanged: (Int) -> Unit,
    onSetInCaseToneEnabled: (Boolean) -> Unit,
    onInCaseToneVolumeChanged: (Int) -> Unit,
    onSetAutoConnectEnabled: (Boolean) -> Unit,
    onSetQsTileOpensSheet: (Boolean) -> Unit,
    onSetShizukuFallbackEnabled: (Boolean) -> Unit,
    onOpenOnboarding: () -> Unit,
    onDismissError: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snapshot = uiState.snapshot
    val settings = uiState.stemAndSettings
    val isReady = snapshot.connectionPhase == ConnectionPhase.READY
    val selectedCycleModes = settings.selectedCycleModes()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val checklist = remember(context, resumeTick) { readSetupChecklistStatus(context) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!uiState.errorBanner.isNullOrBlank()) {
            item(key = "settings_error", contentType = "banner") {
                StatusBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissError
                )
            }
        }
        if (!uiState.statusNotice.isNullOrBlank()) {
            item(key = "settings_notice", contentType = "banner") {
                StatusBanner(
                    message = uiState.statusNotice,
                    isError = false,
                    onDismiss = onDismissNotice
                )
            }
        }

        item(key = "stem_controls", contentType = "settings_card") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Stem & Call Controls", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "Press & Hold Listening Mode Cycle (select at least 2)",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        ListeningMode.entries.forEach { mode ->
                            val isSelected = selectedCycleModes.contains(mode)
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    val next = if (isSelected) {
                                        selectedCycleModes - mode
                                    } else {
                                        selectedCycleModes + mode
                                    }
                                    onSetListeningModeCycle(next)
                                },
                                enabled = isReady,
                                label = { Text(modeLabel(mode)) }
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text("Stem Press Speed (0x17)", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StemPressSpeed.entries.forEach { speed ->
                            FilterChip(
                                selected = settings.pressSpeed == speed,
                                onClick = { onSetPressSpeed(speed) },
                                enabled = isReady,
                                label = { Text(speed.label) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text("Press & Hold Duration (0x18)", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StemHoldDuration.entries.forEach { dur ->
                            FilterChip(
                                selected = settings.holdDuration == dur,
                                onClick = { onSetHoldDuration(dur) },
                                enabled = isReady,
                                label = { Text(dur.label) }
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    SettingsSwitchRow(
                        title = "Touch Swipe Volume (0x25)",
                        subtitle = "Swipe up/down on stem to adjust volume",
                        checked = settings.swipeVolumeEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetSwipeVolumeEnabled
                    )
                    if (settings.swipeVolumeEnabled) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StemPressSpeed.entries.forEach { speed ->
                                FilterChip(
                                    selected = settings.swipeVolumeSpeed == speed,
                                    onClick = { onSetSwipeVolumeSpeed(speed) },
                                    enabled = isReady,
                                    label = { Text("Swipe: ${speed.label}") }
                                )
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text("Call Controls (0x24)", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    SettingsSwitchRow(
                        title = "Mute & Unmute on Double Press",
                        subtitle = if (settings.callMutePressTwice) "Press twice to mute/unmute" else "Press once to mute/unmute",
                        checked = settings.callMutePressTwice,
                        enabled = isReady,
                        onCheckedChange = { muteTwice ->
                            onSetCallControls(muteTwice, settings.callEndPressTwice)
                        }
                    )
                    SettingsSwitchRow(
                        title = "End Call on Double Press",
                        subtitle = if (settings.callEndPressTwice) "Press twice to end call" else "Press once to end call",
                        checked = settings.callEndPressTwice,
                        enabled = isReady,
                        onCheckedChange = { endTwice ->
                            onSetCallControls(settings.callMutePressTwice, endTwice)
                        }
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 10.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text("Microphone Side (0x01)", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        MicModeOption.entries.forEach { option ->
                            FilterChip(
                                selected = settings.micMode == option,
                                onClick = { onSetMicMode(option) },
                                enabled = isReady,
                                label = { Text(option.label) }
                            )
                        }
                    }
                }
            }
        }

        item(key = "safety_and_sounds", contentType = "settings_card") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("Safety, Sleep & Case Sounds", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))

                    SettingsSwitchRow(
                        title = "Pause Media When Falling Asleep (0x35)",
                        subtitle = "Stops playback automatically when sleep is detected",
                        checked = snapshot.sleepDetectionEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetSleepDetection
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Hearing Protection / PPE (0x37)",
                        subtitle = "Cap maximum loudness (${uiState.ppeCapSlider}%)",
                        checked = snapshot.ppeEnabled,
                        enabled = isReady,
                        onCheckedChange = { enabled -> onSetPpe(enabled, uiState.ppeCapSlider) }
                    )
                    if (snapshot.ppeEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("PPE Cap", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(68.dp))
                            Slider(
                                value = uiState.ppeCapSlider.toFloat(),
                                onValueChange = { onPpeCapChanged(it.roundToInt()) },
                                valueRange = 0f..100f,
                                enabled = isReady,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${uiState.ppeCapSlider}%",
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                modifier = Modifier.width(40.dp)
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Optimized Battery Charging (0x3B)",
                        subtitle = "Dynamic end-of-charge preservation",
                        checked = snapshot.dynamicEndOfCharge,
                        enabled = isReady,
                        onCheckedChange = onSetDynamicEndOfCharge
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Allow Off Listening Mode (0x34)",
                        subtitle = "Show 'Off' option in listening mode switchers",
                        checked = snapshot.allowOffMode,
                        enabled = isReady,
                        onCheckedChange = onSetAllowOffMode
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Charging Case Sounds (0x31)",
                        subtitle = "Play case chimes on connect/charge",
                        checked = settings.inCaseToneEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetInCaseToneEnabled
                    )

                    Spacer(modifier = Modifier.height(6.dp))
                    VolumeRow(
                        label = "Chime Volume (0x1F)",
                        value = settings.chimeVolume,
                        enabled = isReady,
                        onValueChange = onChimeVolumeChanged
                    )
                    VolumeRow(
                        label = "Case Tone Volume (0x40)",
                        value = settings.inCaseToneVolume,
                        enabled = isReady,
                        onValueChange = onInCaseToneVolumeChanged
                    )
                }
            }
        }

        item(key = "coloros_reliability", contentType = "settings_card") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("ColorOS 17 & Automation", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(6.dp))
                    SettingsSwitchRow(
                        title = "Auto-Connect on Lid Open / In-Ear",
                        subtitle = "Connect A2DP + AACP automatically unless handoff-suppressed",
                        checked = settings.autoConnectEnabled,
                        enabled = true,
                        onCheckedChange = onSetAutoConnectEnabled
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "QS Tile Opens Control Sheet",
                        subtitle = if (settings.qsTileOpensSheet) {
                            "Tapping QS tile opens quick control sheet"
                        } else {
                            "Tapping QS tile cycles listening mode when Ready"
                        },
                        checked = settings.qsTileOpensSheet,
                        enabled = true,
                        onCheckedChange = onSetQsTileOpensSheet
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Opt-In Shizuku Privileged Driver",
                        subtitle = when {
                            checklist.shizukuAuthorized -> "Shizuku running & authorized"
                            checklist.shizukuRunning -> "Shizuku running (permission needed)"
                            else -> "Direct A2DP + CDM active; Shizuku optional"
                        },
                        checked = settings.shizukuFallbackEnabled,
                        enabled = true,
                        onCheckedChange = onSetShizukuFallbackEnabled
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenOnboarding,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Permissions & CDM")
                        }
                        OutlinedButton(
                            onClick = { openBatteryOptimizationSettings(context) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Battery Rules")
                        }
                    }
                }
            }
        }

        val handoffSettingsSlot = inlineSlots[ExtraSlotId.PEER_HANDOFF_SETTINGS]
        if (handoffSettingsSlot != null) {
            item(key = "peer_handoff_settings_slot", contentType = "extra_slot") {
                handoffSettingsSlot.content()
            }
        }

        val geminiKeySlot = inlineSlots[ExtraSlotId.GEMINI_API_KEY]
        if (geminiKeySlot != null) {
            item(key = "gemini_api_key_slot", contentType = "extra_slot") {
                geminiKeySlot.content()
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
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
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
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

@Composable
private fun VolumeRow(
    label: String,
    value: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(
                text = "$value%",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 0f..100f,
            enabled = enabled
        )
    }
}
