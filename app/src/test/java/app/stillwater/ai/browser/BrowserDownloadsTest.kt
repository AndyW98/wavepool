package app.stillwater.ai.browser

import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.workspace.SandboxLocks
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowserDownloadsTest {
    @get:Rule val temp = TemporaryFolder()

    private val box = BrowserSandbox("s1", "Work", "sandbox-s1-1")
    private lateinit var folder: File
    private var sandboxExists = true
    private var network = SandboxSwitch.ON
    private val gated = mutableListOf<String>()
    private var tier = AiTier.ALLOW
    private val recorded = mutableListOf<Pair<String, SandboxActivity>>()
    private val locks = SandboxLocks()

    /** A fetcher that "downloads" [body] from each URL in [hops] (redirects), asking checkHost for each like the real one. */
    private class FakeFetcher(
        var body: ByteArray = "hello".toByteArray(),
        var hops: List<String>? = null,
        var disposition: String? = null,
        var mime: String? = null,
        var failure: Exception? = null,
        var gate: CompletableDeferred<Unit>? = null,
    ) : DownloadFetcher {
        override suspend fun fetch(request: BrowserDownloadRequest, target: File, maxBytes: Long, checkHost: suspend (String) -> String?): FetchedDownload {
            val urls = hops ?: listOf(request.url)
            for (url in urls) checkHost(java.net.URI(url).host)?.let { throw DownloadRefusedException(it) }
            gate?.await()
            failure?.let { throw it }
            if (body.size > maxBytes) throw DownloadRefusedException("too big")
            target.writeBytes(body)
            return FetchedDownload(urls.last(), disposition, mime, body.size.toLong())
        }
    }

    private val fetcher = FakeFetcher()

    private fun downloads(quota: Long = 1024 * 1024, tempDir: File = File(temp.root, "tmp")): BrowserDownloads {
        folder = File(temp.root, "sandboxes/s1").apply { mkdirs() }
        return BrowserDownloads(
            folderOf = { id -> folder.takeIf { id == "s1" && sandboxExists } },
            network = { network },
            gate = { _, host -> gated += host; tier },
            locks = locks,
            fetcher = fetcher,
            record = { id, activity -> recorded += id to activity },
            tempDir = tempDir,
            scope = CoroutineScope(Dispatchers.Default),
            quota = quota,
            extensionFor = { if (it == "application/pdf") "pdf" else null },
        )
    }

    private fun request(url: String = "https://files.example/docs/report.pdf", byOwner: Boolean = false, pageHost: String? = "files.example") =
        BrowserDownloadRequest(url, byOwner = byOwner, pageHost = pageHost)

    @Test fun `a download is saved in the sandbox's Downloads folder and logged`() = runBlocking<Unit> {
        val downloads = downloads()
        val events = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(15_000) { downloads.events.take(2).toList() } }
        val result = downloads.save(box, request())
        assertEquals(BrowserDownloadEvent.Saved(box, "Downloads/report.pdf", 5), result)
        assertEquals("hello", File(folder, "Downloads/report.pdf").readText())
        assertEquals(listOf(BrowserDownloadEvent.Started(box, "report.pdf"), result), events.await())
        val (id, activity) = recorded.single()
        assertEquals("s1", id)
        activity as SandboxActivity.BrowserDownload
        assertEquals(ActivityOutcome.DONE, activity.outcome)
        assertFalse(activity.byOwner)
        assertEquals("Saved Downloads/report.pdf (5 B)", activity.result)
        assertTrue("nothing goes to the library or is left over", File(temp.root, "tmp").listFiles().orEmpty().isEmpty())
        assertTrue("the page's own host needs no further check", gated.isEmpty())
    }

    @Test fun `a taken name gets a number and an existing file is never replaced`() = runBlocking<Unit> {
        val downloads = downloads()
        File(folder, "Downloads").mkdirs()
        File(folder, "Downloads/report.pdf").writeText("mine")
        val result = downloads.save(box, request()) as BrowserDownloadEvent.Saved
        assertEquals("Downloads/report (2).pdf", result.path)
        assertEquals("mine", File(folder, "Downloads/report.pdf").readText())
    }

    @Test fun `the server's name is made safe`() = runBlocking<Unit> {
        val downloads = downloads()
        fetcher.disposition = "attachment; filename=\"../../../evil/.bashrc\""
        val result = downloads.save(box, request("https://files.example/get?id=1")) as BrowserDownloadEvent.Saved
        assertEquals("Downloads/bashrc", result.path)
        assertTrue(File(folder, "Downloads/bashrc").isFile)
    }

    @Test fun `Network off refuses the download and logs it`() = runBlocking<Unit> {
        val downloads = downloads()
        network = SandboxSwitch.OFF
        val result = downloads.save(box, request(byOwner = true))
        assertTrue(result is BrowserDownloadEvent.Failed)
        assertFalse(File(folder, "Downloads").exists())
        val activity = recorded.single().second as SandboxActivity.BrowserDownload
        assertEquals(ActivityOutcome.REFUSED, activity.outcome)
        assertTrue(activity.byOwner)
    }

    @Test fun `an assistant download redirected to another host needs that host allowed`() = runBlocking<Unit> {
        val downloads = downloads()
        fetcher.hops = listOf("https://files.example/a", "https://cdn.example/a.pdf")
        tier = AiTier.ASK
        val refused = downloads.save(box, request("https://files.example/a")) as BrowserDownloadEvent.Failed
        assertTrue(refused.message, refused.message.contains("cdn.example"))
        assertEquals(listOf("cdn.example"), gated)
        assertFalse(File(folder, "Downloads").exists())

        tier = AiTier.ALLOW
        assertTrue(downloads.save(box, request("https://files.example/a")) is BrowserDownloadEvent.Saved)
    }

    @Test fun `the owner's own download is not gated`() = runBlocking<Unit> {
        val downloads = downloads()
        fetcher.hops = listOf("https://files.example/a", "https://cdn.example/a.pdf")
        tier = AiTier.NEVER
        assertTrue(downloads.save(box, request("https://files.example/a", byOwner = true, pageHost = null)) is BrowserDownloadEvent.Saved)
        assertTrue(gated.isEmpty())
    }

    @Test fun `the sandbox quota applies`() = runBlocking<Unit> {
        val downloads = downloads(quota = 8)
        fetcher.body = ByteArray(6)
        File(folder, "old.bin").writeBytes(ByteArray(4))
        val result = downloads.save(box, request()) as BrowserDownloadEvent.Failed
        assertTrue(result.message, result.message.contains("full"))
        assertFalse(File(folder, "Downloads/report.pdf").exists())
        assertEquals(ActivityOutcome.REFUSED, (recorded.single().second as SandboxActivity.BrowserDownload).outcome)
    }

    @Test fun `a network failure is reported and leaves nothing behind`() = runBlocking<Unit> {
        val tmp = File(temp.root, "tmp")
        val downloads = downloads(tempDir = tmp)
        fetcher.failure = java.io.IOException("reset")
        val result = downloads.save(box, request()) as BrowserDownloadEvent.Failed
        assertEquals("The download didn't finish. Try again.", result.message)
        assertEquals(ActivityOutcome.FAILED, (recorded.single().second as SandboxActivity.BrowserDownload).outcome)
        assertTrue(tmp.listFiles().orEmpty().isEmpty())
    }

    @Test fun `a sandbox deleted during the download gets nothing`() = runBlocking<Unit> {
        val downloads = downloads()
        val release = CompletableDeferred<Unit>()
        fetcher.gate = release
        val job = async(Dispatchers.Default) { downloads.save(box, request()) }
        delay(100)
        sandboxExists = false
        release.complete(Unit)
        assertTrue(job.await() is BrowserDownloadEvent.Failed)
        assertFalse(File(folder, "Downloads").exists())
    }

    @Test fun `the file is moved in under the sandbox lock, not while fetching`() = runBlocking<Unit> {
        val downloads = downloads()
        val release = CompletableDeferred<Unit>()
        fetcher.gate = release
        val job = async(Dispatchers.Default) { downloads.save(box, request()) }
        delay(100)
        assertFalse("fetching doesn't hold the sandbox lock", locks.isLocked(folder))
        val waited = CompletableDeferred<Unit>()
        val holder = async(Dispatchers.Default) {
            locks.withLock(folder) {
                release.complete(Unit)
                delay(200)
                assertFalse("the file waits for the lock", File(folder, "Downloads/report.pdf").exists())
                waited.complete(Unit)
            }
        }
        holder.await()
        waited.await()
        assertTrue(job.await() is BrowserDownloadEvent.Saved)
    }

    @Test fun `file names come from the header, then the URL, then the type`() {
        val ext: (String) -> String? = { if (it == "application/pdf") "pdf" else null }
        fun name(disposition: String?, url: String, mime: String? = null) = BrowserDownloads.fileName(disposition, url, mime, ext)
        assertEquals("Résumé 2026.pdf", name("attachment; filename*=UTF-8''R%C3%A9sum%C3%A9%202026.pdf; filename=\"x.pdf\"", "https://a.example/x"))
        assertEquals("a b.zip", name("attachment; filename=\"a b.zip\"", "https://a.example/x"))
        assertEquals("plain.txt", name("attachment; filename=plain.txt", "https://a.example/x"))
        assertEquals("my file.pdf", name(null, "https://a.example/path/my%20file.pdf?sig=secret#frag"))
        assertEquals("passwd", name(null, "https://a.example/..%2F..%2Fetc%2Fpasswd"))
        assertEquals("b", name("attachment; filename=\"a\\\\b\"", "https://a.example/"))
        assertEquals("download.pdf", name(null, "https://a.example/", "application/pdf; charset=binary"))
        assertEquals("get.pdf", name(null, "https://a.example/get", "application/pdf"))
        assertEquals("download", name(null, "https://a.example/", "application/octet-stream"))
        assertEquals("hidden", name("attachment; filename=\".hidden\"", "https://a.example/"))
        assertEquals("ab.txt", name("attachment; filename=\"a\u0001b.txt\"", "https://a.example/"))
        val long = name("attachment; filename=\"${"x".repeat(400)}.pdf\"", "https://a.example/")
        assertTrue(long.endsWith(".pdf"))
        assertTrue(long.encodeToByteArray().size + " (999)".length <= 128)
    }
}
