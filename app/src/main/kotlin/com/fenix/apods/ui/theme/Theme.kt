package com.fenix.apods.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val LocalApodsDarkTheme = staticCompositionLocalOf { true }

/** The theme the UI is drawn in. */
val LocalApodsThemeStyle = staticCompositionLocalOf { ApodsThemeStyle.DEFAULT }

/** The edge brush for cards in the current theme. */
val LocalApodsCardBorder = staticCompositionLocalOf<Brush> { specularBorderBrush(true) }

/**
 * Vertical specular border brush mimicking machined anodized aluminum in dark mode and
 * crisp cool porcelain edge definition in light mode. This is the Obsidian card edge.
 */
fun specularBorderBrush(isDark: Boolean): Brush = if (isDark) {
    Brush.verticalGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.11f),
            Color.White.copy(alpha = 0.02f)
        )
    )
} else {
    Brush.verticalGradient(
        colors = listOf(
            ApodsColors.LightOutline.copy(alpha = 0.55f),
            ApodsColors.LightOutline.copy(alpha = 0.95f)
        )
    )
}

/** The card edge for the current theme. */
@Composable
fun rememberSpecularBorderBrush(): Brush = LocalApodsCardBorder.current

@Composable
fun apodsSemanticGreen(): Color =
    if (LocalApodsDarkTheme.current) ApodsColors.ReadyGreen else ApodsColors.ReadyGreenLight

@Composable
fun apodsSemanticAmber(): Color =
    if (LocalApodsDarkTheme.current) ApodsColors.WarningAmber else ApodsColors.WarningAmberLight

/** The theme's second accent, used for charging and other "in progress" states. */
@Composable
fun apodsSemanticCyan(): Color = MaterialTheme.colorScheme.secondary

/** The theme picked in Settings, kept in step with the saved choice. */
@Composable
fun rememberApodsThemeStyle(): ApodsThemeStyle {
    val context = LocalContext.current
    val flow = remember(context) { ApodsThemeStore.style(context) }
    val style by flow.collectAsState()
    return style
}

/**
 * Keeps the status and navigation bar icons readable. They follow the system setting by default,
 * which is wrong when a theme stays dark while the phone is in light mode.
 */
@Composable
private fun SystemBarAppearance(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun ApodsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    style: ApodsThemeStyle = rememberApodsThemeStyle(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val dark = darkTheme || style.alwaysDark
    val colorScheme = remember(style, dark, context) { style.colorScheme(context, dark) }
    val cardBorder = remember(style, dark, colorScheme) { style.cardBorderBrush(dark, colorScheme) }
    SystemBarAppearance(dark)
    val shapes = remember(style) { style.shapes() }
    val typography = remember(style) { style.typography() }
    CompositionLocalProvider(
        LocalApodsDarkTheme provides dark,
        LocalApodsThemeStyle provides style,
        LocalApodsCardBorder provides cardBorder
    ) {
        ProvideApodsMotion {
            MaterialTheme(
                colorScheme = colorScheme,
                shapes = shapes,
                typography = typography,
                content = content
            )
        }
    }
}
