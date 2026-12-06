package com.fenix.apods.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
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


/**
 * 4x1 Glance Home Screen Control Widget displaying live L/R/Case 1% battery alongside 1-tap
 * ACK-verified listening mode pills or Connect trigger.
 */
class ControlWidget : GlanceAppWidget() {
    // Lay out for the widget's real size: some launchers report less than the slot when Android
    // picks between preset sizes, which kept a two-row widget on the one-row layout.
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val engine = ApodsEngine.getInstance(context.applicationContext)
        provideContent {
            val snapshot by engine.snapshot.collectAsState()
            ProvideWidgetPalette(context) { ControlWidgetContent(snapshot) }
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

/** Below this height the widget is one row tall and uses the compact layout. */
private val TALL_MIN_HEIGHT = 110.dp

@Composable
private fun ControlWidgetContent(snapshot: ApodsSnapshot) {
    val palette = LocalWidgetPalette.current
    val tall = LocalSize.current.height >= TALL_MIN_HEIGHT

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.border)
            .cornerRadius(palette.corner)
            .padding(1.dp)
    ) {
        if (tall) {
            ControlWidgetTall(snapshot)
        } else {
            ControlWidgetCompact(snapshot)
        }
    }
}

/** One row: name and batteries on one line, the mode buttons or Connect under it. */
@Composable
private fun ControlWidgetCompact(snapshot: ApodsSnapshot) {
    val palette = LocalWidgetPalette.current
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.surface)
            .cornerRadius(palette.corner - 1.dp)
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
                    color = palette.textPrimary,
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
        ControlActions(snapshot, buttonPadding = 3.dp, fontSize = 11.sp)
    }
}

/**
 * Two rows or more: name and connection state at the top, large battery figures in the middle and
 * full-size buttons at the bottom, spread over the whole height instead of bunched in the middle.
 */
@Composable
private fun ControlWidgetTall(snapshot: ApodsSnapshot) {
    val palette = LocalWidgetPalette.current
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.surface)
            .cornerRadius(palette.corner - 1.dp)
            .padding(horizontal = 16.dp, vertical = 14.dp)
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
                    color = palette.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight()
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            Text(
                text = controlStatusText(snapshot),
                style = TextStyle(
                    color = controlStatusColor(snapshot, palette),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
        Row(
            modifier = GlanceModifier
                .fillMaxWidth()
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ControlBatteryCell("Left", snapshot.leftBattery, GlanceModifier.defaultWeight())
            ControlBatteryCell("Right", snapshot.rightBattery, GlanceModifier.defaultWeight())
            ControlBatteryCell(
                "Case",
                snapshot.caseBattery,
                GlanceModifier.defaultWeight(),
                isLastKnown = snapshot.caseBatteryIsLastKnown
            )
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
        ControlActions(snapshot, buttonPadding = 10.dp, fontSize = 13.sp)
    }
}

/** The listening mode buttons when connected, otherwise a Connect button. */
@Composable
private fun ControlActions(snapshot: ApodsSnapshot, buttonPadding: Dp, fontSize: TextUnit) {
    val palette = LocalWidgetPalette.current
    if (snapshot.connectionPhase == ConnectionPhase.READY) {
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
                    active -> palette.accent
                    pending -> palette.pending
                    else -> palette.surfaceElevated
                }
                val fg = when {
                    active -> palette.onAccent
                    pending -> palette.onPending
                    else -> palette.textMuted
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
                        .cornerRadius(palette.chipCorner)
                        .clickable(
                            actionRunCallback<SetListeningModeGlanceAction>(
                                actionParametersOf(PARAM_MODE_BYTE to mode.wireByte.toInt())
                            )
                        )
                        .padding(vertical = buttonPadding, horizontal = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (pending) "$label…" else label,
                        style = TextStyle(
                            color = fg,
                            fontSize = fontSize,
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
        Box(
            modifier = GlanceModifier
                .fillMaxWidth()
                .background(if (isBusy) palette.pending else palette.accent)
                .cornerRadius(palette.chipCorner)
                .clickable(actionRunCallback<ConnectGlanceAction>())
                .padding(vertical = buttonPadding + 1.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = if (isBusy) "Connecting…" else "Connect AirPods",
                style = TextStyle(
                    color = if (isBusy) palette.onPending else palette.onAccent,
                    fontSize = (fontSize.value + 1f).sp,
                    fontWeight = FontWeight.Bold
                )
            )
        }
    }
}

private fun controlStatusText(snapshot: ApodsSnapshot): String = when (snapshot.connectionPhase) {
    ConnectionPhase.READY -> modeLabel(snapshot.listeningMode)
    ConnectionPhase.BLE_NEARBY -> "Nearby"
    ConnectionPhase.CONNECTING_AUDIO,
    ConnectionPhase.CONNECTING_AACP,
    ConnectionPhase.HANDSHAKING -> "Connecting"
    ConnectionPhase.RECONNECTING -> "Reconnecting"
    ConnectionPhase.DISCONNECTED -> "Not connected"
}

private fun controlStatusColor(snapshot: ApodsSnapshot, palette: WidgetPalette): ColorProvider =
    when (snapshot.connectionPhase) {
        ConnectionPhase.READY -> palette.ready
        ConnectionPhase.BLE_NEARBY -> palette.accent
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> palette.warning
        ConnectionPhase.DISCONNECTED -> palette.textMuted
    }

/** A label over a large percentage, for the tall layout. Charging shows in green with a bolt. */
@Composable
private fun ControlBatteryCell(
    label: String,
    reading: BatteryReading?,
    modifier: GlanceModifier,
    isLastKnown: Boolean = false
) {
    val palette = LocalWidgetPalette.current
    val charging = reading?.status == ChargeStatus.CHARGING
    val valueColor = when {
        reading == null || isLastKnown -> palette.textMuted
        charging -> palette.ready
        reading.level <= 10 -> palette.error
        reading.level <= 25 -> palette.warning
        else -> palette.textPrimary
    }
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = TextStyle(color = palette.textMuted, fontSize = 12.sp, fontWeight = FontWeight.Medium),
            maxLines = 1
        )
        Text(
            text = reading?.let { "${it.level}%" + if (charging) " ⚡" else "" } ?: "—",
            style = TextStyle(color = valueColor, fontSize = 24.sp, fontWeight = FontWeight.Bold),
            maxLines = 1
        )
    }
}

/**
 * Single-line "L 79%" battery readout. The stacked label-over-value cell the 2x1 battery widget
 * uses is too tall here: it pushed the mode pills out of a one-row widget and clipped their labels.
 */
@Composable
private fun ControlBatteryChip(label: String, reading: BatteryReading?, isLastKnown: Boolean = false) {
    val palette = LocalWidgetPalette.current
    val value = reading?.let {
        "${it.level}%" + if (it.status == ChargeStatus.CHARGING) "⚡" else ""
    } ?: "—"
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = label,
            style = TextStyle(
                color = palette.textMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium
            )
        )
        Spacer(modifier = GlanceModifier.width(3.dp))
        Text(
            text = value,
            style = TextStyle(
                color = if (isLastKnown) palette.textMuted else palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
    }
}
