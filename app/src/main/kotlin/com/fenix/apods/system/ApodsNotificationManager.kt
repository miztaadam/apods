package com.fenix.apods.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.fenix.apods.MainActivity
import com.fenix.apods.R
import com.fenix.apods.engine.service.ApodsNotificationBridge
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.components.modeLabel

/**
 * Rich persistent foreground notification bridge for `:engine` featuring live 1% L/R/Case battery
 * summary and 1-tap ANC / Transparency / Adaptive / Off actions.
 */
object ApodsNotificationManager : ApodsNotificationBridge {
    private const val CHANNEL_ID = "apods_engine_status"
    private const val CHANNEL_NAME = "Apods Connection"

    override val notificationId: Int = 4101

    override fun buildNotification(context: Context, snapshot: ApodsSnapshot): Notification {
        ensureChannel(context)
        val openAppIntent = PendingIntent.getActivity(
            context,
            REQ_OPEN_APP,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = "${snapshot.targetName} · ${phaseLabel(snapshot.connectionPhase)}"
        val summary = buildSummary(snapshot)

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_pods_notification)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(Notification.BigTextStyle().bigText(summary))
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)

        if (snapshot.connectionPhase == ConnectionPhase.READY) {
            val modes = notificationActionModes(snapshot.listeningMode, snapshot.allowOffMode)
            for (mode in modes) {
                val activeTag = if (!snapshot.allowOffMode && snapshot.listeningMode == mode) "✓ " else ""
                val actionIntent = PendingIntent.getBroadcast(
                    context,
                    REQ_MODE_BASE + mode.wireByte.toInt(),
                    Intent(context, NotificationActionReceiver::class.java).apply {
                        action = NotificationActionReceiver.ACTION_SET_LISTENING_MODE
                        putExtra(NotificationActionReceiver.EXTRA_LISTENING_MODE_BYTE, mode.wireByte)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(context, R.drawable.ic_pods_notification),
                        "$activeTag${modeLabel(mode)}",
                        actionIntent
                    ).build()
                )
            }
        } else {
            val connectIntent = PendingIntent.getBroadcast(
                context,
                REQ_CONNECT,
                Intent(context, NotificationActionReceiver::class.java).apply {
                    action = NotificationActionReceiver.ACTION_CONNECT
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_pods_notification),
                    "Connect",
                    connectIntent
                ).build()
            )
        }

        return builder.build()
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent AirPods battery and listening mode controls"
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildSummary(snapshot: ApodsSnapshot): String {
        val parts = ArrayList<String>(4)
        snapshot.leftBattery?.let { parts.add(formatBattery("L", it)) }
        snapshot.rightBattery?.let { parts.add(formatBattery("R", it)) }
        snapshot.caseBattery?.let {
            val case = formatBattery("Case", it)
            parts.add(if (snapshot.caseBatteryIsLastKnown) "$case (last known)" else case)
        }

        val pendingMode = snapshot.pendingListeningMode
        val modeSegment = when {
            pendingMode != null ->
                "Switching to ${modeLabel(pendingMode)}…"
            snapshot.connectionPhase == ConnectionPhase.READY ->
                modeLabel(snapshot.listeningMode)
            else -> null
        }

        val batteryText = parts.joinToString(" · ")
        return when {
            batteryText.isNotEmpty() && modeSegment != null -> "$batteryText · $modeSegment"
            batteryText.isNotEmpty() -> batteryText
            modeSegment != null -> modeSegment
            else -> "Listening for ${snapshot.targetName}"
        }
    }

    private fun formatBattery(prefix: String, reading: BatteryReading): String {
        val bolt = if (reading.status == ChargeStatus.CHARGING) "⚡" else ""
        return "$prefix ${reading.level}%$bolt"
    }

    private fun phaseLabel(phase: ConnectionPhase): String = when (phase) {
        ConnectionPhase.READY -> "Ready"
        ConnectionPhase.BLE_NEARBY -> "Nearby"
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING -> "Connecting…"
        ConnectionPhase.RECONNECTING -> "Reconnecting…"
        ConnectionPhase.DISCONNECTED -> "Standby"
    }

    internal fun notificationActionModes(
        listeningMode: ListeningMode,
        allowOffMode: Boolean
    ): List<ListeningMode> = if (allowOffMode) {
        listOf(
            ListeningMode.ANC,
            ListeningMode.TRANSPARENCY,
            ListeningMode.ADAPTIVE,
            ListeningMode.OFF
        ).filter { it != listeningMode }.take(3)
    } else {
        listOf(
            ListeningMode.ANC,
            ListeningMode.TRANSPARENCY,
            ListeningMode.ADAPTIVE
        )
    }

    private const val REQ_OPEN_APP = 5100
    private const val REQ_CONNECT = 5101
    private const val REQ_MODE_BASE = 5110
}
