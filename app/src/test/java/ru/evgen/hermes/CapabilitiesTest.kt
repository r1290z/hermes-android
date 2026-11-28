package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The gateway answers these endpoints in several shapes, and a wrong mapping shows an
 * empty screen rather than an error — so the shapes are pinned by tests instead of by
 * a screenshot that looked right once.
 */
class CapabilitiesTest {

    @Test
    fun `plugins come out of the hub envelope`() {
        val raw = """{"plugins":[
            {"name":"hermes-relay","version":"1.13.1","description":"Relay","runtime_status":"enabled",
             "source":"user","can_remove":true,"can_update_git":true},
            {"name":"kanban","version":"2.0","description":"Board","runtime_status":"inactive",
             "source":"bundled","can_remove":false}
        ]}"""
        val rows = Capabilities.plugins(raw)
        assertEquals(2, rows.size)
        assertEquals("hermes-relay", rows[0].name)
        assertTrue(rows[0].enabled)
        assertTrue(rows[0].canUpdate)
        assertTrue(rows[0].canRemove)
        assertFalse(rows[1].enabled)
        assertFalse(rows[1].canUpdate)
    }

    @Test
    fun `plugins accept a bare array as well as an envelope`() {
        val rows = Capabilities.plugins("""[{"name":"a","runtime_status":"enabled"}]""")
        assertEquals(1, rows.size)
        assertEquals("a", rows[0].name)
    }

    @Test
    fun `a plugin without a name is skipped instead of rendering a blank row`() {
        val rows = Capabilities.plugins("""{"plugins":[{"version":"1.0"},{"name":"ok"}]}""")
        assertEquals(1, rows.size)
        assertEquals("ok", rows[0].name)
    }

    @Test
    fun `skills are a bare array with enabled and locked flags`() {
        val raw = """[{"name":"mem0","description":"Memory","category":"ai-memory",
            "enabled":true,"locked":false,"usage":3,"provenance":"agent"}]"""
        val rows = Capabilities.skills(raw)
        assertEquals(1, rows.size)
        assertEquals("mem0", rows[0].name)
        assertTrue(rows[0].enabled)
        assertFalse(rows[0].locked)
        assertTrue(rows[0].installed)
        assertEquals("mem0", rows[0].identifier)
    }

    @Test
    fun `hub skills read both the official envelope and the search one`() {
        val official = Capabilities.hubSkills(
            """{"skills":[{"name":"x","identifier":"official/ai/x","installed":false}]}"""
        )
        assertEquals(1, official.size)
        assertEquals("official/ai/x", official[0].identifier)
        assertFalse(official[0].installed)

        val search = Capabilities.hubSkills(
            """{"results":[{"name":"kanban","identifier":"kanban","source":"clawhub"}]}"""
        )
        assertEquals(1, search.size)
        assertEquals("kanban", search[0].identifier)
        assertEquals("clawhub", search[0].source)
    }

    @Test
    fun `a hub skill without an identifier falls back to its name`() {
        val rows = Capabilities.hubSkills("""{"skills":[{"name":"plain"}]}""")
        assertEquals("plain", rows[0].identifier)
    }

    @Test
    fun `catalog entries carry the fields the install call needs`() {
        val raw = """{"entries":[{"name":"0bull","title":"0bull","description":"Phones",
            "category":"tools","repo":"https://github.com/0bull/agent-plugin",
            "version":"1.0.0","installed":false,"tier":"community"}]}"""
        val rows = Capabilities.catalog(raw)
        assertEquals(1, rows.size)
        assertEquals("0bull", rows[0].name)
        assertEquals("https://github.com/0bull/agent-plugin", rows[0].repo)
        assertFalse(rows[0].installed)
    }

    @Test
    fun `catalog falls back to the name when a title is missing`() {
        val rows = Capabilities.catalog("""{"entries":[{"name":"bare"}]}""")
        assertEquals("bare", rows[0].title)
    }

    @Test
    fun `broken json yields an empty list rather than throwing`() {
        assertTrue(Capabilities.plugins("not json").isEmpty())
        assertTrue(Capabilities.skills(null).isEmpty())
        assertTrue(Capabilities.hubSkills("").isEmpty())
        assertTrue(Capabilities.catalog("{\"entries\":null}").isEmpty())
    }

    @Test
    fun `filter is case-insensitive and matches the description too`() {
        val rows = listOf("Telegram", "kanban", "Discord")
        val hit = Capabilities.filter(rows, "KAN") { it }
        assertEquals(listOf("kanban"), hit)
        val byDescription = Capabilities.filter(
            Capabilities.plugins("""{"plugins":[{"name":"a","description":"Sends Telegram messages"}]}"""),
            "telegram"
        ) { it.name + " " + it.description }
        assertEquals(1, byDescription.size)
    }

    @Test
    fun `a blank query returns everything`() {
        val rows = listOf("a", "b")
        assertEquals(rows, Capabilities.filter(rows, "   ") { it })
    }
}
