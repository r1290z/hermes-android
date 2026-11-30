package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What survives a transcript reload. The failure this guards against is subtle: the
 * message is on screen, a poll rebuilds the list from the server (which does not have
 * it yet), and the message disappears — which reads as "the app lost my text".
 */
class LocalRowsTest {

    @Test
    fun `a message the server does not have yet is kept`() {
        val keep = LocalRows.survivors(listOf("привет"), emptySet())
        assertEquals(listOf("привет"), keep)
    }

    @Test
    fun `a message the server has stored is dropped, so it is not shown twice`() {
        val keep = LocalRows.survivors(listOf("привет"), setOf("привет"))
        assertTrue(keep.isEmpty())
    }

    @Test
    fun `order is the order they were typed`() {
        val keep = LocalRows.survivors(listOf("первое", "второе", "третье"), emptySet())
        assertEquals(listOf("первое", "второе", "третье"), keep)
    }

    @Test
    fun `one of two identical texts is kept when the server has neither`() {
        val keep = LocalRows.survivors(listOf("да", "да"), emptySet())
        assertEquals(listOf("да"), keep)
    }

    @Test
    fun `a mix keeps only what is new`() {
        val keep = LocalRows.survivors(
            listOf("старое", "новое"),
            setOf("старое", "совсем старое")
        )
        assertEquals(listOf("новое"), keep)
    }

    @Test
    fun `blank text never creates a row`() {
        assertTrue(LocalRows.survivors(listOf("", "  "), emptySet()).isEmpty())
    }

    @Test
    fun `nothing local means nothing kept`() {
        assertTrue(LocalRows.survivors(emptyList(), setOf("a", "b")).isEmpty())
    }
}
