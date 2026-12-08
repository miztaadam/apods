package com.fenix.apods

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.service.ApodsForegroundService
import com.fenix.apods.extras.gestures.AndroidPostureAlertBridge
import com.fenix.apods.system.PhoneSkinCopy
import com.fenix.apods.ui.ExtraToolRegistry
import com.fenix.apods.ui.screens.AudioScreen
import com.fenix.apods.ui.screens.DiagnosticsScreen
import com.fenix.apods.ui.screens.OnboardingSheet
import com.fenix.apods.ui.screens.PodsScreen
import com.fenix.apods.ui.screens.SettingsScreen
import com.fenix.apods.ui.screens.ToolsScreen
import com.fenix.apods.ui.screens.openAppDetails
import com.fenix.apods.ui.screens.readSetupChecklistStatus
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.ui.theme.LocalApodsDarkTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush
import com.fenix.apods.viewmodel.ApodsViewModel
import kotlinx.coroutines.flow.first

/** Position of this destination in the bottom bar, or -1 for a tool or diagnostics screen. */
private fun NavBackStackEntry.tabIndex(): Int =
    TopTab.entries.indexOfFirst { it.route == destination.route }

private val NavEnterEasing = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * Where the incoming screen slides from, as a fraction of its width: towards the tab picked, or
 * from the right for a pushed screen and from the left when going back from one.
 */
private fun navDirection(fromTab: Int, toTab: Int): Int = when {
    fromTab >= 0 && toTab >= 0 -> if (toTab > fromTab) 1 else -1
    toTab < 0 -> 1
    else -> -1
}

private fun navEnter(fromTab: Int, toTab: Int, reducedMotion: Boolean): EnterTransition {
    if (reducedMotion) return fadeIn(tween(durationMillis = 120))
    val pushed = fromTab < 0 || toTab < 0
    val direction = navDirection(fromTab, toTab)
    return fadeIn(tween(durationMillis = 220, delayMillis = 60)) +
        slideInHorizontally(tween(durationMillis = 340, easing = NavEnterEasing)) { width ->
            direction * width / if (pushed) 5 else 12
        }
}

private fun navExit(fromTab: Int, toTab: Int, reducedMotion: Boolean): ExitTransition {
    if (reducedMotion) return fadeOut(tween(durationMillis = 90))
    val pushed = fromTab < 0 || toTab < 0
    val direction = navDirection(fromTab, toTab)
    return fadeOut(tween(durationMillis = 140)) +
        slideOutHorizontally(tween(durationMillis = 260, easing = FastOutLinearInEasing)) { width ->
            -direction * width / if (pushed) 8 else 16
        }
}

private enum class TopTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    PODS("pods", "Pods", Icons.Rounded.Headphones),
    AUDIO("audio", "Audio", Icons.Rounded.Equalizer),
    TOOLS("tools", "Tools", Icons.Rounded.Build),
    SETTINGS("settings", "Settings", Icons.Rounded.Settings)
}

private const val ROUTE_DIAGNOSTICS = "diagnostics"
private const val KEY_SHOW_ONBOARDING = "apods_show_onboarding"

class MainActivity : ComponentActivity() {

    private val viewModel: ApodsViewModel by viewModels {
        ApodsViewModel.factory(application)
    }

    private var showOnboarding by mutableStateOf(false)
    private var showBtRationale by mutableStateOf(false)
    private var showNotificationRationale by mutableStateOf(false)
    private var showHealthConnectRationale by mutableStateOf(false)
    private var showPermanentDenialDialog by mutableStateOf<String?>(null)
    private var setupComplete by mutableStateOf(false)
    private var checklistRefreshTick by mutableIntStateOf(0)
    private var pendingExtraRoute by mutableStateOf<String?>(null)

