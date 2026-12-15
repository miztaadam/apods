package com.fenix.apods.engine.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.ChargeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Callback implemented by `:app` to render the rich persistent live notification without creating
 * a circular dependency from `:engine` back into `:app`.
 */
interface ApodsNotificationBridge {
    val notificationId: Int
    fun buildNotification(context: Context, snapshot: ApodsSnapshot): Notification

    /**
     * False stops the service re-posting the notification on every state change, so a notification
     * the user swiped away stays away until the service restarts.
     */
    fun postsLiveUpdates(context: Context): Boolean = true
}

internal object DefaultApodsNotificationBridge : ApodsNotificationBridge {
    private const val CHANNEL_ID = "apods_engine_status"
    private const val CHANNEL_NAME = "Apods Connection"

    override val notificationId: Int = 4101

    override fun buildNotification(context: Context, snapshot: ApodsSnapshot): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        val title = snapshot.targetName
        val summary = buildSummary(snapshot)
        return Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(summary)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun buildSummary(snapshot: ApodsSnapshot): String {
        val parts = ArrayList<String>(4)
        snapshot.leftBattery?.let { parts.add("L ${it.level}%") }
        snapshot.rightBattery?.let { parts.add("R ${it.level}%") }
        snapshot.caseBattery?.let {
            parts.add(if (snapshot.caseBatteryIsLastKnown) "Case ${it.level}% (last known)" else "Case ${it.level}%")
        }
        if (parts.isNotEmpty()) {
            return "${parts.joinToString(" · ")} · ${snapshot.listeningMode.name}"
        }
        return when (snapshot.connectionPhase) {
            ConnectionPhase.READY -> "Connected"
            ConnectionPhase.BLE_NEARBY -> "AirPods nearby"
            ConnectionPhase.CONNECTING_AUDIO,
            ConnectionPhase.CONNECTING_AACP,
            ConnectionPhase.HANDSHAKING -> "Connecting…"
            ConnectionPhase.RECONNECTING -> "Reconnecting…"
            ConnectionPhase.DISCONNECTED -> "Listening for AirPods"
        }
    }
}

/**
 * `connectedDevice` foreground service hosting [ApodsEngine] monitoring, adaptive BLE Continuity
 * scanning, Bluetooth ACL/A2DP state tracking, and live status notification updates.
 */
class ApodsForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notificationJob: Job? = null
    private var idleStopJob: Job? = null
    private var idlePolicyJob: Job? = null
    private var receiverRegistered: Boolean = false
    private var monitoringStarted: Boolean = false

    private val engine: ApodsEngine by lazy { ApodsEngine.getInstance(application) }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                    engine.onBluetoothAdapterStateChanged(state)
                }

                BluetoothDevice.ACTION_ACL_CONNECTED -> {
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    engine.onBluetoothAclConnected(device)
                }

                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    engine.onBluetoothAclDisconnected(device)
                }

                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    engine.onProfileConnectionStateChanged(BluetoothProfile.A2DP, state, device)
                }

                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(
                        BluetoothProfile.EXTRA_STATE,
                        BluetoothProfile.STATE_DISCONNECTED
                    )
                    val device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    engine.onProfileConnectionStateChanged(BluetoothProfile.HEADSET, state, device)
                }

                Intent.ACTION_SCREEN_ON -> {
                    engine.onScreenInteractiveChanged(interactive = true)
                }

                Intent.ACTION_SCREEN_OFF -> {
                    engine.onScreenInteractiveChanged(interactive = false)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        registerBluetoothReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            monitoringStarted = false
            engine.stopMonitoring()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        if (!hasConnectedDeviceRuntimePermission()) {
            stopSelf()
            return START_NOT_STICKY
        }

        val bridge = activeBridge()
        val initialNotification = bridge.buildNotification(this, engine.snapshot.value)
        try {
            startForeground(
                bridge.notificationId,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (_: SecurityException) {
            stopSelf()
            return START_NOT_STICKY
        } catch (_: IllegalStateException) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!monitoringStarted || intent?.action != ACTION_COMPANION_APPEARED) {
            monitoringStarted = true
            engine.startMonitoring()
        }
        // SCREEN_ON/OFF broadcasts only report changes; seed the current state.
        getSystemService(PowerManager::class.java)?.let { power ->
            engine.onScreenInteractiveChanged(interactive = power.isInteractive)
        }
        ensureNotificationUpdates()
        evaluateIdleAutoStop(engine.snapshot.value.connectionPhase)
        return if (engine.autoConnectEnabled) START_STICKY else START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        monitoringStarted = false
        idlePolicyJob?.cancel()
        idlePolicyJob = null
        idleStopJob?.cancel()
        idleStopJob = null
        notificationJob?.cancel()
        notificationJob = null
        unregisterBluetoothReceiver()
        serviceScope.cancel()
        engine.stopMonitoring()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationUpdates() {
        if (idlePolicyJob?.isActive != true) {
            idlePolicyJob = serviceScope.launch {
                engine.idlePolicySignal.collect {
                    evaluateIdleAutoStop(engine.snapshot.value.connectionPhase)
                }
            }
        }
        if (notificationJob?.isActive == true) return
        var lastKey: NotificationKey? = null
        notificationJob = serviceScope.launch {
            engine.snapshot.collect { snap ->
                val key = NotificationKey.from(snap)
                if (key == lastKey) return@collect
                lastKey = key
                postUpdatedNotification(snap)
                evaluateIdleAutoStop(snap.connectionPhase)
            }
        }
    }

    private fun evaluateIdleAutoStop(phase: ConnectionPhase) {
        val idle = !engine.autoConnectEnabled &&
            !engine.isAppForegroundActive() &&
            (phase == ConnectionPhase.DISCONNECTED || phase == ConnectionPhase.BLE_NEARBY)
        if (!idle) {
            idleStopJob?.cancel()
            idleStopJob = null
            return
        }
        if (idleStopJob?.isActive == true) return
        idleStopJob = serviceScope.launch {
            delay(IDLE_STOP_GRACE_MS)
            val currentPhase = engine.snapshot.value.connectionPhase
            val stillIdle = !engine.autoConnectEnabled &&
                !engine.isAppForegroundActive() &&
                (currentPhase == ConnectionPhase.DISCONNECTED || currentPhase == ConnectionPhase.BLE_NEARBY)
            if (stillIdle) {
                monitoringStarted = false
                engine.stopMonitoring()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun postUpdatedNotification(snapshot: ApodsSnapshot) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val bridge = activeBridge()
        if (!bridge.postsLiveUpdates(this)) return
        try {
            manager.notify(bridge.notificationId, bridge.buildNotification(this, snapshot))
        } catch (_: SecurityException) {
            // Notification permission revoked dynamically.
        }
    }

    private fun activeBridge(): ApodsNotificationBridge =
        engine.notificationBridge ?: DefaultApodsNotificationBridge

    private fun hasConnectedDeviceRuntimePermission(): Boolean =
        hasConnectedDeviceRuntimePermission(this)

    private fun registerBluetoothReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        // System Bluetooth stack broadcasts originate from BLUETOOTH_UID (1002); protected-broadcast
        // actions require RECEIVER_EXPORTED on API 34+ so Android delivers them to the service.
        ContextCompat.registerReceiver(this, bluetoothReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        receiverRegistered = true
    }

    private fun unregisterBluetoothReceiver() {
        if (!receiverRegistered) return
        receiverRegistered = false
        try {
            unregisterReceiver(bluetoothReceiver)
        } catch (_: IllegalArgumentException) {
            // Already unregistered.
        }
    }

    private data class NotificationKey(
        val name: String,
        val phase: ConnectionPhase,
        val leftLevel: Int?,
        val rightLevel: Int?,
        val caseLevel: Int?,
        val leftCharge: ChargeStatus?,
        val rightCharge: ChargeStatus?,
        val caseCharge: ChargeStatus?,
        val caseLastKnown: Boolean,
        val mode: String,
        val pendingMode: String?,
        val allowOffMode: Boolean
    ) {
        companion object {
            fun from(s: ApodsSnapshot): NotificationKey = NotificationKey(
                name = s.targetName,
                phase = s.connectionPhase,
                leftLevel = s.leftBattery?.level,
                rightLevel = s.rightBattery?.level,
                caseLevel = s.caseBattery?.level,
                leftCharge = s.leftBattery?.status,
                rightCharge = s.rightBattery?.status,
                caseCharge = s.caseBattery?.status,
                caseLastKnown = s.caseBatteryIsLastKnown,
                mode = s.listeningMode.name,
                pendingMode = s.pendingListeningMode?.name,
                allowOffMode = s.allowOffMode
            )
        }
    }

    companion object {
        private const val ACTION_START = "com.fenix.apods.engine.action.START"
        private const val ACTION_STOP = "com.fenix.apods.engine.action.STOP"
        private const val ACTION_COMPANION_APPEARED = "com.fenix.apods.engine.action.COMPANION_APPEARED"
        private const val ACTION_BOOT_START = "com.fenix.apods.engine.action.BOOT_START"
        private const val IDLE_STOP_GRACE_MS = 15_000L

        /** True while the service exists, so `:app` can re-post its notification after a dismissal. */
        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            startSafely(context, Intent(context, ApodsForegroundService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            appContext.stopService(Intent(appContext, ApodsForegroundService::class.java))
        }

        fun startFromCompanionPresence(context: Context, @Suppress("UNUSED_PARAMETER") macAddress: String?) {
            val intent = Intent(context, ApodsForegroundService::class.java)
                .setAction(ACTION_COMPANION_APPEARED)
            startSafely(context, intent)
        }

        fun startFromBoot(context: Context) {
            startSafely(context, Intent(context, ApodsForegroundService::class.java).setAction(ACTION_BOOT_START))
        }

        private fun startSafely(context: Context, intent: Intent) {
            val appContext = context.applicationContext
            if (!hasConnectedDeviceRuntimePermission(appContext)) return
            try {
                ContextCompat.startForegroundService(appContext, intent)
            } catch (_: SecurityException) {
                // Missing runtime permission for connectedDevice FGS.
            } catch (_: IllegalStateException) {
                // OS blocked background FGS start under current battery/process state.
            }
        }

        private fun hasConnectedDeviceRuntimePermission(context: Context): Boolean {
            val btConnect = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
            val btScan = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
            return btConnect || btScan
        }
    }
}
