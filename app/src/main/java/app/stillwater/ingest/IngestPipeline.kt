package app.stillwater.ingest

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.FileKinds
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Origin
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * The one ingestion pipeline shared by link-paste and manual upload.
 *
 *  submit():  normalize request -> write PENDING index row (instantly visible in the UI)
 *  process(): acquire bytes (per-origin acquirer) -> decide the file's kind -> probe it
 *             (per-kind prober: metadata + thumbnail) -> READY / FAILED
 *
 * The only branches are choosing the [MediaAcquirer] by origin and the [FileProber] by kind;
 * everything else is shared.
 */
class IngestPipeline(
    private val index: IngestIndex,
    private val storage: LibraryStorage,
    private val acquirers: Map<Origin, MediaAcquirer>,
    private val probers: Map<FileKind, FileProber>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Subtitle languages to request for link downloads (empty = none). Read per item. */
    private val subtitleLangs: () -> List<String> = { emptyList() },
) {
    init {
        require(acquirers.keys.containsAll(Origin.entries)) { "Every Origin needs an acquirer" }
        require(probers.keys.containsAll(FileKind.entries)) { "Every FileKind needs a prober" }
    }

    suspend fun submit(request: IngestRequest): String = submit(request, fixedId = null)

    internal suspend fun submit(request: IngestRequest, fixedId: String?): String {
        val spec = IngestNormalizer.normalize(request)
        val id = fixedId ?: spec.restore?.id ?: newId()
        index.insertPending(
            PendingVideo(
                id = id,
                title = spec.provisionalTitle,
                titleIsExplicit = spec.explicitTitle != null,
                origin = spec.origin,
                storageMode = spec.storageMode,
                input = spec.input,
                sourceUrl = spec.sourceUrl,
                folderId = spec.folderId,
                addedAt = spec.restore?.addedAt ?: clock(),
                quality = spec.quality,
                kind = spec.expectedKind,
                lastPage = spec.restore?.lastPage ?: 0,
                pageUrl = spec.pageUrl,
            ),
        )
        return id
    }

    suspend fun process(id: String) {
        val pending = index.loadPending(id) ?: return
        if (index.status(id) == IngestStatus.PAUSED) return
        var acquired: Acquired? = null
        try {
            index.setStatus(id, IngestStatus.ACQUIRING, progress = null)
            acquired = acquirers.getValue(pending.origin).acquire(
                AcquireJob(
                    id, pending.input, pending.storageMode, pending.folderId, pending.quality, subtitleLangs(),
                    expectedKind = PeerProvenance.expectedKind(pending.sourceUrl, pending.kind),
                    referer = pending.pageUrl,
                ),
            ) { p -> index.setStatus(id, IngestStatus.ACQUIRING, p) }

            index.setStatus(id, IngestStatus.PROBING)
            // A source that knew the kind (a restore) wins when the bytes' own type says nothing.
            val kind = kindOf(acquired, pending.input).let { found ->
                if (found == FileKind.OTHER && pending.kind != null && pending.kind != FileKind.VIDEO) pending.kind else found
            }
            val thumb = storage.thumbnailFile(id)
            // A thumbnail supplied by the acquirer (site artwork) beats a grabbed frame.
            val siteThumb = acquired.wroteThumbnail && thumb.exists()
            val frameTarget = if (siteThumb) java.io.File(thumb.parentFile, "$id.frame.jpg") else thumb
            // Probing is best-effort (a video we can't parse headers for is still playable), unless
            // the prober says the file can't be used at all (an unreadable PDF): then the item fails.
            val probe = try {
                probers.getValue(kind).probe(acquired.location, frameTarget)
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnreadableFileException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (siteThumb) frameTarget.delete()

            index.markReady(
                id,
                IngestResult(
                    title = chooseTitle(pending, acquired, probe),
                    location = acquired.location,
                    sourceUrl = pending.sourceUrl,
                    durationMs = probe?.durationMs?.takeIf { it > 0 },
                    sizeBytes = acquired.sizeBytes,
                    mimeType = acquired.mimeType ?: probe?.mimeType,
                    width = probe?.width,
                    height = probe?.height,
                    thumbnailPath = if (siteThumb || probe?.wroteThumbnail == true) storage.relativize(thumb) else null,
                    pageUrl = acquired.pageUrl ?: pending.pageUrl,
                    kind = kind,
                    pageCount = probe?.pageCount,
                ),
            )
            if (acquired.location is MediaLocation.Managed) storage.deleteRecordingInput(pending.input)
        } catch (e: CancellationException) {
            // The coroutine is cancelled, so DB writes must run in NonCancellable.
            withContext(NonCancellable) {
                // Paused by the user: keep partial downloads so resuming can continue them.
                if (index.status(id) != IngestStatus.PAUSED) {
                    cleanup(pending, acquired)
                    index.markFailed(id, "Cancelled")
                }
            }
            throw e
        } catch (e: Exception) {
            cleanup(pending, acquired)
            index.markFailed(id, e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * The acquired file's kind: its MIME type, else the extension of its name. The name is the
     * managed file's, else the file's own name, else the referenced URI's, the title, the input.
     */
    private fun kindOf(a: Acquired, input: String): FileKind {
        val managed = (a.location as? MediaLocation.Managed)?.relativePath
        val reference = (a.location as? MediaLocation.Reference)?.uri
        val name = sequenceOf(managed, a.fileName, reference, a.titleHint, input)
            .filterNotNull()
            .map(::lastPathSegment)
            .firstOrNull { it.substringAfterLast('.', "").isNotEmpty() }
        return FileKinds.detect(a.mimeType, name)
    }

    private fun lastPathSegment(s: String): String {
        val path = s.substringBefore('?').substringBefore('#')
        val decoded = runCatching { java.net.URLDecoder.decode(path.replace("+", "%2B"), "UTF-8") }.getOrDefault(path)
        return decoded.substringAfterLast('/')
    }

    private fun cleanup(p: PendingVideo, acquired: Acquired?) {
        storage.deleteTemp(p.id)
        storage.thumbnailFile(p.id).delete()
        storage.deleteSubtitles(p.id)
        (acquired?.location as? MediaLocation.Managed)?.let { storage.delete(it.relativePath) }
        // Never delete a referenced user file; only bytes the library itself wrote.
        if (p.storageMode == app.stillwater.core.model.StorageMode.MANAGED) storage.deleteManaged(p.id, p.folderId)
    }

    private fun chooseTitle(p: PendingVideo, a: Acquired, probe: ProbeResult?): String = when {
        p.titleIsExplicit -> p.title
        !a.titleHint.isNullOrBlank() -> a.titleHint
        TitleHeuristics.isUsableEmbeddedTitle(probe?.embeddedTitle) -> probe!!.embeddedTitle!!.trim()
        else -> p.title
    }
}
