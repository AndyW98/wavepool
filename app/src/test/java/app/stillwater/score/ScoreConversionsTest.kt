package app.stillwater.score

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.stillwater.score.ScoreConversions.Companion.jpeg
import app.stillwater.score.ScoreConversions.Companion.toGray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScoreConversionsTest {
    @Test fun `bitmaps become grayscale and an image encodes as a JPEG at the asked width`() {
        val bitmap = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply {
            eraseColor(0xFFFFFFFF.toInt())
            for (x in 0 until 40) setPixel(x, 10, 0xFF000000.toInt())
            setPixel(0, 0, 0x00000000) // transparent counts as white paper
        }
        val gray = bitmap.toGray()
        assertEquals(255, gray[5, 5])
        assertEquals(0, gray[3, 10])
        assertEquals(255, gray[0, 0])
        val jpeg = jpeg(gray, 80)
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertEquals("scaled up to the width", 80, decoded.width)
        assertEquals(60, decoded.height)
        val same = jpeg(gray, 40).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        assertEquals(40, same.width)
        assertTrue(jpeg.size > 100)
    }
}
