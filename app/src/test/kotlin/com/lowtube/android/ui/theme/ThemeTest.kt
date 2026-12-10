package com.lowtube.android.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeTest {
    @Test
    fun lightSchemeUsesYoutube() {
        assertEquals(Color(0xFFCC0000), LightColorScheme.primary)
        assertEquals(Color(0xFFFFFFFF), LightColorScheme.onPrimary)
        assertEquals(Color(0xFF065FD4), LightColorScheme.tertiary)
        assertEquals(Color(0xFFFFFFFF), LightColorScheme.background)
        assertEquals(Color(0xFF0F0F0F), LightColorScheme.onBackground)
        assertEquals(Color(0xFFFFFFFF), LightColorScheme.surface)
        assertEquals(Color(0xFF0F0F0F), LightColorScheme.onSurface)
        assertEquals(Color(0xFFF2F2F2), LightColorScheme.surfaceVariant)
        assertEquals(Color(0xFFF9F9F9), LightColorScheme.surfaceContainerLow)
        assertEquals(Color(0xFF717171), LightColorScheme.outline)
    }

    @Test
    fun darkAndLightDistinct() {
        assertNotEquals(LightColorScheme.background, DarkColorScheme.background)
        assertNotEquals(LightColorScheme.surface, DarkColorScheme.surface)
        assertNotEquals(LightColorScheme.onBackground, DarkColorScheme.onBackground)
        assertNotEquals(LightColorScheme.primary, DarkColorScheme.primary)
    }

    @Test
    fun semanticContrastMeetsWcagAa() {
        assertEquals(Color(0xFFFF3040), DarkColorScheme.primary)
        assertEquals(Color(0xFF0F0F0F), DarkColorScheme.onPrimary)
        assertSchemeContrast("Light", LightColorScheme)
        assertSchemeContrast("Dark", DarkColorScheme)
    }

    private fun assertSchemeContrast(name: String, scheme: ColorScheme) {
        val pairs = listOf(
            "onPrimary/primary" to (scheme.onPrimary to scheme.primary),
            "onPrimaryContainer/primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
            "onSecondary/secondary" to (scheme.onSecondary to scheme.secondary),
            "onSecondaryContainer/secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
            "onTertiary/tertiary" to (scheme.onTertiary to scheme.tertiary),
            "onBackground/background" to (scheme.onBackground to scheme.background),
            "onSurface/surface" to (scheme.onSurface to scheme.surface),
            "onSurfaceVariant/surfaceVariant" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
            "onError/error" to (scheme.onError to scheme.error),
        )
        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("$name $label contrast $ratio < 4.5", ratio >= 4.5)
        }
    }

    private fun contrastRatio(foreground: Color, background: Color): Double {
        val fg = relativeLuminance(foreground)
        val bg = relativeLuminance(background)
        return (max(fg, bg) + 0.05) / (min(fg, bg) + 0.05)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linear(channel: Float): Double {
            val value = channel.toDouble()
            return if (value <= 0.03928) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(color.red) + 0.7152 * linear(color.green) + 0.0722 * linear(color.blue)
    }
}
