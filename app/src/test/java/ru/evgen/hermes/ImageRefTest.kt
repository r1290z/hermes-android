package ru.evgen.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `@image:<path>` refs decide whether a photo the user sent is a photo or a path.
 *
 * The gateway stores a picture as `текст\n@image:/home/hermes/.hermes/images/x.jpg`.
 * Before this, the phone drew that line as text — the user saw the server path of
 * their own photo. The cases below are the shapes actually seen in the transcript.
 */
class ImageRefTest {

    @Test
    fun `ref after a caption is found and the caption survives`() {
        val text = "Беда, это water bomb tank\n@image:/home/hermes/.hermes/images/upload_yohg74f3.jpg"
        val found = ImageRef.findAll(text)
        assertEquals(1, found.size)
        assertEquals("/home/hermes/.hermes/images/upload_yohg74f3.jpg", found[0].path)
        assertEquals("Беда, это water bomb tank", ImageRef.strip(text))
    }

    @Test
    fun `path with a space inside quotes is one path`() {
        // Android shares screenshots as "Screenshot 2026-12-09 at 10.11.12.png";
        // splitting on whitespace would cut it in half and download nothing.
        val text = "смотри\n@image:\"/home/hermes/.hermes/images/my photo.png\""
        val found = ImageRef.findAll(text)
        assertEquals(1, found.size)
        assertEquals("/home/hermes/.hermes/images/my photo.png", found[0].path)
        assertEquals("смотри", ImageRef.strip(text))
    }

    @Test
    fun `several photos keep their order`() {
        val text = "два\n@image:/a/1.jpg\n@image:/a/2.png"
        assertEquals(listOf("/a/1.jpg", "/a/2.png"), ImageRef.paths(text))
        assertEquals("два", ImageRef.strip(text))
    }

    @Test
    fun `a photo-only turn leaves no text`() {
        val text = "[вложение]\n@image:/a/1.jpg"
        assertTrue(ImageRef.isOnlyImages(text))
        assertEquals("", ImageRef.strip(text))
    }

    @Test
    fun `a caption is not mistaken for a photo-only turn`() {
        assertFalse(ImageRef.isOnlyImages("текст\n@image:/a/1.jpg"))
    }

    @Test
    fun `the compact projection placeholder is dropped`() {
        // With inline_images=false the server replaces an image part with
        // "[image]"; rendering it leaves a stray word under a picture.
        assertEquals("вот", ImageRef.strip("вот\n[image]"))
    }

    @Test
    fun `plain text is untouched`() {
        val text = "просто сообщение без картинок"
        assertEquals(emptyList<String>(), ImageRef.paths(text))
        assertEquals(text, ImageRef.strip(text))
    }

    @Test
    fun `extensions decide what is a picture`() {
        for (path in listOf("/a/x.jpg", "/a/x.JPEG", "/a/x.png", "/a/x.webp", "/a/x.gif")) {
            assertTrue(path, ImageRef.isImage(path))
        }
        for (path in listOf("/a/x.pdf", "/a/x.apk", "/a/x", "/a/x.txt")) {
            assertFalse(path, ImageRef.isImage(path))
        }
    }

    @Test
    fun `the cache file is keyed by the whole path, not the name`() {
        // Two sessions may both hold "upload_1.jpg"; one must not overwrite the
        // other, or a photo appears in a conversation that never had it.
        val dir = java.io.File("/tmp/hermes-test-cache")
        val a = ImageRef.cacheFile(dir, "/s1/upload_1.jpg")
        val b = ImageRef.cacheFile(dir, "/s2/upload_1.jpg")
        assertFalse(a.name == b.name)
        assertTrue(a.name.endsWith(".jpg"))
    }
}
