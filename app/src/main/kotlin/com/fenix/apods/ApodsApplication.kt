package com.fenix.apods

import android.app.Application
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Sensors
import androidx.glance.appwidget.updateAll
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.store.ReconcilerEffect
import com.fenix.apods.engine.transport.ConnectionPhase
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
import com.fenix.apods.ui.ExtraSlotId
import com.fenix.apods.ui.ExtraToolDestination
import com.fenix.apods.ui.ExtraToolRegistry
import com.fenix.apods.ui.overlay.CasePopupOverlay
import com.fenix.apods.widgets.BatteryWidget
import com.fenix.apods.widgets.ControlWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ApodsApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        HiddenApiBridge.ensureExemptions()

        val engine = ApodsEngine.getInstance(this)
        engine.notificationBridge = ApodsNotificationManager
        ApodsNotificationListener.registerMediaInspectorSafely(this)

        registerHeartRateTool(engine)
        registerGesturesTools(engine)
        observeEffects(engine)
        observeWidgetAndTileSync(engine)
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
        appScope.launch {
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

    private data class SurfaceSyncKey(
        val name: String,
        val phase: ConnectionPhase,
        val leftLevel: Int?,
        val leftCharge: ChargeStatus?,
        val rightLevel: Int?,
        val rightCharge: ChargeStatus?,
        val caseLevel: Int?,
        val caseCharge: ChargeStatus?,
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
                mode = s.listeningMode,
                pendingMode = s.pendingListeningMode,
                allowOff = s.allowOffMode
            )
        }
    }
}
