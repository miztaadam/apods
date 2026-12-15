package com.fenix.apods.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.system.PhoneSkinCopy
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.ThemePickerCard
import com.fenix.apods.ui.components.ApodsCard
import com.fenix.apods.ui.components.AppsbyAdamSignoff
import com.fenix.apods.ui.components.ApodsScreenHeader
import com.fenix.apods.ui.components.ApodsSectionLabel
import com.fenix.apods.ui.components.ApodsSegmentedControl
import com.fenix.apods.ui.components.ApodsStudioSlider
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.components.modeLabel
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.MicModeOption
import com.fenix.apods.viewmodel.StemHoldDuration
import com.fenix.apods.viewmodel.StemPressSpeed
import kotlin.math.roundToInt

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
    onSetShowStatusNotification: (Boolean) -> Unit,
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
    val handoffSettingsSlot = inlineSlots[ExtraSlotId.PEER_HANDOFF_SETTINGS]
    val geminiKeySlot = inlineSlots[ExtraSlotId.GEMINI_API_KEY]

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item(key = "settings_header", contentType = "screen_header") {
            ApodsScreenHeader(
                title = "Settings",
                subtitle = PhoneSkinCopy.current.settingsHeaderSubtitle
            )
        }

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

        item(key = "appearance_section_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Appearance")
        }

        item(key = "theme_picker", contentType = "settings_card") {
            ThemePickerCard()
        }

        item(key = "stem_section_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Stem & Call Controls")
        }

        if (!isReady) {
            item(key = "stem_offline_note", contentType = "offline_note") {
                EarbudsOfflineNote(phase = snapshot.connectionPhase)
            }
        }

        item(key = "stem_controls", contentType = "settings_card") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Press & Hold Listening Mode Cycle",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Choose at least 2 modes to cycle when squeezing the stem",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        // Four chips don't fit one line, and three-then-one left
                        // "Adaptive" stranded; an even 2×2 grid reads as one control.
                        maxItemsInEachRow = 2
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
                                shape = RoundedCornerShape(999.dp),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                                    selectedLabelColor = MaterialTheme.colorScheme.primary
                                ),
                                label = {
                                    Text(
                                        text = modeLabel(mode),
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text(
                        text = "Stem Press Speed",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ApodsSegmentedControl(
                        options = StemPressSpeed.entries,
                        selected = settings.pressSpeed,
                        labelFor = { it.label },
                        onSelect = onSetPressSpeed,
                        enabled = isReady
                    )

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Press & Hold Duration",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ApodsSegmentedControl(
                        options = StemHoldDuration.entries,
                        selected = settings.holdDuration,
                        labelFor = { it.label },
                        onSelect = onSetHoldDuration,
                        enabled = isReady
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    SettingsSwitchRow(
                        title = "Touch Swipe Volume",
                        subtitle = "Swipe up or down on the stem to adjust volume",
                        checked = settings.swipeVolumeEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetSwipeVolumeEnabled
                    )
                    if (settings.swipeVolumeEnabled) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Swipe Speed",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        ApodsSegmentedControl(
                            options = StemPressSpeed.entries,
                            selected = settings.swipeVolumeSpeed,
                            labelFor = { it.label },
                            onSelect = onSetSwipeVolumeSpeed,
                            enabled = isReady
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text(
                        text = "Call Controls",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    SettingsSwitchRow(
                        title = "Mute & Unmute on Double Press",
                        subtitle = if (settings.callMutePressTwice) {
                            "Press twice to mute/unmute"
                        } else {
                            "Press once to mute/unmute"
                        },
                        checked = settings.callMutePressTwice,
                        enabled = isReady,
                        onCheckedChange = { muteTwice ->
                            onSetCallControls(muteTwice, settings.callEndPressTwice)
                        }
                    )
                    SettingsSwitchRow(
                        title = "End Call on Double Press",
                        subtitle = if (settings.callEndPressTwice) {
                            "Press twice to end call"
                        } else {
                            "Press once to end call"
                        },
                        checked = settings.callEndPressTwice,
                        enabled = isReady,
                        onCheckedChange = { endTwice ->
                            onSetCallControls(settings.callMutePressTwice, endTwice)
                        }
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    Text(
                        text = "Microphone Side",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    ApodsSegmentedControl(
                        options = MicModeOption.entries,
                        selected = settings.micMode,
                        labelFor = { it.label },
                        onSelect = onSetMicMode,
                        enabled = isReady
                    )
                }
            }
        }

        item(key = "safety_section_label", contentType = "section_label") {
            ApodsSectionLabel(text = "Safety & Case Sounds")
        }

        if (!isReady) {
            item(key = "safety_offline_note", contentType = "offline_note") {
                EarbudsOfflineNote(phase = snapshot.connectionPhase)
            }
        }

        item(key = "safety_and_sounds", contentType = "settings_card") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    SettingsSwitchRow(
                        title = "Pause Media When Falling Asleep",
                        subtitle = "Stops playback automatically when sleep is detected",
                        checked = snapshot.sleepDetectionEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetSleepDetection
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Hearing Protection / PPE",
                        // The cap only means something while protection is on; until the
                        // earbuds report it the level reads 0, which looked like "muted".
                        subtitle = if (snapshot.ppeEnabled) {
                            "Loudness capped at ${uiState.ppeCapSlider}%"
                        } else {
                            "Cap maximum loudness"
                        },
                        checked = snapshot.ppeEnabled,
                        enabled = isReady,
                        onCheckedChange = { enabled -> onSetPpe(enabled, uiState.ppeCapSlider) }
                    )
                    if (snapshot.ppeEnabled) {
                        Spacer(modifier = Modifier.height(6.dp))
                        ApodsStudioSlider(
                            title = "Loudness Cap",
                            value = uiState.ppeCapSlider.toFloat(),
                            valueText = "${uiState.ppeCapSlider}%",
                            onValueChange = { onPpeCapChanged(it.roundToInt()) },
                            enabled = isReady
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Optimized Battery Charging",
                        subtitle = "Dynamic end-of-charge preservation",
                        checked = snapshot.dynamicEndOfCharge,
                        enabled = isReady,
                        onCheckedChange = onSetDynamicEndOfCharge
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Allow Off Listening Mode",
                        subtitle = "Show 'Off' option in listening mode switchers",
                        checked = snapshot.allowOffMode,
                        enabled = isReady,
                        onCheckedChange = onSetAllowOffMode
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SettingsSwitchRow(
                        title = "Charging Case Sounds",
                        subtitle = "Play case chimes on connect and charge",
                        checked = settings.inCaseToneEnabled,
                        enabled = isReady,
                        onCheckedChange = onSetInCaseToneEnabled
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    ApodsStudioSlider(
                        title = "Chime Volume",
                        value = settings.chimeVolume.toFloat(),
                        valueText = "${settings.chimeVolume}%",
                        onValueChange = { onChimeVolumeChanged(it.roundToInt()) },
                        enabled = isReady
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    ApodsStudioSlider(
                        title = "Case Tone Volume",
                        value = settings.inCaseToneVolume.toFloat(),
                        valueText = "${settings.inCaseToneVolume}%",
                        onValueChange = { onInCaseToneVolumeChanged(it.roundToInt()) },
                        enabled = isReady
                    )
                }
            }
        }

        item(key = "coloros_section_label", contentType = "section_label") {
            ApodsSectionLabel(text = PhoneSkinCopy.current.settingsSectionLabel)
        }

        item(key = "coloros_reliability", contentType = "settings_card") {
            ApodsCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    SettingsSwitchRow(
                        title = "Auto-Connect on Lid Open / In-Ear",
                        subtitle = if (settings.autoConnectEnabled) "Background BLE scanning active for lid-open auto-connect" else "Off (saves battery) — wakes automatically when AirPods connect",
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
                        title = "Show Status Notification",
                        subtitle = if (settings.showStatusNotification) {
                            "Battery and listening mode on the lock screen and in the shade"
                        } else {
                            "Hidden from the lock screen and status bar; minimised in the shade"
                        },
                        checked = settings.showStatusNotification,
                        enabled = true,
                        onCheckedChange = onSetShowStatusNotification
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

                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = onOpenOnboarding,
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Permissions & CDM",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { openBatteryOptimizationSettings(context) },
                            shape = RoundedCornerShape(999.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Battery Rules",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        if (handoffSettingsSlot != null || geminiKeySlot != null) {
            item(key = "ecosystem_section_label", contentType = "section_label") {
                ApodsSectionLabel(text = "Ecosystem")
            }
        }

        if (handoffSettingsSlot != null) {
            item(key = "peer_handoff_settings_slot", contentType = "extra_slot") {
                handoffSettingsSlot.content()
            }
        }

        if (geminiKeySlot != null) {
            item(key = "gemini_api_key_slot", contentType = "extra_slot") {
                geminiKeySlot.content()
            }
        }

        item(key = "brand_signoff", contentType = "signoff") {
            AppsbyAdamSignoff()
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
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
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
            enabled = enabled,
            // Material's disabled "on" track is onSurface at 12%, which on Midnight's
            // black card is barely distinguishable from "off". A faded version of the
            // enabled "on" colours keeps the state readable while still looking inactive.
            colors = SwitchDefaults.colors(
                disabledCheckedTrackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
                disabledCheckedThumbColor = MaterialTheme.colorScheme.onPrimary,
                disabledCheckedBorderColor = Color.Transparent
            )
        )
    }
}

/**
 * Says why a section's controls are greyed out: they write to the earbuds,
 * so they only work once the AirPods are connected and ready.
 */
@Composable
private fun EarbudsOfflineNote(phase: ConnectionPhase) {
    val connecting = when (phase) {
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> true
        else -> false
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (connecting) {
                    "Connecting to your AirPods. These settings unlock when they're ready."
                } else {
                    "Connect your AirPods to change these settings."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
