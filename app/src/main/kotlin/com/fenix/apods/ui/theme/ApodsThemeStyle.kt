package com.fenix.apods.ui.theme

import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The app's selectable looks. Most have a dark and a light variant that follow the system setting;
 * one with [alwaysDark] stays dark either way.
 */
enum class ApodsThemeStyle(
    val displayName: String,
    val tagline: String,
    val alwaysDark: Boolean = false
) {
    OBSIDIAN("Obsidian", "Cool blue on deep black"),
    MIDNIGHT("Midnight", "Pure black and silver, always dark", alwaysDark = true),
    EMBER("Ember", "Warm copper and brass"),
    GLACIER("Glacier", "Teal and ice, light and airy"),
    ORCHID("Orchid", "Violet and rose with a soft glow"),
    WALLPAPER("Wallpaper", "Colours taken from your wallpaper");

    companion object {
        val DEFAULT = OBSIDIAN

        fun fromKey(key: String?): ApodsThemeStyle =
            entries.firstOrNull { it.name == key } ?: DEFAULT
    }
}

/** Whether the app follows the phone's light or dark setting or keeps to one of them. */
enum class ApodsAppearance(val displayName: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark");

    /** Whether to draw dark, given whether the phone itself is in dark mode. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        val DEFAULT = SYSTEM

        fun fromKey(key: String?): ApodsAppearance =
            entries.firstOrNull { it.name == key } ?: DEFAULT
    }
}

/** Holds the chosen theme for the whole process, so every window that draws Apods UI follows it. */
object ApodsThemeStore {
    private const val PREFS_NAME = "apods_ui_prefs"
    private const val KEY_APP_THEME = "app_theme"
    private const val KEY_APPEARANCE = "app_appearance"

    @Volatile
    private var state: MutableStateFlow<ApodsThemeStyle>? = null

    @Volatile
    private var appearanceState: MutableStateFlow<ApodsAppearance>? = null

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun ensure(context: Context): MutableStateFlow<ApodsThemeStyle> =
        state ?: synchronized(this) {
            state ?: MutableStateFlow(
                ApodsThemeStyle.fromKey(prefs(context).getString(KEY_APP_THEME, null))
            ).also { state = it }
        }

    fun style(context: Context): StateFlow<ApodsThemeStyle> = ensure(context).asStateFlow()

    fun setStyle(context: Context, style: ApodsThemeStyle) {
        prefs(context).edit().putString(KEY_APP_THEME, style.name).apply()
        ensure(context).value = style
    }

    private fun ensureAppearance(context: Context): MutableStateFlow<ApodsAppearance> =
        appearanceState ?: synchronized(this) {
            appearanceState ?: MutableStateFlow(
                ApodsAppearance.fromKey(prefs(context).getString(KEY_APPEARANCE, null))
            ).also { appearanceState = it }
        }

    fun appearance(context: Context): StateFlow<ApodsAppearance> = ensureAppearance(context).asStateFlow()

    fun setAppearance(context: Context, appearance: ApodsAppearance) {
        prefs(context).edit().putString(KEY_APPEARANCE, appearance.name).apply()
        ensureAppearance(context).value = appearance
        applyNightMode(context)
    }

    /**
     * Tells Android which mode the app is in, so windows drawn before Compose (the launch screen,
     * dialogs' window backgrounds) match the choice instead of the phone's setting.
     */
    fun applyNightMode(context: Context) {
        // Midnight is left out on purpose: forcing night mode for it would hide the phone's real
        // setting, which the theme picker needs to preview the other themes.
        val mode = when (ensureAppearance(context).value) {
            ApodsAppearance.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            ApodsAppearance.LIGHT -> UiModeManager.MODE_NIGHT_NO
            ApodsAppearance.DARK -> UiModeManager.MODE_NIGHT_YES
        }
        try {
            context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(mode)
        } catch (_: RuntimeException) {
            // Only affects the windows drawn before Compose; the app itself still follows the choice.
        }
    }
}

/** A small swatch description of a theme, used by the theme picker. */
data class ApodsThemePreview(
    val background: Color,
    val surface: Color,
    val primary: Color,
    val secondary: Color
)

internal fun ApodsThemeStyle.colorScheme(context: Context, dark: Boolean): ColorScheme = when (this) {
    ApodsThemeStyle.OBSIDIAN -> if (dark) ObsidianDark else ObsidianLight
    ApodsThemeStyle.MIDNIGHT -> MidnightDark
    ApodsThemeStyle.EMBER -> if (dark) EmberDark else EmberLight
    ApodsThemeStyle.GLACIER -> if (dark) GlacierDark else GlacierLight
    ApodsThemeStyle.ORCHID -> if (dark) OrchidDark else OrchidLight
    ApodsThemeStyle.WALLPAPER -> wallpaperScheme(context, dark)
}

private fun wallpaperScheme(context: Context, dark: Boolean): ColorScheme {
    val base = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    // Keep the "ready" colour green whatever the wallpaper is: it carries meaning.
    return if (dark) {
        base.copy(
            tertiary = ApodsColors.ReadyGreen,
            onTertiary = Color(0xFF00290C),
            tertiaryContainer = Color(0xFF0F351B),
            onTertiaryContainer = Color(0xFFC4FAD0)
        )
    } else {
        base.copy(
            tertiary = ApodsColors.ReadyGreenLight,
            onTertiary = Color.White,
            tertiaryContainer = Color(0xFFD7F7DF),
            onTertiaryContainer = Color(0xFF083915)
        )
    }
}

internal fun ApodsThemeStyle.preview(context: Context, dark: Boolean): ApodsThemePreview {
    val scheme = colorScheme(context, dark)
    return ApodsThemePreview(scheme.background, scheme.surfaceContainerHigh, scheme.primary, scheme.secondary)
}

internal fun ApodsThemeStyle.shapes(): Shapes = when (this) {
    ApodsThemeStyle.OBSIDIAN -> shapesOf(6, 10, 14, 20, 24)
    ApodsThemeStyle.MIDNIGHT -> shapesOf(6, 10, 14, 18, 22)
    ApodsThemeStyle.EMBER -> shapesOf(4, 8, 12, 16, 18)
    ApodsThemeStyle.GLACIER -> shapesOf(8, 12, 18, 24, 28)
    ApodsThemeStyle.ORCHID -> shapesOf(10, 14, 20, 26, 32)
    ApodsThemeStyle.WALLPAPER -> shapesOf(8, 12, 16, 24, 28)
}

/** Corner size for home screen widgets: the theme's card corners. */
internal fun ApodsThemeStyle.widgetCornerRadius(): Dp = when (this) {
    ApodsThemeStyle.OBSIDIAN -> 24.dp
    ApodsThemeStyle.MIDNIGHT -> 22.dp
    ApodsThemeStyle.EMBER -> 18.dp
    ApodsThemeStyle.GLACIER -> 28.dp
    ApodsThemeStyle.ORCHID -> 32.dp
    ApodsThemeStyle.WALLPAPER -> 28.dp
}

private fun shapesOf(xs: Int, s: Int, m: Int, l: Int, xl: Int) = Shapes(
    extraSmall = RoundedCornerShape(xs.dp),
    small = RoundedCornerShape(s.dp),
    medium = RoundedCornerShape(m.dp),
    large = RoundedCornerShape(l.dp),
    extraLarge = RoundedCornerShape(xl.dp)
)

internal fun ApodsThemeStyle.typography(): Typography = when (this) {
    ApodsThemeStyle.EMBER -> EmberTypography
    ApodsThemeStyle.GLACIER -> GlacierTypography
    else -> ApodsTypography
}

/** The edge drawn round cards. Each theme finishes its cards differently. */
internal fun ApodsThemeStyle.cardBorderBrush(dark: Boolean, scheme: ColorScheme): Brush = when (this) {
    ApodsThemeStyle.OBSIDIAN -> specularBorderBrush(dark)
    // Midnight cards are near-black on black, so a fine even edge keeps them apart.
    ApodsThemeStyle.MIDNIGHT -> SolidColor(Color.White.copy(alpha = 0.09f))
    // Ember cards sit on tone alone, with a faint warm light along the top edge.
    ApodsThemeStyle.EMBER -> Brush.verticalGradient(
        if (dark) {
            listOf(Color(0xFFFFB37A).copy(alpha = 0.16f), Color(0xFFFFB37A).copy(alpha = 0.0f))
        } else {
            listOf(Color(0xFFC2560F).copy(alpha = 0.14f), Color(0xFFC2560F).copy(alpha = 0.04f))
        }
    )
    // Glacier uses an even, frosty hairline.
    ApodsThemeStyle.GLACIER -> SolidColor(
        if (dark) Color(0xFF9FE3DA).copy(alpha = 0.12f) else Color(0xFF7FA7B5).copy(alpha = 0.35f)
    )
    // Orchid glows from violet at the top left to rose at the bottom right.
    ApodsThemeStyle.ORCHID -> Brush.linearGradient(
        if (dark) {
            listOf(Color(0xFFD08CFF).copy(alpha = 0.42f), Color(0xFFFF8FB8).copy(alpha = 0.10f))
        } else {
            listOf(Color(0xFF8A35C2).copy(alpha = 0.30f), Color(0xFFB3366A).copy(alpha = 0.12f))
        }
    )
    ApodsThemeStyle.WALLPAPER -> SolidColor(scheme.outlineVariant)
}

// ---------------------------------------------------------------- Obsidian (the original look)

internal val ObsidianDark = darkColorScheme(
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

internal val ObsidianLight = lightColorScheme(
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

// ---------------------------------------------------------------- Shared builder for the new looks

private class Palette(
    val primary: Color,
    val onPrimary: Color,
    val primaryContainer: Color,
    val onPrimaryContainer: Color,
    val secondary: Color,
    val onSecondary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val background: Color,
    val surface: Color,
    val elevated: Color,
    val high: Color,
    val highest: Color,
    val outline: Color,
    val outlineVariant: Color,
    val onSurface: Color,
    val muted: Color
)

private fun darkScheme(p: Palette) = darkColorScheme(
    primary = p.primary,
    onPrimary = p.onPrimary,
    primaryContainer = p.primaryContainer,
    onPrimaryContainer = p.onPrimaryContainer,
    secondary = p.secondary,
    onSecondary = p.onSecondary,
    secondaryContainer = p.secondaryContainer,
    onSecondaryContainer = p.onSecondaryContainer,
    tertiary = ApodsColors.ReadyGreen,
    onTertiary = Color(0xFF00290C),
    tertiaryContainer = Color(0xFF0F351B),
    onTertiaryContainer = Color(0xFFC4FAD0),
    background = p.background,
    onBackground = p.onSurface,
    surface = p.surface,
    onSurface = p.onSurface,
    surfaceVariant = p.elevated,
    onSurfaceVariant = p.muted,
    surfaceContainerLowest = p.background,
    surfaceContainerLow = p.surface,
    surfaceContainer = p.elevated,
    surfaceContainerHigh = p.high,
    surfaceContainerHighest = p.highest,
    outline = p.outline,
    outlineVariant = p.outlineVariant,
    error = ApodsColors.ErrorRed,
    onError = Color.White,
    errorContainer = ApodsColors.ErrorContainerDark,
    onErrorContainer = Color(0xFFFFDAD6)
)

private fun lightScheme(p: Palette) = lightColorScheme(
    primary = p.primary,
    onPrimary = p.onPrimary,
    primaryContainer = p.primaryContainer,
    onPrimaryContainer = p.onPrimaryContainer,
    secondary = p.secondary,
    onSecondary = p.onSecondary,
    secondaryContainer = p.secondaryContainer,
    onSecondaryContainer = p.onSecondaryContainer,
    tertiary = ApodsColors.ReadyGreenLight,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD7F7DF),
    onTertiaryContainer = Color(0xFF083915),
    background = p.background,
    onBackground = p.onSurface,
    surface = p.surface,
    onSurface = p.onSurface,
    surfaceVariant = p.elevated,
    onSurfaceVariant = p.muted,
    surfaceContainerLowest = p.surface,
    surfaceContainerLow = p.background,
    surfaceContainer = p.surface,
    surfaceContainerHigh = p.elevated,
    surfaceContainerHighest = p.high,
    outline = p.outline,
    outlineVariant = p.outlineVariant,
    error = Color(0xFFD92D20),
    onError = Color.White,
    errorContainer = ApodsColors.ErrorContainerLight,
    onErrorContainer = Color(0xFF7A120E)
)

// ---------------------------------------------------------------- Midnight

/** True black for OLED screens, with white and silver in place of a colour accent. */
internal val MidnightDark = darkScheme(
    Palette(
        primary = Color(0xFFF2F2F2),
        onPrimary = Color(0xFF000000),
        primaryContainer = Color(0xFF2A2A2A),
        onPrimaryContainer = Color(0xFFF2F2F2),
        secondary = Color(0xFFB4B4B4),
        onSecondary = Color(0xFF000000),
        secondaryContainer = Color(0xFF242424),
        onSecondaryContainer = Color(0xFFE6E6E6),
        background = Color(0xFF000000),
        surface = Color(0xFF0B0B0B),
        elevated = Color(0xFF141414),
        high = Color(0xFF1C1C1C),
        highest = Color(0xFF262626),
        outline = Color(0xFF333333),
        outlineVariant = Color(0xFF1C1C1C),
        onSurface = Color(0xFFF2F2F2),
        muted = Color(0xFF8F8F8F)
    )
)

// ---------------------------------------------------------------- Ember

internal val EmberDark = darkScheme(
    Palette(
        primary = Color(0xFFFF8A3D),
        onPrimary = Color(0xFF2B1200),
        primaryContainer = Color(0xFF4A2410),
        onPrimaryContainer = Color(0xFFFFDCC7),
        secondary = Color(0xFFF2C46D),
        onSecondary = Color(0xFF2A1E00),
        secondaryContainer = Color(0xFF3D2F12),
        onSecondaryContainer = Color(0xFFFCE7B8),
        background = Color(0xFF0C0A09),
        surface = Color(0xFF181412),
        elevated = Color(0xFF221C19),
        high = Color(0xFF2B2420),
        highest = Color(0xFF362D28),
        outline = Color(0xFF433830),
        outlineVariant = Color(0xFF2B2420),
        onSurface = Color(0xFFF7F1EC),
        muted = Color(0xFFB3A69B)
    )
)

internal val EmberLight = lightScheme(
    Palette(
        primary = Color(0xFFC2560F),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFE1CC),
        onPrimaryContainer = Color(0xFF3D1600),
        secondary = Color(0xFF8A6410),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFF8E6B8),
        onSecondaryContainer = Color(0xFF2B1E00),
        background = Color(0xFFF6F0E9),
        surface = Color(0xFFFFFBF7),
        elevated = Color(0xFFF0E7DE),
        high = Color(0xFFE8DDD2),
        highest = Color(0xFFDFD2C5),
        outline = Color(0xFFD3C4B5),
        outlineVariant = Color(0xFFE8DDD2),
        onSurface = Color(0xFF1F1915),
        muted = Color(0xFF6E6157)
    )
)

