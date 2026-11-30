package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three palettes have to stay distinguishable and complete: a palette missing a
 * style, or two palettes sharing one, would paint the whole app in the wrong colours
 * with nothing failing at build time.
 */
class PaletteTest {

    @Test
    fun `there are exactly three palettes`() {
        assertEquals(3, Theme.Palette.values().size)
    }

    @Test
    fun `each palette has its own style, dialog and sheet`() {
        val styles = Theme.Palette.values().map { it.style }
        val dialogs = Theme.Palette.values().map { it.dialog }
        val sheets = Theme.Palette.values().map { it.sheet }
        assertEquals(3, styles.toSet().size)
        assertEquals(3, dialogs.toSet().size)
        assertEquals(3, sheets.toSet().size)
        styles.forEach { assertNotEquals(0, it) }
    }

    @Test
    fun `each palette has a preview strip of four colours`() {
        for (palette in Theme.Palette.values()) {
            assertEquals(palette.name, 4, palette.swatch.size)
            // A swatch that is fully transparent would leave a hole in the picker.
            assertTrue(palette.name, palette.swatch.all { (it ushr 24) != 0 })
        }
    }

    @Test
    fun `only the light palette reports itself as light`() {
        assertTrue(Theme.Palette.LATTE.light)
        assertTrue(!Theme.Palette.RISTRETTO.light)
        assertTrue(!Theme.Palette.TOKYO_NIGHT.light)
    }

    @Test
    fun `ids are stable strings, not enum names`() {
        // They are persisted in SharedPreferences; renaming an enum constant must not
        // silently drop the user's choice.
        assertEquals("ristretto", Theme.Palette.RISTRETTO.id)
        assertEquals("tokyo", Theme.Palette.TOKYO_NIGHT.id)
        assertEquals("latte", Theme.Palette.LATTE.id)
    }
}
