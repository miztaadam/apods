package com.fenix.apods.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val ApodsDarkColorScheme = darkColorScheme(
    primary = ApodsColors.AccentBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF0D2E57),
    onPrimaryContainer = Color(0xFFD6E9FF),
    secondary = ApodsColors.AccentCyan,
    onSecondary = Color(0xFF00202C),
    secondaryContainer = Color(0xFF143140),
    onSecondaryContainer = Color(0xFFC5EEFF),
    tertiary = ApodsColors.ReadyGreen,
    onTertiary = Color(0xFF00290C),
    tertiaryContainer = Color(0xFF10381C),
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
    surfaceContainerHighest = Color(0xFF2B3242),
    outline = ApodsColors.DarkOutline,
    outlineVariant = Color(0xFF222836),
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
    secondary = Color(0xFF006788),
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
    outlineVariant = Color(0xFFE3E8F0),
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = ApodsColors.ErrorContainerLight,
    onErrorContainer = Color(0xFF7A120E)
)

@Composable
fun ApodsTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) ApodsDarkColorScheme else ApodsLightColorScheme
    ProvideApodsMotion {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = ApodsTypography,
            content = content
        )
    }
}
