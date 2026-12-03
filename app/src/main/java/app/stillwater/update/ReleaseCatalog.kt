package app.stillwater.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal const val RELEASES_WEB = "https://github.com/AndyW98/wave-pool/releases"

@Serializable
internal data class GitHubRelease(
    @SerialName("tag_name") val tag: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val published: String? = null,
    val body: String? = null,
    val assets: List<GitHubAsset> = emptyList(),
)

@Serializable
internal data class GitHubAsset(val name: String, val size: Long)

internal data class AppUpdate(
    val tag: String,
    val version: String,
    val prerelease: Boolean,
    val date: String?,
    val notes: String,
    val apk: GitHubAsset,
    val expectedCode: Long,
) {
    val releaseUrl get() = "$RELEASES_WEB/tag/$tag"
}

internal sealed interface UpdateCheck {
    data object Current : UpdateCheck
    data object NoCompatiblePackage : UpdateCheck
    data class Available(val update: AppUpdate) : UpdateCheck
}

internal object ReleaseCatalog {
    const val CHECKSUMS = "SHA256SUMS.txt"
    const val MAX_APK_BYTES = 512L * 1024 * 1024
    private val packagedAbis = setOf("arm64-v8a", "armeabi-v7a", "x86_64")

    fun select(releases: List<GitHubRelease>, installed: String, deviceAbis: List<String>, prereleases: Boolean): UpdateCheck {
        val current = ReleaseVersion.parse(installed) ?: throw UpdateException("Couldn't read the installed version.")
        val newer = releases.mapNotNull { release ->
            if (release.draft || !release.tag.startsWith('v')) return@mapNotNull null
            val version = ReleaseVersion.parse(release.tag.drop(1)) ?: return@mapNotNull null
            val preview = release.prerelease || version.preview
            if ((!prereleases && preview) || version <= current) return@mapNotNull null
            Triple(release, version, preview)
        }.sortedByDescending { it.second }
        for ((release, version, preview) in newer) {
            if (release.assets.none { it.name == CHECKSUMS }) continue
            val versionName = release.tag.drop(1)
            val apk = deviceAbis.asSequence().filter { it in packagedAbis }.mapNotNull { abi ->
                release.assets.singleOrNull { it.name == "wave-pool-$versionName-$abi.apk" && it.size in 1..MAX_APK_BYTES }
            }.firstOrNull() ?: continue
            return UpdateCheck.Available(
                AppUpdate(release.tag, versionName, preview, release.published?.take(10), release.body.orEmpty(), apk, version.code),
            )
        }
        return if (newer.isEmpty()) UpdateCheck.Current else UpdateCheck.NoCompatiblePackage
    }

    fun checksum(manifest: String, name: String): String? =
        manifest.lineSequence().mapNotNull { line ->
            val match = CHECKSUM_LINE.matchEntire(line.trim()) ?: return@mapNotNull null
            match.groupValues[1].takeIf { match.groupValues[2] == name }?.lowercase()
        }.toList().singleOrNull()

    private val CHECKSUM_LINE = Regex("""([0-9a-fA-F]{64})\s+\*?([A-Za-z0-9._-]+)""")
}

/** The release workflow uses SemVer tags and encodes the three numeric parts in the Android version code. */
private data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int, val pre: List<String>) :
    Comparable<ReleaseVersion> {
    val code get() = major * 1_000_000L + minor * 1_000 + patch
    val preview get() = pre.isNotEmpty()

    override fun compareTo(other: ReleaseVersion): Int {
        val core = code.compareTo(other.code)
        if (core != 0) return core
        if (pre.isEmpty() || other.pre.isEmpty()) return pre.isEmpty().compareTo(other.pre.isEmpty())
        for ((left, right) in pre.zip(other.pre)) {
            val a = left.all(Char::isDigit)
            val b = right.all(Char::isDigit)
            val order = when {
                a && b -> left.length.compareTo(right.length).takeIf { it != 0 } ?: left.compareTo(right)
                a != b -> b.compareTo(a) // numeric identifiers precede text
                else -> left.compareTo(right)
            }
            if (order != 0) return order
        }
        return pre.size.compareTo(other.pre.size)
    }

    companion object {
        private val VERSION = Regex("""(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})(?:-([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*))?""")

        fun parse(raw: String): ReleaseVersion? {
            if (raw.length !in 5..80) return null
            val match = VERSION.matchEntire(raw) ?: return null
            val (a, b, c, suffix) = match.destructured
            val pre = suffix.takeIf { it.isNotEmpty() }?.split('.').orEmpty()
            if (pre.any { it.length > 1 && it[0] == '0' && it.all(Char::isDigit) }) return null
            return ReleaseVersion(a.toInt(), b.toInt(), c.toInt(), pre)
        }
    }
}
