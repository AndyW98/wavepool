package app.stillwater.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseCatalogTest {
    private val abis = listOf("arm64-v8a", "armeabi-v7a")

    @Test fun `chooses the newest compatible stable version and prefers the device ABI order`() {
        val releases = listOf(
            release("3.0.0", draft = true), release("2.9.1", "x86_64"),
            release("2.10.0-beta.1"), release("2.9.0", "armeabi-v7a", "arm64-v8a"),
            release("2.8.9"),
        )
        val result = ReleaseCatalog.select(releases, "2.8.0", abis, prereleases = false) as UpdateCheck.Available
        assertEquals("2.9.0", result.update.version)
        assertEquals("wave-pool-2.9.0-arm64-v8a.apk", result.update.apk.name)
        assertEquals(2_009_000L, result.update.expectedCode)
    }

    @Test fun `prereleases opt in and compare numeric components and final versions`() {
        val releases = listOf(release("2.0.0-rc.9"), release("2.0.0-rc.10"))
        val preview = ReleaseCatalog.select(releases, "1.9.0", abis, true) as UpdateCheck.Available
        assertEquals("2.0.0-rc.10", preview.update.version)
        assertEquals(UpdateCheck.Current, ReleaseCatalog.select(releases, "1.9.0", abis, false))
        assertEquals("2.0.0", (ReleaseCatalog.select(listOf(release("2.0.0")), "2.0.0-rc.10", abis, false) as UpdateCheck.Available).update.version)
    }

    @Test fun `distinguishes current from missing APK or checksum`() {
        assertEquals(UpdateCheck.Current, ReleaseCatalog.select(listOf(release("2.1.0")), "2.1.0", abis, false))
        assertEquals(UpdateCheck.NoCompatiblePackage, ReleaseCatalog.select(listOf(release("2.1.0", "x86_64")), "2.0.0", abis, false))
        val unsignedList = release("2.1.0").let { it.copy(assets = it.assets.dropLast(1)) }
        assertEquals(UpdateCheck.NoCompatiblePackage, ReleaseCatalog.select(listOf(unsignedList), "2.0.0", abis, false))
    }

    @Test fun `checksum must name exactly one matching package`() {
        val hash = "a".repeat(64)
        val name = "wave-pool-2.1.0-arm64-v8a.apk"
        assertEquals(hash, ReleaseCatalog.checksum("$hash  $name\n", name))
        assertNull(ReleaseCatalog.checksum("$hash  other.apk\n", name))
        assertNull(ReleaseCatalog.checksum("$hash  $name\n$hash  $name\n", name))
        val x86 = "wave-pool-2.1.0-x86_64.apk"
        assertEquals(hash, ReleaseCatalog.checksum("$hash  $x86\n", x86))
    }

    @Test fun `selects the APK names the release script publishes`() {
        // Gradle runs unit tests from the app module; scripts/ sits beside it.
        val script = java.io.File("../scripts/build-release.sh").readText()
        assertTrue(script.contains("dist/wave-pool-\$version-\$abi.apk"))
        assertTrue(script.contains(ReleaseCatalog.CHECKSUMS))
    }

    @Test fun `archive must match the installed package and signers and the newer release version`() {
        val installed = ApkIdentity("app.wavepool", "2.0.0", 2_000_000, setOf("same"))
        val update = (ReleaseCatalog.select(listOf(release("2.1.0")), installed.versionName, abis, false) as UpdateCheck.Available).update
        val archive = installed.copy(versionName = "2.1.0", versionCode = 2_001_000)
        verifyApk(archive, installed, update)
        for (bad in listOf(null, archive.copy(packageName = "other"), archive.copy(signers = setOf("wrong")), installed)) {
            assertThrows(UpdateException::class.java) { verifyApk(bad, installed, update) }
        }
    }

    private fun release(version: String, vararg arch: String, draft: Boolean = false): GitHubRelease =
        GitHubRelease(
            "v$version", draft = draft, prerelease = '-' in version,
            assets = arch.toList().ifEmpty { listOf("arm64-v8a") }.map { GitHubAsset("wave-pool-$version-$it.apk", 5) } +
                GitHubAsset(ReleaseCatalog.CHECKSUMS, 100),
        )
}
