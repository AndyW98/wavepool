package app.stillwater.ingest

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import java.io.Closeable
import kotlin.math.max
import kotlin.math.roundToInt

/** Opens PDFs for page counting and rendering (port, so probing and reading are testable). */
interface PdfPages {
    /** Takes ownership of [fd]: it is closed with the returned document, or here if opening fails. */
    fun open(fd: ParcelFileDescriptor): PdfDoc
}

/** An open PDF. Not thread-safe: render one page at a time. */
interface PdfDoc : Closeable {
    val pageCount: Int

    /** Renders page [index] (0-based) so its long edge is [maxEdge] px, on a white background. */
    fun renderPage(index: Int, maxEdge: Int): Bitmap

    /**
     * The text in page [index]'s embedded text layer (no OCR), one text run per line; "" for a page without any
     * (an image-only scan). Null when this device can't read text layers at all ([PDF_TEXT_MIN_SDK]).
     */
    fun pageText(index: Int): String? = null
}

/** First Android API whose `PdfRenderer.Page.getTextContents()` exists (Android 15). */
const val PDF_TEXT_MIN_SDK = 35

/** [PdfPages] on the platform's [PdfRenderer] (API 21+). Throws for corrupt or encrypted files. */
class AndroidPdfPages : PdfPages {
    override fun open(fd: ParcelFileDescriptor): PdfDoc {
        val renderer = try {
            PdfRenderer(fd) // owns fd from here on and closes it in close()
        } catch (e: Exception) {
            runCatching { fd.close() }
            throw e
        }
        return object : PdfDoc {
            override val pageCount: Int = renderer.pageCount

            override fun renderPage(index: Int, maxEdge: Int): Bitmap = renderer.openPage(index).use { page ->
                val scale = maxEdge.toFloat() / max(page.width, page.height).coerceAtLeast(1)
                val w = (page.width * scale).roundToInt().coerceAtLeast(1)
                val h = (page.height * scale).roundToInt().coerceAtLeast(1)
                // Pages are transparent; paint white first so they read like paper (and JPEG well).
                val bitmap = createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                try {
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } catch (e: Exception) {
                    bitmap.recycle()
                    throw e
                }
            }

            override fun pageText(index: Int): String? {
                if (Build.VERSION.SDK_INT < PDF_TEXT_MIN_SDK) return null
                return renderer.openPage(index).use { page ->
                    page.textContents.joinToString("\n") { it.text }
                }
            }

            override fun close() = renderer.close()
        }
    }
}
