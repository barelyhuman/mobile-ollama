package com.barelyhuman.kamal.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Swiss industrial print by day (paper, carbon ink), tactical telemetry at night (dead CRT, white phosphor).
// One accent in both: hazard red. No gradients, no shadows, no rounded corners.
val Hazard = Color(0xFFE61919)
private val Paper = Color(0xFFF4F4F0)
private val Ink = Color(0xFF111111)

private val Light = lightColorScheme(
    primary = Ink,
    onPrimary = Paper,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = Color(0xFFEAE8E3),
    onSurfaceVariant = Color(0xFF55554F),
    outline = Ink,
    outlineVariant = Color(0xFFB9B7B0),
    error = Hazard,
    secondary = Hazard,
)

private val Dark = darkColorScheme(
    primary = Color(0xFFEAEAEA),
    onPrimary = Color(0xFF0A0A0A),
    background = Color(0xFF0A0A0A),
    onBackground = Color(0xFFEAEAEA),
    surface = Color(0xFF0A0A0A),
    onSurface = Color(0xFFEAEAEA),
    surfaceVariant = Color(0xFF121212),
    onSurfaceVariant = Color(0xFF9A9A9A),
    outline = Color(0xFF3A3A3A),
    outlineVariant = Color(0xFF262626),
    error = Hazard,
    secondary = Hazard,
)

private val Mono = FontFamily.Monospace
private fun mono(size: Int, line: Int = size + 6) = TextStyle(fontFamily = Mono, fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.2.sp)

private val Type = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontSize = 40.sp, lineHeight = 36.sp, letterSpacing = (-1.6).sp),
    headlineLarge = mono(24), headlineMedium = mono(20), headlineSmall = mono(18),
    titleLarge = mono(18), titleMedium = mono(15), titleSmall = mono(13),
    bodyLarge = mono(15, 22), bodyMedium = mono(14, 20), bodySmall = mono(12, 17),
    labelLarge = mono(13).copy(letterSpacing = 1.sp), labelMedium = mono(12), labelSmall = mono(11),
)

private val Square = Shapes(
    extraSmall = RoundedCornerShape(0.dp), small = RoundedCornerShape(0.dp), medium = RoundedCornerShape(0.dp),
    large = RoundedCornerShape(0.dp), extraLarge = RoundedCornerShape(0.dp),
)

@Composable
fun KamalTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, typography = Type, shapes = Square, content = content)
}
