package com.barelyhuman.kamal.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barelyhuman.kamal.R

// Warm paper and ink by day, near-black by night. Fixed palette: no dynamic colour. See /DESIGN.md.

/** Inter, bundled as static TTFs (Latin subset, OFL; see docs/Inter-OFL.txt). */
val Inter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
)

/** Colours the Material roles have no name for. Read as `MaterialTheme.kamal`. */
@Immutable
data class KamalColors(
    val attention: Color,
    val raised: Color,
    val inset: Color,
    val chip: Color,
    val fill: Color,
    val fillHigh: Color,
    val fillStrong: Color,
    val hairline: Color,
    val scrimWash: Color,
    val scrimDark: Color,
    val destructive: Color,
    val destructiveContainer: Color,
    val onDestructiveContainer: Color,
)

internal val LightKamalColors = KamalColors(
    attention = Color(0xFFE61919),
    raised = Color(0xFFFAFAF7),
    inset = Color(0xFFEFEDE8),
    chip = Color(0xFFECEAE5),
    fill = Color(0xFFE6E4DE),
    fillHigh = Color(0xFFD9D6CE),
    fillStrong = Color(0xFFD0CEC8),
    hairline = Color(0xFFE4E2DC),
    scrimWash = Color(0xFFF4F4F0).copy(alpha = 0.65f),
    scrimDark = Color(0xFF111111).copy(alpha = 0.50f),
    destructive = Color(0xFFB3261E),
    destructiveContainer = Color(0xFFF6D3D3),
    onDestructiveContainer = Color(0xFF8C1010),
)

internal val DarkKamalColors = KamalColors(
    attention = Color(0xFFE61919),
    raised = Color(0xFF141414),
    inset = Color(0xFF1C1C1C),
    chip = Color(0xFF141414),
    fill = Color(0xFF1C1C1C),
    fillHigh = Color(0xFF2A2A2A),
    fillStrong = Color(0xFF2A2A2A),
    hairline = Color(0xFF1F1F1F),
    scrimWash = Color(0xFF0A0A0A).copy(alpha = 0.70f),
    scrimDark = Color(0xFF000000).copy(alpha = 0.60f),
    destructive = Color(0xFFFF6B6B),
    destructiveContainer = Color(0xFF3B1717),
    onDestructiveContainer = Color(0xFFF2B8B5),
)

private val LightBackground = Color(0xFFF4F4F0)
private val LightInk = Color(0xFF111111)
private val LightMuted = Color(0xFF66665F)
private val DarkBackground = Color(0xFF0A0A0A)
private val DarkInk = Color(0xFFEAEAEA)
private val DarkMuted = Color(0xFFA3A3A3)

internal val LightScheme: ColorScheme = lightColorScheme(
    primary = LightInk, onPrimary = LightBackground,
    primaryContainer = LightKamalColors.fill, onPrimaryContainer = LightInk,
    secondary = LightKamalColors.fill, onSecondary = LightInk,
    secondaryContainer = LightKamalColors.fill, onSecondaryContainer = LightInk,
    tertiary = LightKamalColors.fill, onTertiary = LightInk,
    tertiaryContainer = LightKamalColors.fill, onTertiaryContainer = LightInk,
    background = LightBackground, onBackground = LightInk,
    surface = LightBackground, onSurface = LightInk,
    surfaceVariant = LightKamalColors.fill, onSurfaceVariant = LightMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = LightInk, inverseOnSurface = LightBackground, inversePrimary = LightMuted,
    error = LightKamalColors.destructive, onError = LightBackground,
    errorContainer = LightKamalColors.destructiveContainer, onErrorContainer = LightKamalColors.onDestructiveContainer,
    outline = LightKamalColors.fillStrong, outlineVariant = LightKamalColors.hairline,
    scrim = LightKamalColors.scrimDark,
    surfaceBright = LightKamalColors.raised, surfaceDim = LightKamalColors.fill,
    surfaceContainerLowest = LightKamalColors.raised, surfaceContainerLow = LightKamalColors.inset,
    surfaceContainer = LightKamalColors.chip, surfaceContainerHigh = LightKamalColors.fill,
    surfaceContainerHighest = LightKamalColors.fillHigh,
)

