package com.office.app.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.office.app.data.Accent
import com.office.app.data.ThemeMode
import com.office.core.FileKind

// Midnight Pro: charcoal pages with outlined cards and one teal accent; dark is the main theme, light and
// black follow the same structure. Cards, sheets, menus and dialogs use the surfaceContainer roles, the page
// itself is background/surface, and surfaceVariant is the quiet raised fill.

private val Teal = Color(0xFF2DD4BF)
private val TealDeep = Color(0xFF0F766E)
private val Violet = Color(0xFFA78BFA)

private val DarkColors = darkColorScheme(
    primary = Teal,
    onPrimary = Color(0xFF04201C),
    primaryContainer = Color(0xFF173A38),
    onPrimaryContainer = Color(0xFF99F6E4),
    inversePrimary = TealDeep,
    secondary = Color(0xFF9AA3AF),
    onSecondary = Color(0xFF11141A),
    secondaryContainer = Color(0xFF173A38),
    onSecondaryContainer = Color(0xFF99F6E4),
    tertiary = Violet,
    onTertiary = Color(0xFF1E1240),
    tertiaryContainer = Color(0xFF2E2650),
    onTertiaryContainer = Color(0xFFE9E5FF),
    background = Color(0xFF11141A),
    onBackground = Color(0xFFF1F3F6),
    surface = Color(0xFF11141A),
    onSurface = Color(0xFFF1F3F6),
    surfaceVariant = Color(0xFF232833),
    onSurfaceVariant = Color(0xFF9AA3AF),
    surfaceTint = Teal,
    inverseSurface = Color(0xFFF1F3F6),
    inverseOnSurface = Color(0xFF11141A),
    surfaceContainerLowest = Color(0xFF0C0E12),
    surfaceContainerLow = Color(0xFF1B1F27),
    surfaceContainer = Color(0xFF1B1F27),
    surfaceContainerHigh = Color(0xFF232833),
    surfaceContainerHighest = Color(0xFF2A303B),
    surfaceDim = Color(0xFF0C0E12),
    surfaceBright = Color(0xFF2A303B),
    outline = Color(0xFF3A414D),
    outlineVariant = Color(0xFF2A303B),
    scrim = Color.Black,
    error = Color(0xFFF87171),
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF4C1D1D),
    onErrorContainer = Color(0xFFFECACA),
)

private val LightColors = lightColorScheme(
    primary = TealDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF134E4A),
    inversePrimary = Teal,
    secondary = Color(0xFF5B6472),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCCFBF1),
    onSecondaryContainer = Color(0xFF134E4A),
    tertiary = Color(0xFF6D28D9),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFEDE9FE),
    onTertiaryContainer = Color(0xFF3B0764),
    background = Color(0xFFF5F6F8),
    onBackground = Color(0xFF11141A),
    surface = Color(0xFFF5F6F8),
    onSurface = Color(0xFF11141A),
    surfaceVariant = Color(0xFFECEEF2),
    onSurfaceVariant = Color(0xFF5B6472),
    surfaceTint = TealDeep,
    inverseSurface = Color(0xFF1B1F27),
    inverseOnSurface = Color(0xFFF1F3F6),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color(0xFFE7EAEE),
    surfaceDim = Color(0xFFE3E6EB),
    surfaceBright = Color.White,
    outline = Color(0xFFC9CED6),
    outlineVariant = Color(0xFFE3E6EB),
    error = Color(0xFFB91C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

/** True black for OLED screens: black page, near-black cards with a thin outline. */
private val BlackColors = DarkColors.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF15181E),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0E1014),
    surfaceContainer = Color(0xFF0E1014),
    surfaceContainerHigh = Color(0xFF15181E),
    surfaceContainerHighest = Color(0xFF1F242D),
    surfaceDim = Color.Black,
    surfaceBright = Color(0xFF1F242D),
    outline = Color(0xFF2A303B),
    outlineVariant = Color(0xFF1F242D),
)

/** One accent colour in both themes: the bright dark-theme tone and the deeper light-theme tone. */
private class AccentPalette(
    val dark: Color, val onDark: Color, val darkContainer: Color, val onDarkContainer: Color,
    val light: Color, val lightContainer: Color, val onLightContainer: Color,
)

