package app.stillwater.ai.models

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val u = UseCase.ISOLATE_PART

    private class FakeJobs : ModelSetupJobs {
        val enqueued = mutableListOf<Pair<Boolean, Boolean>>()
        var cancelled = 0
        override fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean) { enqueued += wifiOnly to replace }
        override fun cancel(useCase: UseCase) { cancelled++ }
    }

    private val prefs get() = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("models-test", Context.MODE_PRIVATE)
    private val files = mutableMapOf<String, ByteArray>()
    private lateinit var jobs: FakeJobs
    private lateinit var root: File

    private fun store() = ModelStore(root, prefs, jobs) { uri -> files[uri]?.let(::ByteArrayInputStream) }

    @Before fun setUp() {
        prefs.edit().clear().commit()
        jobs = FakeJobs()
        root = File(tmp.root, "models")
    }

    @Test fun `set-up goes from missing through downloading and preparing to ready`() {
        val store = store()
        assertEquals(ModelState.Missing, store.state(u).value)
        assertFalse(store.selected(u).value)
        store.setUp(u)
        assertTrue(store.selected(u).value)
        assertEquals(listOf(true to false), jobs.enqueued)
        assertEquals(ModelState.Downloading(0f), store.state(u).value)
        store.setUp(u) // already queued
        assertEquals(1, jobs.enqueued.size)
        store.report(u, ModelState.Downloading(0.34f))
        assertEquals("Downloading 34%", progressLabel(store.state(u).value))
        store.report(u, ModelState.Preparing(0.6f))
        assertEquals("Preparing model 60%", progressLabel(store.state(u).value))
        root.mkdirs()
        store.defaultFile(u).writeText("GGUF")
        store.finishSetup(u)
        assertEquals(ModelState.Ready(store.defaultFile(u), isCustom = false), store.state(u).value)
        assertEquals(store.defaultFile(u), store.readyFile(u))
    }

    @Test fun `a failure is shown and set-up can start again`() {
        val store = store()
        store.setUp(u)
        store.failSetup(u, "Not enough space")
        assertEquals(ModelState.Failed("Not enough space"), store.state(u).value)
        store.report(u, ModelState.Downloading(0.5f)) // late report from a finished job is ignored
        assertEquals(ModelState.Failed("Not enough space"), store.state(u).value)
        store.setUp(u)
        assertEquals(2, jobs.enqueued.size)
    }

    @Test fun `a pending set-up survives a restart and is queued again`() {
        val first = store()
        first.setUp(u)
        File(first.setupDir(u).apply { mkdirs() }, "mvsep-53stems.ckpt.part").writeBytes(ByteArray(1000))
        jobs = FakeJobs()
        val again = store()
        assertTrue(again.state(u).value is ModelState.Downloading)
        assertEquals(1, jobs.enqueued.size)
    }

    @Test fun `cancelling deletes partial downloads, and turning AI off cancels every set-up`() {
        val store = store()
        store.setUp(u)
        store.setupDir(u).mkdirs()
        store.cancelAllSetups()
        assertEquals(1, jobs.cancelled)
        assertFalse(store.setupDir(u).exists())
        assertEquals(ModelState.Missing, store.state(u).value)
    }

    @Test fun `wifi only is on by default and a change re-queues a pending set-up`() {
        val store = store()
        assertTrue(store.wifiOnly.value)
        store.setUp(u)
        store.setWifiOnly(false)
        assertEquals(false to true, jobs.enqueued.last())
        assertFalse(store().wifiOnly.value)
    }

    @Test fun `GGUF magic`() {
        assertTrue(ModelStore.isGguf("GGUF\u0003".toByteArray()))
        assertFalse(ModelStore.isGguf("PK\u0003\u0004".toByteArray()))
        assertFalse(ModelStore.isGguf("GG".toByteArray()))
    }

    @Test fun `a file from this device is used, a non-GGUF is refused, and back to default drops it`() = runBlocking {
        val store = store()
        files["content://x/model.gguf"] = "GGUF".toByteArray() + ByteArray(64)
        files["content://x/model.ckpt"] = "PK".toByteArray() + ByteArray(64)
        assertNotNull(store.useCustom(u, "content://x/model.ckpt"))
        assertEquals(ModelState.Missing, store.state(u).value)
        assertEquals(null, store.useCustom(u, "content://x/model.gguf"))
        assertEquals(ModelState.Ready(store.customFile(u), isCustom = true), store.state(u).value)
        assertEquals(68L, store.customFile(u).length())
        store.backToDefault(u)
        assertFalse(store.customFile(u).exists())
        assertEquals(ModelState.Missing, store.state(u).value)
    }

    @Test fun `delete removes default and custom files`() = runBlocking {
        val store = store()
        root.mkdirs()
        store.defaultFile(u).writeText("GGUF")
        files["content://x/m.gguf"] = "GGUF".toByteArray()
        store.useCustom(u, "content://x/m.gguf")
        store.delete(u)
        assertFalse(store.defaultFile(u).exists())
        assertFalse(store.customFile(u).exists())
        assertEquals(ModelState.Missing, store.state(u).value)
    }

    @Test fun `whoever has a model loaded is told before its files are deleted or replaced`() = runBlocking {
        val store = store()
        root.mkdirs()
        store.defaultFile(u).apply { parentFile?.mkdirs() }.writeText("GGUF")
        val told = mutableListOf<String>()
        store.onFilesChanging { told += "${it?.id} ${store.defaultFile(u).exists()} ${store.customFile(u).exists()}" }
        files["content://x/m.gguf"] = "GGUF".toByteArray()
        store.useCustom(u, "content://x/m.gguf")
        store.backToDefault(u)
        store.delete(u)
        store.deleteAll()
        assertEquals(listOf("${u.id} true false", "${u.id} true true", "${u.id} true false", "null false false"), told)
    }

    @Test fun `deleting all AI data removes every model file, download and choice`() = runBlocking {
        val store = store()
        store.setUp(u)
        store.setupDir(u).apply { mkdirs(); File(this, "m.ckpt.part").writeText("partial") }
        store.defaultFile(u).writeText("GGUF")
        store.setWifiOnly(false)
        store.deleteAll()
        assertFalse(root.exists())
        assertEquals(UseCase.entries.size, jobs.cancelled) // every use case's job
        assertEquals(ModelState.Missing, store.state(u).value)
        assertFalse(store.selected(u).value)
        assertTrue(store.wifiOnly.value)
        val again = store()
        assertFalse(again.pending(u))
        assertFalse(again.selected(u).value)
    }

    @Test fun `speech models take whisper ggml files from this device and refuse GGUF`() = runBlocking {
        val store = store()
        val w = UseCase.TRANSCRIBE_RECORDINGS
        files["content://x/ggml-small.bin"] = byteArrayOf(0x6c, 0x6d, 0x67, 0x67) + ByteArray(16)
        files["content://x/model.gguf"] = "GGUF".toByteArray() + ByteArray(16)
        assertEquals("That isn't a whisper.cpp ggml model file", store.useCustom(w, "content://x/model.gguf"))
        assertEquals(null, store.useCustom(w, "content://x/ggml-small.bin"))
        assertEquals("custom-transcribe-recordings.bin", store.customFile(w).name)
        assertEquals(ModelState.Ready(store.customFile(w), isCustom = true), store.state(w).value)
        assertEquals(ModelState.Missing, store.state(UseCase.SPEAK_TO_ASSISTANT).value)
        assertTrue(ModelStore.isWhisperGgml(byteArrayOf(0x6c, 0x6d, 0x67, 0x67)))
        assertFalse(ModelStore.isWhisperGgml("GGUF".toByteArray()))
    }

    @Test fun `each use case keeps its own state and model file`() {
        val store = store()
        root.mkdirs()
        store.defaultFile(UseCase.SPEAK_TO_ASSISTANT).writeText("lmgg")
        val again = store()
        assertTrue(again.state(UseCase.SPEAK_TO_ASSISTANT).value is ModelState.Ready)
        assertEquals(ModelState.Missing, again.state(UseCase.TRANSCRIBE_RECORDINGS).value)
        assertEquals(ModelState.Missing, again.state(UseCase.ISOLATE_PART).value)
        again.setUp(UseCase.SPEAK_TO_ASSISTANT) // already on the phone: nothing to download
        assertTrue(jobs.enqueued.isEmpty())
        assertEquals("Set up Speak to the assistant in Settings → AI first", setUpFirstMessage(UseCase.SPEAK_TO_ASSISTANT))
    }
}
