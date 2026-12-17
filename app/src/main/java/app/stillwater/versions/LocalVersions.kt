package app.stillwater.versions

import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** A Markdown note's versions: each holds the note's whole text. */
interface NoteVersions {
    val writable: Boolean get() = true
    fun observe(fileId: String): Flow<List<VersionNode>>
    suspend fun read(node: VersionNode): String
    /** The version's text file on this device; null for another device's. */
    fun file(node: VersionNode): File?
    suspend fun save(fileId: String, parent: VersionRef?, text: String, name: String?): String
}

/** A file's versions as the reader sees them; generic in the stroke type so tests can use plain values. */
interface Versions<S> {
    val writable: Boolean get() = true
    /** This device's versions of [fileId], with matching versions from other devices. */
    fun observe(fileId: String): Flow<List<VersionNode>>

    /** Stores [layer] as a new version on top of [parent] (null: the original); returns its id. */
    suspend fun save(fileId: String, parent: VersionRef?, layer: InkLayer<S>, name: String?): String

    /** The ink layer file of a version stored on this device; null for another device's. */
    fun layerFile(node: VersionNode): File?

    suspend fun loadPeerLayer(node: VersionNode): InkLayer<S> = throw java.io.IOException("Device unavailable")
}

/**
 * This device's versions: one `file_versions` row plus one ink layer at `<root>/versions/<id>.ink` each.
 * The original file is never touched. The first save also records the original's content hash ([hashes]),
 * which is how the same PDF on another device finds this tree.
 */
class LocalVersions<S>(
    private val dao: VersionDao,
    private val storage: LibraryStorage,
    private val ink: InkStore<S>,
    /** SHA-256 of a local file's bytes (see [ContentHash]). */
    private val hashes: suspend (fileId: String) -> String?,
    private val deviceName: () -> String,
    private val clock: () -> Long,
    private val peers: PeerVersions<S>? = null,
) : Versions<S> {
    override fun observe(fileId: String): Flow<List<VersionNode>> = flow {
        val hash = if (peers != null) hashFor(fileId) else null
        if (hash == null || peers == null) {
            emitAll(dao.observeVersionsOf(fileId).map { rows -> rows.map { it.toNode() } })
        } else {
            emitAll(combine(dao.observeLocalForHash(hash), peers.observe(hash)) { local, remote ->
                (local.map { it.toNode() } + remote).distinctBy { it.id }
            })
        }
    }

    override suspend fun loadPeerLayer(node: VersionNode): InkLayer<S> =
        peers?.load(node) ?: throw java.io.IOException("Device unavailable")

    suspend fun hashFor(fileId: String): String? = dao.hashOf(fileId) ?: try {
        withContext(Dispatchers.IO) { hashes(fileId) }?.also { dao.putHash(FileHashEntity(fileId, it)) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Version count per local file, for the library's cards. */
    fun counts(): Flow<Map<String, Int>> = dao.observeCounts().map { list -> list.associate { it.fileId to it.count } }

    override suspend fun save(fileId: String, parent: VersionRef?, layer: InkLayer<S>, name: String?): String =
        savePayload(fileId, parent, name, KIND_PDF_INK) { ink.save(it, layer) }

    /** Markdown notes: each version is the note's whole text. */
    val notes: NoteVersions = textVersions(KIND_MARKDOWN_TEXT)

    private fun textVersions(kind: String): NoteVersions = object : NoteVersions {
        override fun observe(fileId: String) = this@LocalVersions.observe(fileId)
        override suspend fun read(node: VersionNode): String =
            if (node.local) withContext(Dispatchers.IO) { storage.resolve(payloadPath(node.id, kind)).readText() }
            else peers?.loadBytes(node)?.decodeToString() ?: throw java.io.IOException("Device unavailable")
        override fun file(node: VersionNode): File? = if (node.local) storage.resolve(payloadPath(node.id, kind)) else null
        override suspend fun save(fileId: String, parent: VersionRef?, text: String, name: String?): String =
            savePayload(fileId, parent, name, kind) { it.writeText(text) }
    }

    private suspend fun savePayload(fileId: String, parent: VersionRef?, name: String?, kind: String, write: (File) -> Unit): String {
        val id = UUID.randomUUID().toString()
        val path = payloadPath(id, kind)
        val file = storage.resolve(path)
        withContext(Dispatchers.IO) {
            write(file.also { it.parentFile?.mkdirs() })
        }
        try {
            insert(id, fileId, parent, name, path, kind)
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { file.delete() } // no row, so no orphan layer either
            throw e
        }
        hashFor(fileId)
        return id
    }

    private suspend fun insert(id: String, fileId: String, parent: VersionRef?, name: String?, path: String, kind: String) {
        dao.insertVersion(
            FileVersionEntity(
                id = id, fileId = fileId,
                parentId = (parent as? VersionRef.Local)?.id,
                parentPeerId = (parent as? VersionRef.Remote)?.peerId,
                parentVersionId = (parent as? VersionRef.Remote)?.id,
                kind = kind, name = name?.trim()?.ifEmpty { null },
                deviceName = deviceName(), createdAt = clock(), payloadPath = path,
            ),
        )
    }

    override fun layerFile(node: VersionNode): File? = if (node.local) storage.resolve(payloadPath(node.id)) else null

    companion object {
        const val KIND_PDF_INK = "PDF_INK"
        const val KIND_MARKDOWN_TEXT = "MARKDOWN_TEXT"
        /** Version kinds this app shows, serves to peers and keeps in backups. */
        val KINDS = setOf(KIND_PDF_INK, KIND_MARKDOWN_TEXT)
        fun payloadPath(versionId: String, kind: String = KIND_PDF_INK) =
            "versions/$versionId." + when (kind) {
                KIND_MARKDOWN_TEXT -> "md"
                else -> "ink"
            }
    }
}

internal fun FileVersionEntity.toNode() = VersionNode(
    id = id,
    parent = when {
        parentId != null -> VersionRef.Local(parentId)
        parentPeerId != null && parentVersionId != null -> VersionRef.Remote(parentPeerId, parentVersionId)
        else -> null
    },
    name = name, device = deviceName, createdAt = createdAt, available = true, local = true,
)
