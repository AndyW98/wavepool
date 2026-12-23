package app.stillwater.ai.optimize

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The real application as it starts in the test process. */
class TestProcessApp : StillwaterApp() {
    var startedWork = false
    override fun processName() = "app.wavepool:modeltest"
    override fun startBackgroundWork() { startedWork = true }
}

@RunWith(RobolectricTestRunner::class)
class ModelTestProcessTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test @Config(application = TestProcessApp::class)
    fun `the app starts nothing and opens nothing in the test process`() {
        val app = app as TestProcessApp
        assertFalse(app.startedWork)
        assertTrue(runCatching { app.container }.exceptionOrNull() is UninitializedPropertyAccessException)
        assertTrue(app.databaseList().isEmpty())
        assertTrue(File(app.applicationInfo.dataDir, "shared_prefs").list().isNullOrEmpty())
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE) // nothing to free
    }

    @Test fun `only the test process is taken for one`() {
        assertTrue(isModelTestProcess("app.wavepool:modeltest"))
        assertFalse(isModelTestProcess("app.wavepool"))
        assertFalse(isModelTestProcess(null))
        assertNotNull((app as StillwaterApp).container.modelTester)
    }

    @Test fun `the service is private and has a process of its own`() {
        val service = app.packageManager.getServiceInfo(ComponentName(app, ModelTestService::class.java), PackageManager.GET_META_DATA)
        assertTrue(isModelTestProcess(service.processName))
        assertFalse(service.exported)
        // Android starts providers before the application: none may run in the test process too.
        val providers = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
        assertTrue(providers.isNotEmpty())
        assertTrue(providers.none { it.multiprocess || isModelTestProcess(it.processName) })
    }

    @Test fun `the recordings have their words and make up two minutes`() {
        val clips = AssetSpeechClips(app.assets).load()
        assertEquals(18, clips.size)
        assertTrue(clips.all { !it.reference.isNullOrBlank() && it.durationMs in 1_500..10_000 })
        assertTrue(clips.sumOf { it.durationMs } in 120_000..150_000)
        // Each clip is about as long as its words take to read.
        assertTrue(clips.all { it.reference!!.split(" ").size * 1_000.0 / it.durationMs in 1.5..4.5 })
    }
}
