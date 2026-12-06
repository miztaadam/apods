package com.fenix.apods.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

val LocalApodsDarkTheme = staticCompositionLocalOf { true }

private val ApodsDarkColorScheme = darkColorScheme(
    primary = ApodsColors.AccentBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0D2E57),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = ApodsColors.AccentCyan,
    onSecondary = Color(0xFF00202C),
    secondaryContainer = Color(0xFF122C3B),
    onSecondaryContainer = Color(0xFFC5EEFF),
    tertiary = ApodsColors.ReadyGreen,
    onTertiary = Color(0xFF00290C),
    tertiaryContainer = Color(0xFF0F351B),
    onTertiaryContainer = Color(0xFFC4FAD0),
    background = ApodsColors.DarkBackground,
    onBackground = ApodsColors.DarkOnSurface,
    surface = ApodsColors.DarkSurface,
    onSurface = ApodsColors.DarkOnSurface,
    surfaceVariant = ApodsColors.DarkSurfaceElevated,
    onSurfaceVariant = ApodsColors.DarkOnSurfaceMuted,
    surfaceContainerLowest = ApodsColors.DarkBackground,
    surfaceContainerLow = ApodsColors.DarkSurface,
    surfaceContainer = ApodsColors.DarkSurfaceElevated,
    surfaceContainerHigh = ApodsColors.DarkSurfaceContainerHigh,
    surfaceContainerHighest = ApodsColors.DarkSurfaceContainerHighest,
    outline = ApodsColors.DarkOutline,
    outlineVariant = Color(0xFF1E2534),
    error = ApodsColors.ErrorRed,
    onError = Color.White,
    errorContainer = ApodsColors.ErrorContainerDark,
    onErrorContainer = Color(0xFFFFDAD6)
)

private val ApodsLightColorScheme = lightColorScheme(
    primary = ApodsColors.AccentBlueLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = Color(0xFF00295C),
    secondary = ApodsColors.AccentCyanLight,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3F1FF),
    onSecondaryContainer = Color(0xFF002C3C),
    tertiary = ApodsColors.ReadyGreenLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7F7DF),
    onTertiaryContainer = Color(0xFF083915),
    background = ApodsColors.LightBackground,
    onBackground = ApodsColors.LightOnSurface,
    surface = ApodsColors.LightSurface,
    onSurface = ApodsColors.LightOnSurface,
    surfaceVariant = ApodsColors.LightSurfaceElevated,
    onSurfaceVariant = ApodsColors.LightOnSurfaceMuted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = ApodsColors.LightBackground,
    surfaceContainer = ApodsColors.LightSurface,
    surfaceContainerHigh = ApodsColors.LightSurfaceElevated,
    surfaceContainerHighest = ApodsColors.LightSurfaceContainerHigh,
    outline = ApodsColors.LightOutline,
    outlineVariant = Color(0xFFDCE3EE),
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = ApodsColors.ErrorContainerLight,
    onErrorContainer = Color(0xFF7A120E)
)

/**
 * Vertical specular border brush mimicking machined anodized aluminum in dark mode and
 * crisp cool porcelain edge definition in light mode.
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

@Composable
fun rememberSpecularBorderBrush(): Brush {
    val isDark = LocalApodsDarkTheme.current
    return remember(isDark) { specularBorderBrush(isDark) }
}

@Composable
fun apodsSemanticGreen(): Color =
    if (LocalApodsDarkTheme.current) ApodsColors.ReadyGreen else ApodsColors.ReadyGreenLight

@Composable
fun apodsSemanticAmber(): Color =
    if (LocalApodsDarkTheme.current) ApodsColors.WarningAmber else ApodsColors.WarningAmberLight

@Composable
fun apodsSemanticCyan(): Color =
    if (LocalApodsDarkTheme.current) ApodsColors.AccentCyan else ApodsColors.AccentCyanLight

@Composable
fun ApodsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ApodsDarkColorScheme else ApodsLightColorScheme
    CompositionLocalProvider(LocalApodsDarkTheme provides darkTheme) {
        ProvideApodsMotion {
            MaterialTheme(
                colorScheme = colorScheme,
                typography = ApodsTypography,
                content = content
            )
        }
    }
}
