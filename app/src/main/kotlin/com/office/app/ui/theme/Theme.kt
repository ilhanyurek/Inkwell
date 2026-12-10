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
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.office.app.R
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

/** Headings and the wordmark. */
val SpaceGrotesk = FontFamily(
    Font(R.font.space_grotesk_semibold, FontWeight.SemiBold),
    Font(R.font.space_grotesk_bold, FontWeight.Bold),
)

/** Everything else. */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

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
        displayLarge = t.displayLarge.f(SpaceGrotesk, FontWeight.Bold, spacing = -0.5),
        displayMedium = t.displayMedium.f(SpaceGrotesk, FontWeight.Bold, spacing = -0.5),
        displaySmall = t.displaySmall.f(SpaceGrotesk, FontWeight.Bold, spacing = -0.4),
        headlineLarge = t.headlineLarge.f(SpaceGrotesk, FontWeight.Bold, size = 30, line = 36, spacing = -0.4),
        headlineMedium = t.headlineMedium.f(SpaceGrotesk, FontWeight.Bold, size = 24, line = 30, spacing = -0.25),
        headlineSmall = t.headlineSmall.f(SpaceGrotesk, FontWeight.Bold, size = 21, line = 27, spacing = -0.2),
        titleLarge = t.titleLarge.f(SpaceGrotesk, FontWeight.SemiBold, size = 19, line = 25, spacing = -0.1),
        titleMedium = t.titleMedium.f(Inter, FontWeight.SemiBold, size = 15, line = 21, spacing = 0.0),
        titleSmall = t.titleSmall.f(Inter, FontWeight.SemiBold, size = 14, line = 20, spacing = 0.0),
        bodyLarge = t.bodyLarge.f(Inter, FontWeight.Normal, size = 15, line = 22, spacing = 0.0),
        bodyMedium = t.bodyMedium.f(Inter, FontWeight.Normal, size = 14, line = 20, spacing = 0.0),
        bodySmall = t.bodySmall.f(Inter, FontWeight.Normal, size = 12, line = 16, spacing = 0.0),
        labelLarge = t.labelLarge.f(Inter, FontWeight.SemiBold, size = 14, line = 20, spacing = 0.0),
        labelMedium = t.labelMedium.f(Inter, FontWeight.SemiBold, size = 12, line = 16, spacing = 0.96),
        labelSmall = t.labelSmall.f(Inter, FontWeight.Medium, size = 11, line = 16, spacing = 0.2),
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
    dynamicColor: Boolean = false,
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
    }
    val colors = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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
