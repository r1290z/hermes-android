package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A line with two or more pipes that is not a table must still be parsed.
 *
 * The paragraph branch of `Markdown.parse` used to reject every such line, and no
 * other branch claimed it, so the outer `while (i < lines.size)` loop never advanced
 * its index. That was an infinite loop, not an exception: `parse` runs inside
 * `RecyclerView`'s `bind()`, i.e. on the UI thread, so the app froze and the process
 * was killed by ANR with an empty crash log — the exact reason «вхожу в сеанс с
 * историей и вылетает» left no stack trace behind.
 *
 * Real history contains 50+ such rows (tool output with pipes in JSON, tables whose
 * separator row was stripped, `наименование | ⭐ | ➕`), in 41 of 658 sessions.
 */
class MarkdownParseTest {

    /** Runs `block` with a hard deadline: a hang fails the test instead of stalling
     *  the whole build, which is the only way a liveness bug can be asserted. */
    private fun withTimeout(ms: Long = 5_000, block: () -> Unit) {
        val pool = Executors.newSingleThreadExecutor()
        val task = pool.submit { block() }
        try {
            task.get(ms, TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            task.cancel(true)
            throw AssertionError("Markdown.parse did not terminate within ${ms}ms — the loop is stuck")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `pipes without a table body terminate and stay text`() {
        withTimeout {
            // Two pipes, no `|---|` row under it: matched no branch, and the
            // paragraph branch skipped it too.
            val blocks = Markdown.parse("Сейчас это выглядит как «наименование | ⭐ | ➕» — непонятно.")
            assertEquals(1, blocks.size)
            assertTrue(blocks.single() is Markdown.Block.Paragraph)
            assertTrue(
                (blocks.single() as Markdown.Block.Paragraph).text.contains("наименование")
            )
        }
    }

    @Test
    fun `json tool output full of pipes terminates`() {
        withTimeout {
            val json = """
                {"output": "https://github.com/x/y/releases/tag/v8.3.5 | body chars: 1295 | msg:", "exit_code": 0}
                {"status": "success", "output": "True", "error": null}

                tail after the blob
            """.trimIndent()
            val blocks = Markdown.parse(json)
            assertTrue("expected something parsed", blocks.isNotEmpty())
            val text = blocks.filterIsInstance<Markdown.Block.Paragraph>().joinToString("\n") { it.text }
            assertTrue("the pipe line must survive as text", text.contains("body chars: 1295"))
            assertTrue("and so must what follows it", text.contains("tail after the blob"))
        }
    }

    @Test
    fun `a real table still renders as a table`() {
        withTimeout {
            val md = """
                | Файл | Что | 
                | --- | --- |
                | `a.png` | список |
                | `b.png` | чат |
            """.trimIndent()
            val blocks = Markdown.parse(md)
            val table = blocks.filterIsInstance<Markdown.Block.Table>().singleOrNull()
            assertTrue("table must not regress into paragraphs", table != null)
            assertEquals(2, table!!.headers.size)
            assertEquals(2, table.rows.size)
        }
    }

    @Test
    fun `a table row whose separator was lost does not swallow the rest`() {
        withTimeout {
            val md = "| Файл | Что |\n| `a.png` | список |\nобычный текст"
            val blocks = Markdown.parse(md)
            val text = blocks.filterIsInstance<Markdown.Block.Paragraph>().joinToString("\n") { it.text }
            assertTrue(text.contains("обычный текст"))
        }
    }

    @Test
    fun `an unclosed fence does not loop`() {
        withTimeout {
            val blocks = Markdown.parse("```\nнезакрытый блок\nвсё ещё внутри")
            assertTrue(blocks.isNotEmpty())
        }
    }
}
