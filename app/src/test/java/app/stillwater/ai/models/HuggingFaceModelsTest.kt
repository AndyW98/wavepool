package app.stillwater.ai.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HuggingFaceModelsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val sha = "0123456789abcdef0123456789abcdef01234567"

    @Before fun setUp() = server.start()
    @After fun tearDown() = server.close()

    private fun fixture(name: String) = javaClass.getResource("/hf/$name")!!.readText()
    private fun client() = HuggingFaceModels(OkHttpClient(), server.url("/").toString().trimEnd('/'))
    private fun enqueue(body: String, code: Int = 200) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    @Test fun `GGUF use cases list only gguf files with size, hash and licence`() {
        val repo = HuggingFaceModels.parseRepo(fixture("gguf-repo.json"), ModelFormat.GGUF)
        assertEquals("example/Tiny-Chat-GGUF", repo.id)
        assertEquals(sha, repo.sha)
        assertEquals("apache-2.0", repo.licence)
        assertEquals(listOf("Tiny-Chat-Q4_K_M.gguf", "quants/Tiny-Chat-Q8_0.gguf"), repo.files.map { it.path })
        val f = repo.files.first()
        assertEquals(532_517_120L, f.sizeBytes)
        assertEquals("bd258782e35f7f458f8aced1adc053e6e92e89bc735ba3be89d38a06121dc517", f.sha256)
        assertEquals("Q8_0", "quants/Tiny-Chat-Q8_0.gguf".substringAfterLast('-').removeSuffix(".gguf"))
    }

    @Test fun `Whisper lists only ggml-star-dot-bin`() {
        val repo = HuggingFaceModels.parseRepo(fixture("whisper-repo.json"), ModelFormat.WHISPER_GGML)
        assertEquals(listOf("ggml-base-q5_1.bin"), repo.files.map { it.path })
        assertEquals("mit", repo.licence) // from the license: tag when cardData has none
    }

    @Test fun `every use case's format finds files in its own fixture and none of the other kind`() {
        // A sherpa-onnx model is several files and only comes from its release (SherpaArchiveTest).
        UseCase.entries.filter { ModelRegistry.defaultFor(it).format != ModelFormat.SHERPA_ONNX }.forEach { u ->
            val format = ModelRegistry.defaultFor(u).format
            val fixture = if (format == ModelFormat.GGUF) "gguf-repo.json" else "whisper-repo.json"
            assertTrue(u.id, HuggingFaceModels.parseRepo(fixture(fixture), format).files.isNotEmpty())
        }
        try {
            HuggingFaceModels.parseRepo("""{"id":"a/b","sha":"$sha","siblings":[{"rfilename":"ggml-base.bin"}]}""", ModelFormat.GGUF)
            fail("a repo without gguf files has nothing to offer")
        } catch (e: HfException) {
            assertTrue(e.message!!.contains("no GGUF files"))
        }
    }

    @Test fun `a gated repo is refused with a message about needing an account`() {
        try {
            HuggingFaceModels.parseRepo(fixture("gated-repo.json"), ModelFormat.GGUF)
            fail("gated")
        } catch (e: HfException) {
            assertTrue(e.message!!.contains("gated"))
            assertTrue(e.message!!.contains("account"))
        }
        assertTrue(
            runCatching {
                HuggingFaceModels.parseRepo("""{"id":"a/b","gated":"auto","sha":"$sha","siblings":[]}""", ModelFormat.GGUF)
            }.exceptionOrNull() is HfException,
        )
    }

    @Test fun `a private repo and a repo without a commit are refused`() {
        assertTrue(runCatching { HuggingFaceModels.parseRepo("""{"id":"a/b","private":true,"sha":"$sha"}""", ModelFormat.GGUF) }.exceptionOrNull() is HfException)
        assertTrue(runCatching { HuggingFaceModels.parseRepo("""{"id":"a/b","siblings":[{"rfilename":"x.gguf"}]}""", ModelFormat.GGUF) }.exceptionOrNull() is HfException)
        assertTrue(runCatching { HuggingFaceModels.parseRepo("not json", ModelFormat.GGUF) }.exceptionOrNull() is HfException)
    }

    @Test fun `repo ids parse from owner-name and from page links`() {
        assertEquals("a/b", HuggingFaceModels.parseRepoId(" a/b "))
        assertEquals("ggerganov/whisper.cpp", HuggingFaceModels.parseRepoId("https://huggingface.co/ggerganov/whisper.cpp/tree/main"))
        assertNull(HuggingFaceModels.parseRepoId("justaname"))
        assertNull(HuggingFaceModels.parseRepoId("a/b c"))
        assertNull(HuggingFaceModels.parseRepoId("../etc"))
    }

    @Test fun `download urls are pinned to the commit and keep subfolders`() {
        val repo = HuggingFaceModels.parseRepo(fixture("gguf-repo.json"), ModelFormat.GGUF)
        assertEquals(
            "https://huggingface.co/example/Tiny-Chat-GGUF/resolve/$sha/quants/Tiny-Chat-Q8_0.gguf",
            HuggingFaceModels.downloadUrl("https://huggingface.co", repo.files[1]),
        )
        val spec = HuggingFaceModels.specFor("https://huggingface.co", repo.files[0], ModelFormat.GGUF)
        val d = spec.downloads.single()
        assertEquals("https://huggingface.co/example/Tiny-Chat-GGUF/resolve/$sha/Tiny-Chat-Q4_K_M.gguf", d.url)
        assertEquals(532_517_120L, d.sizeBytes)
        assertEquals(ModelPreparation.NONE, spec.preparation)
        assertEquals("apache-2.0", spec.licence.name)
    }

    @Test fun `look-up calls the models api with blobs and parses the answer`() = runBlocking {
        enqueue(fixture("gguf-repo.json"))
        val repo = client().lookUp("example/Tiny-Chat-GGUF", ModelFormat.GGUF)
        val req = server.takeRequest()
        assertEquals("/api/models/example/Tiny-Chat-GGUF?blobs=true", req.target)
        assertNull(req.headers["Authorization"]) // no account or token
        assertEquals(2, repo.files.size)
    }

    @Test fun `look-up maps http errors to messages and never calls the network for a bad id`() = runBlocking {
        enqueue("", 401)
        assertTrue(runCatching { client().lookUp("a/b", ModelFormat.GGUF) }.exceptionOrNull()!!.message!!.contains("account"))
        enqueue("", 404)
        assertTrue(runCatching { client().lookUp("a/b", ModelFormat.GGUF) }.exceptionOrNull()!!.message!!.contains("No public repo"))
        val before = server.requestCount
        assertTrue(runCatching { client().lookUp("nonsense", ModelFormat.GGUF) }.exceptionOrNull() is HfException)
        assertEquals(before, server.requestCount)
    }

    @Test fun `a chosen file downloads as a custom model, records its hash and goes back to default`() = runBlocking {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("hf-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val queued = mutableListOf<UseCase>()
        val jobs = object : ModelSetupJobs {
            override fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean) { queued += useCase }
            override fun cancel(useCase: UseCase) {}
        }
        val root = File(tmp.root, "models")
        val store = ModelStore(root, prefs, jobs) { null }
        val u = UseCase.CHAT_ON_DEVICE
        val bytes = "GGUF".toByteArray() + ByteArray(2000) { 7 }
        // No size or hash from the hub: the app records the file's own hash after the download.
        val file = HfFile("example/x", sha, "x-Q4.gguf", null, null, "mit")
        store.useHuggingFace(u, HuggingFaceModels.specFor("https://huggingface.co", file, ModelFormat.GGUF))
        assertEquals(listOf(u), queued)
        assertTrue(store.selected(u).value)
        assertEquals("x-Q4.gguf", store.activeSpec(u).downloads.single().fileName)
        assertEquals(store.customFile(u), store.activeFile(u))

        server.enqueue(MockResponse.Builder().body(okio.Buffer().write(bytes)).build())
        val spec = store.activeSpec(u).let { s -> s.copy(downloads = listOf(s.downloads.single().copy(url = server.url("/dl").toString()))) }
        ModelSetup(OkHttpClient()).run(spec, store.setupDir(u), store.activeFile(u)) { store.report(u, it) }
        store.finishSetup(u)

        val ready = store.state(u).value as ModelState.Ready
        assertTrue(ready.isCustom)
        assertEquals(ModelSetup.sha256(ready.file), store.customSha256(u))
        assertTrue(store.verifyCustom(u))
        ready.file.appendBytes(byteArrayOf(1))
        assertFalse(store.verifyCustom(u))

        store.backToDefault(u)
        assertEquals(ModelState.Missing, store.state(u).value)
        assertNull(store.customSha256(u))
        assertEquals(store.defaultFile(u), store.activeFile(u))
    }

    @Test fun `a downloaded file that isn't the right format is rejected`() {
        val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("hf-test2", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val jobs = object : ModelSetupJobs {
            override fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean) {}
            override fun cancel(useCase: UseCase) {}
        }
        val store = ModelStore(File(tmp.root, "m2"), prefs, jobs) { null }
        val u = UseCase.CHAT_ON_DEVICE
        store.useHuggingFace(u, HuggingFaceModels.specFor("https://huggingface.co", HfFile("a/b", sha, "x.gguf", null, null, null), ModelFormat.GGUF))
        store.customFile(u).apply { parentFile!!.mkdirs(); writeText("not a model") }
        store.finishSetup(u)
        assertTrue(store.state(u).value is ModelState.Failed)
        assertFalse(store.customFile(u).exists())
    }
}