private val Palettes = mapOf(
    Accent.TURQUOISE to AccentPalette(Teal, Color(0xFF04201C), Color(0xFF173A38), Color(0xFF99F6E4), TealDeep, Color(0xFFCCFBF1), Color(0xFF134E4A)),
    Accent.BLUE to AccentPalette(Color(0xFF60A5FA), Color(0xFF0B1B33), Color(0xFF172B4A), Color(0xFFBFDBFE), Color(0xFF1D4ED8), Color(0xFFDBEAFE), Color(0xFF1E3A8A)),
    Accent.VIOLET to AccentPalette(Violet, Color(0xFF1E1240), Color(0xFF2E2650), Color(0xFFE9E5FF), Color(0xFF6D28D9), Color(0xFFEDE9FE), Color(0xFF3B0764)),
    Accent.PINK to AccentPalette(Color(0xFFF472B6), Color(0xFF3B0A24), Color(0xFF4A1D35), Color(0xFFFBCFE8), Color(0xFFBE185D), Color(0xFFFCE7F3), Color(0xFF831843)),
    Accent.ORANGE to AccentPalette(Color(0xFFFB923C), Color(0xFF3A1604), Color(0xFF4A2A14), Color(0xFFFED7AA), Color(0xFFC2410C), Color(0xFFFFEDD5), Color(0xFF7C2D12)),
    Accent.GREEN to AccentPalette(Color(0xFF4ADE80), Color(0xFF052E16), Color(0xFF163A24), Color(0xFFBBF7D0), Color(0xFF15803D), Color(0xFFDCFCE7), Color(0xFF14532D)),
)

/** The swatch shown for [accent] in settings (null for the wallpaper option). */
fun accentSwatch(accent: Accent, dark: Boolean): Color? = Palettes[accent]?.let { if (dark) it.dark else it.light }

private fun ColorScheme.withAccent(accent: Accent, dark: Boolean): ColorScheme {
    val p = Palettes[accent] ?: return this
    return if (dark) copy(
        primary = p.dark, onPrimary = p.onDark, primaryContainer = p.darkContainer, onPrimaryContainer = p.onDarkContainer,
        inversePrimary = p.light, secondaryContainer = p.darkContainer, onSecondaryContainer = p.onDarkContainer, surfaceTint = p.dark,
    ) else copy(
        primary = p.light, onPrimary = Color.White, primaryContainer = p.lightContainer, onPrimaryContainer = p.onLightContainer,
        inversePrimary = p.dark, secondaryContainer = p.lightContainer, onSecondaryContainer = p.onLightContainer, surfaceTint = p.light,
    )
}

@Immutable
data class KindColors(val document: Color, val sheet: Color, val pdf: Color, val slides: Color, val text: Color, val ebook: Color) {
    fun of(kind: FileKind): Color = when (kind) {
        FileKind.DOCUMENT -> document
        FileKind.SPREADSHEET, FileKind.CSV -> sheet
        FileKind.PDF -> pdf
        FileKind.PRESENTATION -> slides
        FileKind.TEXT, FileKind.MARKDOWN -> text
        FileKind.EBOOK -> ebook
        FileKind.ARCHIVE -> text
    }
}

private val LightKinds = KindColors(Color(0xFF2563EB), Color(0xFF16A34A), Color(0xFFDC2626), Color(0xFFEA580C), Color(0xFF64748B), Color(0xFF7C3AED))
private val DarkKinds = KindColors(Color(0xFF60A5FA), Color(0xFF4ADE80), Color(0xFFF87171), Color(0xFFFB923C), Color(0xFF94A3B8), Color(0xFFA78BFA))

val LocalKindColors = staticCompositionLocalOf { DarkKinds }

/** Extra design tokens the Material colour scheme has no slot for. */
@Immutable
data class Appearance(
    /** The hairline drawn around cards. */
    val cardBorder: Color?,
    val dark: Boolean,
    val black: Boolean,
    /** Fill of the app's bars (bottom navigation, tool rails), a step off the page colour. */
    val chrome: Color = Color.Unspecified,
)

val LocalAppearance = staticCompositionLocalOf { Appearance(cardBorder = null, dark = true, black = false) }

/** The system font everywhere; headings only change weight and size. */
private val SystemFont = FontFamily.Default

