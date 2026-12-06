package com.fenix.apods

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import com.fenix.apods.ui.theme.ApodsThemeStyle
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Draws the main screens in every theme with demo AirPods data and saves them as PNGs in
 * app/build/outputs/theme-screenshots. Off by default; run with:
 *
 *     ./gradlew :app:testDebugUnitTest -PapodsThemeScreenshots --tests '*ThemeScreenshotTest*'
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class ThemeScreenshotTest(
    private val style: ApodsThemeStyle,
    private val dark: Boolean,
    private val route: String
) {
    @Test
    fun capture() {
        assumeTrue(System.getProperty("apods.themeScreenshots") == "true")
        // Robolectric stops running Compose animation frames after the first test in a JVM, so
        // draw the settled screens: with animations off the entrances and rings skip to the end.
        Settings.Global.putFloat(
            RuntimeEnvironment.getApplication().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            0f
        )
        val intent = Intent(RuntimeEnvironment.getApplication(), ThemeShowcaseActivity::class.java)
            .putExtra("theme", style.name)
            .putExtra("route", route)
            .putExtra("mode", if (dark) "dark" else "light")
        val controller = Robolectric.buildActivity(ThemeShowcaseActivity::class.java, intent).setup()
        val activity = controller.get()
        // Let navigation, entrance animations and the battery rings settle.
        repeat(4) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800)) }

        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/outputs/theme-screenshots").apply { mkdirs() }
        val name = "${style.name.lowercase()}_${if (dark) "dark" else "light"}_$route.png"
        File(dir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        controller.pause().stop().destroy()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}-{2}")
        fun cases(): List<Array<Any>> = ApodsThemeStyle.entries.flatMap { style ->
            listOf(
                arrayOf<Any>(style, true, "pods"),
                arrayOf<Any>(style, true, "audio"),
                arrayOf<Any>(style, true, "settings"),
                arrayOf<Any>(style, false, "pods"),
                arrayOf<Any>(style, false, "settings")
            )
        }
    }
}