// ---------------------------------------------------------------- Glacier

internal val GlacierDark = darkScheme(
    Palette(
        primary = Color(0xFF4FD1C5),
        onPrimary = Color(0xFF00201D),
        primaryContainer = Color(0xFF0B3B37),
        onPrimaryContainer = Color(0xFFB8F5EE),
        secondary = Color(0xFF8AB4F8),
        onSecondary = Color(0xFF0A1F40),
        secondaryContainer = Color(0xFF1A2E4D),
        onSecondaryContainer = Color(0xFFD7E5FF),
        background = Color(0xFF070B10),
        surface = Color(0xFF0F161E),
        elevated = Color(0xFF16202B),
        high = Color(0xFF1D2A37),
        highest = Color(0xFF253444),
        outline = Color(0xFF2A3A4B),
        outlineVariant = Color(0xFF1D2A37),
        onSurface = Color(0xFFEEF6FB),
        muted = Color(0xFF93A7B8)
    )
)

internal val GlacierLight = lightScheme(
    Palette(
        primary = Color(0xFF00796F),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFCDEFEA),
        onPrimaryContainer = Color(0xFF00201D),
        secondary = Color(0xFF2F5FA8),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFDCE7FB),
        onSecondaryContainer = Color(0xFF0A1F40),
        background = Color(0xFFEDF3F6),
        surface = Color(0xFFFBFDFE),
        elevated = Color(0xFFE3ECF1),
        high = Color(0xFFD9E4EA),
        highest = Color(0xFFCEDBE3),
        outline = Color(0xFFC0D0DA),
        outlineVariant = Color(0xFFDCE6EC),
        onSurface = Color(0xFF0D1A22),
        muted = Color(0xFF52656F)
    )
)

