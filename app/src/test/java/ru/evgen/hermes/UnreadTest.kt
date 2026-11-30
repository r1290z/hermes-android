package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The notifications card's selection and wording. The card is built from the list's
 * own unread marker ([ReadMarks]), so the filter and the ordering are what decide
 * whether the user sees anything at all.
 */
class UnreadTest {

    private fun session(
        id: String,
        title: String = "Сеанс",
        preview: String = "",
        active: Long = 0,
        unread: Boolean = true,
        running: Boolean = false,
        count: Int = 4
    ) = Session(
        id = id, title = title, preview = preview, lastActive = active,
        pinned = false, archived = false, messageCount = count, model = "",
        source = "local", unread = unread, running = running
    )

    @Test
    fun `only unread sessions are listed`() {
        val rows = Unread.sessions(
            listOf(
                session("a", unread = true),
                session("b", unread = false)
            )
        )
        assertEquals(listOf("a"), rows.map { it.id })
    }

    @Test
    fun `newest first`() {
        val rows = Unread.sessions(
            listOf(
                session("old", active = 1_000_000),
                session("new", active = 9_000_000),
                session("mid", active = 5_000_000)
            )
        )
        assertEquals(listOf("new", "mid", "old"), rows.map { it.id })
    }

    @Test
    fun `a session with a running turn is not a notification`() {
        // The answer has not arrived yet; announcing it would announce nothing.
        val rows = Unread.sessions(
            listOf(
                session("running", unread = true, running = true),
                session("answered", unread = true, active = 10)
            )
        )
        assertEquals(listOf("answered"), rows.map { it.id })
    }

    @Test
    fun `hidden count never goes negative`() {
        assertEquals(6, Unread.hidden(10, 4))
        assertEquals(0, Unread.hidden(2, 4))
        assertEquals(0, Unread.hidden(0, 4))
    }

    @Test
    fun `a row falls back to a readable line without a preview`() {
        assertEquals("готово", Unread.line(session("a", preview = "готово")))
        assertEquals("новый ответ", Unread.line(session("a", preview = "", count = 6)))
        assertEquals("новый сеанс", Unread.line(session("a", preview = "", count = 0)))
    }

    @Test
    fun `time reads in minutes then hours then days`() {
        val now = 1_000_000_000_000L
        assertEquals("сейчас", Unread.whenText(now - 20_000, now))
        assertEquals("5 мин", Unread.whenText(now - 5 * 60_000, now))
        assertEquals("3 ч", Unread.whenText(now - 3 * 3600_000, now))
        assertEquals("2 д", Unread.whenText(now - 2 * 86400_000, now))
        assertTrue(Unread.whenText(0) == "")
    }

    @Test
    fun `an old notification shows its date instead of a huge day count`() {
        val now = 1_800_000_000_000L
        val text = Unread.whenText(now - 30L * 86400_000, now)
        assertTrue("ожидалась дата, получено $text", Regex("""\d{2}\.\d{2}""").matches(text))
    }

    @Test
    fun `an empty list is an empty card, not a crash`() {
        assertTrue(Unread.sessions(emptyList()).isEmpty())
    }
}