internal val DarkScheme: ColorScheme = darkColorScheme(
    primary = DarkInk, onPrimary = DarkBackground,
    primaryContainer = DarkKamalColors.fill, onPrimaryContainer = DarkInk,
    secondary = DarkKamalColors.fill, onSecondary = DarkInk,
    secondaryContainer = DarkKamalColors.fill, onSecondaryContainer = DarkInk,
    tertiary = DarkKamalColors.fill, onTertiary = DarkInk,
    tertiaryContainer = DarkKamalColors.fill, onTertiaryContainer = DarkInk,
    background = DarkBackground, onBackground = DarkInk,
    surface = DarkBackground, onSurface = DarkInk,
    surfaceVariant = DarkKamalColors.fill, onSurfaceVariant = DarkMuted,
    surfaceTint = Color.Transparent,
    inverseSurface = DarkInk, inverseOnSurface = DarkBackground, inversePrimary = DarkMuted,
    error = DarkKamalColors.destructive, onError = DarkBackground,
    errorContainer = DarkKamalColors.destructiveContainer, onErrorContainer = DarkKamalColors.onDestructiveContainer,
    outline = DarkKamalColors.fillStrong, outlineVariant = DarkKamalColors.hairline,
    scrim = DarkKamalColors.scrimDark,
    surfaceBright = DarkKamalColors.raised, surfaceDim = DarkKamalColors.fill,
    surfaceContainerLowest = DarkKamalColors.raised, surfaceContainerLow = DarkKamalColors.inset,
    surfaceContainer = DarkKamalColors.chip, surfaceContainerHigh = DarkKamalColors.fill,
    surfaceContainerHighest = DarkKamalColors.fillHigh,
)

private val LocalKamalColors = staticCompositionLocalOf { LightKamalColors }

val MaterialTheme.kamal: KamalColors
    @Composable @ReadOnlyComposable get() = LocalKamalColors.current

private fun inter(size: Int, line: Int, weight: FontWeight, spacing: Double = 0.0) =
    TextStyle(fontFamily = Inter, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

internal val KamalTypography: Typography = Typography().let { d ->
    d.copy(
        displayLarge = d.displayLarge.copy(fontFamily = Inter),
        displayMedium = d.displayMedium.copy(fontFamily = Inter),
        displaySmall = d.displaySmall.copy(fontFamily = Inter),
        headlineLarge = d.headlineLarge.copy(fontFamily = Inter),
        headlineMedium = d.headlineMedium.copy(fontFamily = Inter),
        headlineSmall = inter(24, 30, FontWeight.Bold, -0.48),
        titleLarge = inter(18, 24, FontWeight.Bold),
        titleMedium = inter(16, 22, FontWeight.SemiBold),
        titleSmall = inter(16, 22, FontWeight.Medium),
        bodyLarge = inter(15, 23, FontWeight.Normal),
        bodyMedium = inter(15, 22, FontWeight.Normal),
        bodySmall = inter(13, 18, FontWeight.Normal),
        labelLarge = inter(15, 20, FontWeight.SemiBold),
        labelMedium = inter(14, 20, FontWeight.SemiBold),
        labelSmall = inter(12, 16, FontWeight.Normal),
    )
}

/** Monospace styles for code; everything else comes from `MaterialTheme.typography`. */
object KamalType {
    val code = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    val codeBlock = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
}

internal val KamalShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp), small = RoundedCornerShape(14.dp), medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp), extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun KamalTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalKamalColors provides if (dark) DarkKamalColors else LightKamalColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = KamalTypography, shapes = KamalShapes, content = content,
        )
    }
}
