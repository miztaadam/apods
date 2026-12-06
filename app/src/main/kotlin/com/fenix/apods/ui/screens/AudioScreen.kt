package com.fenix.apods.ui.screens

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.Spatializer
import android.provider.Settings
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.HeadphoneAccommodation
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.components.StatusBanner
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.tabular
import com.fenix.apods.viewmodel.ApodsUiState
import com.fenix.apods.viewmodel.CustomEqPreset
import kotlin.math.roundToInt

private val ACCOMMODATION_BAND_LABELS = listOf(
    "250 Hz", "500 Hz", "1 kHz", "2 kHz", "3 kHz", "4 kHz", "6 kHz", "8 kHz"
)

private data class SpatializerStatus(
    val isAvailable: Boolean = false,
    val isEnabled: Boolean = false,
    val isHeadTrackerAvailable: Boolean = false
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AudioScreen(
    uiState: ApodsUiState,
    inlineSlots: Map<ExtraSlotId, ExtraInlineSlot>,
    contentPadding: PaddingValues,
    onCustomEqEnabledChanged: (Boolean) -> Unit,
    onApplyCustomEqPreset: (CustomEqPreset) -> Unit,
    onCustomEqBandsChanged: (low: Int, mid: Int, high: Int) -> Unit,
    onAccommodationTogglesChanged: (mediaEnabled: Boolean, phoneEnabled: Boolean) -> Unit,
    onAccommodationBandChanged: (index: Int, value: Float) -> Unit,
    onResetAccommodationFlat: () -> Unit,
    onApplyAccommodation: () -> Unit,
    onDismissError: () -> Unit,
    onDismissNotice: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isReady = uiState.snapshot.connectionPhase == ConnectionPhase.READY
    val eq = uiState.customEqDraft
    val acc = uiState.accommodationDraft
    val context = LocalContext.current
    val spatializerStatus = rememberSpatializerStatus(context)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!uiState.errorBanner.isNullOrBlank()) {
            item(key = "audio_error", contentType = "banner") {
                StatusBanner(
                    message = uiState.errorBanner,
                    isError = true,
                    onDismiss = onDismissError
                )
            }
        }
        if (!uiState.statusNotice.isNullOrBlank()) {
            item(key = "audio_notice", contentType = "banner") {
                StatusBanner(
                    message = uiState.statusNotice,
                    isError = false,
                    onDismiss = onDismissNotice
                )
            }
        }

        item(key = "custom_eq", contentType = "custom_eq") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("On-Chip 3-Band EQ", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "Stored in AirPods DSP (0x63)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = eq.enabled,
                            onCheckedChange = onCustomEqEnabledChanged,
                            enabled = isReady
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CustomEqPreset.entries.forEach { preset ->
                            val selected = eq.enabled &&
                                eq.low == preset.low &&
                                eq.mid == preset.mid &&
                                eq.high == preset.high
                            FilterChip(
                                selected = selected,
                                onClick = { onApplyCustomEqPreset(preset) },
                                enabled = isReady,
                                label = { Text(preset.label) }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    LabeledIntSlider(
                        label = "Low",
                        value = eq.low,
                        enabled = isReady && eq.enabled,
                        onValueChange = { onCustomEqBandsChanged(it, eq.mid, eq.high) }
                    )
                    LabeledIntSlider(
                        label = "Mid",
                        value = eq.mid,
                        enabled = isReady && eq.enabled,
                        onValueChange = { onCustomEqBandsChanged(eq.low, it, eq.high) }
                    )
                    LabeledIntSlider(
                        label = "High",
                        value = eq.high,
                        enabled = isReady && eq.enabled,
                        onValueChange = { onCustomEqBandsChanged(eq.low, eq.mid, it) }
                    )
                }
            }
        }

        item(key = "headphone_accommodation", contentType = "accommodation") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "8-Band Headphone Accommodation",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Precision 8-band profile (0x53) for Media & Calls",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Apply to Media", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = acc.mediaEnabled,
                            onCheckedChange = { media ->
                                onAccommodationTogglesChanged(media, acc.phoneEnabled)
                            }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Apply to Phone Calls", style = MaterialTheme.typography.bodyMedium)
                        Switch(
                            checked = acc.phoneEnabled,
                            onCheckedChange = { phone ->
                                onAccommodationTogglesChanged(acc.mediaEnabled, phone)
                            }
                        )
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 8.dp),
                        color = MaterialTheme.colorScheme.outlineVariant
                    )

                    for (index in 0 until HeadphoneAccommodation.BAND_COUNT) {
                        val bandValue = acc.eq[index]
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = ACCOMMODATION_BAND_LABELS[index],
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                modifier = Modifier.width(60.dp)
                            )
                            Slider(
                                value = bandValue,
                                onValueChange = { onAccommodationBandChanged(index, it) },
                                valueRange = 0f..100f,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${bandValue.roundToInt()}",
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                modifier = Modifier.width(34.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = onResetAccommodationFlat,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Reset Flat")
                        }
                        Button(
                            onClick = onApplyAccommodation,
                            enabled = isReady,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Save & Apply")
                        }
                    }
                }
            }
        }

        item(key = "spatializer", contentType = "spatializer") {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Android Spatializer", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when {
                                    !spatializerStatus.isAvailable -> "Unavailable on current device audio route"
                                    spatializerStatus.isEnabled -> "Enabled in Android Audio framework"
                                    else -> "Available in Bluetooth device sound settings"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (spatializerStatus.isEnabled) {
                                ApodsColors.ReadyGreen.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        ) {
                            Text(
                                text = when {
                                    !spatializerStatus.isAvailable -> "Unavailable"
                                    spatializerStatus.isEnabled -> "Enabled"
                                    else -> "Off"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (spatializerStatus.isEnabled) {
                                    ApodsColors.ReadyGreen
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                    if (spatializerStatus.isHeadTrackerAvailable) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "OS Head-Tracking hardware reported available",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    ) {
                        Text("Open Bluetooth Audio Settings")
                    }
                }
            }
        }

        val recorderSlot = inlineSlots[ExtraSlotId.HI_RES_RECORDER]
        if (recorderSlot != null) {
            item(key = "hi_res_recorder_slot", contentType = "extra_slot") {
                recorderSlot.content()
            }
        }
    }
}

