package app.stillwater.ui.image

import android.graphics.Bitmap
import android.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UprightPhotoTest {
    private fun photo(width: Int, height: Int, orientation: Int?): File {
        val file = File.createTempFile("photo", ".jpg")
        file.outputStream().use {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFFFFFF.toInt()) }
                .compress(Bitmap.CompressFormat.JPEG, 80, it)
        }
        if (orientation != null) ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return file
    }

    @Test fun `photos are scaled down and turned upright by their EXIF orientation`() {
        val file = photo(4000, 1000, ExifInterface.ORIENTATION_ROTATE_90)
        try {
            val bitmap = decodeUprightPhoto(file)
            assertEquals(500, bitmap.width) // 2000 × 500, then turned a quarter
            assertEquals(2000, bitmap.height)
        } finally {
            file.delete()
        }
    }

    @Test fun `a small photo with no orientation is decoded as it is`() {
        val file = photo(300, 200, null)
        try {
            val bitmap = decodeUprightPhoto(file)
            assertEquals(300, bitmap.width)
            assertEquals(200, bitmap.height)
        } finally {
            file.delete()
        }
    }
}
