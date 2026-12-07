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
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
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

/**
 * Home screen battery widget showing 1% Left / Right / Case telemetry and connection state.
 * It is placed at 2x1 but can be resized, so it lays itself out for the size it is given.
 */
class BatteryWidget : GlanceAppWidget() {
    // Exact, not Responsive: some launchers (the X10's among them) report the placed size in a way
    // Responsive buckets never match, which left the one-row layout floating in a taller slot.
    override val sizeMode = SizeMode.Exact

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

/** One home screen row is about 77dp on the X10, two rows about 153dp. */
private val TALL_MIN_HEIGHT = 110.dp

/** Three rows or more: room to list the batteries one under another. */
private val LIST_MIN_HEIGHT = 190.dp

/** Narrower than this, the large figures shrink so three of them still fit side by side. */
private val WIDE_MIN_WIDTH = 220.dp

@Composable
internal fun BatteryWidgetContent(snapshot: ApodsSnapshot) {
    val palette = LocalWidgetPalette.current
    val size = LocalSize.current

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.border)
            .cornerRadius(palette.corner)
            .padding(1.dp)
    ) {
        when {
            size.height >= LIST_MIN_HEIGHT -> BatteryWidgetList(snapshot, wide = size.width >= WIDE_MIN_WIDTH)
            size.height >= TALL_MIN_HEIGHT -> BatteryWidgetTall(snapshot, wide = size.width >= WIDE_MIN_WIDTH)
            else -> BatteryWidgetCompact(snapshot)
        }
    }
}

/** The inner surface every layout draws on; tapping anywhere opens the app. */
@Composable
private fun BatterySurface(
    horizontalPadding: Dp,
    verticalPadding: Dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalWidgetPalette.current
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(palette.surface)
            .cornerRadius(palette.corner - 1.dp)
            .clickable(actionStartActivity<MainActivity>())
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        content()
    }
}

