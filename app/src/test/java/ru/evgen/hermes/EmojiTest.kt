package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The emoji catalog is data pasted from Unicode, so the failures it can have are
 * data failures: an empty group, a stray separator that yields a blank cell, or a
 * duplicate group label that makes two tabs indistinguishable.
 */
class EmojiTest {

    @Test
    fun `every group has emoji and a label`() {
        assertEquals(9, Emoji.groups.size)
        for (group in Emoji.groups) {
            assertTrue("пустая группа: ${group.label}", group.emojis.size > 20)
            assertTrue("пустой ярлык", group.label.isNotBlank())
        }
    }

    @Test
    fun `no cell is blank`() {
        // A double space in the pasted string would draw an empty tappable cell
        // that inserts nothing.
        for (group in Emoji.groups) {
            for (emoji in group.emojis) {
                assertTrue("пустая ячейка в ${group.label}", emoji.isNotBlank())
            }
        }
    }

    @Test
    fun `group labels are unique`() {
        val labels = Emoji.groups.map { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test
    fun `the first tab holds the faces people look for`() {
        // The picker opens on this tab; if the catalog were ever re-cut, this is
        // the one thing that must still be true.
        val first = Emoji.groups.first().emojis
        assertTrue(first.contains("😀"))
        assertTrue(first.contains("😂"))
        assertTrue(first.contains("🙂"))
    }

    @Test
    fun `the catalog is a few thousand glyphs, not a hundred`() {
        // Skin-tone variants are deliberately excluded; the base set is ~1.9K.
        assertTrue("каталог подозрительно мал: ${Emoji.all.size}", Emoji.all.size > 1500)
        assertFalse(Emoji.all.isEmpty())
    }
}
