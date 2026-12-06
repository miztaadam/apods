package com.fenix.apods.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.fenix.apods.MainActivity
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.ui.components.modeLabel

private val PARAM_MODE_BYTE = ActionParameters.Key<Int>("mode_wire_byte")

private val CtrlBorderColor = Color(0xFF283144)
private val CtrlSurfaceColor = Color(0xFF0E1118)
private val CtrlSurfaceElevated = Color(0xFF151A24)
private val CtrlTextPrimary = Color(0xFFF5F7FA)
private val CtrlTextMuted = Color(0xFF9BA5B6)
private val CtrlAccentBlue = Color(0xFF0A84FF)
private val CtrlPendingBg = Color(0xFF0D2E57)
private val CtrlPendingFg = Color(0xFF5AC8FA)

/**
 * 4x1 Glance Home Screen Control Widget displaying live L/R/Case 1% battery alongside 1-tap
 * ACK-verified listening mode pills or Connect trigger.
 */
class ControlWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val engine = ApodsEngine.getInstance(context.applicationContext)
        provideContent {
            val snapshot by engine.snapshot.collectAsState()
            ControlWidgetContent(snapshot)
        }
    }
}

class ControlWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ControlWidget()
}

class SetListeningModeGlanceAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val wireByte = parameters[PARAM_MODE_BYTE]?.toByte() ?: return
        val mode = ListeningMode.fromWireByte(wireByte) ?: return
        val engine = ApodsEngine.getInstance(context.applicationContext)
        engine.setListeningMode(mode)
        ControlWidget().updateAll(context.applicationContext)
        BatteryWidget().updateAll(context.applicationContext)
    }
}

class ConnectGlanceAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val engine = ApodsEngine.getInstance(context.applicationContext)
        engine.connect()
        ControlWidget().updateAll(context.applicationContext)
        BatteryWidget().updateAll(context.applicationContext)
    }
}

@Composable
private fun ControlWidgetContent(snapshot: ApodsSnapshot) {
    val isReady = snapshot.connectionPhase == ConnectionPhase.READY

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(CtrlBorderColor)
            .cornerRadius(24.dp)
            .padding(1.dp)
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(CtrlSurfaceColor)
                .cornerRadius(23.dp)
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = snapshot.targetName,
                    style = TextStyle(
                        color = ColorProvider(CtrlTextPrimary),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight()
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                ControlBatteryChip("L", snapshot.leftBattery)
                Spacer(modifier = GlanceModifier.width(10.dp))
                ControlBatteryChip("R", snapshot.rightBattery)
                Spacer(modifier = GlanceModifier.width(10.dp))
                ControlBatteryChip("Case", snapshot.caseBattery, isLastKnown = snapshot.caseBatteryIsLastKnown)
            }

            Spacer(modifier = GlanceModifier.height(4.dp))

            if (isReady) {
                val modes = buildList {
                    add(ListeningMode.ANC)
                    add(ListeningMode.TRANSPARENCY)
                    add(ListeningMode.ADAPTIVE)
                    if (snapshot.allowOffMode) add(ListeningMode.OFF)
                }
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    modes.forEachIndexed { idx, mode ->
                        val active = snapshot.listeningMode == mode
                        val pending = snapshot.pendingListeningMode == mode
                        val bg = when {
                            active -> CtrlAccentBlue
                            pending -> CtrlPendingBg
                            else -> CtrlSurfaceElevated
                        }
                        val fg = when {
                            active -> Color.White
                            pending -> CtrlPendingFg
                            else -> CtrlTextMuted
                        }
                        val label = if (modes.size >= 4 && mode == ListeningMode.TRANSPARENCY) {
                            "Transp."
                        } else {
                            modeLabel(mode)
                        }
                        Box(
                            modifier = GlanceModifier
                                .defaultWeight()
                                .background(bg)
                                .cornerRadius(14.dp)
                                .clickable(
                                    actionRunCallback<SetListeningModeGlanceAction>(
                                        actionParametersOf(PARAM_MODE_BYTE to mode.wireByte.toInt())
                                    )
                                )
                                .padding(vertical = 3.dp, horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (pending) "$label…" else label,
                                style = TextStyle(
                                    color = ColorProvider(fg),
                                    fontSize = 11.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                ),
                                maxLines = 1
                            )
                        }
                        if (idx < modes.lastIndex) {
                            Spacer(modifier = GlanceModifier.width(6.dp))
                        }
                    }
                }
            } else {
                val isBusy = snapshot.connectionPhase == ConnectionPhase.CONNECTING_AUDIO ||
                    snapshot.connectionPhase == ConnectionPhase.CONNECTING_AACP ||
                    snapshot.connectionPhase == ConnectionPhase.HANDSHAKING ||
                    snapshot.connectionPhase == ConnectionPhase.RECONNECTING
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = GlanceModifier
                            .defaultWeight()
                            .background(if (isBusy) CtrlPendingBg else CtrlAccentBlue)
                            .cornerRadius(14.dp)
                            .clickable(actionRunCallback<ConnectGlanceAction>())
                            .padding(vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isBusy) "Connecting…" else "Connect AirPods",
                            style = TextStyle(
                                color = ColorProvider(if (isBusy) CtrlPendingFg else Color.White),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }
            }
        }
    }
}

/**
 * Single-line "L 79%" battery readout. The stacked label-over-value cell the 2x1 battery widget
 * uses is too tall here: it pushed the mode pills out of a one-row widget and clipped their labels.
 */
@Composable
private fun ControlBatteryChip(label: String, reading: BatteryReading?, isLastKnown: Boolean = false) {
    val value = reading?.let {
        "${it.level}%" + if (it.status == ChargeStatus.CHARGING) "⚡" else ""
    } ?: "—"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = TextStyle(
                color = ColorProvider(CtrlTextMuted),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        )
        Spacer(modifier = GlanceModifier.width(3.dp))
        Text(
            text = value,
            style = TextStyle(
                color = ColorProvider(if (isLastKnown) CtrlTextMuted else CtrlTextPrimary),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
    }
}
