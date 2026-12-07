package com.fenix.apods.ui.components

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.fenix.apods.ui.theme.ApodsTheme
import com.fenix.apods.ui.theme.ApodsThemeStyle
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Draws the AppsbyAdam sign-off on light and dark themes. Writes PNGs to
 * build/outputs/brand-screenshots; runs only with -PapodsThemeScreenshots.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w400dp-h200dp-xxhdpi")
class BrandSignoffScreenshotTest(
    private val style: ApodsThemeStyle,
    private val dark: Boolean
) {
    @Test
    fun capture() {
        assumeTrue(System.getProperty("apods.themeScreenshots") == "true")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            ApodsTheme(darkTheme = dark, style = style) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(modifier = Modifier.padding(16.dp)) { AppsbyAdamSignoff() }
                }
            }
        }
        repeat(2) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500)) }
        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/outputs/brand-screenshots").apply { mkdirs() }
        val name = "signoff_${style.name.lowercase()}_${if (dark) "dark" else "light"}.png"
        File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        controller.pause().stop().destroy()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = listOf(
            arrayOf(ApodsThemeStyle.entries.first(), true),
            arrayOf(ApodsThemeStyle.entries.first(), false),
            arrayOf(ApodsThemeStyle.entries[2], true),
            arrayOf(ApodsThemeStyle.entries[3], false)
        )
    }
}
