package com.fenix.apods.widgets

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.glance.unit.ColorProvider
import com.fenix.apods.ui.theme.ApodsAppearance
import com.fenix.apods.ui.theme.ApodsColors
import com.fenix.apods.ui.theme.ApodsThemeStore
import com.fenix.apods.ui.theme.ApodsThemeStyle
import com.fenix.apods.ui.theme.colorScheme
import com.fenix.apods.ui.theme.widgetCornerRadius
import androidx.glance.color.ColorProvider as DayNightColorProvider

/**
 * The colours and corners a home screen widget draws with, taken from the theme picked in the app.
 * When the app follows the phone's light or dark setting, every colour carries both versions and
 * the launcher picks one, so the widget switches with the phone without needing a redraw.
 */
internal class WidgetPalette(
    val border: ColorProvider,
    val surface: ColorProvider,
    val surfaceElevated: ColorProvider,
    val textPrimary: ColorProvider,
    val textMuted: ColorProvider,
    val accent: ColorProvider,
    val onAccent: ColorProvider,
    val pending: ColorProvider,
    val onPending: ColorProvider,
    val ready: ColorProvider,
    val warning: ColorProvider,
    val error: ColorProvider,
    val corner: Dp,
    val chipCorner: Dp
)

internal fun widgetPalette(
    context: Context,
    style: ApodsThemeStyle,
    appearance: ApodsAppearance
): WidgetPalette {
    // null: follow the phone; true / false: always dark / always light.
    val forcedDark: Boolean? = when {
        style.alwaysDark -> true
        appearance == ApodsAppearance.DARK -> true
        appearance == ApodsAppearance.LIGHT -> false
        else -> null
    }
    val darkScheme = style.colorScheme(context, dark = true)
    val lightScheme = style.colorScheme(context, dark = false)

    fun color(pick: (scheme: ColorScheme, dark: Boolean) -> Color): ColorProvider = when (forcedDark) {
        null -> DayNightColorProvider(day = pick(lightScheme, false), night = pick(darkScheme, true))
        true -> ColorProvider(pick(darkScheme, true))
        false -> ColorProvider(pick(lightScheme, false))
    }

    val corner = style.widgetCornerRadius()
    return WidgetPalette(
        border = color { s, _ -> s.outlineVariant },
        surface = color { s, _ -> s.surfaceContainer },
        surfaceElevated = color { s, _ -> s.surfaceContainerHighest },
        textPrimary = color { s, _ -> s.onSurface },
        textMuted = color { s, _ -> s.onSurfaceVariant },
        accent = color { s, _ -> s.primary },
        onAccent = color { s, _ -> s.onPrimary },
        pending = color { s, _ -> s.primaryContainer },
        onPending = color { s, _ -> s.onPrimaryContainer },
        // Status colours keep their meaning in every theme, as they do in the app.
        ready = color { _, dark -> if (dark) ApodsColors.ReadyGreen else ApodsColors.ReadyGreenLight },
        warning = color { _, dark -> if (dark) ApodsColors.WarningAmber else ApodsColors.WarningAmberLight },
        error = color { _, _ -> ApodsColors.ErrorRed },
        corner = corner,
        chipCorner = (corner.value * 0.6f).dp
    )
}

internal val LocalWidgetPalette = staticCompositionLocalOf<WidgetPalette> {
    error("Widget content must be wrapped in ProvideWidgetPalette")
}

/** Draws [content] with the app's current theme, redrawing when the theme or mode changes. */
@Composable
internal fun ProvideWidgetPalette(context: Context, content: @Composable () -> Unit) {
    val appContext = context.applicationContext
    val style by remember(appContext) { ApodsThemeStore.style(appContext) }.collectAsState()
    val appearance by remember(appContext) { ApodsThemeStore.appearance(appContext) }.collectAsState()
    val palette = remember(style, appearance) { widgetPalette(appContext, style, appearance) }
    CompositionLocalProvider(LocalWidgetPalette provides palette, content = content)
}
