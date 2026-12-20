package app.stillwater.ai.agent

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** #146: the assistant keeps running while the owner is in another app, and only while it has work. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AssistantKeepAliveTest {
    private class FakeService : AssistantKeepAlive.Service {
        val calls = mutableListOf<AssistantKeepAlive.Work?>()
        override fun hold(work: AssistantKeepAlive.Work): Boolean {
            calls += work
            return true
        }
        override fun release() {
            calls += null
        }
    }

    private fun task(chat: String, phase: TaskPhase = TaskPhase.THINKING, paused: Boolean = false) =
        LiveTask(chat, startedAt = 1, phase = phase, paused = paused)

    @Test fun `it holds the service while any chat works and lets go when none does`() = runTest(StandardTestDispatcher()) {
        val status = AssistantStatus()
        val service = FakeService()
        val job = AssistantKeepAlive(status, service).start(this)
        advanceUntilIdle()
        assertEquals(listOf<AssistantKeepAlive.Work?>(null), service.calls) // nothing running: nothing held

        status.publish(task("a"))
        advanceUntilIdle()
        status.publish(task("a", TaskPhase.WRITING)) // same counts: no new call
        status.publish(task("b", TaskPhase.WAITING_FOR_APPROVAL))
        advanceUntilIdle()
        status.publish(task("a", TaskPhase.DONE)) // finished tasks leave the status
        advanceUntilIdle()
        status.publish(task("b", TaskPhase.STOPPED))
        advanceUntilIdle()
        assertEquals(
            listOf(
                null,
                AssistantKeepAlive.Work(working = 1, waiting = 0),
                AssistantKeepAlive.Work(working = 1, waiting = 1),
                AssistantKeepAlive.Work(working = 0, waiting = 1),
                null,
            ),
            service.calls,
        )
        job.cancel()
    }

    @Test fun `a paused chat counts as waiting`() {
        val work = AssistantKeepAlive.workOf(mapOf("a" to task("a", paused = true), "b" to task("b", TaskPhase.RUNNING)))
        assertEquals(AssistantKeepAlive.Work(working = 1, waiting = 1), work)
        assertFalse(AssistantKeepAlive.workOf(emptyMap()).any)
    }

    @Test fun `the notification says what is going on`() {
        assertEquals(
            "The assistant is working on a chat" to "It keeps going if you leave Wave Pool.",
            AssistantWorkService.text(AssistantKeepAlive.Work(1, 0)),
        )
        assertEquals("It needs your approval to go on.", AssistantWorkService.text(AssistantKeepAlive.Work(0, 1)).second)
        assertEquals(
            "The assistant is working on 3 chats" to "2 need your approval to go on.",
            AssistantWorkService.text(AssistantKeepAlive.Work(1, 2)),
        )
    }

    @Test fun `the service starts in the foreground with the work and stops when released`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val port = AssistantWorkService.Port(app)
        assertTrue(port.hold(AssistantKeepAlive.Work(1, 0)))
        val started = shadowOf(app).nextStartedService
        assertEquals(AssistantWorkService::class.java.name, started.component?.className)

        val controller = Robolectric.buildService(AssistantWorkService::class.java, Intent(started)).create().startCommand(0, 1)
        val service = controller.get()
        val notification = shadowOf(service).lastForegroundNotification
        assertNotNull(notification)
        assertEquals("The assistant is working on a chat", shadowOf(notification).contentTitle)

        // While it runs, a change updates the notification without starting the service again.
        assertTrue(port.hold(AssistantKeepAlive.Work(0, 1)))
        assertNull(shadowOf(app).nextStartedService)
        val shown = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.last()
        assertEquals("It needs your approval to go on.", shadowOf(shown).contentText)

        port.release()
        assertEquals(AssistantWorkService::class.java.name, shadowOf(app).nextStoppedService.component?.className)
        controller.destroy()
    }

    @Test fun `a start command with no work stops at once`() {
        AssistantWorkService.Port(ApplicationProvider.getApplicationContext()).release()
        val controller = Robolectric.buildService(AssistantWorkService::class.java).create().startCommand(0, 1)
        assertTrue(shadowOf(controller.get()).isStoppedBySelf)
    }
}
