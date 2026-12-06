package com.fenix.apods.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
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

/** The System / Light / Dark choice from Settings, kept in step with the saved value. */
@Composable
fun rememberApodsAppearance(): ApodsAppearance {
    val context = LocalContext.current
    val flow = remember(context) { ApodsThemeStore.appearance(context) }
    val appearance by flow.collectAsState()
    return appearance
}

/** Whether the app should draw dark: the Settings choice, or the phone's setting for System. */
@Composable
fun rememberApodsDarkTheme(): Boolean = rememberApodsAppearance().isDark(isSystemInDarkTheme())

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

/** Fades between colour schemes so switching theme, or light and dark, is smooth. */
@Composable
private fun animateColorScheme(target: ColorScheme): ColorScheme {
    val context = LocalContext.current
    val reducedMotion = remember(context) { isReducedMotionEnabled(context) }
    val spec = ApodsMotion.colorFade<Color>(reducedMotion)

    @Composable
    fun fade(color: Color, label: String): Color = animateColorAsState(color, spec, label = label).value

    return target.copy(
        primary = fade(target.primary, "primary"),
        onPrimary = fade(target.onPrimary, "onPrimary"),
        primaryContainer = fade(target.primaryContainer, "primaryContainer"),
        onPrimaryContainer = fade(target.onPrimaryContainer, "onPrimaryContainer"),
        secondary = fade(target.secondary, "secondary"),
        onSecondary = fade(target.onSecondary, "onSecondary"),
        secondaryContainer = fade(target.secondaryContainer, "secondaryContainer"),
        onSecondaryContainer = fade(target.onSecondaryContainer, "onSecondaryContainer"),
        tertiary = fade(target.tertiary, "tertiary"),
        onTertiary = fade(target.onTertiary, "onTertiary"),
        background = fade(target.background, "background"),
        onBackground = fade(target.onBackground, "onBackground"),
        surface = fade(target.surface, "surface"),
        onSurface = fade(target.onSurface, "onSurface"),
        surfaceVariant = fade(target.surfaceVariant, "surfaceVariant"),
        onSurfaceVariant = fade(target.onSurfaceVariant, "onSurfaceVariant"),
        surfaceContainerLowest = fade(target.surfaceContainerLowest, "surfaceContainerLowest"),
        surfaceContainerLow = fade(target.surfaceContainerLow, "surfaceContainerLow"),
        surfaceContainer = fade(target.surfaceContainer, "surfaceContainer"),
        surfaceContainerHigh = fade(target.surfaceContainerHigh, "surfaceContainerHigh"),
        surfaceContainerHighest = fade(target.surfaceContainerHighest, "surfaceContainerHighest"),
        outline = fade(target.outline, "outline"),
        outlineVariant = fade(target.outlineVariant, "outlineVariant")
    )
}

@Composable
fun ApodsTheme(
    darkTheme: Boolean = rememberApodsDarkTheme(),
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
                colorScheme = animateColorScheme(colorScheme),
                shapes = shapes,
                typography = typography,
                content = content
            )
        }
    }
}