private val AppTypography = Typography().let { t ->
    fun TextStyle.f(
        family: FontFamily,
        weight: FontWeight,
        size: Int? = null,
        line: Int? = null,
        spacing: Double? = null,
    ) = copy(
        fontFamily = family,
        fontWeight = weight,
        fontSize = size?.sp ?: fontSize,
        lineHeight = line?.sp ?: lineHeight,
        letterSpacing = spacing?.sp ?: letterSpacing,
    )
    Typography(
        displayLarge = t.displayLarge.f(SystemFont, FontWeight.Bold, spacing = -0.5),
        displayMedium = t.displayMedium.f(SystemFont, FontWeight.Bold, spacing = -0.5),
        displaySmall = t.displaySmall.f(SystemFont, FontWeight.Bold, spacing = -0.4),
        headlineLarge = t.headlineLarge.f(SystemFont, FontWeight.Bold, size = 30, line = 36, spacing = -0.4),
        headlineMedium = t.headlineMedium.f(SystemFont, FontWeight.Bold, size = 24, line = 30, spacing = -0.25),
        headlineSmall = t.headlineSmall.f(SystemFont, FontWeight.Bold, size = 21, line = 27, spacing = -0.2),
        titleLarge = t.titleLarge.f(SystemFont, FontWeight.SemiBold, size = 19, line = 25, spacing = -0.1),
        titleMedium = t.titleMedium.f(SystemFont, FontWeight.SemiBold, size = 15, line = 21, spacing = 0.0),
        titleSmall = t.titleSmall.f(SystemFont, FontWeight.SemiBold, size = 14, line = 20, spacing = 0.0),
        bodyLarge = t.bodyLarge.f(SystemFont, FontWeight.Normal, size = 15, line = 22, spacing = 0.0),
        bodyMedium = t.bodyMedium.f(SystemFont, FontWeight.Normal, size = 14, line = 20, spacing = 0.0),
        bodySmall = t.bodySmall.f(SystemFont, FontWeight.Normal, size = 12, line = 16, spacing = 0.0),
        labelLarge = t.labelLarge.f(SystemFont, FontWeight.SemiBold, size = 14, line = 20, spacing = 0.0),
        labelMedium = t.labelMedium.f(SystemFont, FontWeight.SemiBold, size = 12, line = 16, spacing = 0.96),
        labelSmall = t.labelSmall.f(SystemFont, FontWeight.Medium, size = 11, line = 16, spacing = 0.2),
    )
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Colours used for a document drawn as a white sheet, whatever the app theme. */
val PaperColorScheme: ColorScheme get() = LightColors.copy(
    background = Color.White,
    surface = Color.White,
    surfaceContainerHigh = Color(0xFFEEF0F4),
)

/** Monospace style used for cell references and formulas. */
val MonoStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp)

@Composable
fun OfficeTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accent: Accent = Accent.TURQUOISE,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK, ThemeMode.BLACK -> true
    }
    val black = themeMode == ThemeMode.BLACK
    val base = when {
        black -> BlackColors
        dark -> DarkColors
        else -> LightColors
    }.withAccent(accent, dark)
    val colors = if (accent == Accent.WALLPAPER && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        // Wallpaper colours only replace the accent; the page and cards keep the app's own greys.
        val ctx = LocalContext.current
        val dyn = if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        base.copy(
            primary = dyn.primary,
            onPrimary = dyn.onPrimary,
            primaryContainer = dyn.primaryContainer,
            onPrimaryContainer = dyn.onPrimaryContainer,
            secondaryContainer = dyn.secondaryContainer,
            onSecondaryContainer = dyn.onSecondaryContainer,
        )
    } else base

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    val appearance = when {
        black -> Appearance(cardBorder = Color(0xFF1F242D), dark = true, black = true, chrome = Color.Black)
        dark -> Appearance(cardBorder = Color(0xFF2A303B), dark = true, black = false, chrome = Color(0xFF161A21))
        else -> Appearance(cardBorder = Color(0xFFE3E6EB), dark = false, black = false, chrome = Color.White)
    }
    CompositionLocalProvider(
        LocalKindColors provides if (dark) DarkKinds else LightKinds,
        LocalAppearance provides appearance,
    ) {
        MaterialTheme(colorScheme = colors, typography = AppTypography, shapes = AppShapes, content = content)
    }
}
