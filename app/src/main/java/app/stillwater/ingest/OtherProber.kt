package app.stillwater.ingest

import android.content.Context
import android.graphics.Bitmap
import androidx.core.net.toUri
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.MediaLocation
import app.stillwater.storage.LibraryStorage
import app.stillwater.ui.image.decodeUprightPhoto
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Markdown: shown as text, with no thumbnail and nothing to read beyond the size and MIME type the acquirer found. */
class TextProber(private val kind: FileKind = FileKind.MARKDOWN) : FileProber {
    override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult = nothingRead(kind, wroteThumbnail = false)
}

/** [FileKind.OTHER]: a picture gets a small upright copy as its thumbnail; any other file has nothing to read. */
class OtherProber(
    private val context: Context,
    private val storage: LibraryStorage,
    private val maxThumbEdge: Int = 640,
) : FileProber {
    override suspend fun probe(location: MediaLocation, thumbnailOut: File): ProbeResult = withContext(Dispatchers.IO) {
        val wrote = runCatching {
            val bitmap = decodeUprightPhoto(maxThumbEdge) { open(location) }
            try {
                thumbnailOut.outputStream().use { out -> check(bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)) }
            } finally {
                bitmap.recycle()
            }
        }.onFailure { thumbnailOut.delete() }.isSuccess
        nothingRead(FileKind.OTHER, wrote)
    }

    private fun open(location: MediaLocation): InputStream = when (location) {
        is MediaLocation.Managed -> storage.resolve(location.relativePath).inputStream()
        is MediaLocation.Reference -> context.contentResolver.openInputStream(location.uri.toUri())
            ?: throw FileNotFoundException("Can't read ${location.uri}")
    }
}

private fun nothingRead(kind: FileKind, wroteThumbnail: Boolean) = ProbeResult(
    durationMs = null, width = null, height = null, embeddedTitle = null, mimeType = null, wroteThumbnail = wroteThumbnail, kind = kind,
)
