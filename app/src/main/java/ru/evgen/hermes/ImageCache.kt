package ru.evgen.hermes

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File

/**
 * Photos from the gateway, decoded once and kept two ways.
 *
 * The phone cannot read the server's filesystem: a picture in the transcript
 * arrives as a path (`@image:…` from the user, `MEDIA:…` from the agent) and the
 * bytes come back through `GET /api/fs/read-data-url`. A transcript is re-bound
 * on every scroll, so without a cache a scroll through a photo-heavy session
 * would re-download the same JPEG dozens of times.
 *
 * Two layers, deliberately:
 *  - memory ([LruCache], a quarter of the app heap) for the bitmap on screen;
 *  - disk (`cacheDir/images/<hash>.<ext>`) so a restart, or a scroll back after
 *    eviction, does not need the network again.
 *
 * Decoding is downscaled to the view's size: a 4080×3072 phone photo decoded at
 * full size is ~48 MB, and three of those are an OOM, not a picture.
 */
object ImageCache {

    private val memory = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024 / 4).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    /** In-flight downloads, so two rows asking for one photo share a request. */
    private val inflight = HashMap<String, MutableList<(Bitmap?) -> Unit>>()

    /**
     * The bitmap for [path], or null when it cannot be had.
     *
     * [onDone] always fires — on the calling thread for a memory hit, and on the
     * same thread for a miss once the bytes are read (the caller posts to the UI
     * thread itself, because this object must not own a Handler).
     */
    fun load(
        context: Context,
        path: String,
        reqWidth: Int,
        reqHeight: Int,
        fetch: (String) -> String?,
        onDone: (Bitmap?) -> Unit
    ) {
        val key = path + "@" + reqWidth + "x" + reqHeight
        memory.get(key)?.let { onDone(it); return }

        synchronized(inflight) {
            inflight[path + "@" + reqWidth + "x" + reqHeight]?.let { waiting ->
                waiting += onDone
                return
            }
            inflight[key] = mutableListOf(onDone)
        }

        val bitmap = runCatching {
            val file = ImageRef.cacheFile(context.cacheDir, path)
            if (!file.exists() || file.length() == 0L) {
                val dataUrl = fetch(path) ?: return@runCatching null
                val comma = dataUrl.indexOf(',')
                if (comma < 0) return@runCatching null
                val bytes = android.util.Base64.decode(
                    dataUrl.substring(comma + 1), android.util.Base64.DEFAULT
                )
                // Written to a temp file and renamed: a half-written JPEG read by
                // a recycled view decodes to nothing and looks like a broken photo.
                val tmp = File(file.absolutePath + ".part")
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
            }
            decode(file, reqWidth, reqHeight)
        }.getOrNull()

        if (bitmap != null) memory.put(key, bitmap)
        val waiting = synchronized(inflight) { inflight.remove(key) } ?: emptyList()
        for (callback in waiting) callback(bitmap)
    }

    /** True when the bytes are already on disk — a row may draw without waiting. */
    fun cached(context: Context, path: String, reqWidth: Int = 640, reqHeight: Int = 640): Bitmap? =
        runCatching {
            val file = ImageRef.cacheFile(context.cacheDir, path)
            if (file.exists()) decode(file, reqWidth, reqHeight) else null
        }.getOrNull()

    /**
     * [load] on a worker thread, answering on the main thread.
     *
     * A transcript binds its rows on the UI thread, and [load] fetches over the
     * network on a miss: calling it from a bind would put an HTTP round-trip in
     * the middle of a scroll. So the list asks for the disk copy only (which is
     * cheap) and hands the miss to this.
     */
    fun loadAsync(
        context: Context,
        path: String,
        reqWidth: Int,
        reqHeight: Int,
        fetch: (String) -> String?,
        onDone: (Bitmap?) -> Unit
    ) {
        memory.get(path + "@" + reqWidth + "x" + reqHeight)?.let { onDone(it); return }
        val app = context.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        workers.execute {
            load(app, path, reqWidth, reqHeight, fetch) { bitmap -> main.post { onDone(bitmap) } }
        }
    }

    /** Three at a time: enough to fill a photo-heavy screen, not enough to
     *  starve the gateway of the requests that actually matter. */
    private val workers = java.util.concurrent.Executors.newFixedThreadPool(3)

    private fun decode(file: File, reqWidth: Int, reqHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        val targetW = reqWidth.coerceAtLeast(1)
        val targetH = reqHeight.coerceAtLeast(1)
        // Halve until the decoded image is at least the view's size: `inSampleSize`
        // only accepts powers of two, and going below the view would show a blur.
        while (w / 2 >= targetW && h / 2 >= targetH) {
            w /= 2
            h /= 2
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return runCatching { BitmapFactory.decodeFile(file.absolutePath, opts) }.getOrNull()
    }

    /** Bytes already fetched for [path], as a file — the viewer needs a URI. */
    fun file(context: Context, path: String): File = ImageRef.cacheFile(context.cacheDir, path)

    fun clearDisk(context: Context) {
        runCatching {
            File(context.cacheDir, "images").listFiles()?.forEach { it.delete() }
        }
        memory.evictAll()
    }
}
