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
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

/** The optimizer's side of [ModelStore] (#171): saved choices and models under test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelChoiceTest {
    @get:Rule val tmp = TemporaryFolder()
    private val server = MockWebServer()
    private val chat = UseCase.CHAT_ON_DEVICE
    private val speak = UseCase.SPEAK_TO_ASSISTANT
    private val transcribe = UseCase.TRANSCRIBE_RECORDINGS
    private val base = ModelRegistry.whisperBase
    private val small = ModelRegistry.whisperSmall
    private val gemma = ModelRegistry.chatModel
    private val qwen = ModelRegistry.compactChatModel

    private val cancelled = mutableListOf<UseCase>()
    private val jobs = object : ModelSetupJobs {
        override fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean) = Unit
        override fun cancel(useCase: UseCase) { cancelled += useCase }
    }
    private val prefs get() = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("choice-test", Context.MODE_PRIVATE)
    private val root get() = File(tmp.root, "models")
    private val setup = ModelSetup(
        OkHttpClient(), freeBytes = { Long.MAX_VALUE },
        preparers = mapOf(
            ModelPreparation.SHERPA_VOICE to ModelPreparer { downloads, out, _, _ ->
                SherpaArchive.installFolder(out) { dir ->
                    File(dir, out.name).writeText("{}")
                    downloads.single().copyTo(File(dir, "model.onnx"))
                }
            },
        ),
    )

    private fun store() = ModelStore(root, prefs, jobs) { ByteArrayInputStream("GGUF-mine".toByteArray()) }

    /** [ModelSpec]'s file, as if it had been set up. */
    private fun install(spec: ModelSpec) = File(root, spec.installedFileName).apply { parentFile!!.mkdirs(); writeText(spec.id) }

    /** [spec] served by the test server as one small file. */
    private fun served(spec: ModelSpec) =
        spec.copy(downloads = listOf(ModelDownload(server.url("/${spec.id}").toString(), "download.bin", 10L, null)))

    private fun serve(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Before fun start() { prefs.edit().clear().commit(); server.start() }
    @After fun stop() = server.close()

    @Test fun `accepted terms are remembered for that licence until all AI data is deleted`() {
        val spec = ModelRegistry.supertonic
        assertTrue(store().termsAccepted(gemma))
        assertFalse(store().termsAccepted(spec))
        store().acceptTerms(spec, now = 5)
        assertTrue(store().termsAccepted(spec))
        assertEquals("OpenRAIL-M 5", prefs.getString("terms_supertonic-3", null))
        assertFalse(store().termsAccepted(spec.copy(licence = spec.licence.copy(name = "Another licence"))))
        store().deleteAll()
        assertFalse(store().termsAccepted(spec))
    }

    @Test fun `an install from before keeps its models, ticks and custom model`() {
        prefs.edit().putBoolean("selected_chat-on-device", true).putBoolean("selected_read-aloud", true)
            .putBoolean("custom_transcribe-recordings", true).putBoolean("wifi_only", false).commit()
        install(gemma); install(ModelRegistry.kokoro); install(ModelRegistry.pocketTts)
        File(root, "custom-transcribe-recordings.bin").writeText("mine")
        val store = store()
        UseCase.entries.forEach {
            assertNull(store.choice(it))
            assertEquals(ModelRegistry.defaultFor(it), store.defaultSpec(it))
        }
        assertEquals(gemma.id, store.readyFile(chat)!!.readText())
        assertEquals(ModelRegistry.kokoro.id, store.readyFile(UseCase.READ_ALOUD)!!.readText())
        assertEquals(ModelRegistry.pocketTts.id, store.readyFile(UseCase.VOICE_POCKET)!!.readText())
        assertEquals("mine", store.readyFile(transcribe)!!.readText())
        assertTrue(store.selected(chat).value)
        assertFalse(store.wifiOnly.value)
        assertTrue(store.usesCustom(OptimizerJob.TRANSCRIBE_RECORDINGS))
        assertFalse(store.usesCustom(OptimizerJob.CHAT))
    }

    @Test fun `without a choice chat follows the default for the phone's memory`() {
        val store = ModelStore(root, prefs, jobs, chatDefault = qwen) { null }
        assertEquals(qwen, store.defaultSpec(chat))
        store.choose(chat, gemma.id)
        assertEquals(gemma, store.defaultSpec(chat))
        store.choose(chat, null)
        assertEquals(qwen, store.defaultSpec(chat))
    }

    @Test fun `a choice is followed everywhere, survives a restart and can be undone`() {
        install(gemma); install(qwen)
        val store = store()
        store.choose(chat, qwen.id)
        for (s in listOf(store, store())) {
            assertEquals(qwen.id, s.choice(chat))
            assertEquals(qwen, s.defaultSpec(chat))
            assertEquals(qwen, s.activeSpec(chat))
            assertEquals(s.defaultFile(chat), s.activeFile(chat))
            assertEquals(qwen.id, s.readyFile(chat)!!.readText())
        }
        assertTrue(File(root, gemma.installedFileName).isFile)
        store.choose(chat, null)
        assertEquals(gemma.id, store.readyFile(chat)!!.readText())
        assertNull(store().choice(chat))
    }

    @Test fun `a model of another job can't be chosen, and one that isn't installed leaves the job missing`() {
        val store = store()
        assertThrows(IllegalArgumentException::class.java) { store.choose(chat, base.id) }
        assertThrows(IllegalArgumentException::class.java) { store.choose(UseCase.LIVE_SPEECH, ModelRegistry.liveSpeech.id) }
        install(gemma)
        store.choose(chat, qwen.id)
        assertEquals(ModelState.Missing, store.state(chat).value)
    }

    @Test fun `choosing another model cancels the set-up of the old one but not a custom download`() {
        val store = store()
        store.setUp(chat)
        store.choose(chat, gemma.id) // the same model: carry on
        assertTrue(store.pending(chat))
        store.choose(chat, qwen.id)
        assertEquals(listOf(chat), cancelled)
        assertFalse(store.pending(chat))

        val mine = base.copy(id = "mine", name = "Mine")
        store.useHuggingFace(speak, mine)
        store.choose(speak, small.id)
        assertTrue(store.pending(speak))
        assertEquals("mine", store.activeSpec(speak).id)
        assertTrue(store.usesCustom(speak))
    }

    @Test fun `a candidate is fetched out of the way, then adopted without another download`() = runBlocking {
        install(gemma)
        val store = store()
        serve("0123456789")
        val file = store.fetchCandidate(served(qwen), setup)
        assertEquals("0123456789", file.readText())
        assertEquals(file, store.candidateFile(qwen))
        assertEquals(file, store.fetchCandidate(served(qwen), setup))
        assertNull(store.installedFile(qwen))
        assertEquals(gemma.id, store.readyFile(chat)!!.readText())
        assertEquals(gemma.id, store().readyFile(chat)!!.readText())

        val installed = store.adopt(chat, qwen)
        assertEquals(1, server.requestCount)
        assertEquals("0123456789", installed.readText())
        assertEquals(ModelState.Ready(installed, isCustom = false), store.state(chat).value)
        assertTrue(store.selected(chat).value)
        assertFalse(File(root, ".candidates/${qwen.id}").exists())
        assertEquals(installed, store.adopt(chat, qwen)) // again after an interruption: nothing left to do

        assertTrue(File(root, gemma.installedFileName).isFile)
        assertTrue(store.deleteIfUnused(gemma))
        assertNull(store.installedFile(gemma))
        assertFalse(store.deleteIfUnused(qwen))
        assertTrue(installed.isFile)
    }

    @Test fun `an interrupted candidate download resumes`() = runBlocking {
        val store = store()
        serve("0123")
        assertThrows(IOException::class.java) { runBlocking { store.fetchCandidate(served(qwen), setup) } }
        assertNull(store.candidateFile(qwen))
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes 4-9/10").body("456789").build())
        assertEquals("0123456789", store.fetchCandidate(served(qwen), setup).readText())
        server.takeRequest()
        assertEquals("bytes=4-", server.takeRequest().headers["Range"])
    }

    @Test fun `a discarded candidate leaves nothing and changes nothing`() = runBlocking {
        install(gemma)
        val store = store()
        serve("0123456789")
        store.fetchCandidate(served(qwen), setup)
        store.discardCandidate(qwen)
        store.discardCandidate(gemma) // installed: stays
        assertNull(store.candidateFile(qwen))
        assertFalse(File(root, ".candidates/${qwen.id}").exists())
        assertEquals(gemma.id, store.readyFile(chat)!!.readText())
        assertThrows(IOException::class.java) { store.adopt(chat, qwen) }
        assertNull(store.choice(chat))
    }

    @Test fun `an installed model is tested where it is`() = runBlocking {
        val file = install(gemma)
        assertEquals(file, store().fetchCandidate(served(gemma), setup))
        assertEquals(0, server.requestCount)
    }

    @Test fun `a model of several files moves as its folder`() = runBlocking {
        val store = store()
        val voice = ModelRegistry.pocketTts
        serve("0123456789")
        assertEquals("0123456789", File(store.fetchCandidate(served(voice), setup).parentFile, "model.onnx").readText())
        assertEquals(ModelState.Missing, store.state(UseCase.VOICE_POCKET).value)
        val file = store.adopt(UseCase.VOICE_POCKET, voice)
        assertEquals(File(root, voice.installedFileName), file)
        assertEquals("0123456789", File(file.parentFile, "model.onnx").readText())
        assertEquals(file, store.readyFile(UseCase.VOICE_POCKET))
        store.delete(UseCase.VOICE_POCKET)
        assertFalse(file.parentFile!!.exists())
    }

    @Test fun `a shared Whisper file goes only when no use case has it`() {
        install(base)
        val store = store()
        store.setSelected(speak, true)
        store.adopt(transcribe, base)
        store.delete(transcribe)
        assertTrue(store.readyFile(speak)!!.isFile)
        for (s in listOf(store, store())) assertEquals(ModelState.Missing, s.state(transcribe).value)

        store.setUp(transcribe) // still on the phone: ready at once
        assertFalse(store.pending(transcribe))
        assertEquals(store.readyFile(speak), store.readyFile(transcribe))

        store.delete(transcribe)
        store.delete(speak)
        assertNull(store.installedFile(base))
        assertEquals(ModelState.Missing, store.state(speak).value)
        // Set up again for one: ready for both, as for any shared model.
        store.setUp(speak)
        install(base)
        store.finishSetup(speak)
        assertTrue(store.readyFile(transcribe)!!.isFile)
    }

    @Test fun `adopting a model another use case is downloading ends that download`() {
        val store = store()
        store.setUp(speak)
        install(base)
        store.adopt(transcribe, base)
        assertEquals(listOf(speak), cancelled)
        assertTrue(store.readyFile(speak)!!.isFile)
    }

    @Test fun `deleting a use case also deletes the model it used before`() {
        install(gemma); install(qwen)
        val store = store()
        store.choose(chat, qwen.id)
        store.delete(chat)
        assertNull(store.installedFile(gemma))
        assertNull(store.installedFile(qwen))
    }

    @Test fun `a custom model stays in use and on the phone`() = runBlocking {
        install(gemma); install(qwen)
        val store = store()
        assertNull(store.useCustom(chat, "content://mine"))
        assertTrue(store.usesCustom(OptimizerJob.CHAT))
        store.adopt(chat, qwen)
        store.discardCandidate(qwen)
        assertFalse(store.deleteIfUnused(qwen)) // the default beneath the custom model
        assertTrue(store.deleteIfUnused(gemma))
        assertEquals(ModelState.Ready(store.customFile(chat), isCustom = true), store.state(chat).value)
        assertEquals("GGUF-mine", store().readyFile(chat)!!.readText())
        store.backToDefault(chat)
        assertFalse(store.usesCustom(OptimizerJob.CHAT))
        assertEquals(qwen.id, store.readyFile(chat)!!.readText())
    }

    @Test fun `a use case can be put back exactly, thread count included`() {
        install(gemma); install(qwen); install(base)
        val store = store()
        store.delete(speak) // base goes: it's no other use case's model
        install(small)
        val before = store.savedUse(chat)
        assertEquals(SavedUse(), before)
        val tuned = SavedUse(qwen.id, selected = true, threads = 2)
        store.restoreUse(chat, tuned)
        for (s in listOf(store, store())) {
            assertEquals(tuned, s.savedUse(chat))
            assertEquals(2, s.threads(chat))
            assertEquals(qwen.id, s.readyFile(chat)!!.readText())
        }
        store.restoreUse(chat, before)
        assertEquals(before, store().savedUse(chat))
        assertNull(store.threads(chat))
        assertEquals(gemma.id, store.readyFile(chat)!!.readText())

        store.restoreUse(chat, SavedUse(removed = true))
        assertEquals(ModelState.Missing, store.state(chat).value)
        store.restoreUse(chat, SavedUse(choice = "gone from the app"))
        assertEquals(gemma, store.defaultSpec(chat))
        store.uninstall(gemma) // also while it's the model in use
        assertEquals(ModelState.Missing, store.state(chat).value)
        assertNull(store.installedFile(gemma))
    }

    @Test fun `delete all removes choices and models under test`() = runBlocking {
        val store = store()
        serve("0123456789")
        store.fetchCandidate(served(qwen), setup)
        store.choose(chat, qwen.id)
        store.deleteAll()
        assertFalse(root.exists())
        assertNull(store.choice(chat))
        assertEquals(gemma, store().defaultSpec(chat))
    }
}