// ---------------------------------------------------------------- Orchid

internal val OrchidDark = darkScheme(
    Palette(
        primary = Color(0xFFD08CFF),
        onPrimary = Color(0xFF2D0A47),
        primaryContainer = Color(0xFF3E1C5C),
        onPrimaryContainer = Color(0xFFF1DBFF),
        secondary = Color(0xFFFF8FB8),
        onSecondary = Color(0xFF4A0F27),
        secondaryContainer = Color(0xFF4A1A30),
        onSecondaryContainer = Color(0xFFFFD9E6),
        background = Color(0xFF0B0710),
        surface = Color(0xFF150F1C),
        elevated = Color(0xFF1E1628),
        high = Color(0xFF271D34),
        highest = Color(0xFF312540),
        outline = Color(0xFF3D2F4E),
        outlineVariant = Color(0xFF271D34),
        onSurface = Color(0xFFF7F0FC),
        muted = Color(0xFFAE9FBE)
    )
)

internal val OrchidLight = lightScheme(
    Palette(
        primary = Color(0xFF8A35C2),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFF1DBFF),
        onPrimaryContainer = Color(0xFF2D0A47),
        secondary = Color(0xFFB3366A),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFFFD9E6),
        onSecondaryContainer = Color(0xFF3E0A21),
        background = Color(0xFFF7F1FA),
        surface = Color(0xFFFFFCFF),
        elevated = Color(0xFFF0E6F5),
        high = Color(0xFFE8DCEF),
        highest = Color(0xFFDFD0E8),
        outline = Color(0xFFD3C2DE),
        outlineVariant = Color(0xFFE6DAEE),
        onSurface = Color(0xFF1D1424),
        muted = Color(0xFF685A74)
    )
)

// ---------------------------------------------------------------- Type variants

/** Ember sets its large titles in a serif, like a printed programme. */
private val EmberTypography: Typography = ApodsTypography.let { base ->
    fun serif(style: androidx.compose.ui.text.TextStyle) =
        style.copy(fontFamily = FontFamily.Serif, letterSpacing = 0.sp)
    base.copy(
        displayLarge = serif(base.displayLarge),
        displayMedium = serif(base.displayMedium),
        displaySmall = serif(base.displaySmall),
        headlineLarge = serif(base.headlineLarge),
        headlineMedium = serif(base.headlineMedium),
        headlineSmall = serif(base.headlineSmall)
    )
}

/** Glacier uses lighter large titles for a calmer, airier page. */
private val GlacierTypography: Typography = ApodsTypography.let { base ->
    fun light(style: androidx.compose.ui.text.TextStyle) = style.copy(fontWeight = FontWeight.Light)
    base.copy(
        displayLarge = light(base.displayLarge),
        displayMedium = light(base.displayMedium),
        displaySmall = light(base.displaySmall),
        headlineLarge = light(base.headlineLarge),
        headlineMedium = light(base.headlineMedium)
    )
}
