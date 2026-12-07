package com.fenix.apods.widgets

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.compose
import androidx.glance.appwidget.provideContent
import com.fenix.apods.engine.store.ApodsSnapshot
import com.fenix.apods.engine.transport.ConnectionPhase
import com.fenix.apods.protocol.model.BatteryReading
import com.fenix.apods.protocol.model.ChargeStatus
import com.fenix.apods.protocol.model.DataSource
import com.fenix.apods.protocol.model.ListeningMode
import com.fenix.apods.protocol.model.PodComponent
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws the battery widget at the sizes a launcher can give it, to check each layout fills its
 * slot. Writes PNGs to build/outputs/widget-screenshots; runs only with -PapodsThemeScreenshots.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w400dp-h860dp-xxhdpi")
class WidgetScreenshotTest(
    private val label: String,
    private val widthDp: Int,
    private val heightDp: Int
) {
    private class PreviewBatteryWidget(private val snapshot: ApodsSnapshot) : GlanceAppWidget() {
        override val sizeMode = SizeMode.Exact
        override suspend fun provideGlance(context: Context, id: GlanceId) {
            provideContent { ProvideWidgetPalette(context) { BatteryWidgetContent(snapshot) } }
        }
    }

    @OptIn(ExperimentalGlanceApi::class)
    @Test
    fun capture() {
        assumeTrue(System.getProperty("apods.themeScreenshots") == "true")
        val context = RuntimeEnvironment.getApplication()
        fun reading(component: PodComponent, level: Int, status: ChargeStatus) =
            BatteryReading(component, level, status, DataSource.entries.first(), 0L)
        val snapshot = ApodsSnapshot(
            targetName = "AirPods Pro 3",
            connectionPhase = ConnectionPhase.READY,
            listeningMode = ListeningMode.entries.last(),
            leftBattery = reading(PodComponent.entries[0], 100, ChargeStatus.CHARGING),
            rightBattery = reading(PodComponent.entries[1], 82, ChargeStatus.DISCHARGING),
            caseBattery = reading(PodComponent.entries[2], 18, ChargeStatus.DISCHARGING)
        )
        val views = runBlocking {
            PreviewBatteryWidget(snapshot).compose(context, size = DpSize(widthDp.dp, heightDp.dp))
        }
        val density = context.resources.displayMetrics.density
        val w = (widthDp * density).toInt()
        val h = (heightDp * density).toInt()
        val host = FrameLayout(context)
        host.addView(views.apply(context, host))
        host.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        )
        host.layout(0, 0, w, h)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.rgb(40, 60, 80))
        host.draw(canvas)
        val dir = File("build/outputs/widget-screenshots").apply { mkdirs() }
        File(dir, "battery_$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    companion object {
        // One home screen row on the X10 is about 77dp tall and a column about 85dp wide.
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = listOf(
            arrayOf("2x1", 170, 77),
            arrayOf("4x1", 340, 77),
            arrayOf("2x2", 170, 153),
            arrayOf("3x2", 255, 153),
            arrayOf("4x2", 340, 153),
            arrayOf("2x3", 170, 230),
            arrayOf("4x3", 340, 230)
        )
    }
}
