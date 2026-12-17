package app.stillwater.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest

internal class UpdateException(message: String) : IOException(message)

internal data class ApkIdentity(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val signers: Set<String>,
)

/** These checks run before the APK gets a FileProvider URI. Android verifies the signature again at install. */
internal fun verifyApk(archive: ApkIdentity?, installed: ApkIdentity, expected: AppUpdate) {
    if (archive == null || archive.packageName != installed.packageName ||
        archive.signers.isEmpty() || archive.signers != installed.signers
    ) throw UpdateException("This APK doesn't match the signing identity of the installed app.")
    if (archive.versionName != expected.version || archive.versionCode != expected.expectedCode ||
        archive.versionCode < installed.versionCode
    ) throw UpdateException("This APK doesn't match the selected update version.")
}

/** Public GitHub Releases metadata and assets. The app constructs every production URL from the official repo. */
internal class AppUpdates(
    baseHttp: OkHttpClient,
    private val cache: File,
    private val installed: ApkIdentity,
    private val inspect: (File) -> ApkIdentity?,
    private val api: String = "https://api.github.com/repos/AndyW98/wave-pool/releases?per_page=25",
    private val downloads: String = "$RELEASES_WEB/download",
) {
    private val http = baseHttp.newBuilder().followSslRedirects(false).build()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun check(abis: List<String>, prereleases: Boolean): UpdateCheck = get(api) { response ->
        val releases = try {
            json.decodeFromString<List<GitHubRelease>>(response.readSmall(2L * 1024 * 1024))
        } catch (_: SerializationException) {
            throw UpdateException("GitHub returned unreadable release information.")
        }
        ReleaseCatalog.select(releases, installed.versionName, abis, prereleases)
    }

    suspend fun download(update: AppUpdate, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val manifest = get(assetUrl(update, ReleaseCatalog.CHECKSUMS)) { it.readSmall(64 * 1024L) }
        val sha256 = ReleaseCatalog.checksum(manifest, update.apk.name)
            ?: throw UpdateException("GitHub didn't publish a checksum for this APK.")

        val export = File(cache, "stillwater-updates")
        if ((!export.isDirectory && !export.mkdirs()) || cache.usableSpace < update.apk.size) {
            throw UpdateException("There isn't enough free space to download the update.")
        }
        val partial = File.createTempFile("update-", ".apk", cache)
        try {
            val actual = get(assetUrl(update, update.apk.name)) { response ->
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                response.body.byteStream().use { from ->
                    partial.outputStream().buffered().use { to ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        while (true) {
                            ensureActive()
                            val count = from.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > update.apk.size) throw UpdateException("The APK download has an unexpected size.")
                            digest.update(buffer, 0, count)
                            to.write(buffer, 0, count)
                            progress(received.toFloat() / update.apk.size)
                        }
                    }
                }
                if (received != update.apk.size) throw UpdateException("The APK download ended early.")
                digest.digest().joinToString("") { "%02x".format(it) }
            }
            if (actual != sha256) throw UpdateException("The APK checksum doesn't match the published release.")
            verifyApk(runCatching { inspect(partial) }.getOrNull(), installed, update)
            ensureActive()
            val verified = File(export, update.apk.name)
            if (!partial.renameTo(verified)) throw UpdateException("Couldn't save the verified update.")
            export.listFiles()?.filter { it != verified && it.extension == "apk" }?.forEach(File::delete)
            verified
        } finally {
            partial.delete()
        }
    }

    private fun assetUrl(update: AppUpdate, asset: String) = "$downloads/${update.tag}/$asset"

    private suspend fun <T> get(url: String, read: suspend (Response) -> T): T = coroutineScope {
        val call = http.newCall(Request.Builder().url(url).build())
        val work = async(Dispatchers.IO) {
            runCatching {
                call.execute().use { response ->
                    when {
                        response.code == 429 || response.code == 403 && response.header("X-RateLimit-Remaining") == "0" ->
                            throw UpdateException("GitHub is limiting requests. Try again later.")
                        !response.isSuccessful -> throw UpdateException("GitHub couldn't provide this update (HTTP ${response.code}).")
                        else -> read(response)
                    }
                }
            }
        }
        try {
            work.await().getOrThrow()
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } catch (e: UpdateException) {
            throw e
        } catch (_: IOException) {
            throw UpdateException("Couldn't download from GitHub. Check your internet connection and try again.")
        }
    }

    private fun Response.readSmall(limit: Long): String {
        val source = body.source()
        if (source.request(limit + 1)) throw UpdateException("GitHub returned too much update information.")
        return source.readUtf8()
    }
}
