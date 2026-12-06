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
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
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
import com.fenix.apods.ui.components.modeLabel

private val WidgetBorderColor = Color(0xFF283144)
private val WidgetSurfaceColor = Color(0xFF0E1118)
private val WidgetTextPrimary = Color(0xFFF5F7FA)
private val WidgetTextMuted = Color(0xFF9BA5B6)
private val WidgetAccentBlue = Color(0xFF0A84FF)
private val WidgetReadyGreen = Color(0xFF30D158)
private val WidgetWarningAmber = Color(0xFFFF9F0A)
private val WidgetErrorRed = Color(0xFFFF453A)

/**
 * 2x1 Glance Home Screen Battery Widget showing 1% Left / Right / Case telemetry and connection state.
 */
class BatteryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val engine = ApodsEngine.getInstance(context.applicationContext)
        provideContent {
            val snapshot by engine.snapshot.collectAsState()
            BatteryWidgetContent(snapshot)
        }
    }
}

class BatteryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BatteryWidget()
}

@Composable
private fun BatteryWidgetContent(snapshot: ApodsSnapshot) {
    val statusText = when (snapshot.connectionPhase) {
        ConnectionPhase.READY -> modeLabel(snapshot.listeningMode)
        ConnectionPhase.BLE_NEARBY -> "Nearby"
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING -> "Connecting"
        ConnectionPhase.RECONNECTING -> "Reconnecting"
        ConnectionPhase.DISCONNECTED -> "Standby"
    }
    val statusColor = when (snapshot.connectionPhase) {
        ConnectionPhase.READY -> WidgetReadyGreen
        ConnectionPhase.BLE_NEARBY -> WidgetAccentBlue
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> WidgetWarningAmber
        ConnectionPhase.DISCONNECTED -> WidgetTextMuted
    }

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(WidgetBorderColor)
            .cornerRadius(22.dp)
            .padding(1.dp)
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(WidgetSurfaceColor)
                .cornerRadius(21.dp)
                .clickable(actionStartActivity<MainActivity>())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = snapshot.targetName,
                    style = TextStyle(
                        color = ColorProvider(WidgetTextPrimary),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1,
                    modifier = GlanceModifier.defaultWeight()
                )
                Spacer(modifier = GlanceModifier.width(6.dp))
                Text(
                    text = statusText,
                    style = TextStyle(
                        color = ColorProvider(statusColor),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    maxLines = 1
                )
            }
            Spacer(modifier = GlanceModifier.height(6.dp))
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WidgetBatteryCell("L", snapshot.leftBattery, GlanceModifier.defaultWeight())
                WidgetBatteryCell("R", snapshot.rightBattery, GlanceModifier.defaultWeight())
                WidgetBatteryCell(
                    "Case",
                    snapshot.caseBattery,
                    GlanceModifier.defaultWeight(),
                    isLastKnown = snapshot.caseBatteryIsLastKnown
                )
            }
        }
    }
}

@Composable
internal fun WidgetBatteryCell(
    label: String,
    reading: BatteryReading?,
    modifier: GlanceModifier = GlanceModifier
,
    isLastKnown: Boolean = false
) {
    val value = if (reading != null) {
        val bolt = if (reading.status == ChargeStatus.CHARGING) "⚡" else ""
        "${reading.level}%$bolt"
    } else {
        "—"
    }
    val valueColor = when {
        reading == null || isLastKnown -> WidgetTextMuted
        reading.status == ChargeStatus.CHARGING -> WidgetReadyGreen
        reading.level <= 10 -> WidgetErrorRed
        reading.level <= 25 -> WidgetWarningAmber
        else -> WidgetTextPrimary
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = ColorProvider(WidgetTextMuted),
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        )
        Text(
            text = value,
            style = TextStyle(
                color = ColorProvider(valueColor),
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        )
    }
}
