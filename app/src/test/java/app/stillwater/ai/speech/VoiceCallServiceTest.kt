package app.stillwater.ai.speech

import android.content.Intent
import app.stillwater.StillwaterApp
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class VoiceCallServiceTest {
    @Test fun `the service keeps only the selected call alive and ends it from the notification action`() {
        val app = RuntimeEnvironment.getApplication() as StillwaterApp
        val calls = app.container.voiceCalls
        val conversation = VoiceConversation(
            ears = UtteranceEars(listen = { awaitCancellation() }, finish = {}),
            ask = { emptyFlow() }, speak = { _, _ -> }, stopReply = {},
            aiEnabled = flowOf(true), approvalPending = flowOf(false),
        )
        val job = Job()
        val call = calls.begin("chat", conversation, job)
        val intent = Intent(app, VoiceCallService::class.java).putExtra("voice_started_at", call.startedAt)
        val controller = Robolectric.buildService(VoiceCallService::class.java, intent).create().startCommand(0, 1)
        val service = controller.get()
        try {
            assertTrue(call.foregroundService.value)
            calls.background()
            assertFalse(job.isCancelled)
            val notification = shadowOf(service).lastForegroundNotification
            notification.actions.single().actionIntent.send()
            val end = shadowOf(app).nextStartedService
            service.onStartCommand(end, 0, 2)
            assertTrue(job.isCancelled)
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            controller.destroy()
            calls.finished(conversation)
        }
    }
}
