package app.stillwater.ui.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Photos are decoded at most this size on the long edge: plenty for a phone screen, small enough to hold. */
internal const val PHOTO_EDGE = 2000

/** Decodes the photo in [file], scaled to at most [maxEdge] on the long edge and turned upright by its EXIF orientation. */
internal fun decodeUprightPhoto(file: File, maxEdge: Int = PHOTO_EDGE): Bitmap = decodeUprightPhoto(maxEdge) { file.inputStream() }

/** The same for a photo read through [open], which is called more than once. */
internal fun decodeUprightPhoto(maxEdge: Int, open: () -> InputStream): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open().buffered().use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("This image can't be read")
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    var bitmap = open().buffered().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        ?: throw IOException("This image can't be read")
    val edge = maxOf(bitmap.width, bitmap.height)
    if (edge > maxEdge) {
        val scaled = Bitmap.createScaledBitmap(bitmap, bitmap.width * maxEdge / edge, bitmap.height * maxEdge / edge, true)
        if (scaled !== bitmap) bitmap.recycle()
        bitmap = scaled
    }
    val degrees = exifRotation(open)
    if (degrees == 0f) return bitmap
    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    if (turned !== bitmap) bitmap.recycle()
    return turned
}

/** Clockwise degrees that turn the photo upright (0 when it has no EXIF orientation). */
private fun exifRotation(open: () -> InputStream): Float =
    when (runCatching { open().buffered().use { ExifInterface(it) } }.getOrNull()
        ?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
