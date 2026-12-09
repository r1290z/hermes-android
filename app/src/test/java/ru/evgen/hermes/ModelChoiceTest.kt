package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picker's selection rule: a tick is a pending choice, not a switch.
 *
 * This is the defect that shipped: the rows were `CheckBox`es, so tapping one
 * flipped the tick (the box handles its own clicks) while the list's item click —
 * the only thing that applied a model — never fired. With no positive button the
 * picker had no way to commit at all.
 */
class ModelChoiceTest {

    private fun provider(slug: String, name: String, models: List<String>, auth: Boolean = true) =
        ApiClient.ModelProvider(slug = slug, name = name, models = models, isCurrent = false, authenticated = auth)

    private fun choice() = ModelChoice(
        listOf(
            provider("routerai", "RouterAI", listOf("z-ai/glm-4.6", "anthropic/claude-sonnet-4.5")),
            provider("ollama", "Ollama", listOf("qwen2.5:1.5b")),
            provider("offline", "Offline", listOf("x"), auth = false)
        ),
        current = "qwen2.5:1.5b"
    )

    @Test
    fun `unauthenticated providers are not offered`() {
        val rows = choice().shown.map { it.text }
        assertFalse(rows.any { it.startsWith("Offline") })
        assertFalse(rows.contains("x"))
    }

    @Test
    fun `the first row is a heading and cannot be picked`() {
        val c = choice()
        assertTrue(c.shown[0].isHeader)
        assertFalse(c.select(0))
        assertFalse(c.canApply())
    }

    @Test
    fun `picking a row does not apply it until the user confirms`() {
        val c = choice()
        val row = c.shown.indexOfFirst { it.slug == "z-ai/glm-4.6" }
        assertTrue(c.select(row))
        assertEquals("z-ai/glm-4.6", c.pending)
        // Nothing was taken yet — take() is what «Применить» calls.
        assertTrue(c.canApply())
        assertEquals("z-ai/glm-4.6", c.take())
    }

    @Test
    fun `applying the model already in force is a no-op`() {
        val c = choice()
        assertFalse(c.canApply())
        assertNull(c.take())
        val row = c.shown.indexOfFirst { it.slug == "qwen2.5:1.5b" }
        assertTrue(c.select(row))
        assertFalse("та же модель — применять нечего", c.canApply())
    }

    @Test
    fun `committing moves the current model`() {
        val c = choice()
        val other = c.shown.first { !it.isHeader && it.slug != c.current }
        c.select(c.shown.indexOf(other))
        c.committed(other.slug)
        assertEquals(other.slug, c.current)
        assertFalse(c.canApply())
    }

    @Test
    fun `search keeps the whole provider group of a match`() {
        val c = choice()
        c.filter("glm")
        // Heading + both routerai models: a match with no home is a row the user
        // cannot place.
        assertEquals(3, c.shown.size)
        assertTrue(c.shown[0].isHeader)
        assertEquals(2, c.shown.count { !it.isHeader })
        assertEquals(1, c.shown.count { it.slug.contains("glm") })
        assertTrue(c.shown.all { it.provider == "routerai" })
    }

    @Test
    fun `search ignores case and stray spaces`() {
        val c = choice()
        c.filter("  GLM  ")
        assertTrue(c.shown.any { it.slug == "z-ai/glm-4.6" })
    }

    @Test
    fun `an empty search restores every row`() {
        val c = choice()
        val all = c.shown.size
        c.filter("qwen")
        c.filter("")
        assertEquals(all, c.shown.size)
    }
}
