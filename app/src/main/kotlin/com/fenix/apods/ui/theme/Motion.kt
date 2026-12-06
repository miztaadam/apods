package com.fenix.apods.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

val LocalReducedMotion = staticCompositionLocalOf { false }

object ApodsMotion {
    const val PRESS_SCALE = 0.97f

    fun <T> standardSpring(reducedMotion: Boolean): AnimationSpec<T> =
        if (reducedMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            )
        }

    fun <T> sheetSpring(reducedMotion: Boolean): AnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = 160)
        } else {
            spring(
                dampingRatio = 0.84f,
                stiffness = 380f
            )
        }

    fun <T> pressSpring(reducedMotion: Boolean): AnimationSpec<T> =
        if (reducedMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh
            )
        }

    /** Colour changes: status lights, glows and switching themes. */
    fun <T> colorFade(reducedMotion: Boolean): AnimationSpec<T> =
        if (reducedMotion) snap() else tween(durationMillis = 420, easing = FastOutSlowInEasing)

    fun <T> pillSpring(reducedMotion: Boolean): AnimationSpec<T> =
        if (reducedMotion) {
            snap()
        } else {
            spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMedium
            )
        }
}

fun isReducedMotionEnabled(context: Context): Boolean = try {
    val scale = Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1.0f
    )
    scale <= 0f
} catch (_: Throwable) {
    false
}

@Composable
fun ProvideApodsMotion(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    CompositionLocalProvider(LocalReducedMotion provides reducedMotion, content = content)
}
