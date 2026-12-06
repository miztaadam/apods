package com.fenix.apods.extras.audiopro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import com.fenix.apods.extras.audiopro.translation.LiveTranslationUiState
import com.fenix.apods.extras.audiopro.translation.SUPPORTED_TRANSLATION_LANGUAGES
import com.fenix.apods.extras.audiopro.translation.TranscriptTurn
import com.fenix.apods.extras.audiopro.translation.TranslationBackend
import com.fenix.apods.extras.audiopro.translation.TranslationChannel
import com.fenix.apods.extras.audiopro.translation.TranslationLanguage
import com.fenix.apods.extras.audiopro.translation.TranslationStemTrigger
import kotlinx.coroutines.launch

private val TranslateReadyGreen = Color(0xFF30D158)
private val TranslateAccentBlue = Color(0xFF0A84FF)
private val TranslateWarningAmber = Color(0xFFFF9F0A)
private val TranslateActiveRed = Color(0xFFFF453A)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveTranslationScreen(
    coordinator: LiveTranslationCoordinator,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by coordinator.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var resumeTick by remember { mutableIntStateOf(0) }
    var isActionBusy by remember { mutableStateOf(false) }
    var showMicRationale by remember { mutableStateOf(false) }
    var showMicDeniedDialog by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, coordinator) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumeTick++
                    coordinator.setUiForeground(true)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    coordinator.setUiForeground(false)
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            coordinator.setUiForeground(false)
        }
    }

    val micGranted = remember(context, resumeTick) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun startTranslationSafely() {
        if (isActionBusy) return
        isActionBusy = true
        scope.launch {
            try {
                coordinator.startTranslation(isForeground = true)
            } finally {
                isActionBusy = false
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        resumeTick++
        if (!granted) {
            val activity = context.findActivity()
            if (activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.RECORD_AUDIO
                )
            ) {
                showMicDeniedDialog = true
            }
        }
        startTranslationSafely()
    }

    fun requestStartOrPermission() {
        if (uiState.isActive) {
            if (isActionBusy) return
            isActionBusy = true
            scope.launch {
                try {
                    coordinator.stopTranslation()
                } finally {
                    isActionBusy = false
                }
            }
            return
        }

        if (micGranted) {
            startTranslationSafely()
        } else {
            val activity = context.findActivity()
            if (activity != null && ActivityCompat.shouldShowRequestPermissionRationale(
                    activity,
                    Manifest.permission.RECORD_AUDIO
                )
            ) {
                showMicRationale = true
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = { Text("Live Translation") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    val badgeLabel = when {
                        uiState.isActive && uiState.activeBackend != null -> uiState.activeBackend!!.label
                        else -> "Standby"
                    }
                    Surface(
                        shape = CircleShape,
                        color = if (uiState.isActive) {
                            TranslateReadyGreen.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (uiState.isActive) {
                                TranslateReadyGreen
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = innerPadding.calculateBottomPadding() + 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!uiState.statusMessage.isNullOrBlank()) {
                item(key = "tx_status_banner", contentType = "banner") {
                    TranslationStatusBanner(
                        message = uiState.statusMessage.orEmpty(),
                        onDismiss = coordinator::clearStatusMessage
                    )
                }
            }

            item(key = "tx_controls_hero", contentType = "hero") {
                InterpreterControlsCard(
                    uiState = uiState,
                    micPermissionGranted = micGranted,
                    isActionBusy = isActionBusy,
                    onToggleStartStop = ::requestStartOrPermission,
                    onStartSpeakHold = { scope.launch { coordinator.startSpeaking() } },
                    onStopSpeakHold = { scope.launch { coordinator.stopSpeaking() } },
                    onToggleSpeakTap = {
                        scope.launch {
                            if (uiState.isSpeakingToPhoneSpeaker) {
                                coordinator.stopSpeaking()
                            } else {
                                coordinator.startSpeaking()
                            }
                        }
                    }
                )
            }

            item(key = "tx_settings_card", contentType = "config") {
                TranslationConfigCard(
                    uiState = uiState,
                    onSelectSourceLang = { code ->
                        coordinator.updateConfig { it.copy(sourceLang = code) }
                    },
                    onSelectTargetLang = { code ->
                        coordinator.updateConfig { it.copy(targetLang = code) }
                    },
                    onSwapLanguages = coordinator::swapLanguages,
                    onSelectBackend = { backend ->
                        coordinator.updateConfig { it.copy(backend = backend) }
                    },
                    onToggleTwoWay = { enabled ->
                        coordinator.updateConfig { it.copy(twoWayEnabled = enabled) }
                    },
                    onSelectStemTrigger = coordinator::setStemTrigger
                )
            }

            item(key = "tx_transcript_header", contentType = "header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Live Bilingual Transcript",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "${uiState.turns.size} turns",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (uiState.turns.isEmpty()) {
                item(key = "tx_empty_transcript", contentType = "empty") {
                    Card(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Translate,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Start the interpreter to translate speech in real time",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Nearby voices play translated audio in your AirPods (Transparency mode). Hold to Speak translates your AirPods 64 kHz mic out through the phone speaker.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(
                    items = uiState.turns,
                    key = { it.id },
                    contentType = { "transcript_turn" }
                ) { turn ->
                    TranscriptTurnBubble(turn = turn)
                }
            }
        }
    }

    if (showMicRationale) {
        AlertDialog(
            onDismissRequest = { showMicRationale = false },
            title = { Text("Microphone permission for nearby speech") },
            text = {
                Text(
                    "Phone microphone capture is used ONLY while Live Translation is open on screen so nearby speakers translate cleanly into your AirPods. Background stem triggers automatically use your AirPods 64 kHz mic without the phone microphone."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMicRationale = false
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                ) {
                    Text("Allow Mic")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showMicRationale = false
                        startTranslationSafely()
                    }
                ) {
                    Text("Use AirPods Mic Only")
                }
            }
        )
    }

    if (showMicDeniedDialog) {
        AlertDialog(
            onDismissRequest = { showMicDeniedDialog = false },
            title = { Text("Phone microphone unavailable") },
            text = {
                Text(
                    if (uiState.isActive) {
                        "Live Translation is running with your AirPods 64 kHz mic. Grant Microphone permission in App Info anytime to use the phone microphone for nearby speakers."
                    } else {
                        "Phone mic permission is denied. Connect your AirPods Pro 3 to use AirPods-only mode, or grant Microphone permission in Settings for two-way nearby speech."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showMicDeniedDialog = false
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null)
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    }
                ) {
                    Text("App Info")
                }
            },
            dismissButton = {
                TextButton(onClick = { showMicDeniedDialog = false }) {
                    Text("Continue")
                }
            }
        )
    }
}

@Composable
private fun TranslationStatusBanner(
    message: String,
    onDismiss: () -> Unit
) {
    AnimatedVisibility(
        visible = message.isNotBlank(),
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut()
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
private fun InterpreterControlsCard(
    uiState: LiveTranslationUiState,
    micPermissionGranted: Boolean,
    isActionBusy: Boolean,
    onToggleStartStop: () -> Unit,
    onStartSpeakHold: () -> Unit,
    onStopSpeakHold: () -> Unit,
    onToggleSpeakTap: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (micText, micColor) = when {
                    uiState.isSpeakingToPhoneSpeaker -> "AirPods 64 kHz → Phone Speaker" to TranslateAccentBlue
                    uiState.isPhoneMicActive -> "Listening (Phone Mic 16 kHz)" to TranslateReadyGreen
                    uiState.isAirPodsMicStreaming -> "Listening (AirPods 64 kHz L2CAP)" to TranslateReadyGreen
                    !micPermissionGranted && !uiState.isAirPodsReady -> "Grant Mic or Connect AirPods" to TranslateWarningAmber
                    else -> "Ready · Transparency Auto-Switch" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = CircleShape,
                    color = micColor.copy(alpha = 0.14f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (uiState.isSpeakingToPhoneSpeaker) {
                                Icons.Rounded.RecordVoiceOver
                            } else {
                                Icons.Rounded.Hearing
                            },
                            contentDescription = null,
                            tint = micColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = micText,
                            style = MaterialTheme.typography.labelSmall,
                            color = micColor
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            val (echoIcon, echoLabel, echoColor) = when {
                uiState.isSpeakerPlaybackActive -> Triple(
                    Icons.AutoMirrored.Rounded.VolumeOff,
                    "Acoustic Echo Guard: Listen Capture Muted During Speaker Playback",
                    TranslateWarningAmber
                )
                uiState.config.twoWayEnabled -> Triple(
                    Icons.Rounded.GraphicEq,
                    "Acoustic Echo Guard: Armed (Mutes Listen Mic While Phone Speaker Plays)",
                    TranslateReadyGreen
                )
                else -> Triple(
                    Icons.Rounded.Hearing,
                    "One-Way Listen Mode (Translated Speech → AirPods A2DP)",
                    MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = echoIcon,
                        contentDescription = null,
                        tint = echoColor,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = echoLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = echoColor
                    )
                }
            }

            if (uiState.isDownloadingModel) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = onToggleStartStop,
                enabled = !isActionBusy,
                colors = if (uiState.isActive) {
                    ButtonDefaults.buttonColors(
                        containerColor = TranslateActiveRed,
                        contentColor = Color.White
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = if (uiState.isActive) Icons.Rounded.Stop else Icons.Rounded.Translate,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (uiState.isActive) "Stop Interpreter" else "Start Live Translation")
            }

            if (uiState.isActive && uiState.config.twoWayEnabled) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (uiState.isSpeakingToPhoneSpeaker) {
                            TranslateAccentBlue
                        } else {
                            MaterialTheme.colorScheme.primaryContainer
                        },
                        modifier = Modifier
                            .weight(1f)
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        onStartSpeakHold()
                                        try {
                                            tryAwaitRelease()
                                        } finally {
                                            onStopSpeakHold()
                                        }
                                    }
                                )
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp, horizontal = 12.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Mic,
                                contentDescription = null,
                                tint = if (uiState.isSpeakingToPhoneSpeaker) {
                                    Color.White
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (uiState.isSpeakingToPhoneSpeaker) {
                                    "Speaking to Phone Speaker…"
                                } else {
                                    "Hold to Speak (AirPods)"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (uiState.isSpeakingToPhoneSpeaker) {
                                    Color.White
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                }
                            )
                        }
                    }

                    OutlinedButton(onClick = onToggleSpeakTap) {
                        Text(if (uiState.isSpeakingToPhoneSpeaker) "Done" else "Lock")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TranslationConfigCard(
    uiState: LiveTranslationUiState,
    onSelectSourceLang: (String) -> Unit,
    onSelectTargetLang: (String) -> Unit,
    onSwapLanguages: () -> Unit,
    onSelectBackend: (TranslationBackend) -> Unit,
    onToggleTwoWay: (Boolean) -> Unit,
    onSelectStemTrigger: (TranslationStemTrigger) -> Unit
) {
    val cfg = uiState.config
    val controlsEnabled = !uiState.isActive

    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("Languages & Engine", style = MaterialTheme.typography.titleMedium)
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LanguageDropdownField(
                    label = "You",
                    selectedCode = cfg.sourceLang,
                    enabled = controlsEnabled,
                    onSelected = onSelectSourceLang,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = onSwapLanguages,
                    enabled = controlsEnabled
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SwapHoriz,
                        contentDescription = "Swap languages"
                    )
                }
                LanguageDropdownField(
                    label = "Nearby",
                    selectedCode = cfg.targetLang,
                    enabled = controlsEnabled,
                    onSelected = onSelectTargetLang,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))
            Text("Translation Backend", style = MaterialTheme.typography.labelLarge)
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TranslationBackend.entries.forEach { backend ->
                    FilterChip(
                        selected = cfg.backend == backend,
                        onClick = { onSelectBackend(backend) },
                        enabled = controlsEnabled,
                        label = { Text(backend.label) }
                    )
                }
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Two-Way Conversation", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Reply via AirPods 64 kHz mic → built-in phone speaker",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = cfg.twoWayEnabled,
                    onCheckedChange = onToggleTwoWay,
                    enabled = controlsEnabled
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )

            Text("Background Stem Trigger (0x39)", style = MaterialTheme.typography.labelLarge)
            Text(
                text = "Uses pure AirPods L2CAP mic (0x58) when locked/backgrounded — never starts phone mic",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TranslationStemTrigger.entries.forEach { trigger ->
                    FilterChip(
                        selected = uiState.stemTrigger == trigger,
                        onClick = { onSelectStemTrigger(trigger) },
                        label = { Text(trigger.label) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LanguageDropdownField(
    label: String,
    selectedCode: String,
    enabled: Boolean,
    onSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedLang: TranslationLanguage = SUPPORTED_TRANSLATION_LANGUAGES.firstOrNull {
        it.code.equals(selectedCode, ignoreCase = true)
    } ?: SUPPORTED_TRANSLATION_LANGUAGES.first()

    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { if (enabled) expanded = !expanded },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = selectedLang.displayName,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
        )
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            SUPPORTED_TRANSLATION_LANGUAGES.forEach { lang ->
                DropdownMenuItem(
                    text = { Text("${lang.displayName} (${lang.code})") },
                    onClick = {
                        expanded = false
                        onSelected(lang.code)
                    }
                )
            }
        }
    }
}

@Composable
private fun TranscriptTurnBubble(turn: TranscriptTurn) {
    val isOperator = turn.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER
    val align = if (isOperator) Alignment.CenterEnd else Alignment.CenterStart
    val containerColor = if (isOperator) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surface
    }
    val textColor = if (isOperator) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = align
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = containerColor,
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = if (isOperator) "You → Phone Speaker" else "Nearby → AirPods",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isOperator) {
                        textColor.copy(alpha = 0.8f)
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )
                if (turn.sourceText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = turn.sourceText,
                        style = MaterialTheme.typography.bodySmall,
                        color = textColor.copy(alpha = 0.78f)
                    )
                }
                if (turn.translatedText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = turn.translatedText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = textColor
                    )
                }
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
