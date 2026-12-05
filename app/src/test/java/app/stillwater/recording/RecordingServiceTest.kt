package app.stillwater.recording

import android.content.Intent
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Service wiring on Robolectric. The microphone, the notification shade and background-start limits need a device. */
@RunWith(RobolectricTestRunner::class)
class RecordingServiceTest {
    @Test fun `started with no take in progress the service ends itself`() {
        val intent = Intent(RuntimeEnvironment.getApplication(), RecordingService::class.java)
        val service = Robolectric.buildService(RecordingService::class.java, intent).create().startCommand(0, 1).get()
        val deadline = System.currentTimeMillis() + 3_000
        while (!shadowOf(service).isStoppedBySelf && System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `stop from the notification with nothing recording stops the service`() {
        val intent = Intent(RuntimeEnvironment.getApplication(), RecordingService::class.java).setAction(RecordingService.ACTION_STOP)
        val service = Robolectric.buildService(RecordingService::class.java, intent).create().startCommand(0, 1).get()
        assertTrue(shadowOf(service).isStoppedBySelf)
    }
}
