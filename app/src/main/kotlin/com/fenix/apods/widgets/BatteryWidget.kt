package com.fenix.apods.widgets

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.fenix.apods.MainActivity
import com.fenix.apods.engine.ApodsEngine
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.ui.components.modeLabel

/**
 * 2x1 Glance Home Screen Battery Widget showing 1% Left / Right / Case telemetry and connection state.
 */
class BatteryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val engine = ApodsEngine.getInstance(context.applicationContext)
        provideContent {
            val snapshot by engine.snapshot.collectAsState()
            ProvideWidgetPalette(context) { BatteryWidgetContent(snapshot) }
        }
    }
}

class BatteryWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = BatteryWidget()
}

@Composable
private fun BatteryWidgetContent(snapshot: ApodsSnapshot) {
    val palette = LocalWidgetPalette.current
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
        ConnectionPhase.READY -> palette.ready
        ConnectionPhase.BLE_NEARBY -> palette.accent
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> palette.warning
        ConnectionPhase.DISCONNECTED -> palette.textMuted
    }

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.border)
            .cornerRadius(palette.corner)
            .padding(1.dp)
    ) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(palette.surface)
                .cornerRadius(palette.corner - 1.dp)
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
                        color = palette.textPrimary,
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
                        color = statusColor,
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
    val palette = LocalWidgetPalette.current
    val valueColor = when {
        reading == null || isLastKnown -> palette.textMuted
        reading.status == ChargeStatus.CHARGING -> palette.ready
        reading.level <= 10 -> palette.error
        reading.level <= 25 -> palette.warning
        else -> palette.textPrimary
    }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = palette.textMuted,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium
            )
        )
        Text(
            text = value,
            style = TextStyle(
                color = valueColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
        )
    }
}
