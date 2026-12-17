package app.stillwater.ui.reader

import android.graphics.Bitmap

/**
 * Least-recently-used cache of rendered PDF pages, keyed by page, render width and version. Keeps at most
 * [maxPages] bitmaps and recycles the ones it evicts, except a page still on screen ([pin]ned):
 * that one is recycled when its last [unpin] comes, so a drawn bitmap is never recycled under it.
 * Main thread only. Each reader visit has its own cache. A closing visit retains only pinned
 * bitmaps, until their display leases release them.
 */
class PageCache(private val maxPages: Int = 3) {
    /** [version] is the version id whose ink the page shows (null: the original), less the unsaved [erased] strokes. */
    data class Key(val page: Int, val widthPx: Int, val version: String? = null, val erased: List<app.stillwater.versions.StrokeRef> = emptyList())

    private val entries = LinkedHashMap<Key, Bitmap>(16, 0.75f, true)
    /** Evicted while pinned: recycled on the last unpin. */
    private val retired = HashMap<Key, Bitmap>()
    private val pins = HashMap<Key, Int>()
    private var closed = false

    operator fun get(key: Key): Bitmap? {
        if (closed) return null
        entries[key]?.let { return it }
        // Still on screen after eviction: take it back rather than render it again.
        return retired.remove(key)?.also { put(key, it) }
    }

    fun put(key: Key, bitmap: Bitmap) {
        val old = entries.put(key, bitmap)
        if (old != null && old !== bitmap) discard(key, old)
        while (entries.size > maxPages) {
            val eldest = entries.entries.first()
            entries.remove(eldest.key)
            discard(eldest.key, eldest.value)
        }
    }

    fun pin(key: Key) { pins[key] = (pins[key] ?: 0) + 1 }

    fun unpin(key: Key) {
        val n = (pins[key] ?: return) - 1
        if (n > 0) { pins[key] = n; return }
        pins.remove(key)
        retired.remove(key)?.recycle()
    }

    /** Recycles unused bitmaps. A displayed page lives until its final lease is closed. */
    fun close() {
        closed = true
        entries.forEach { (key, bitmap) -> discard(key, bitmap) }
        entries.clear()
    }

    private fun discard(key: Key, bitmap: Bitmap) {
        if ((pins[key] ?: 0) > 0) retired.put(key, bitmap)?.takeIf { it !== bitmap }?.recycle() else bitmap.recycle()
    }
}
