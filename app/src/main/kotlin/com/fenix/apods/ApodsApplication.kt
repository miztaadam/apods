package com.fenix.apods

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Translate
import androidx.glance.appwidget.updateAll
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.ReconcilerEffect
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.extras.audiopro.GeminiApiKeyCard
import com.fenix.apods.extras.audiopro.LiveTranslationScreen
import com.fenix.apods.extras.audiopro.translation.LiveTranslationCoordinator
import com.fenix.apods.extras.findmy.FindMyCoordinator
import com.fenix.apods.extras.findmy.FindMyScreen
import com.fenix.apods.extras.gestures.AndroidCallActionBridge
import com.fenix.apods.extras.gestures.AndroidCameraShutterBridge
import com.fenix.apods.extras.gestures.AndroidGesturesSettingsStore
import com.fenix.apods.extras.gestures.AndroidPostureAlertBridge
import com.fenix.apods.extras.gestures.ApodsNotificationListener
import com.fenix.apods.extras.gestures.CallGestureCoordinator
import com.fenix.apods.extras.gestures.CameraRemoteScreen
import com.fenix.apods.extras.gestures.EngineGesturesTransport
import com.fenix.apods.extras.gestures.GesturesCoordinator
import com.fenix.apods.extras.gestures.GesturesScreen
import com.fenix.apods.extras.handoff.HandoffCoordinator
import com.fenix.apods.extras.handoff.HandoffSettingsScreen
import com.fenix.apods.extras.handoff.PeerHandoffStatusPill
import com.fenix.apods.extras.heartrate.AndroidHealthConnectSync
import com.fenix.apods.extras.heartrate.EngineHeartRateTransport
import com.fenix.apods.extras.heartrate.HeartRateController
import com.fenix.apods.extras.heartrate.HeartRateScreen
import com.fenix.apods.extras.heartrate.db.HeartRateDatabase
import com.fenix.apods.extras.heartrate.db.RoomHeartRateRepository
import com.fenix.apods.hiddenapi.HiddenApiBridge
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.system.ApodsNotificationManager
import com.fenix.apods.system.ApodsQsTileService
import com.fenix.apods.ui.ExtraInlineSlot
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.ExtraToolDestination
import com.fenix.apods.ui.ExtraToolRegistry
import com.fenix.apods.ui.overlay.CasePopupOverlay
import com.fenix.apods.ui.theme.ApodsThemeStore
import com.fenix.apods.widgets.BatteryWidget
import com.fenix.apods.widgets.ControlWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

class ApodsApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val resumedActivityCount = AtomicInteger(0)
    @Volatile
    private var liveTranslationCoordinator: LiveTranslationCoordinator? = null

    override fun onCreate() {
        super.onCreate()
        HiddenApiBridge.ensureExemptions()
        trackAppForegroundState()
        ApodsThemeStore.applyNightMode(this)

        val engine = ApodsEngine.getInstance(this)
        engine.notificationBridge = ApodsNotificationManager
        ApodsNotificationListener.registerMediaInspectorSafely(this)

        registerHeartRateTool(engine)
        registerGesturesTools(engine)
        registerAudioProTools(engine)
        registerHandoffTools(engine)
        registerFindMyTool(engine)
        observeEffects(engine)
        observeWidgetAndTileSync(engine)
        observeThemeForWidgets()
    }

    private fun trackAppForegroundState() {
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityResumed(activity: Activity) {
                    resumedActivityCount.incrementAndGet()
                }

                override fun onActivityPaused(activity: Activity) {
                    if (resumedActivityCount.decrementAndGet() <= 0) {
                        resumedActivityCount.set(0)
                        liveTranslationCoordinator?.setUiForeground(false)
                    }
                }

                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }
        )
    }

    private fun registerHeartRateTool(engine: ApodsEngine) {
        val database = HeartRateDatabase.getInstance(this)
        val controller = HeartRateController(
            transport = EngineHeartRateTransport(engine),
            repository = RoomHeartRateRepository(database),
            healthConnect = AndroidHealthConnectSync(this),
            scope = appScope
        )
        ExtraToolRegistry.registerTool(
            ExtraToolDestination(
                id = ExtraSlotId.HEART_RATE,
                title = "Heart Rate Monitor",
                subtitle = "Live optical BPM, session history & Health Connect sync",
                icon = Icons.Rounded.MonitorHeart,
                route = "heart_rate",
                content = { onBack ->
                    HeartRateScreen(
                        controller = controller,
                        onBack = onBack
                    )
                }
            )
        )
    }

    private fun registerGesturesTools(engine: ApodsEngine) {
        val coordinator = GesturesCoordinator(
            transport = EngineGesturesTransport(engine),
            settingsStore = AndroidGesturesSettingsStore(this),
            callGestureCoordinator = CallGestureCoordinator(AndroidCallActionBridge(this)),
            notificationBridge = ApodsNotificationListener.createGestureBridge(),
            postureAlertBridge = AndroidPostureAlertBridge(this),
            cameraShutterBridge = AndroidCameraShutterBridge(this),
            scope = appScope
        )
        ExtraToolRegistry.registerTool(
            ExtraToolDestination(
                id = ExtraSlotId.GESTURES_POSTURE,
                title = "Head Gestures & Posture",
                subtitle = "6-DOF nod/shake calls, alerts & neck slouch monitor",
                icon = Icons.Rounded.Sensors,
                route = AndroidPostureAlertBridge.ROUTE_GESTURES_POSTURE,
                content = { onBack ->
                    GesturesScreen(
                        coordinator = coordinator,
                        onBack = onBack
                    )
                }
            )
        )
        ExtraToolRegistry.registerTool(
            ExtraToolDestination(
                id = ExtraSlotId.CAMERA_REMOTE,
                title = "Camera Shutter Remote",
                subtitle = "Stem press shutter with ColorOS & crosshair hybrid",
                icon = Icons.Rounded.CameraAlt,
                route = "camera_remote",
                content = { onBack ->
                    CameraRemoteScreen(
                        coordinator = coordinator,
                        onBack = onBack
                    )
                }
            )
        )
    }

    private fun registerAudioProTools(engine: ApodsEngine) {
        val coordinator = LiveTranslationCoordinator.createAndroid(
            context = this,
            engine = engine,
            isAppForeground = { resumedActivityCount.get() > 0 },
            scope = appScope
        )
        liveTranslationCoordinator = coordinator

        ExtraToolRegistry.registerTool(
            ExtraToolDestination(
                id = ExtraSlotId.LIVE_TRANSLATION,
                title = "Live Translation",
                subtitle = "Two-way Gemini Live & offline ML Kit interpreter",
                icon = Icons.Rounded.Translate,
                route = "live_translation",
                content = { onBack ->
                    LiveTranslationScreen(
                        coordinator = coordinator,
                        onBack = onBack
                    )
                }
            )
        )
        ExtraToolRegistry.registerInline(
            ExtraInlineSlot(
                id = ExtraSlotId.GEMINI_API_KEY,
                content = {
                    GeminiApiKeyCard(keyStore = engine.keyStore)
                }
            )
        )
    }

    private fun registerHandoffTools(engine: ApodsEngine) {
        val coordinator = HandoffCoordinator.createAndroid(
            context = this,
            engine = engine,
            scope = appScope
        )
        ExtraToolRegistry.registerInline(
            ExtraInlineSlot(
                id = ExtraSlotId.PEER_HANDOFF_STATUS,
                content = {
                    PeerHandoffStatusPill(coordinator = coordinator)
                }
            )
        )
        ExtraToolRegistry.registerInline(
            ExtraInlineSlot(
                id = ExtraSlotId.PEER_HANDOFF_SETTINGS,
                content = {
                    HandoffSettingsScreen(coordinator = coordinator)
                }
            )
        )
    }

    private fun registerFindMyTool(engine: ApodsEngine) {
        val coordinator = FindMyCoordinator.createAndroid(
            context = this,
            engine = engine,
            scope = appScope
        )
        ExtraToolRegistry.registerTool(
            ExtraToolDestination(
                id = ExtraSlotId.FIND_MY,
                title = "Find My AirPods",
                subtitle = "BLE proximity radar, last-known GPS pin & safe L/R ping",
                icon = Icons.Rounded.Radar,
                route = "find_my",
                content = { onBack ->
                    FindMyScreen(
                        coordinator = coordinator,
                        onBack = onBack
                    )
                }
            )
        )
    }

    private fun observeEffects(engine: ApodsEngine) {
        appScope.launch {
            engine.effects.collect { effect ->
                if (effect is ReconcilerEffect.ShowCasePopup) {
                    CasePopupOverlay.show(this@ApodsApplication, effect.snapshot)
                }
            }
        }
    }

    private fun observeWidgetAndTileSync(engine: ApodsEngine) {
        var lastKey: SurfaceSyncKey? = null
        appScope.launch(Dispatchers.IO) {
            engine.snapshot.collect { snap ->
                val key = SurfaceSyncKey.from(snap)
                if (key == lastKey) return@collect
                lastKey = key
                ApodsQsTileService.requestUpdate(this@ApodsApplication)
                runCatching { BatteryWidget().updateAll(this@ApodsApplication) }
                runCatching { ControlWidget().updateAll(this@ApodsApplication) }
            }
        }
    }

    /** Redraws the home screen widgets when the theme or the System / Light / Dark choice changes. */
    private fun observeThemeForWidgets() {
        appScope.launch(Dispatchers.IO) {
            combine(
                ApodsThemeStore.style(this@ApodsApplication),
                ApodsThemeStore.appearance(this@ApodsApplication)
            ) { style, appearance -> style to appearance }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    runCatching { BatteryWidget().updateAll(this@ApodsApplication) }
                    runCatching { ControlWidget().updateAll(this@ApodsApplication) }
                }
        }
    }

    private data class SurfaceSyncKey(
        val name: String,
        val phase: ConnectionPhase,
        val leftLevel: Int?,
        val leftCharge: ChargeStatus?,
        val rightLevel: Int?,
        val rightCharge: ChargeStatus?,
        val caseLevel: Int?,
        val caseCharge: ChargeStatus?,
        val caseLastKnown: Boolean,
        val mode: ListeningMode,
        val pendingMode: ListeningMode?,
        val allowOff: Boolean
    ) {
        companion object {
            fun from(s: ApodsSnapshot): SurfaceSyncKey = SurfaceSyncKey(
                name = s.targetName,
                phase = s.connectionPhase,
                leftLevel = s.leftBattery?.level,
                leftCharge = s.leftBattery?.status,
                rightLevel = s.rightBattery?.level,
                rightCharge = s.rightBattery?.status,
                caseLevel = s.caseBattery?.level,
                caseCharge = s.caseBattery?.status,
                caseLastKnown = s.caseBatteryIsLastKnown,
                mode = s.listeningMode,
                pendingMode = s.pendingListeningMode,
                allowOff = s.allowOffMode
            )
        }
    }
}
