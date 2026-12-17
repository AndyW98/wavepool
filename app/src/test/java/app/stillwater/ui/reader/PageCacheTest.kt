package app.stillwater.ui.reader

import android.graphics.Bitmap
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PageCacheTest {
    private fun bmp() = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
    private fun key(page: Int, width: Int = 100) = PageCache.Key(page, width)

    @Test fun `the fourth insert evicts the least recently used page and recycles it`() {
        val cache = PageCache(maxPages = 3)
        val b = List(4) { bmp() }
        cache.put(key(0), b[0]); cache.put(key(1), b[1]); cache.put(key(2), b[2])
        assertSame(b[0], cache[key(0)]) // page 0 is now the most recent; page 1 is the oldest
        cache.put(key(3), b[3])

        assertNull(cache[key(1)])
        assertTrue(b[1].isRecycled)
        listOf(0, 2, 3).forEach { assertFalse(b[it].isRecycled) }
    }

    @Test fun `pages are keyed by width too`() {
        val cache = PageCache()
        val narrow = bmp()
        cache.put(key(0, 100), narrow)
        assertNull(cache[key(0, 200)])
        assertSame(narrow, cache[key(0, 100)])
    }

    @Test fun `a page on screen is recycled only once it is released`() {
        val cache = PageCache(maxPages = 1)
        val shown = bmp()
        cache.put(key(0), shown)
        cache.pin(key(0))
        cache.put(key(1), bmp())
        assertFalse(shown.isRecycled)
        cache.unpin(key(0))
        assertTrue(shown.isRecycled)
    }

    @Test fun `closing recycles unused pages and leaves displayed ones to their leases`() {
        val cache = PageCache()
        val a = bmp(); val b = bmp()
        cache.put(key(0), a); cache.put(key(1), b); cache.pin(key(1))
        cache.close()
        assertTrue(a.isRecycled)
        assertFalse(b.isRecycled)
        assertNull(cache[key(1)])
        cache.unpin(key(1))
        assertTrue(b.isRecycled)
    }
}
