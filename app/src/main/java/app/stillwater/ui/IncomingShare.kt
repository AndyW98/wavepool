package app.stillwater.ui

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat

/**
 * What another app handed to Stillwater ("Share → Stillwater" or "Open with Stillwater"), read from the intent.
 * Pure parsing, so it is unit-tested without an activity.
 */
sealed interface IncomingShare {
    /** Shared text, which may hold a link (the existing link flow). */
    data class Text(val text: String?) : IncomingShare

    /** Files to import as copies: content URIs carry only a temporary read grant. */
    data class Files(val uris: List<Uri>) : IncomingShare

    companion object {
        private val viewable = setOf(
            "application/pdf", "application/vnd.recordare.musicxml+xml", "application/vnd.recordare.musicxml",
        )
        private val viewableExtensions = setOf("pdf", "musicxml", "mxl")

        /** Null when the intent is not a share or "open with" we handle. Text with no file stream stays a link. */
        fun parse(intent: Intent?): IncomingShare? {
            intent ?: return null
            return when (intent.action) {
                Intent.ACTION_SEND -> {
                    val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    val text = intent.getStringExtra(Intent.EXTRA_TEXT)
                    val isText = intent.type?.startsWith("text/") == true
                    when {
                        // A browser or video app shares a link as text; keep that on the link flow even if it adds a thumbnail.
                        isText && !text.isNullOrBlank() -> Text(text)
                        stream != null -> Files(listOf(stream))
                        isText -> Text(text)
                        else -> null
                    }
                }
                Intent.ACTION_SEND_MULTIPLE -> {
                    val streams = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                    val clip = intent.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty()
                    streams.ifEmpty { clip }.distinct().takeIf { it.isNotEmpty() }?.let(::Files)
                }
                Intent.ACTION_VIEW -> {
                    val data = intent.data ?: return null
                    if (data.scheme != ContentResolver.SCHEME_CONTENT) return null
                    val ext = data.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
                    val type = intent.type?.lowercase()?.substringBefore(';')?.trim()
                    if (type in viewable || ext in viewableExtensions) Files(listOf(data)) else null
                }
                else -> null
            }
        }

        /** The picked-file form of [uris], using the display name and size the sharing app reports. */
        fun pick(resolver: ContentResolver, uris: List<Uri>): List<PickedFile> = uris.map { uri ->
            val (name, size) = runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) null else c.getLong(1)) else null
                }
            }.getOrNull() ?: (null to null)
            PickedFile(uri.toString(), name ?: uri.lastPathSegment, size)
        }

    /**
     * Copies each shared file into the app's staging area while the sender's temporary grant is still valid, so the
     * import can't fail later when the grant lapses. Files that can't be read are left out. Call off the main thread.
     */
    fun stage(resolver: android.content.ContentResolver, files: List<app.stillwater.ui.PickedFile>, newFile: (String?) -> java.io.File): List<app.stillwater.ui.PickedFile> =
        files.mapNotNull { f ->
            val target = newFile(f.displayName)
            runCatching {
                val input = resolver.openInputStream(android.net.Uri.parse(f.uri)) ?: error("unreadable")
                input.use { i -> target.outputStream().use { i.copyTo(it) } }
                app.stillwater.ui.PickedFile(target.toURI().toString(), f.displayName, target.length())
            }.getOrElse { target.delete(); target.parentFile?.delete(); null } // the folder only goes if empty
        }
    }
}
