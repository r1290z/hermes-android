package ru.evgen.hermes

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Parses the REAL catalog, when one is present, to measure what the phone will do.
 *
 * The document is 9.5 MB of JSON with 2692 entries, which is the largest thing this
 * app ever parses. A unit test on a fast host is not a phone, but it answers the two
 * questions that matter: does the mapping produce rows, and is the parse time in
 * seconds rather than minutes. Skipped when the file is absent, so a plain checkout
 * still builds.
 */
class CatalogRealFileTest {

    @Test
    fun `the real catalog parses into entries`() {
        val file = File("/tmp/catalog-real.json")
        assumeTrue("нет /tmp/catalog-real.json — пропускаю", file.exists() && file.length() > 1_000_000)

        val started = System.currentTimeMillis()
        val text = file.readText()
        val rows = Capabilities.catalog(text)
        val elapsed = System.currentTimeMillis() - started

        println("каталог: ${file.length()} байт → ${rows.size} записей за $elapsed мс")
        assertTrue("записей слишком мало: ${rows.size}", rows.size > 1000)
        assertTrue("разбор дольше 60 с — на телефоне это зависание", elapsed < 60_000)

        val named = rows.count { it.name.isNotEmpty() }
        val installed = rows.count { it.installed }
        println("с именем: $named, помечено установленными: $installed")
        assertTrue(named == rows.size)

        // The install call needs a repo or a name; make sure every row has one.
        val withoutSource = rows.count { it.repo.isEmpty() && it.name.isEmpty() }
        assertTrue("строки без имени и репозитория: $withoutSource", withoutSource == 0)
    }
}
