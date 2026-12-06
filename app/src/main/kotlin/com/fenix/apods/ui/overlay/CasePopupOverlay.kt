package com.fenix.apods.ui.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.fenix.apods.MainActivity
import com.fenix.apods.R
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.system.NotificationActionReceiver
import com.fenix.apods.ui.components.AirPodsVectorArt
import com.fenix.apods.ui.components.BatteryRingsCard
import com.fenix.apods.ui.components.ListeningModeBar
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsMotion
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.ui.theme.LocalReducedMotion
import com.fenix.apods.ui.theme.rememberSpecularBorderBrush
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Spring-animated case-open bottom card overlay rendered over `WindowManager`
 * `TYPE_APPLICATION_OVERLAY` when [Settings.canDrawOverlays] is granted, falling back gracefully
 * to a high-priority heads-up notification when overlay permission has not been granted.
 */
object CasePopupOverlay {
    private const val HEADS_UP_CHANNEL_ID = "apods_case_popup"
    private const val HEADS_UP_CHANNEL_NAME = "Case Open Popups"
    private const val HEADS_UP_NOTIFICATION_ID = 4102
    private const val HEADS_UP_TIMEOUT_MS = 12_000L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val overlayActionScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    private var activeWindowManager: WindowManager? = null
    private var activeView: ComposeView? = null
    private var activeOwner: OverlayViewTreeOwner? = null

    fun show(context: Context, initialSnapshot: ApodsSnapshot) {
        val appContext = context.applicationContext
        if (!Looper.getMainLooper().isCurrentThread) {
            mainHandler.post { showOnMain(appContext, initialSnapshot) }
            return
        }
        showOnMain(appContext, initialSnapshot)
    }

    private fun showOnMain(appContext: Context, initialSnapshot: ApodsSnapshot) {
        if (!Settings.canDrawOverlays(appContext)) {
            postFallbackHeadsUpNotification(appContext, initialSnapshot)
            return
        }

        if (activeView != null) {
            return
        }

        val wm = appContext.getSystemService(WindowManager::class.java) ?: run {
            postFallbackHeadsUpNotification(appContext, initialSnapshot)
            return
        }

        val owner = OverlayViewTreeOwner()
        owner.performRestore()
        owner.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        owner.handleLifecycleEvent(Lifecycle.Event.ON_START)
        owner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

        val engine = ApodsEngine.getInstance(appContext)
        val composeView = ComposeView(appContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                ApodsTheme {
                    val liveSnapshot by engine.snapshot.collectAsStateWithLifecycle(initialValue = initialSnapshot)
                    CasePopupCard(
                        snapshot = liveSnapshot,
                        onConnect = {
                            overlayActionScope.launch {
                                runCatching { engine.connect() }
                            }
                        },
                        onSelectMode = { mode ->
                            overlayActionScope.launch {
                                runCatching { engine.setListeningMode(mode) }
                            }
                        },
                        onOpenApp = {
                            dismiss()
                            appContext.startActivity(
                                Intent(appContext, MainActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                }
                            )
                        },
                        onDismiss = { dismiss() }
                    )
                }
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

        try {
            wm.addView(composeView, params)
            activeWindowManager = wm
            activeView = composeView
            activeOwner = owner
            runCatching {
                appContext.getSystemService(NotificationManager::class.java)
                    ?.cancel(HEADS_UP_NOTIFICATION_ID)
            }
        } catch (_: Throwable) {
            runCatching { composeView.disposeComposition() }
            owner.destroy()
            postFallbackHeadsUpNotification(appContext, initialSnapshot)
        }
    }

    fun dismiss() {
        if (!Looper.getMainLooper().isCurrentThread) {
            mainHandler.post { dismissOnMain() }
            return
        }
        dismissOnMain()
    }

    private fun dismissOnMain() {
        val wm = activeWindowManager
        val view = activeView
        val owner = activeOwner
        activeWindowManager = null
        activeView = null
        activeOwner = null
        if (view != null) {
            runCatching { view.disposeComposition() }
            if (wm != null && view.isAttachedToWindow) {
                runCatching { wm.removeViewImmediate(view) }
            }
        }
        owner?.destroy()
    }

    @SuppressLint("MissingPermission")
    private fun postFallbackHeadsUpNotification(context: Context, snapshot: ApodsSnapshot) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(HEADS_UP_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                HEADS_UP_CHANNEL_ID,
                HEADS_UP_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Heads-up AirPods case popup when overlay permission is off"
            }
            manager.createNotificationChannel(channel)
        }

        val batterySummary = buildList {
            snapshot.leftBattery?.let { add("L ${it.level}%") }
            snapshot.rightBattery?.let { add("R ${it.level}%") }
            snapshot.caseBattery?.let {
                add(if (snapshot.caseBatteryIsLastKnown) "Case ${it.level}% (last known)" else "Case ${it.level}%")
            }
        }.joinToString(" · ").ifEmpty { "AirPods case opened nearby" }

        val openIntent = PendingIntent.getActivity(
            context,
            7201,
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val connectIntent = PendingIntent.getBroadcast(
            context,
            7202,
            Intent(context, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_CONNECT
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = Notification.Builder(context, HEADS_UP_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pods_notification)
            .setContentTitle("${snapshot.targetName} Nearby")
            .setContentText(batterySummary)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .setTimeoutAfter(HEADS_UP_TIMEOUT_MS)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_pods_notification),
                    "Connect",
                    connectIntent
                ).build()
            )
            .build()

