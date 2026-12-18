package app.stillwater.ai.models

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** A file of a Hugging Face repo the use case can load, pinned to the repo's commit [sha]. */
data class HfFile(
    val repo: String,
    val sha: String,
    val path: String,
    val sizeBytes: Long?,
    /** From the hub's LFS record; null when it isn't given (the hash is then recorded after the download). */
    val sha256: String?,
    val licence: String?,
) {
    /** Name of the file in the set-up folder (the path's last segment). */
    val fileName: String get() = path.substringAfterLast('/')
}

/** A public repo's files the use case accepts. */
data class HfRepo(val id: String, val sha: String, val licence: String?, val files: List<HfFile>)

/** What the picker shows instead of a repo (the message is for the owner as is). */
class HfException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Reads a public Hugging Face repo's file list and builds download URLs pinned to its commit. No account or
 * token: gated and private repos are refused. Only called when the owner asks (the picker's Look up button).
 */
class HuggingFaceModels(
    private val http: OkHttpClient,
    private val base: String = "https://huggingface.co",
) {
    suspend fun lookUp(input: String, format: ModelFormat): HfRepo = withContext(Dispatchers.IO) {
        val id = parseRepoId(input) ?: throw HfException("Enter a repo as owner/name, e.g. ggerganov/whisper.cpp")
        val url: HttpUrl = base.toHttpUrl().newBuilder().addPathSegments("api/models/$id").addQueryParameter("blobs", "true").build()
        val body = try {
            http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { r ->
                when {
                    r.code == 401 || r.code == 403 ->
                        throw HfException("That repo needs a Hugging Face account. Wave Pool only downloads public models.")
                    r.code == 404 -> throw HfException("No public repo called $id")
                    !r.isSuccessful -> throw HfException("Hugging Face answered HTTP ${r.code}")
                    else -> r.body.string()
                }
            }
        } catch (e: HfException) {
            throw e
        } catch (e: IOException) {
            throw HfException("Couldn't reach Hugging Face: ${e.message ?: "network error"}", e)
        }
        parseRepo(body, format)
    }

    /** The URL [file] downloads from, pinned to the commit its size and hash were read for. */
    fun downloadUrl(file: HfFile): String = downloadUrl(base, file)

    /** The one-file [ModelSpec] the set-up worker downloads for [file]. */
    fun specFor(file: HfFile, format: ModelFormat): ModelSpec = specFor(base, file, format)

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val repoId = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._-]*$")
        private val commitSha = Regex("^[0-9a-f]{40}$")

        /** `owner/name` from what was typed or pasted (a huggingface.co page link works too); null if it isn't one. */
        fun parseRepoId(input: String): String? {
            val s = input.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").removePrefix("huggingface.co/")
            val parts = s.substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
            if (parts.size < 2) return null
            return "${parts[0]}/${parts[1]}".takeIf { repoId.matches(it) }
        }

        /** Whether [path] is a file [format] loads: `*.gguf`, or whisper.cpp's `ggml-*.bin`. */
        fun accepts(format: ModelFormat, path: String): Boolean {
            val name = path.substringAfterLast('/')
            return when (format) {
                ModelFormat.GGUF -> name.endsWith(".gguf", ignoreCase = true)
                ModelFormat.WHISPER_GGML -> name.startsWith("ggml-") && name.endsWith(".bin")
                // A sherpa-onnx model is several files; it is only set up from its release.
                ModelFormat.SHERPA_ONNX -> false
            }
        }

        fun downloadUrl(base: String, file: HfFile): String {
            val b = base.toHttpUrl().newBuilder().addPathSegments(file.repo).addPathSegment("resolve").addPathSegment(file.sha)
            file.path.split('/').forEach { b.addPathSegment(it) }
            return b.build().toString()
        }

        /** Parses `GET /api/models/{repo}?blobs=true`: refuses gated or private repos, keeps the files [format] accepts. */
        fun parseRepo(body: String, format: ModelFormat): HfRepo {
            val dto = try {
                json.decodeFromString<RepoDto>(body)
            } catch (e: Exception) {
                throw HfException("Hugging Face sent something Wave Pool doesn't understand", e)
            }
            val id = dto.id ?: dto.modelId ?: throw HfException("Hugging Face sent something Wave Pool doesn't understand")
            if (isGated(dto.gated)) {
                throw HfException("$id is gated: it needs a Hugging Face account and accepting its terms. Wave Pool only downloads public models.")
            }
            if (dto.isPrivate == true) throw HfException("$id is private. Wave Pool only downloads public models.")
            val sha = dto.sha?.takeIf { commitSha.matches(it) }
                ?: throw HfException("Hugging Face didn't give a version of $id to pin the download to")
            val licence = dto.cardData?.licenseText() ?: dto.tags.firstOrNull { it.startsWith("license:") }?.removePrefix("license:")
            val files = dto.siblings.filter { accepts(format, it.rfilename) }.map {
                HfFile(id, sha, it.rfilename, it.size ?: it.lfs?.size, it.lfs?.sha256?.lowercase(), licence)
            }
            if (files.isEmpty()) {
                throw HfException("$id has no ${format.label} files (${if (format == ModelFormat.GGUF) "*.gguf" else "ggml-*.bin"})")
            }
            return HfRepo(id, sha, licence, files.sortedBy { it.path })
        }

        /** `gated` is `false`, or `"auto"` / `"manual"`. */
        private fun isGated(e: JsonElement?): Boolean = when (e) {
            null, JsonNull -> false
            is JsonPrimitive -> if (e.isString) e.content.isNotBlank() && e.content != "false" else e.content == "true"
            else -> true
        }

        fun specFor(base: String, file: HfFile, format: ModelFormat): ModelSpec {
            val size = file.sizeBytes
            return ModelSpec(
                id = "hf:${file.repo}@${file.sha}:${file.path}",
                name = "${file.repo}: ${file.fileName}",
                downloads = listOf(ModelDownload(downloadUrl(base, file), file.fileName, size, file.sha256)),
                preparation = ModelPreparation.NONE,
                installedFileName = file.fileName,
                installedBytes = size ?: 0L,
                format = format,
                licence = ModelLicence(file.licence ?: "Not stated", "$base/${file.repo}"),
                sourceUrl = "$base/${file.repo}",
            )
        }
    }

    @Serializable
    private class RepoDto(
        val id: String? = null,
        val modelId: String? = null,
        val sha: String? = null,
        val gated: JsonElement? = null,
        @SerialName("private") val isPrivate: Boolean? = null,
        val tags: List<String> = emptyList(),
        val cardData: CardDto? = null,
        val siblings: List<SiblingDto> = emptyList(),
    )

    @Serializable
    private class CardDto(val license: JsonElement? = null) {
        fun licenseText(): String? = when (license) {
            is JsonPrimitive -> license.content.takeIf { it.isNotBlank() }
            is JsonArray -> license.joinToString(", ") { (it as? JsonPrimitive)?.content ?: "" }.takeIf { it.isNotBlank() }
            else -> null
        }
    }

    @Serializable
    private class SiblingDto(val rfilename: String, val size: Long? = null, val lfs: LfsDto? = null)

    @Serializable
    private class LfsDto(val sha256: String? = null, val size: Long? = null)
}
