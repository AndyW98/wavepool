package app.stillwater.ai.optimize

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import app.stillwater.StillwaterApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The optimizer as the app wires it up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OptimizerWorkerTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val c get() = (context as StillwaterApp).container
    private val dir get() = File(context.noBackupFilesDir, "optimizer")

    private fun queued() = WorkManager.getInstance(context).getWorkInfosForUniqueWork(OptimizerWorker.WORK_NAME).get()

    @Test fun `with nothing to do the worker ends`() = runBlocking {
        assertEquals(ListenableWorker.Result.success(), TestListenableWorkerBuilder<OptimizerWorker>(context).build().doWork())
        assertEquals(OptimizerState.Idle(), c.optimizer.state.value)
    }

    @Test fun `waiting for a network follows the Wi-Fi setting`() {
        val jobs = WorkManagerOptimizerJobs(context)
        jobs.runWhenOnline(wifiOnly = true)
        assertEquals(NetworkType.UNMETERED, queued().single().constraints.requiredNetworkType)
        jobs.runWhenOnline(wifiOnly = false, replace = true)
        assertEquals(NetworkType.CONNECTED, queued().single { it.state == WorkInfo.State.ENQUEUED }.constraints.requiredNetworkType)
        jobs.run() // stays as it is
        assertEquals(1, queued().count { !it.state.isFinished })
        jobs.cancel()
        assertTrue(queued().all { it.state.isFinished })
    }

    @Test fun `the AI switch and Delete all AI data reach the optimizer`() = runBlocking<Unit> {
        c.optimizer.start()
        assertEquals("AI is off", OptimizerState.Idle(), c.optimizer.state.value)
        dir.mkdirs()
        OptimizerFiles(dir).run = RunRecord(startedAt = System.currentTimeMillis(), wanted = false)
        OptimizerFiles(dir).last = LastRun(1, emptyList(), emptySet(), seen = true)
        c.aiSettings.setEnabled(true)
        c.aiSettings.setEnabled(false)
        withTimeout(10_000) { while (OptimizerFiles(dir).run != null) kotlinx.coroutines.delay(10) }
        withTimeout(10_000) { c.optimizer.state.first { (it as? OptimizerState.Idle)?.last != null } }
        c.deviceOptimizer.deleteAll()
        assertFalse(dir.exists())
        assertEquals(OptimizerState.Idle(), c.optimizer.state.value)
    }

    @Test fun `the notification says what a run is doing or waiting for`() {
        val running = OptimizerState.Running(OptimizerStage.TESTING, progress = 0.424f)
        assertEquals("Testing a model" to 42, notificationText(running))
        assertEquals("Waiting until you're done" to 42, notificationText(running.copy(pause = OptimizerPause.BUSY)))
    }
}
