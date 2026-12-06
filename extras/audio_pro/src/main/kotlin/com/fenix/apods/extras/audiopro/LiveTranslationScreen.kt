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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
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
import java.util.Locale

private val StudioIndigo = Color(0xFF5E5CE6)
private val StudioCyan = Color(0xFF5AC8FA)
private val TranslateReadyGreen = Color(0xFF30D158)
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
    val haptics = LocalHapticFeedback.current
    val reducedMotion = remember(context) { isTranslationReducedMotionEnabled(context) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()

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
        if (granted) {
            startTranslationSafely()
        } else {
            val activity = context.findActivity()
            val permanentlyDenied = activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(
                activity,
                Manifest.permission.RECORD_AUDIO
            )
            if (permanentlyDenied) {
                showMicDeniedDialog = true
                if (uiState.isAirPodsReady) {
                    startTranslationSafely()
                }
            } else {
                startTranslationSafely()
            }
        }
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
        modifier = modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Live Translation",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f)
                            ),
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                    contentDescription = "Back",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                },
                actions = {
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary
                    val backend = uiState.activeBackend
                    val badgeLabel = when {
                        uiState.isActive && backend != null -> backend.label
                        uiState.isActive -> "Live"
                        else -> "Standby"
                    }
                    Surface(
                        shape = CircleShape,
                        color = if (uiState.isActive) {
                            StudioIndigo.copy(alpha = 0.20f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            1.dp,
                            if (uiState.isActive) {
                                cyanAccent.copy(alpha = 0.45f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                            }
                        ),
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = if (uiState.isActive) {
                                    cyanAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                },
                                modifier = Modifier.size(6.dp)
                            ) {}
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = badgeLabel,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (uiState.isActive) {
                                    cyanAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                ),
                scrollBehavior = scrollBehavior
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

            item(key = "tx_language_pair", contentType = "language_pair") {
                LanguagePairPillCard(
                    uiState = uiState,
                    reducedMotion = reducedMotion,
                    onSelectSourceLang = { code ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.updateConfig { it.copy(sourceLang = code) }
                    },
                    onSelectTargetLang = { code ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.updateConfig { it.copy(targetLang = code) }
                    },
                    onSwapLanguages = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.swapLanguages()
                    },
                    onSelectBackend = { backend ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.updateConfig { it.copy(backend = backend) }
                    }
                )
            }

            item(key = "tx_controls_hero", contentType = "hero") {
                InterpreterControlsCard(
                    uiState = uiState,
                    micPermissionGranted = micGranted,
                    isActionBusy = isActionBusy,
                    reducedMotion = reducedMotion,
                    onToggleStartStop = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        requestStartOrPermission()
                    },
                    onSpeakHoldFeedback = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    onStartSpeakHold = { scope.launch { coordinator.startSpeaking() } },
                    onStopSpeakHold = { scope.launch { coordinator.stopSpeaking() } },
                    onToggleSpeakTap = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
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
                SessionHardwareCard(
                    uiState = uiState,
                    onToggleTwoWay = { enabled ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.updateConfig { it.copy(twoWayEnabled = enabled) }
                    },
                    onSelectStemTrigger = { trigger ->
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        coordinator.setStemTrigger(trigger)
                    }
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
                        text = "LIVE BILINGUAL TRANSCRIPT",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.10.em
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Text(
                            text = "${uiState.turns.size} turns",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum"
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (uiState.turns.isEmpty()) {
                item(key = "tx_empty_transcript", contentType = "empty") {
                    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
                    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary
                    SpecularTranslationCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = StudioIndigo.copy(alpha = 0.16f),
                                border = BorderStroke(1.dp, cyanAccent.copy(alpha = 0.32f)),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Translate,
                                        contentDescription = null,
                                        tint = cyanAccent,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Ready for Two-Way Interpretation",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.SemiBold
                                ),
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Nearby speech translates straight into your AirPods. Hold Speak to translate your 64 kHz AirPods mic out through the phone speaker.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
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
                    when {
                        uiState.isActive ->
                            "Live Translation is running with your AirPods 64 kHz mic. Grant Microphone permission in App Info anytime to use the phone microphone for nearby speakers."
                        uiState.isAirPodsReady ->
                            "AirPods Pro 3 are connected and ready for AirPods-only Live Translation. Grant Microphone permission in App Info anytime to capture nearby speakers with the phone microphone."
                        else ->
                            "Phone mic permission is denied. Connect your AirPods Pro 3 to use AirPods-only mode, or grant Microphone permission in App Info for two-way nearby speech."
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
private fun SpecularTranslationCard(
    modifier: Modifier = Modifier,
    topHighlight: Color? = null,
    bottomHighlight: Color? = null,
    content: @Composable () -> Unit
) {
    val defaultTop = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)
    val defaultBottom = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    val borderBrush = remember(defaultTop, defaultBottom, topHighlight, bottomHighlight) {
        Brush.verticalGradient(
            listOf(
                topHighlight ?: defaultTop,
                bottomHighlight ?: defaultBottom
            )
        )
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, borderBrush),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        content()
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
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
            )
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
private fun LanguagePairPillCard(
    uiState: LiveTranslationUiState,
    reducedMotion: Boolean,
    onSelectSourceLang: (String) -> Unit,
    onSelectTargetLang: (String) -> Unit,
    onSwapLanguages: () -> Unit,
    onSelectBackend: (TranslationBackend) -> Unit
) {
    val cfg = uiState.config
    val controlsEnabled = !uiState.isActive
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary
    var swapTurns by remember { mutableIntStateOf(0) }
    val swapRotationState = animateFloatAsState(
        targetValue = swapTurns * 180f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        },
        label = "langSwapRotation"
    )

    SpecularTranslationCard {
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
                Text(
                    text = "LANGUAGE PAIR",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.10.em
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!controlsEnabled) {
                    Text(
                        text = "Locked while live",
                        style = MaterialTheme.typography.labelSmall,
                        color = cyanAccent
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LanguagePillSelector(
                    caption = "FROM",
                    selectedCode = cfg.sourceLang,
                    enabled = controlsEnabled,
                    onSelected = onSelectSourceLang,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )

                IconButton(
                    onClick = {
                        swapTurns++
                        onSwapLanguages()
                    },
                    enabled = controlsEnabled
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (controlsEnabled) {
                            StudioIndigo.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            1.dp,
                            if (controlsEnabled) {
                                cyanAccent.copy(alpha = 0.40f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
                            }
                        ),
                        modifier = Modifier.size(40.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.SwapHoriz,
                                contentDescription = "Swap languages",
                                tint = if (controlsEnabled) {
                                    cyanAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                },
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer {
                                        rotationZ = swapRotationState.value
                                    }
                            )
                        }
                    }
                }

                LanguagePillSelector(
                    caption = "TO",
                    selectedCode = cfg.targetLang,
                    enabled = controlsEnabled,
                    onSelected = onSelectTargetLang,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = "TRANSLATION ENGINE",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Max)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TranslationBackend.entries.forEach { backend ->
                        val selected = cfg.backend == backend
                        val displayLabel = when (backend) {
                            TranslationBackend.AUTO -> "Auto"
                            TranslationBackend.GEMINI_LIVE -> "Gemini Live"
                            TranslationBackend.OFFLINE_MLKIT -> "Offline"
                        }
                        Surface(
                            onClick = { onSelectBackend(backend) },
                            enabled = controlsEnabled,
                            shape = RoundedCornerShape(12.dp),
                            color = when {
                                selected && controlsEnabled -> StudioIndigo
                                selected -> MaterialTheme.colorScheme.surfaceContainerHigh
                                else -> Color.Transparent
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .heightIn(min = 38.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = displayLabel,
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                    ),
                                    color = when {
                                        selected && controlsEnabled -> Color.White
                                        selected -> MaterialTheme.colorScheme.onSurface
                                        controlsEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguagePillSelector(
    caption: String,
    selectedCode: String,
    enabled: Boolean,
    onSelected: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) {
        if (!enabled) expanded = false
    }
    val selectedLang: TranslationLanguage = SUPPORTED_TRANSLATION_LANGUAGES.firstOrNull {
        it.code.equals(selectedCode, ignoreCase = true)
    } ?: SUPPORTED_TRANSLATION_LANGUAGES.first()

    Box(modifier = modifier) {
        Surface(
            onClick = { if (enabled) expanded = true },
            enabled = enabled,
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(
                1.dp,
                if (enabled) {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.22f)
                }
            ),
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = caption,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.08.em
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = selectedLang.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (enabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ArrowDropDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            SUPPORTED_TRANSLATION_LANGUAGES.forEach { lang ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "${lang.displayName} · ${lang.code.uppercase(Locale.US)}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    },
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
private fun InterpreterControlsCard(
    uiState: LiveTranslationUiState,
    micPermissionGranted: Boolean,
    isActionBusy: Boolean,
    reducedMotion: Boolean,
    onToggleStartStop: () -> Unit,
    onSpeakHoldFeedback: () -> Unit,
    onStartSpeakHold: () -> Unit,
    onStopSpeakHold: () -> Unit,
    onToggleSpeakTap: () -> Unit
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary
    val readyGreen = if (isDark) TranslateReadyGreen else Color(0xFF1B8A3A)
    val amberWarning = if (isDark) TranslateWarningAmber else Color(0xFFB25E00)

    val activeGlowAlpha = animateFloatAsState(
        targetValue = if (uiState.isActive) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = 360),
        label = "interpreterActiveGlow"
    )

    SpecularTranslationCard(
        topHighlight = if (uiState.isActive) StudioCyan.copy(alpha = 0.45f) else null,
        bottomHighlight = if (uiState.isActive) StudioIndigo.copy(alpha = 0.35f) else null
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .interpreterAmbientGlow(activeGlowAlpha)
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
                    Text(
                        text = "INTERPRETER CONSOLE",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.10.em
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    val (micText, micColor) = when {
                        uiState.isSpeakingToPhoneSpeaker -> "64 kHz → Speaker" to cyanAccent
                        uiState.isPhoneMicActive -> "Phone Mic · 16 kHz" to readyGreen
                        uiState.isAirPodsMicStreaming -> "AirPods Mic · 64 kHz" to cyanAccent
                        !micPermissionGranted && !uiState.isAirPodsReady -> "Grant Mic or Connect Pods" to amberWarning
                        else -> "Transparency Ready" to MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Surface(
                        shape = CircleShape,
                        color = micColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, micColor.copy(alpha = 0.30f))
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
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = micText,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum"
                                ),
                                color = micColor
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                val (echoIcon, echoLabel, echoColor) = when {
                    uiState.isSpeakerPlaybackActive -> Triple(
                        Icons.AutoMirrored.Rounded.VolumeOff,
                        "Echo Guard Active · Listen mic muted during speaker output",
                        amberWarning
                    )
                    uiState.config.twoWayEnabled -> Triple(
                        Icons.Rounded.GraphicEq,
                        "Echo Guard Armed · Mutes listen mic while phone speaker plays",
                        readyGreen
                    )
                    else -> Triple(
                        Icons.Rounded.Hearing,
                        "One-Way Listen Mode · Translated audio routes to AirPods",
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.85f),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.30f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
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
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        color = cyanAccent,
                        trackColor = StudioIndigo.copy(alpha = 0.22f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = onToggleStartStop,
                    enabled = !isActionBusy,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
                    colors = if (uiState.isActive) {
                        ButtonDefaults.buttonColors(
                            containerColor = TranslateActiveRed,
                            contentColor = Color.White
                        )
                    } else {
                        ButtonDefaults.buttonColors(
                            containerColor = StudioIndigo,
                            contentColor = Color.White
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                ) {
                    Icon(
                        imageVector = if (uiState.isActive) Icons.Rounded.Stop else Icons.Rounded.Translate,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (uiState.isActive) "Stop Interpreter" else "Start Live Translation",
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                if (uiState.isActive && uiState.config.twoWayEnabled) {
                    Spacer(modifier = Modifier.height(12.dp))
                    SpeakPushToTalkBar(
                        isSpeakingRemote = uiState.isSpeakingToPhoneSpeaker,
                        reducedMotion = reducedMotion,
                        onSpeakHoldFeedback = onSpeakHoldFeedback,
                        onStartSpeakHold = onStartSpeakHold,
                        onStopSpeakHold = onStopSpeakHold,
                        onToggleSpeakTap = onToggleSpeakTap
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeakPushToTalkBar(
    isSpeakingRemote: Boolean,
    reducedMotion: Boolean,
    onSpeakHoldFeedback: () -> Unit,
    onStartSpeakHold: () -> Unit,
    onStopSpeakHold: () -> Unit,
    onToggleSpeakTap: () -> Unit
) {
    var isPressedLocally by remember { mutableStateOf(false) }
    val isSpeakingActive = isSpeakingRemote || isPressedLocally
    val currentFeedback by rememberUpdatedState(onSpeakHoldFeedback)
    val currentStartHold by rememberUpdatedState(onStartSpeakHold)
    val currentStopHold by rememberUpdatedState(onStopSpeakHold)
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary

    val pressScaleState = animateFloatAsState(
        targetValue = if (isSpeakingActive) 0.975f else 1f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh
            )
        },
        label = "speakHoldScale"
    )
    val glowAlphaState = animateFloatAsState(
        targetValue = if (isSpeakingActive) 1f else 0f,
        animationSpec = if (reducedMotion) snap() else tween(durationMillis = 180),
        label = "speakHoldGlow"
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = if (isSpeakingActive) {
                StudioIndigo
            } else {
                StudioIndigo.copy(alpha = 0.16f)
            },
            border = BorderStroke(
                1.dp,
                if (isSpeakingActive) {
                    StudioCyan.copy(alpha = 0.75f)
                } else {
                    StudioIndigo.copy(alpha = 0.42f)
                }
            ),
            modifier = Modifier
                .weight(1f)
                .graphicsLayer {
                    val s = pressScaleState.value
                    scaleX = s
                    scaleY = s
                }
                .drawWithCache {
                    val speakGlow = Brush.horizontalGradient(
                        listOf(
                            StudioIndigo.copy(alpha = 0.35f),
                            StudioCyan.copy(alpha = 0.28f)
                        )
                    )
                    onDrawBehind {
                        val a = glowAlphaState.value
                        if (a > 0.005f) {
                            drawRect(brush = speakGlow, alpha = a)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            isPressedLocally = true
                            currentFeedback()
                            currentStartHold()
                            try {
                                tryAwaitRelease()
                            } finally {
                                isPressedLocally = false
                                currentStopHold()
                            }
                        }
                    )
                }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 13.dp, horizontal = 14.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = CircleShape,
                    color = if (isSpeakingActive) {
                        StudioCyan.copy(alpha = 0.24f)
                    } else {
                        StudioIndigo.copy(alpha = 0.24f)
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = if (isSpeakingActive) Color.White else cyanAccent,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = if (isSpeakingActive) {
                            "Speaking to Phone Speaker…"
                        } else {
                            "Hold to Speak"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = if (isSpeakingActive) {
                            Color.White
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                    )
                    Text(
                        text = "AirPods 64 kHz Mic → Speaker",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = if (isSpeakingActive) {
                            Color.White.copy(alpha = 0.85f)
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }

        OutlinedButton(
            onClick = onToggleSpeakTap,
            shape = RoundedCornerShape(18.dp),
            border = BorderStroke(
                1.dp,
                if (isSpeakingRemote) {
                    cyanAccent.copy(alpha = 0.6f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                }
            ),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            modifier = Modifier.heightIn(min = 54.dp)
        ) {
            Icon(
                imageVector = if (isSpeakingRemote) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                contentDescription = null,
                tint = if (isSpeakingRemote) cyanAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = if (isSpeakingRemote) "Done" else "Lock",
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}

private fun Modifier.interpreterAmbientGlow(alphaState: State<Float>): Modifier = drawWithCache {
    val indigoGlow = Brush.radialGradient(
        colors = listOf(StudioIndigo.copy(alpha = 0.20f), Color.Transparent),
        center = Offset(size.width * 0.16f, size.height * 0.14f),
        radius = (size.maxDimension * 0.72f).coerceAtLeast(1f)
    )
    val cyanGlow = Brush.radialGradient(
        colors = listOf(StudioCyan.copy(alpha = 0.14f), Color.Transparent),
        center = Offset(size.width * 0.86f, size.height * 0.18f),
        radius = (size.maxDimension * 0.65f).coerceAtLeast(1f)
    )
    onDrawBehind {
        val alpha = alphaState.value
        if (alpha > 0.005f) {
            drawRect(brush = indigoGlow, alpha = alpha)
            drawRect(brush = cyanGlow, alpha = alpha)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionHardwareCard(
    uiState: LiveTranslationUiState,
    onToggleTwoWay: (Boolean) -> Unit,
    onSelectStemTrigger: (TranslationStemTrigger) -> Unit
) {
    val cfg = uiState.config
    val controlsEnabled = !uiState.isActive
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val chipSelectedText = if (isDark) StudioCyan else StudioIndigo

    SpecularTranslationCard {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "CONVERSATION & HARDWARE",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "Two-Way Conversation",
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = FontWeight.Medium
                        )
                    )
                    Text(
                        text = "Reply via AirPods 64 kHz mic → phone speaker",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFeatureSettings = "tnum"
                        ),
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
                modifier = Modifier.padding(vertical = 12.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
            )

            Text(
                text = "BACKGROUND STEM TRIGGER",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.10.em
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Uses AirPods 64 kHz mic when locked or backgrounded — phone mic stays off",
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFeatureSettings = "tnum"
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TranslationStemTrigger.entries.forEach { trigger ->
                    val selected = uiState.stemTrigger == trigger
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectStemTrigger(trigger) },
                        shape = CircleShape,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = StudioIndigo.copy(alpha = 0.22f),
                            selectedLabelColor = chipSelectedText
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            selectedBorderColor = chipSelectedText.copy(alpha = 0.45f),
                            borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        ),
                        label = {
                            Text(
                                text = trigger.label,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun TranscriptTurnBubble(turn: TranscriptTurn) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val cyanAccent = if (isDark) StudioCyan else MaterialTheme.colorScheme.secondary
    val isOperator = turn.channel == TranslationChannel.SPEAK_TO_PHONE_SPEAKER
    val align = if (isOperator) Alignment.CenterEnd else Alignment.CenterStart

    val bubbleShape = if (isOperator) {
        RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = 20.dp,
            bottomEnd = 6.dp
        )
    } else {
        RoundedCornerShape(
            topStart = 20.dp,
            topEnd = 20.dp,
            bottomStart = 6.dp,
            bottomEnd = 20.dp
        )
    }

    val containerColor = if (isOperator) {
        StudioIndigo.copy(alpha = 0.18f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderStroke = if (isOperator) {
        BorderStroke(1.dp, StudioIndigo.copy(alpha = 0.44f))
    } else {
        BorderStroke(
            1.dp,
            Brush.verticalGradient(
                listOf(
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f),
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f)
                )
            )
        )
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = align
    ) {
        Surface(
            shape = bubbleShape,
            color = containerColor,
            border = borderStroke,
            modifier = Modifier.widthIn(max = 316.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                Text(
                    text = if (isOperator) "YOU → PHONE SPEAKER" else "NEARBY → AIRPODS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.09.em
                    ),
                    color = if (isOperator) cyanAccent else MaterialTheme.colorScheme.primary
                )
                if (turn.translatedText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(5.dp))
                    Text(
                        text = turn.translatedText,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                if (turn.sourceText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = turn.sourceText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

private fun isTranslationReducedMotionEnabled(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    ) <= 0f
} catch (_: Throwable) {
    false
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