/** One row: the name and state over three small figures. */
@Composable
private fun BatteryWidgetCompact(snapshot: ApodsSnapshot) {
    BatterySurface(horizontalPadding = 12.dp, verticalPadding = 8.dp) {
        BatteryHeader(snapshot, nameSize = 13.sp, statusSize = 11.sp)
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

/**
 * Two rows: the name and state pinned to the top and large figures centred in the space below,
 * instead of the one-row layout bunched in the middle of an empty slot.
 */
@Composable
private fun BatteryWidgetTall(snapshot: ApodsSnapshot, wide: Boolean) {
    val valueSize = if (wide) 26.sp else 18.sp
    BatterySurface(horizontalPadding = 14.dp, verticalPadding = 12.dp) {
        BatteryHeader(snapshot, nameSize = 15.sp, statusSize = 12.sp, stacked = !wide)
        Spacer(modifier = GlanceModifier.defaultWeight())
        Row(
            modifier = GlanceModifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WidgetBatteryCell("Left", snapshot.leftBattery, GlanceModifier.defaultWeight(), 12.sp, valueSize)
            WidgetBatteryCell("Right", snapshot.rightBattery, GlanceModifier.defaultWeight(), 12.sp, valueSize)
            WidgetBatteryCell(
                "Case",
                snapshot.caseBattery,
                GlanceModifier.defaultWeight(),
                12.sp,
                valueSize,
                isLastKnown = snapshot.caseBatteryIsLastKnown
            )
        }
        Spacer(modifier = GlanceModifier.defaultWeight())
    }
}

/** Three rows or more: one line per battery, label on the left and figure on the right. */
@Composable
private fun BatteryWidgetList(snapshot: ApodsSnapshot, wide: Boolean) {
    BatterySurface(horizontalPadding = 16.dp, verticalPadding = 14.dp) {
        BatteryHeader(snapshot, nameSize = 16.sp, statusSize = 12.sp, stacked = !wide)
        Spacer(modifier = GlanceModifier.defaultWeight())
        BatteryListRow("Left", snapshot.leftBattery)
        Spacer(modifier = GlanceModifier.defaultWeight())
        BatteryListRow("Right", snapshot.rightBattery)
        Spacer(modifier = GlanceModifier.defaultWeight())
        BatteryListRow("Case", snapshot.caseBattery, isLastKnown = snapshot.caseBatteryIsLastKnown)
        Spacer(modifier = GlanceModifier.defaultWeight())
    }
}

@Composable
private fun BatteryHeader(
    snapshot: ApodsSnapshot,
    nameSize: TextUnit,
    statusSize: TextUnit,
    stacked: Boolean = false
) {
    val palette = LocalWidgetPalette.current
    if (stacked) {
        // Narrow: the state goes under the name so the name is not cut short beside it.
        Column(modifier = GlanceModifier.fillMaxWidth()) {
            Text(
                text = snapshot.targetName,
                style = TextStyle(color = palette.textPrimary, fontSize = nameSize, fontWeight = FontWeight.Bold),
                maxLines = 1
            )
            Text(
                text = batteryStatusText(snapshot),
                style = TextStyle(
                    color = batteryStatusColor(snapshot, palette),
                    fontSize = statusSize,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
        return
    }
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = snapshot.targetName,
            style = TextStyle(
                color = palette.textPrimary,
                fontSize = nameSize,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight()
        )
        Spacer(modifier = GlanceModifier.width(6.dp))
        Text(
            text = batteryStatusText(snapshot),
            style = TextStyle(
                color = batteryStatusColor(snapshot, palette),
                fontSize = statusSize,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun BatteryListRow(label: String, reading: BatteryReading?, isLastKnown: Boolean = false) {
    val palette = LocalWidgetPalette.current
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = TextStyle(color = palette.textMuted, fontSize = 14.sp, fontWeight = FontWeight.Medium),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight()
        )
        Text(
            text = batteryValueText(reading),
            style = TextStyle(
                color = batteryValueColor(reading, isLastKnown, palette),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
    }
}

private fun batteryStatusText(snapshot: ApodsSnapshot): String = when (snapshot.connectionPhase) {
    ConnectionPhase.READY -> modeLabel(snapshot.listeningMode)
    ConnectionPhase.BLE_NEARBY -> "Nearby"
    ConnectionPhase.CONNECTING_AUDIO,
    ConnectionPhase.CONNECTING_AACP,
    ConnectionPhase.HANDSHAKING -> "Connecting"
    ConnectionPhase.RECONNECTING -> "Reconnecting"
    ConnectionPhase.DISCONNECTED -> "Standby"
}

private fun batteryStatusColor(snapshot: ApodsSnapshot, palette: WidgetPalette): ColorProvider =
    when (snapshot.connectionPhase) {
        ConnectionPhase.READY -> palette.ready
        ConnectionPhase.BLE_NEARBY -> palette.accent
        ConnectionPhase.CONNECTING_AUDIO,
        ConnectionPhase.CONNECTING_AACP,
        ConnectionPhase.HANDSHAKING,
        ConnectionPhase.RECONNECTING -> palette.warning
        ConnectionPhase.DISCONNECTED -> palette.textMuted
    }

private fun batteryValueText(reading: BatteryReading?, withBolt: Boolean = true): String =
    reading?.let { "${it.level}%" + if (withBolt && it.status == ChargeStatus.CHARGING) "⚡" else "" } ?: "—"

private fun batteryValueColor(reading: BatteryReading?, isLastKnown: Boolean, palette: WidgetPalette): ColorProvider =
    when {
        reading == null || isLastKnown -> palette.textMuted
        reading.status == ChargeStatus.CHARGING -> palette.ready
        reading.level <= 10 -> palette.error
        reading.level <= 25 -> palette.warning
        else -> palette.textPrimary
    }

/** A label over a percentage. Charging puts the bolt by the label, so "100%" still fits a narrow cell. */
@Composable
internal fun WidgetBatteryCell(
    label: String,
    reading: BatteryReading?,
    modifier: GlanceModifier = GlanceModifier,
    labelSize: TextUnit = 10.sp,
    valueSize: TextUnit = 14.sp,
    isLastKnown: Boolean = false
) {
    val palette = LocalWidgetPalette.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = if (reading?.status == ChargeStatus.CHARGING) "$label ⚡" else label,
            style = TextStyle(
                color = palette.textMuted,
                fontSize = labelSize,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
        Text(
            text = batteryValueText(reading, withBolt = false),
            style = TextStyle(
                color = batteryValueColor(reading, isLastKnown, palette),
                fontSize = valueSize,
                fontWeight = FontWeight.Bold
            ),
            maxLines = 1
        )
    }
}