        runCatching {
            manager.notify(HEADS_UP_NOTIFICATION_ID, notification)
        }
    }
}

@Composable
private fun CasePopupCard(
    snapshot: ApodsSnapshot,
    onConnect: () -> Unit,
    onSelectMode: (ListeningMode) -> Unit,
    onOpenApp: () -> Unit,
    onDismiss: () -> Unit
) {
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val initialOffsetPx = with(density) { 360.dp.toPx() }
    val dismissThresholdPx = with(density) { 110.dp.toPx() }
    val dragY = remember { Animatable(initialOffsetPx) }
    var isDismissing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val isReady = snapshot.connectionPhase == ConnectionPhase.READY
    val isConnecting = snapshot.connectionPhase == ConnectionPhase.CONNECTING_AUDIO ||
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

    LaunchedEffect(Unit) {
        dragY.animateTo(0f, animationSpec = ApodsMotion.sheetSpring(reducedMotion))
    }

    fun animateAndDismiss(velocity: Float = 0f) {
        if (isDismissing) return
        isDismissing = true
        scope.launch {
            dragY.animateTo(
                targetValue = initialOffsetPx,
                initialVelocity = velocity,
                animationSpec = ApodsMotion.standardSpring(reducedMotion)
            )
            onDismiss()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val scrimAlpha = (1f - (dragY.value / initialOffsetPx).coerceIn(0f, 1f)) * 0.52f
                drawRect(Color.Black.copy(alpha = scrimAlpha))
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { animateAndDismiss() }
            .safeDrawingPadding()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(0, dragY.value.roundToInt().coerceAtLeast(0)) }
                .draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { delta ->
                        scope.launch {
                            val next = (dragY.value + delta).coerceAtLeast(-24f)
                            dragY.snapTo(next)
                        }
                    },
                    onDragStopped = { velocity ->
                        val projected = dragY.value + (velocity / 1000f) * 0.99f / (1f - 0.99f) * 0.15f
                        if (projected > dismissThresholdPx || velocity > 900f) {
                            animateAndDismiss(velocity)
                        } else {
                            scope.launch {
                                dragY.animateTo(
                                    targetValue = 0f,
                                    initialVelocity = velocity,
                                    animationSpec = ApodsMotion.sheetSpring(reducedMotion)
                                )
                            }
                        }
                    }
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { /* consume clicks inside card */ },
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
                        val innerGlow = Brush.radialGradient(
                            colors = listOf(glowAccent.copy(alpha = 0.14f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 0.28f),
                            radius = (size.width * 0.72f).coerceAtLeast(1f)
                        )
                        onDrawBehind {
                            drawRect(brush = innerGlow)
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
                                text = when (snapshot.connectionPhase) {
                                    ConnectionPhase.READY -> "Connected · Ready"
                                    ConnectionPhase.BLE_NEARBY -> "Detected nearby"
                                    ConnectionPhase.CONNECTING_AUDIO,
                                    ConnectionPhase.CONNECTING_AACP,
                                    ConnectionPhase.HANDSHAKING -> "Connecting…"
                                    ConnectionPhase.RECONNECTING -> "Reconnecting…"
                                    ConnectionPhase.DISCONNECTED -> "Standby"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { animateAndDismiss() }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Dismiss")
                        }
                    }

                    AirPodsVectorArt(
                        lidOpen = snapshot.lidOpen,
                        leftPlacement = snapshot.leftPlacement,
                        rightPlacement = snapshot.rightPlacement,
                        caseChargeStatus = snapshot.caseBattery?.status,
                        connectionPhase = snapshot.connectionPhase,
                        height = 116.dp
                    )

                    BatteryRingsCard(
                        leftBattery = snapshot.leftBattery,
                        rightBattery = snapshot.rightBattery,
                        caseBattery = snapshot.caseBattery,
                        caseIsLastKnown = snapshot.caseBatteryIsLastKnown,
                        leftPlacement = snapshot.leftPlacement,
                        rightPlacement = snapshot.rightPlacement,
                        lidOpen = snapshot.lidOpen,
                        ringSize = 64.dp
                    )

                    if (isReady) {
                        ListeningModeBar(
                            currentMode = snapshot.listeningMode,
                            pendingMode = snapshot.pendingListeningMode,
                            allowOffMode = snapshot.allowOffMode,
                            enabled = true,
                            onSelectMode = onSelectMode
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!isReady) {
                            Button(
                                onClick = onConnect,
                                enabled = !isConnecting,
                                shape = RoundedCornerShape(999.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                if (isConnecting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                }
                                Text(if (isConnecting) "Connecting…" else "Connect")
                            }
                        }
                        OutlinedButton(
                            onClick = onOpenApp,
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

private class OverlayViewTreeOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    fun performRestore() {
        savedStateController.performRestore(Bundle())
    }

    fun handleLifecycleEvent(event: Lifecycle.Event) {
        lifecycleRegistry.handleLifecycleEvent(event)
    }

    fun destroy() {
        if (lifecycleRegistry.currentState == Lifecycle.State.RESUMED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        if (lifecycleRegistry.currentState == Lifecycle.State.STARTED) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        if (lifecycleRegistry.currentState != Lifecycle.State.DESTROYED &&
            lifecycleRegistry.currentState != Lifecycle.State.INITIALIZED
        ) {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
    }
}
