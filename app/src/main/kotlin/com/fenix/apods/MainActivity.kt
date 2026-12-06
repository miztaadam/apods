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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.service.ApodsForegroundService
import com.fenix.apods.extras.gestures.AndroidPostureAlertBridge
import com.fenix.apods.ui.ExtraToolRegistry
import com.fenix.apods.ui.screens.AudioScreen
import com.fenix.apods.ui.screens.DiagnosticsScreen
import com.fenix.apods.ui.screens.OnboardingSheet
import com.fenix.apods.ui.screens.PodsScreen
import com.fenix.apods.ui.screens.SettingsScreen
import com.fenix.apods.ui.screens.ToolsScreen
import com.fenix.apods.ui.screens.openAppDetails
import com.fenix.apods.ui.screens.readSetupChecklistStatus
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.viewmodel.ApodsViewModel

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
        if (isHealthConnectRationaleIntent(intent)) {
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
                            Text("Notifications keep Apods's background Bluetooth service alive on ColorOS 17 and provide 1-tap ANC controls.")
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractOpenRoute(intent)?.let { pendingExtraRoute = it }
        if (isHealthConnectRationaleIntent(intent)) {
            showHealthConnectRationale = true
        }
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
private fun ApodsRoot(
    viewModel: ApodsViewModel,
    setupComplete: Boolean,
    pendingExtraRoute: String?,
    onConsumedExtraRoute: () -> Unit,
    onOpenOnboarding: () -> Unit
) {
    val navController = rememberNavController()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val packets by viewModel.diagnostics.collectAsStateWithLifecycle()
    val registeredTools by ExtraToolRegistry.toolDestinations.collectAsStateWithLifecycle()
    val inlineSlots by ExtraToolRegistry.inlineSlots.collectAsStateWithLifecycle()

    LaunchedEffect(pendingExtraRoute, registeredTools) {
        val targetRoute = pendingExtraRoute ?: return@LaunchedEffect
        if (registeredTools.values.any { it.route == targetRoute }) {
            navController.navigate(targetRoute) {
                launchSingleTop = true
            }
            onConsumedExtraRoute()
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isTopTab = TopTab.entries.any { tab ->
        currentDestination?.hierarchy?.any { it.route == tab.route } == true
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = if (isTopTab || currentDestination == null) {
            WindowInsets.safeDrawing
        } else {
            WindowInsets(0, 0, 0, 0)
        },
        bottomBar = {
            if (isTopTab || currentDestination == null) {
                NavigationBar {
                    TopTab.entries.forEach { tab ->
                        val selected = currentDestination?.hierarchy?.any { it.route == tab.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        val listContentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = innerPadding.calculateTopPadding() + 12.dp,
            bottom = innerPadding.calculateBottomPadding() + 16.dp
        )

        NavHost(
            navController = navController,
            startDestination = TopTab.PODS.route,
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
                    inlineSlots = inlineSlots,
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
                    onOpenDiagnostics = { navController.navigate(ROUTE_DIAGNOSTICS) },
                    onOpenExtraTool = { tool -> navController.navigate(tool.route) },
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
                    onBack = { navController.popBackStack() }
                )
            }

            registeredTools.values.forEach { destination ->
                composable(destination.route) {
                    destination.content { navController.popBackStack() }
                }
            }
        }
    }
}
