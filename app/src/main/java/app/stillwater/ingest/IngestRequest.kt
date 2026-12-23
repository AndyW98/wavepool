package app.stillwater.ingest

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode

/** What the user asked for. Both entry points (link paste, file picker) produce one of these. */
/** Identity to keep when re-adding a video from a backup (so progress/tags still match). */
data class RestoreInfo(val id: String, val title: String, val addedAt: Long, val lastPage: Int = 0)

sealed interface IngestRequest {
    val folderId: Long?
    val restore: RestoreInfo? get() = null

    /** A pasted web link: a direct media URL or a page exposing one (og:video, <video>). */
    data class Link(
        val url: String,
        override val folderId: Long? = null,
        /** Optional known title (e.g. when downloading an item from a peer). */
        val title: String? = null,
        /**
         * Stable identifier recorded as the row's source instead of [url], e.g.
         * `stillwater-peer://<installId>/<videoId>` so a peer's changing IP isn't persisted.
         */
        val provenanceUrl: String? = null,
        /** Download quality for sites the extractor handles (a [app.stillwater.extract.Quality] name). */
        val quality: String? = null,
        override val restore: RestoreInfo? = null,
        /**
         * The kind the source already knows the file is (a peer's catalog entry). Stored as the
         * new row's kind and, for a peer download, used when the response's type says nothing.
         */
        val expectedKind: FileKind? = null,
        /** The page [url] was found on, when it was picked from a page's list. */
        val pageUrl: String? = null,
    ) : IngestRequest

    /** A file picked via the system chooser. */
    data class File(
        val uri: String,
        /** true = keep the file where it is and only index a reference; false = copy into the library. */
        val keepInPlace: Boolean,
        override val folderId: Long? = null,
        val displayName: String? = null,
        override val restore: RestoreInfo? = null,
        /** The kind a restore already knows the file is; stored as the row's initial kind. */
        val expectedKind: FileKind? = null,
        val title: String? = null,
    ) : IngestRequest
}

/** The single normalized form every request is reduced to before entering the pipeline. */
data class IngestSpec(
    val origin: Origin,
    /** URL for REMOTE_LINK, content/file URI for LOCAL_FILE. */
    val input: String,
    val storageMode: StorageMode,
    val folderId: Long?,
    /** A title the user/caller explicitly supplied; wins over anything discovered later. */
    val explicitTitle: String?,
    /** Best guess shown while the item is still being ingested. */
    val provisionalTitle: String,
    /** Recorded provenance for REMOTE_LINK rows; null for local files. */
    val sourceUrl: String? = null,
    val quality: String? = null,
    val restore: RestoreInfo? = null,
    val expectedKind: FileKind? = null,
    val pageUrl: String? = null,
)

/** Provenance of a copy downloaded from a peer: `stillwater-peer://<installId>/<videoId>`. */
object PeerProvenance {
    const val SCHEME = "stillwater-peer://"

    /**
     * The kind a download with this provenance is known to be, whatever type its response
     * claims: the kind the peer's catalog gave, stored on the row when it was queued. A row
     * queued before kinds were recorded is a video (peers served nothing else then).
     */
    fun expectedKind(sourceUrl: String?, storedKind: FileKind?): FileKind? =
        if (sourceUrl?.startsWith(SCHEME) == true) storedKind ?: FileKind.VIDEO else null
}

class InvalidIngestRequestException(message: String) : IllegalArgumentException(message)

object IngestNormalizer {
    fun normalize(request: IngestRequest): IngestSpec = when (request) {
        is IngestRequest.Link -> {
            val url = request.url.trim()
            val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
            if (scheme != "http" && scheme != "https") {
                throw InvalidIngestRequestException("Only http(s) links can be added.")
            }
            if (url.substringAfter("://").substringBefore('/').isBlank()) {
                throw InvalidIngestRequestException("That link has no host.")
            }
            IngestSpec(
                origin = Origin.REMOTE_LINK,
                input = url,
                storageMode = StorageMode.MANAGED,
                folderId = request.folderId,
                explicitTitle = request.title?.takeIf { it.isNotBlank() },
                provisionalTitle = request.title?.takeIf { it.isNotBlank() } ?: TitleHeuristics.fromUrl(url),
                sourceUrl = request.provenanceUrl ?: url,
                quality = request.quality,
                restore = request.restore,
                expectedKind = request.expectedKind,
                pageUrl = request.pageUrl,
            ).withRestore()
        }
        is IngestRequest.File -> {
            if (request.uri.isBlank()) throw InvalidIngestRequestException("No file selected.")
            IngestSpec(
                origin = Origin.LOCAL_FILE,
                input = request.uri,
                storageMode = if (request.keepInPlace) StorageMode.REFERENCE else StorageMode.MANAGED,
                folderId = request.folderId,
                explicitTitle = request.title?.takeIf { it.isNotBlank() },
                provisionalTitle = request.title?.takeIf { it.isNotBlank() } ?: request.displayName?.let(TitleHeuristics::fromFileName)
                    ?: TitleHeuristics.fromUrl(request.uri),
                restore = request.restore,
                expectedKind = request.expectedKind,
            ).withRestore()
        }
    }
}

/** A restored item keeps its original title. */
private fun IngestSpec.withRestore(): IngestSpec =
    restore?.let { copy(explicitTitle = it.title, provisionalTitle = it.title) } ?: this

object TitleHeuristics {
    fun fromFileName(name: String): String =
        name.substringAfterLast('/').substringBeforeLast('.', name.substringAfterLast('/'))
            .replace('_', ' ').trim().ifBlank { "Untitled video" }

    fun fromUrl(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').trimEnd('/')
        val raw = path.substringAfterLast('/')
        // Malformed escapes (a bare '%') must never fail ingestion; fall back to the raw segment.
        val last = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw)
        val hostOnly = path.substringAfter("://").substringBefore('/')
        return if (last.isBlank() || last == hostOnly) hostOnly.ifBlank { "Untitled video" } else fromFileName(last)
    }

    /** Container metadata titles are often encoder junk; only accept ones that look human. */
    fun isUsableEmbeddedTitle(title: String?): Boolean {
        if (title.isNullOrBlank()) return false
        val t = title.lowercase()
        return listOf("handler", "produced by", "lavf", "encoded", "iso media").none { it in t }
    }
}