@Composable
private fun LabeledIntSlider(
    label: String,
    value: Int,
    enabled: Boolean,
    onValueChange: (Int) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.width(48.dp)
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.roundToInt()) },
            valueRange = 0f..100f,
            enabled = enabled,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$value",
            style = MaterialTheme.typography.labelLarge.tabular(),
            modifier = Modifier.width(34.dp)
        )
    }
}

@Composable
private fun rememberSpatializerStatus(context: Context): SpatializerStatus {
    val audioManager = remember(context) {
        context.getSystemService(AudioManager::class.java)
    }
    var status by remember(audioManager) {
        val sp = runCatching { audioManager?.spatializer }.getOrNull()
        mutableStateOf(
            if (sp != null) {
                SpatializerStatus(
                    isAvailable = runCatching { sp.isAvailable }.getOrDefault(false),
                    isEnabled = runCatching { sp.isEnabled }.getOrDefault(false),
                    isHeadTrackerAvailable = runCatching { sp.isHeadTrackerAvailable }.getOrDefault(false)
                )
            } else {
                SpatializerStatus()
            }
        )
    }

    DisposableEffect(audioManager, context) {
        val sp = runCatching { audioManager?.spatializer }.getOrNull()
        if (sp == null) {
            return@DisposableEffect onDispose {}
        }
        val listener = object : Spatializer.OnSpatializerStateChangedListener {
            override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                status = status.copy(isEnabled = enabled)
            }

            override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                status = status.copy(isAvailable = available)
            }
        }
        runCatching {
            sp.addOnSpatializerStateChangedListener(context.mainExecutor, listener)
        }
        onDispose {
            runCatching { sp.removeOnSpatializerStateChangedListener(listener) }
        }
    }

    return status
}
