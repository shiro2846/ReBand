package com.shiro.reband

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BandThemeTest {

    @Test
    fun testThemeColorsSerializationAndRoundtrip() {
        val theme = ThemeColors(
            base = 0x7842CF,
            highlight = 0xA869F9,
            lowlight = 0x6638B0,
            secondaryText = 0x904BF2,
            highContrast = 0x8A5FCE,
            muted = 0x432474
        )
        val bytes = theme.toBytes()
        assertEquals(24, bytes.size)

        // Ensure top byte of every 32-bit integer is 0x00 (24-bit RGB per StrappColorPalette)
        for (i in 0 until 6) {
            val topByte = bytes[i * 4 + 3].toInt() and 0xFF
            assertEquals("Color index $i top byte must be 0x00 (24-bit RGB)", 0, topByte)
        }

        val parsed = ThemeColors.parse(bytes)
        assertNotNull(parsed)
        assertEquals(theme.base, parsed!!.base)
        assertEquals(theme.highlight, parsed.highlight)
        assertEquals(theme.lowlight, parsed.lowlight)
        assertEquals(theme.secondaryText, parsed.secondaryText)
        assertEquals(theme.highContrast, parsed.highContrast)
        assertEquals(theme.muted, parsed.muted)
    }

    @Test
    fun testARGBValuesAreMaskedTo24BitRGB() {
        // Test that passing 32-bit ARGB values with 0xFF in alpha produces clean 24-bit RGB in toBytes()
        val themeWithAlpha = ThemeColors(
            base = 0xFF141124.toInt(),
            highlight = 0xFF8B5CF6.toInt(),
            lowlight = 0x808B5CF6.toInt(),
            secondaryText = 0xFF9E97B0.toInt(),
            highContrast = 0xFFFFFFFF.toInt(),
            muted = 0xFF2C244C.toInt()
        )
        val bytes = themeWithAlpha.toBytes()
        assertEquals(24, bytes.size)

        for (i in 0 until 6) {
            val topByte = bytes[i * 4 + 3].toInt() and 0xFF
            assertEquals("ARGB alpha byte must be masked out to 0x00 at color index $i", 0, topByte)
        }
    }

    @Test
    fun testOfficialBand2NeonThemesHaveValidColors() {
        assertEquals(18, OfficialBand2NeonThemes.size)
        for (preset in OfficialBand2NeonThemes) {
            assertTrue(preset.name.isNotBlank())
            val colors = preset.colors
            val bytes = colors.toBytes()
            assertEquals(24, bytes.size)
            // Verify top byte is 0x00
            for (i in 0 until 6) {
                assertEquals(0, bytes[i * 4 + 3].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun testOfficialBand1ClassicThemesHaveValidColors() {
        assertEquals(13, OfficialBand1ClassicThemes.size)
        for (preset in OfficialBand1ClassicThemes) {
            assertTrue(preset.name.isNotBlank())
            val colors = preset.colors
            val bytes = colors.toBytes()
            assertEquals(24, bytes.size)
            for (i in 0 until 6) {
                assertEquals(0, bytes[i * 4 + 3].toInt() and 0xFF)
            }
        }
    }

    @Test
    fun testCreateThemeForAccentProducesClean24BitRGB() {
        val crimson = Color(0xFFE81123)
        val derivedTheme = createThemeForAccent(crimson)

        val bytes = derivedTheme.toBytes()
        assertEquals(24, bytes.size)
        for (i in 0 until 6) {
            assertEquals(0, bytes[i * 4 + 3].toInt() and 0xFF)
        }
        assertEquals(0x00E81123, derivedTheme.highlight and 0x00FFFFFF)
    }
}
