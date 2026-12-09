package ru.evgen.hermes

import java.io.File

/**
 * `@image:<path>` refs in a user turn — the phone's own photos.
 *
 * When a picture is sent from the app the gateway stores it and rewrites the
 * message to `текст\n@image:/home/hermes/.hermes/images/upload_xxx.jpg`. The
 * transcript then showed that line as plain text: the user's own photo appeared
 * as a path, which is the same defect `MEDIA:` had on the assistant side.
 *
 * The `[image]` placeholder (what `inline_images=false` leaves for an image part
 * with no readable path) is dropped instead of rendered: a thumbnail cannot be
 * drawn from it, and a stray `[image]` is noise.
 */
object ImageRef {

    /** One ref: the path plus the range it occupied in the text. */
    data class Found(val path: String, val start: Int, val end: Int)

    /** `@image:` optionally wrapped in quotes or backticks, then the path. */
    private val REF = Regex("""[`"']?@image:([`"'][^`"'\n]+[`"']|\S+)""")

    /** The placeholder the compact projection puts in place of an image part. */
    private const val PLACEHOLDER = "[image]"

    fun findAll(text: String): List<Found> {
        val out = mutableListOf<Found>()
        for (match in REF.findAll(text)) {
            val raw = match.groupValues[1]
            val path = raw.trim('\'', '"', '`')
            if (path.length < 2) continue
            out += Found(path, match.range.first, match.range.last + 1)
        }
        return out
    }

    /** Paths only, in the order they appear. */
    fun paths(text: String): List<String> = findAll(text).map { it.path }

    /**
     * The text without the refs and the placeholders, cleaned up.
     *
     * A turn that was only a photo (`[вложение]\n@image:…`) must not leave a
     * bubble that is a single bracketed word — the bubble then holds the photo
     * alone, which is exactly what Telegram shows.
     */
    fun strip(text: String): String {
        var out = text
        for (tag in findAll(text).asReversed()) {
            out = out.removeRange(tag.start, minOf(tag.end, out.length))
        }
        out = out.replace(PLACEHOLDER, "")
        // The gateway writes this label for an attachment-only turn; with the
        // image now visible it is a caption for nothing.
        out = out.replace("[вложение]", "")
        return out.lines()
            .joinToString("\n") { it.trimEnd() }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    /** True when the message is only a photo, so the bubble draws no text box. */
    fun isOnlyImages(text: String): Boolean = strip(text).isEmpty() && findAll(text).isNotEmpty()

    /** A path that looks like an image by extension. */
    fun isImage(path: String): Boolean =
        path.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")

    /** File name as a person reads it. */
    fun name(path: String): String = path.substringAfterLast('/').ifEmpty { path }

    /**
     * Where the cached copy of [path] lives.
     *
     * Keyed by the path's hash: the same photo referenced twice (the gateway
     * writes the ref into both the user row and its display projection) must be
     * one download, and a re-fetch after a cache wipe must not collide with a
     * different file that happens to share a name.
     */
    fun cacheFile(cacheDir: File, path: String): File {
        val dir = File(cacheDir, "images").apply { mkdirs() }
        val ext = path.substringAfterLast('.', "jpg").lowercase().let {
            if (it in setOf("png", "jpg", "jpeg", "webp", "gif", "bmp")) it else "jpg"
        }
        return File(dir, path.hashCode().toUInt().toString(16) + "." + ext)
    }
}
