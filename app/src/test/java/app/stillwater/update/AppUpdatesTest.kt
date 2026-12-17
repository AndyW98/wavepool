package app.stillwater.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AppUpdatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val installed = ApkIdentity("app.wavepool", "2.0.0", 2_000_000, setOf("same"))
    private val newer = installed.copy(versionName = "2.1.0", versionCode = 2_001_000)
    private val name = "wave-pool-2.1.0-arm64-v8a.apk"

    @Test fun `manual check reads public releases and rate limiting is explained`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().body("""
                [{"tag_name":"v2.1.0","assets":[{"name":"$name","size":3},{"name":"SHA256SUMS.txt","size":100}]}]
            """.trimIndent()).build())
            server.enqueue(MockResponse.Builder().code(429).build())
            val client = client(server)
            val available = client.check(listOf("arm64-v8a"), false) as UpdateCheck.Available
            assertEquals(name, available.update.apk.name)
            assertNull(server.takeRequest().headers["Authorization"])
            val failure = runCatching { client.check(listOf("arm64-v8a"), false) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("limiting requests"))
        }
    }

    @Test fun `offline check leaves a readable network error`() = runBlocking {
        val server = MockWebServer().apply { start() }
        val client = client(server)
        server.close()
        val failure = runCatching { client.check(listOf("arm64-v8a"), false) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("internet connection"))
    }

    @Test fun `download publishes only the checked signed package`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            server.enqueue(MockResponse.Builder().body("${digest("apk")}  $name\n").build())
            server.enqueue(MockResponse.Builder().body("apk").build())
            val verified = client(server).download(update(3)) {}
            assertEquals("apk", verified.readText())
            assertEquals("stillwater-updates", verified.parentFile?.name)
            assertEquals("/downloads/v2.1.0/SHA256SUMS.txt", server.takeRequest().target)
            assertEquals("/downloads/v2.1.0/$name", server.takeRequest().target)
        }
    }

    @Test fun `wrong bytes and wrong signing identity never become shareable`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            for (match in listOf(false, true)) {
                server.enqueue(MockResponse.Builder().body("${digest(if (match) "apk" else "bad")}  $name\n").build())
                server.enqueue(MockResponse.Builder().body("apk").build())
                val failure = runCatching {
                    client(server) { newer.copy(signers = setOf("different")) }.download(update(3)) {}
                }.exceptionOrNull()
                assertTrue(failure?.message.orEmpty().contains(if (match) "signing identity" else "checksum"))
                assertTrue(tmp.root.listFiles().orEmpty().none { it.isFile })
                assertFalse(File(tmp.root, "stillwater-updates/$name").exists())
            }
        }
    }

    @Test(timeout = 10_000) fun `cancelling an in-flight download removes its staging file`() = runBlocking {
        MockWebServer().apply { start() }.use { server ->
            val bytes = "a".repeat(16_384)
            server.enqueue(MockResponse.Builder().body("${digest(bytes)}  $name\n").build())
            server.enqueue(MockResponse.Builder().body(bytes).throttleBody(512, 250, TimeUnit.MILLISECONDS).build())
            val started = CompletableDeferred<Unit>()
            val job = async { client(server).download(update(bytes.length.toLong())) { started.complete(Unit) } }
            started.await()
            job.cancelAndJoin()
            assertTrue(tmp.root.listFiles().orEmpty().none { it.isFile })
            assertFalse(File(tmp.root, "stillwater-updates/$name").exists())
        }
    }

    private fun client(server: MockWebServer, inspect: (File) -> ApkIdentity? = { newer }): AppUpdates =
        AppUpdates(OkHttpClient(), tmp.root, installed, inspect, server.url("/releases").toString(), server.url("/downloads").toString().trimEnd('/'))

    private fun update(bytes: Long) = AppUpdate("v2.1.0", "2.1.0", false, null, "", GitHubAsset(name, bytes), newer.versionCode)

    private fun digest(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
}