    private val bluetoothPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val granted = results.values.all { it }
            refreshSetupStatusAndService()
            if (!granted) {
                val anyRationale = BLUETOOTH_PERMISSIONS.any {
                    shouldShowRequestPermissionRationale(it)
                }
                if (!anyRationale) {
                    showPermanentDenialDialog =
                        "Bluetooth Scan & Connect permissions were denied permanently. Enable them in App Info so Apods can detect and connect your AirPods."
                }
            }
        }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refreshSetupStatusAndService()
            if (!granted && !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                showPermanentDenialDialog =
                    "Notification permission was denied permanently. Enable notifications in App Info for live shade controls."
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false

        val initialChecklist = readSetupChecklistStatus(this)
        setupComplete = initialChecklist.coreComplete
        pendingExtraRoute = extractOpenRoute(intent)
        if (savedInstanceState != null) {
            showOnboarding = savedInstanceState.getBoolean(KEY_SHOW_ONBOARDING, false)
        } else if (isHealthConnectRationaleIntent(intent)) {
            showHealthConnectRationale = true
        } else if (!initialChecklist.bluetoothGranted || !initialChecklist.notificationsGranted) {
            showOnboarding = true
        }

        setContent {
            ApodsTheme {
                ApodsRoot(
                    viewModel = viewModel,
                    setupComplete = setupComplete,
                    pendingExtraRoute = pendingExtraRoute,
                    onConsumedExtraRoute = { pendingExtraRoute = null },
                    onOpenOnboarding = { showOnboarding = true }
                )

                if (showOnboarding) {
                    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                    OnboardingSheet(
                        targetMac = uiState.snapshot.targetMac,
                        refreshSignal = checklistRefreshTick,
                        onRequestBluetooth = ::requestBluetoothPermissionsSafely,
                        onRequestNotifications = ::requestNotificationPermissionSafely,
                        onRequestCdmAssociation = {
                            val mac = uiState.snapshot.targetMac.orEmpty()
                            ApodsEngine.getInstance(application).requestCdmAssociation(
                                activity = this@MainActivity,
                                macAddress = mac
                            ) {
                                refreshSetupStatusAndService()
                            }
                        },
                        onDismiss = {
                            showOnboarding = false
                            refreshSetupStatusAndService()
                        }
                    )
                }

                if (showBtRationale) {
                    AlertDialog(
                        onDismissRequest = { showBtRationale = false },
                        title = { Text("Bluetooth access required") },
                        text = {
                            Text("Apods needs Nearby Devices permissions to read live AirPods battery advertisements and send AACP control commands.")
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showBtRationale = false
                                    bluetoothPermissionsLauncher.launch(BLUETOOTH_PERMISSIONS)
                                }
                            ) {
                                Text("Continue")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showBtRationale = false }) {
                                Text("Cancel")
                            }
                        }
                    )
                }

                if (showNotificationRationale) {
                    AlertDialog(
                        onDismissRequest = { showNotificationRationale = false },
                        title = { Text("Notification access") },
                        text = {
                            Text(PhoneSkinCopy.current.notificationRationale)
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showNotificationRationale = false
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            ) {
                                Text("Allow")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showNotificationRationale = false }) {
                                Text("Not now")
                            }
                        }
                    )
                }

                if (showHealthConnectRationale) {
                    AlertDialog(
                        onDismissRequest = { showHealthConnectRationale = false },
                        title = { Text("Health Connect Heart Rate access") },
                        text = {
                            Text("Apods requests write-only Heart Rate access to save optical BPM readings measured by your AirPods Pro 3 into Health Connect when you tap Sync. Data stays on your device unless you choose to sync it.")
                        },
                        confirmButton = {
                            TextButton(onClick = { showHealthConnectRationale = false }) {
                                Text("Got it")
                            }
                        }
                    )
                }

                showPermanentDenialDialog?.let { reason ->
                    AlertDialog(
                        onDismissRequest = { showPermanentDenialDialog = null },
                        title = { Text("Permission needed in Settings") },
                        text = { Text(reason) },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showPermanentDenialDialog = null
                                    openAppDetails(this@MainActivity)
                                }
                            ) {
                                Text("Open Settings")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showPermanentDenialDialog = null }) {
                                Text("Cancel")
                            }
                        }
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_SHOW_ONBOARDING, showOnboarding)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractOpenRoute(intent)?.let { pendingExtraRoute = it }
        if (isHealthConnectRationaleIntent(intent)) {
            showHealthConnectRationale = true
        }
    }

    override fun onStart() {
        super.onStart()
        ApodsEngine.getInstance(application).setAppForeground(true)
    }

    override fun onStop() {
        ApodsEngine.getInstance(application).setAppForeground(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatusAndService()
        viewModel.refreshBondedDevices()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        ApodsEngine.getInstance(application).handleCdmAssociationResult(requestCode, resultCode, data)
        refreshSetupStatusAndService()
    }

    private fun refreshSetupStatusAndService() {
        val status = readSetupChecklistStatus(this)
        setupComplete = status.coreComplete
        checklistRefreshTick++
        if (hasAnyBluetoothPermission()) {
            ApodsForegroundService.start(this)
        }
    }

    private fun hasAnyBluetoothPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED

    private fun requestBluetoothPermissionsSafely() {
        val allGranted = BLUETOOTH_PERMISSIONS.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        when {
            allGranted -> refreshSetupStatusAndService()
            BLUETOOTH_PERMISSIONS.any { shouldShowRequestPermissionRationale(it) } -> {
                showBtRationale = true
            }
            else -> {
                bluetoothPermissionsLauncher.launch(BLUETOOTH_PERMISSIONS)
            }
        }
    }

    private fun requestNotificationPermissionSafely() {
        val perm = Manifest.permission.POST_NOTIFICATIONS
        when {
            ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED -> {
                refreshSetupStatusAndService()
            }
            shouldShowRequestPermissionRationale(perm) -> {
                showNotificationRationale = true
            }
            else -> {
                notificationPermissionLauncher.launch(perm)
            }
        }
    }

    private fun isHealthConnectRationaleIntent(intent: Intent?): Boolean {
        val action = intent?.action ?: return false
        return action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" ||
            action == Intent.ACTION_VIEW_PERMISSION_USAGE
    }

    private fun extractOpenRoute(intent: Intent?): String? =
        intent?.getStringExtra(AndroidPostureAlertBridge.EXTRA_OPEN_ROUTE)?.takeIf { it.isNotBlank() }

    private companion object {
        val BLUETOOTH_PERMISSIONS = arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
    }
}

