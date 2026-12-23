package com.orbynx.orbynx_android.shared

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePaletteTest {
    /** The same ids and order as on the Mac (`ThemePaletteTests`). They are saved, so none may be renamed. */
    @Test
    fun idsNeverChange() {
        assertEquals(
            listOf("obsidian", "emerald", "sapphire", "copper", "eclipse", "graphite", "midnight", "aurora", "nebula", "ember"),
            ThemePalette.all.map { it.id },
        )
        assertEquals(listOf(false, false, false, false, true, true, true, true, true, true), ThemePalette.all.map { it.isDark })
    }

    @Test
    fun anUnknownIdGivesTheDefault() {
        assertEquals("obsidian", ThemePalette.named(null).id)
        assertEquals("obsidian", ThemePalette.named("removed").id)
        for (palette in ThemePalette.all) assertEquals(palette, ThemePalette.named(palette.id))
    }

    /** WCAG AA: 4.5 for text, 3 for icons and large shapes. */
    @Test
    fun darkPalettesAreReadable() {
        for (palette in ThemePalette.all.filter { it.isDark }) {
            val tones = palette.tones
            for (background in listOf(tones.canvas, tones.surface, tones.subtleSurface, palette.wash)) {
                check(palette, "ink", palette.ink, background, 7.0)
                check(palette, "secondaryInk", tones.secondaryInk, background, 4.5)
            }
            check(palette, "tertiaryInk", tones.tertiaryInk, tones.surface, 4.5)
            for (status in listOf(tones.success, tones.warning, tones.danger)) check(palette, "status", status, tones.surface, 4.5)
            for (accent in listOf(palette.primary, palette.secondary)) {
                check(palette, "onAccent", tones.onAccent, accent, 4.5)
                check(palette, "accent", accent, palette.wash, 3.0)
            }
        }
    }

    /** The launch screen must not flash in another color than the app. */
    @Test
    fun theWindowHasTheColorOfTheCanvas() {
        val xml = File("src/main/res/values/colors.xml").readText()
        for (palette in ThemePalette.all) {
            val name = if (palette.isDark) "canvas_${palette.id}" else "canvas"
            assertTrue(palette.id, "<color name=\"$name\">#%08X</color>".format(palette.tones.canvas.toArgb()) in xml)
        }
    }

    private fun check(palette: ThemePalette, name: String, color: Color, background: Color, minimum: Double) {
        val (dark, light) = listOf(color.luminance(), background.luminance()).sorted()
        val contrast = (light + 0.05) / (dark + 0.05)
        assertTrue("${palette.id}: $name has a contrast of $contrast", contrast >= minimum)
    }
}
