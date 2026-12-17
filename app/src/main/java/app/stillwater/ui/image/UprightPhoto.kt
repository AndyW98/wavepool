package app.stillwater.ui.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import java.io.File
import java.io.IOException

/** Photos are decoded at most this size on the long edge: plenty for a phone screen, small enough to hold. */
internal const val PHOTO_EDGE = 2000

/** Decodes the photo in [file], scaled to at most [maxEdge] on the long edge and turned upright by its EXIF orientation. */
internal fun decodeUprightPhoto(file: File, maxEdge: Int = PHOTO_EDGE): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
    var bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
        ?: throw IOException("This image can't be read")
    val edge = maxOf(bitmap.width, bitmap.height)
    if (edge > maxEdge) {
        val scaled = Bitmap.createScaledBitmap(bitmap, bitmap.width * maxEdge / edge, bitmap.height * maxEdge / edge, true)
        if (scaled !== bitmap) bitmap.recycle()
        bitmap = scaled
    }
    val degrees = exifRotation(file)
    if (degrees == 0f) return bitmap
    val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(degrees) }, true)
    if (turned !== bitmap) bitmap.recycle()
    return turned
}

/** Clockwise degrees that turn the photo in [file] upright (0 when it has no EXIF orientation). */
private fun exifRotation(file: File): Float =
    when (runCatching { ExifInterface(file.path) }.getOrNull()
        ?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }
