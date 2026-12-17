package app.stillwater.source

import android.net.Uri
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.MediaLocation
import app.stillwater.core.model.Provenance
import app.stillwater.core.model.StorageMode
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.FolderOverview
import app.stillwater.data.local.LocalLibrary
import app.stillwater.data.local.LocalFile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

class LocalLibrarySource(
    private val library: LocalLibrary,
    private val playback: app.stillwater.playback.PlaybackStore? = null,
    /** URI another app can read a managed file through (a FileProvider content:// URI in the app). */
    private val sharedUri: (java.io.File) -> String = { Uri.fromFile(it).toString() },
    /** Version count per file id. */
    private val versionCounts: Flow<Map<String, Int>> = kotlinx.coroutines.flow.flowOf(emptyMap()),
) : LibrarySource {
    private val states = playback?.states ?: kotlinx.coroutines.flow.flowOf(emptyMap())
    override val id = SourceId.ThisDevice
    override val provenance = Provenance.LOCAL
    override val readOnly = false

    override fun folders(): Flow<FolderOverview> = library.folderOverview()

    override fun files(filter: FolderFilter, query: String): Flow<List<FileCard>> =
        combine(library.videos(filter, query), states, versionCounts) { list, st, counts ->
            list.map { it.toCard(st, counts) }
        }

    override fun file(id: String): Flow<FileDetail?> =
        combine(library.video(id), library.folderOverview(), states, versionCounts) { v, folders, st, counts ->
            v?.let {
                FileDetail(
                    card = it.toCard(st, counts),
                    provenance = Provenance.LOCAL,
                    folderId = it.folderId,
                    folderName = folders.folders.firstOrNull { f -> f.id == it.folderId }?.name,
                    sourceUrl = it.sourceUrl,
                    addedAt = it.addedAt,
                    width = it.video?.width,
                    height = it.video?.height,
                    mimeType = it.mimeType,
                    isReference = it.storageMode == StorageMode.REFERENCE,
                )
            }
        }

    override suspend fun shareTarget(id: String): OpenTarget.External? {
        val v = library.get(id)?.takeIf { it.status == app.stillwater.core.model.IngestStatus.READY } ?: return null
        val (file, uri) = library.mediaFileOrUri(v)
        val shared = file?.let { runCatching { sharedUri(it) }.getOrNull() } ?: uri ?: return null
        return OpenTarget.External(shared, externalType(v.mimeType, file?.extension ?: uri?.substringAfterLast('.')), v.title)
    }

    override suspend fun open(id: String): OpenTarget? {
        val v = library.get(id) ?: return null
        val (file, uri) = library.mediaFileOrUri(v)
        val rawUri = file?.let { Uri.fromFile(it).toString() } ?: uri ?: return null
        return when (v.kind) {
            FileKind.VIDEO -> {
                val subs = library.subtitles(id).mapValues { (_, f) -> Uri.fromFile(f).toString() }
                OpenTarget.Video(rawUri, v.mimeType, v.title, subs)
            }
            FileKind.PDF -> OpenTarget.Pdf(rawUri, v.title, lastPage = v.pdf?.lastPage ?: 0, isRemote = false)
            // Other apps can't read our file:// paths; managed files go out through the FileProvider.
            FileKind.MARKDOWN -> OpenTarget.Markdown(
                rawUri, v.title, isRemote = false,
                shareUri = if (file != null) runCatching { sharedUri(file) }.getOrNull() else rawUri,
            )
            FileKind.OTHER -> OpenTarget.External(file?.let(sharedUri) ?: rawUri, externalType(v.mimeType, file?.extension), v.title)
        }
    }

    private fun LocalFile.toCard(st: Map<String, app.stillwater.playback.PlaybackState>, versions: Map<String, Int>) =
        st[app.stillwater.playback.PlaybackKeys.local(id)].let { ps -> FileCard(
        sourceId = SourceId.ThisDevice,
        id = id,
        title = title,
        kind = kind,
        durationMs = video?.durationMs,
        thumbnail = library.thumbnailFile(this),
        sizeBytes = sizeBytes,
        status = status,
        progress = progress,
        error = error,
        addedAt = addedAt,
        watchFraction = ps?.fraction,
        watched = ps?.watched == true,
        lastPlayedAt = ps?.updatedAt,
        resumable = app.stillwater.playback.ResumePolicy.inProgress(ps),
        favorite = favorite,
        role = role,
        pageCount = pdf?.pageCount,
        extension = extensionOf(location, title),
        versionCount = versions[id] ?: 0,
    ) }

    private fun extensionOf(location: MediaLocation?, name: String): String? {
        val path = when (location) {
            is MediaLocation.Managed -> location.relativePath
            is MediaLocation.Reference -> location.uri.substringBefore('?')
            null -> name
        }
        return fileExtension(path) ?: fileExtension(name)
    }
}

/**
 * The type to hand another app. MusicXML is decided by the extension (.musicxml/.mxl), because Android may record it
 * as plain XML, which catch-all and XML apps (e.g. Termux) take. Otherwise the recorded type unless it's generic,
 * else the stored extension's.
 */
internal fun externalType(recorded: String?, extension: String?): String? =
    extension?.lowercase()?.takeIf { it == "musicxml" || it == "mxl" }?.let { app.stillwater.ingest.MediaTypes.mimeForExtension(it) }
        ?: recorded?.takeUnless { app.stillwater.core.model.FileKinds.isGeneric(it) }
        ?: extension?.let { app.stillwater.ingest.MediaTypes.mimeForExtension(it) }
        ?: recorded