@Composable
internal fun ApodsRoot(
    viewModel: ApodsViewModel,
    setupComplete: Boolean,
    pendingExtraRoute: String?,
    onConsumedExtraRoute: () -> Unit,
    onOpenOnboarding: () -> Unit,
    startTabRoute: String = TopTab.PODS.route
) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val packets by viewModel.diagnostics.collectAsStateWithLifecycle()
    val autoConnectTrace by viewModel.autoConnectTrace.collectAsStateWithLifecycle()
    val registeredTools by ExtraToolRegistry.toolDestinations.collectAsStateWithLifecycle()
    val inlineSlots by ExtraToolRegistry.inlineSlots.collectAsStateWithLifecycle()
    val reducedMotion = LocalReducedMotion.current

    LaunchedEffect(pendingExtraRoute, registeredTools) {
        val targetRoute = pendingExtraRoute ?: return@LaunchedEffect
        val isKnownRoute = targetRoute == ROUTE_DIAGNOSTICS ||
            TopTab.entries.any { it.route == targetRoute } ||
            registeredTools.values.any { it.route == targetRoute }
        if (isKnownRoute) {
            // The NavHost sets its graph during the first composition; navigating before that throws.
            navController.currentBackStackEntryFlow.first()
            navController.navigate(targetRoute) {
                launchSingleTop = true
            }
            onConsumedExtraRoute()
        } else if (registeredTools.isNotEmpty()) {
            onConsumedExtraRoute()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val selectedTabIndex = TopTab.entries.indexOfFirst { tab ->
        currentDestination?.hierarchy?.any { it.route == tab.route } == true
    }
    val isTopTab = selectedTabIndex >= 0

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = if (isTopTab || currentDestination == null) {
                WindowInsets.safeDrawing
            } else {
                WindowInsets(0, 0, 0, 0)
            }
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val listContentPadding = PaddingValues(
                start = innerPadding.calculateStartPadding(layoutDirection) + 16.dp,
                end = innerPadding.calculateEndPadding(layoutDirection) + 16.dp,
                top = innerPadding.calculateTopPadding() + 10.dp,
                bottom = innerPadding.calculateBottomPadding() + 92.dp
            )

            NavHost(
                navController = navController,
                startDestination = startTabRoute.takeIf { route -> TopTab.entries.any { it.route == route } }
                    ?: TopTab.PODS.route,
                // Tabs slide a short way towards the tab you picked; tools and diagnostics push in
                // from the right and slide back out when you leave them.
                enterTransition = { navEnter(initialState.tabIndex(), targetState.tabIndex(), reducedMotion) },
                exitTransition = { navExit(initialState.tabIndex(), targetState.tabIndex(), reducedMotion) },
                popEnterTransition = { navEnter(initialState.tabIndex(), targetState.tabIndex(), reducedMotion) },
                popExitTransition = { navExit(initialState.tabIndex(), targetState.tabIndex(), reducedMotion) },
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(innerPadding)
            ) {
                composable(TopTab.PODS.route) {
                    PodsScreen(
                        uiState = uiState,
                        inlineSlots = inlineSlots,
                        setupComplete = setupComplete,
                        contentPadding = listContentPadding,
                        onConnect = viewModel::connect,
                        onDisconnect = viewModel::disconnect,
                        onSelectBondedDevice = viewModel::selectTargetDevice,
                        onSelectListeningMode = viewModel::selectListeningMode,
                        onAdaptiveStrengthChanged = viewModel::onAdaptiveStrengthChanged,
                        onConversationAwarenessChanged = viewModel::setConversationAwareness,
                        onPersonalizedVolumeChanged = viewModel::setPersonalizedVolume,
                        onOneBudAncChanged = viewModel::setOneBudAnc,
                        onEarDetectionPolicyChanged = viewModel::setEarDetectionPolicy,
                        onDismissError = viewModel::dismissErrorBanner,
                        onDismissNotice = viewModel::dismissStatusNotice,
                        onOpenOnboarding = onOpenOnboarding
                    )
                }

                composable(TopTab.AUDIO.route) {
                    AudioScreen(
                        uiState = uiState,
                        contentPadding = listContentPadding,
                        onCustomEqEnabledChanged = viewModel::setCustomEqEnabled,
                        onApplyCustomEqPreset = viewModel::applyCustomEqPreset,
                        onCustomEqBandsChanged = viewModel::onCustomEqBandsChanged,
                        onAccommodationTogglesChanged = viewModel::updateAccommodationToggles,
                        onAccommodationBandChanged = viewModel::updateAccommodationBand,
                        onResetAccommodationFlat = viewModel::resetAccommodationFlat,
                        onApplyAccommodation = viewModel::applyHeadphoneAccommodation,
                        onDismissError = viewModel::dismissErrorBanner,
                        onDismissNotice = viewModel::dismissStatusNotice
                    )
                }

                composable(TopTab.TOOLS.route) {
                    ToolsScreen(
                        uiState = uiState,
                        packetCount = packets.size,
                        registeredTools = registeredTools,
                        contentPadding = listContentPadding,
                        onRenameAirPods = viewModel::renameAirPods,
                        onOpenDiagnostics = {
                            navController.navigate(ROUTE_DIAGNOSTICS) {
                                launchSingleTop = true
                            }
                        },
                        onOpenExtraTool = { tool ->
                            navController.navigate(tool.route) {
                                launchSingleTop = true
                            }
                        },
                        onDismissError = viewModel::dismissErrorBanner,
                        onDismissNotice = viewModel::dismissStatusNotice
                    )
                }

                composable(TopTab.SETTINGS.route) {
                    SettingsScreen(
                        uiState = uiState,
                        inlineSlots = inlineSlots,
                        contentPadding = listContentPadding,
                        onSetListeningModeCycle = viewModel::setListeningModeCycle,
                        onSetPressSpeed = viewModel::setPressSpeed,
                        onSetHoldDuration = viewModel::setHoldDuration,
                        onSetSwipeVolumeEnabled = viewModel::setSwipeVolumeEnabled,
                        onSetSwipeVolumeSpeed = viewModel::setSwipeVolumeSpeed,
                        onSetCallControls = viewModel::setCallControls,
                        onSetMicMode = viewModel::setMicMode,
                        onSetSleepDetection = viewModel::setSleepDetection,
                        onSetPpe = viewModel::setPpe,
                        onPpeCapChanged = viewModel::onPpeCapLevelChanged,
                        onSetDynamicEndOfCharge = viewModel::setDynamicEndOfCharge,
                        onSetAllowOffMode = viewModel::setAllowOffMode,
                        onChimeVolumeChanged = viewModel::onChimeVolumeChanged,
                        onSetInCaseToneEnabled = viewModel::setInCaseToneEnabled,
                        onInCaseToneVolumeChanged = viewModel::onInCaseToneVolumeChanged,
                        onSetAutoConnectEnabled = viewModel::setAutoConnectEnabled,
                        onSetQsTileOpensSheet = viewModel::setQsTileOpensSheet,
                        onSetShowStatusNotification = viewModel::setShowStatusNotification,
                        onSetShizukuFallbackEnabled = viewModel::setShizukuFallbackEnabled,
                        onOpenOnboarding = onOpenOnboarding,
                        onDismissError = viewModel::dismissErrorBanner,
                        onDismissNotice = viewModel::dismissStatusNotice
                    )
                }

                composable(ROUTE_DIAGNOSTICS) {
                    DiagnosticsScreen(
                        snapshot = uiState.snapshot,
                        packets = packets,
                        autoConnectTrace = autoConnectTrace,
                        onBack = {
                            if (navController.previousBackStackEntry != null) {
                                navController.popBackStack()
                            }
                        }
                    )
                }

                registeredTools.values.forEach { destination ->
                    composable(destination.route) {
                        destination.content {
                            if (navController.previousBackStackEntry != null) {
                                navController.popBackStack()
                            }
                        }
                    }
                }
            }
        }

        if (isTopTab || currentDestination == null) {
            FloatingPillDock(
                selectedIndex = selectedTabIndex.coerceAtLeast(0),
                onSelectTab = { tab ->
                    navController.navigate(tab.route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun FloatingPillDock(
    selectedIndex: Int,
    onSelectTab: (TopTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val reducedMotion = LocalReducedMotion.current
    val isDark = LocalApodsDarkTheme.current
    val haptic = LocalHapticFeedback.current
    val animatedIndex: State<Float> = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = ApodsMotion.pillSpring(reducedMotion),
        label = "floatingDockSlide"
    )
    val pillFill = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.22f else 0.13f)
    val pillBorder = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.45f else 0.30f)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, rememberSpecularBorderBrush()),
        shadowElevation = 14.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp)
                .drawWithCache {
                    val corner = CornerRadius(24.dp.toPx(), 24.dp.toPx())
                    val borderStroke = Stroke(width = 1.dp.toPx())
                    onDrawBehind {
                        if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
                        val count = TopTab.entries.size
                        val tabWidth = size.width / count
                        val clamped = animatedIndex.value.coerceIn(0f, (count - 1).toFloat())
                        val visualIndex = if (layoutDirection == LayoutDirection.Rtl) {
                            (count - 1) - clamped
                        } else {
                            clamped
                        }
                        val left = visualIndex * tabWidth
                        drawRoundRect(
                            color = pillFill,
                            topLeft = Offset(left, 0f),
                            size = Size(tabWidth, size.height),
                            cornerRadius = corner
                        )
                        drawRoundRect(
                            color = pillBorder,
                            topLeft = Offset(left, 0f),
                            size = Size(tabWidth, size.height),
                            cornerRadius = corner,
                            style = borderStroke
                        )
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            TopTab.entries.forEachIndexed { idx, tab ->
                val isSelected = idx == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                val isPressed by interactionSource.collectIsPressedAsState()
                val scale = animateFloatAsState(
                    targetValue = if (isPressed) 0.95f else 1f,
                    animationSpec = ApodsMotion.pressSpring(reducedMotion),
                    label = "dockTabScale_${tab.name}"
                )
                val itemColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = tween(durationMillis = if (reducedMotion) 0 else 150),
                    label = "dockTabColor_${tab.name}"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .graphicsLayer {
                            val s = scale.value
                            scaleX = s
                            scaleY = s
                        }
                        .clip(MaterialTheme.shapes.extraLarge)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Tab
                        ) {
                            if (!isSelected) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            onSelectTab(tab)
                        }
                        .semantics {
                            this.selected = isSelected
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = null,
                            tint = itemColor,
                            modifier = Modifier.size(21.dp)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = itemColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
