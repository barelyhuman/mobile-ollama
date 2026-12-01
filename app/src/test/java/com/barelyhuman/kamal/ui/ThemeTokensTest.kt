package com.barelyhuman.kamal.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private fun contrast(a: Color, b: Color): Double {
    val hi = maxOf(a.luminance(), b.luminance())
    val lo = minOf(a.luminance(), b.luminance())
    return (hi + 0.05) / (lo + 0.05)
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2000dp-xxhdpi")
class ThemeTokensTest {
    @get:Rule val rule = createComposeRule()

    private fun check(name: String, fg: Color, bg: Color, min: Double = 4.5) {
        val c = contrast(fg, bg)
        assertTrue("$name is $c, needs $min", c >= min)
    }

    @Test fun `light text pairs hold their contrast`() {
        val s = LightScheme
        val k = LightKamalColors
        check("ink/background", s.onBackground, s.background)
        check("muted/background", s.onSurfaceVariant, s.background)
        check("muted/raised", s.onSurfaceVariant, k.raised)
        check("muted/chip", s.onSurfaceVariant, k.chip)
        check("muted/fill", s.onSurfaceVariant, k.fill)
        check("destructive/raised", k.destructive, k.raised)
        check("onDestructiveContainer/container", k.onDestructiveContainer, k.destructiveContainer)
        check("onInk/ink", s.onPrimary, s.primary)
        check("ink/fillHigh", s.onBackground, k.fillHigh)
        check("ink/fillStrong", s.onBackground, k.fillStrong)
        check("attention on paper (non-text)", k.attention, s.background, 3.0)
    }

    @Test fun `dark text pairs hold their contrast`() {
        val s = DarkScheme
        val k = DarkKamalColors
        check("ink/background", s.onBackground, s.background)
        check("muted/background", s.onSurfaceVariant, s.background)
        check("muted/fill", s.onSurfaceVariant, k.fill)
        check("muted/raised", s.onSurfaceVariant, k.raised)
        check("destructive/raised", k.destructive, k.raised)
        check("onDestructiveContainer/container", k.onDestructiveContainer, k.destructiveContainer)
        check("ink/fillStrong", s.onBackground, k.fillStrong)
        check("onInk/ink", s.onPrimary, s.primary)
        check("attention on black (non-text)", k.attention, s.background, 3.0)
    }

    @Test fun `schemes are fixed and have no baseline purple`() {
        assertEquals(Color(0xFFF4F4F0), LightScheme.background)
        assertEquals(Color(0xFF0A0A0A), DarkScheme.background)
        for (s in listOf(LightScheme, DarkScheme)) {
            assertEquals(Color.Transparent, s.surfaceTint)
            assertNotEquals(Color(0xFF6650A4), s.primary)
            assertNotEquals(Color(0xFFEADDFF), s.primaryContainer)
        }
        assertNotEquals(LightKamalColors, DarkKamalColors)
        assertEquals(LightKamalColors.fill, LightScheme.surfaceContainerHigh)
        assertEquals(DarkKamalColors.fillHigh, DarkScheme.surfaceContainerHighest)
    }

    @Test fun `type follows the design`() {
        assertEquals(24f, KamalTypography.headlineSmall.fontSize.value)
        assertEquals(15f, KamalTypography.bodyLarge.fontSize.value)
        assertEquals(12f, KamalTypography.labelSmall.fontSize.value)
        assertEquals(13f, KamalType.code.fontSize.value)
        assertEquals(12f, KamalType.codeBlock.fontSize.value)
    }

    @Test fun `scrim wash dims without darkening`() {
        assertTrue(LightKamalColors.scrimWash.alpha < 1f && DarkKamalColors.scrimDark.alpha < 1f)
        assertTrue(LightKamalColors.scrimWash.compositeOver(Color.White).luminance() > 0.5f)
    }

    @Test fun `light theme renders text and provides light tokens`() {
        var seen: KamalColors? = null
        rule.setContent { KamalTheme(dark = false) { seen = MaterialTheme.kamal; Text("x") } }
        rule.onNodeWithText("x").assertIsDisplayed()
        assertEquals(LightKamalColors, seen)
    }

    @Test fun `dark theme provides dark tokens`() {
        var seen: KamalColors? = null
        var bg: Color? = null
        rule.setContent { KamalTheme(dark = true) { seen = MaterialTheme.kamal; bg = MaterialTheme.colorScheme.background; Text("x") } }
        rule.onNodeWithText("x").assertIsDisplayed()
        assertEquals(DarkKamalColors, seen)
        assertEquals(DarkScheme.background, bg)
    }
}
