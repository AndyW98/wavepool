package app.stillwater.ai.phone

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.actionOutcome
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneReadScreenActionTest {
    private val chrome = ScreenSnapshot(
        "com.android.chrome", "Chrome", null,
        ScreenNode(children = listOf(ScreenNode(text = "Secret plans", clickable = true), ScreenNode(text = "pw", password = true))),
    )
    private var ai = true
    private var grant = PhoneControlGrant.READ
    private var screen: ScreenRead = ScreenRead.Window(chrome)
    private var reads = 0
    private val observed = mutableListOf<Boolean>()
    private var observing = false

    private val action = PhoneReadScreenAction(
        screen = { reads++; observed += observing; screen },
        aiEnabled = { ai },
        observing = { block -> observing = true; try { block() } finally { observing = false } },
        ownPackage = "app.wavepool",
    )

    private fun run(): String = runBlocking {
        withContext(SandboxCall({ null }, { SandboxSettings.ALL_OFF.copy(phoneControl = grant) }) { _, _ -> false }) { action.run("{}") }
    }

    @Test fun `with the grant it returns the outline, read while the indicator is on`() {
        val result = run()
        assertTrue(result.startsWith("Screen of Chrome (com.android.chrome)\n"))
        assertTrue(result.contains("Secret plans"))
        assertFalse(result.contains("\"pw\""))
        assertEquals(listOf(true), observed)
        assertEquals(ActivityOutcome.DONE, actionOutcome(result))
    }

    @Test fun `the sandbox and the master switch are checked again when it runs`() {
        grant = PhoneControlGrant.OFF
        assertTrue(run().startsWith(SandboxPolicy.REFUSAL_PREFIX))
        grant = PhoneControlGrant.READ_AND_ACT
        ai = false
        assertEquals(PhoneReadScreenAction.AI_OFF, run())
        assertEquals(0, reads)
        // Outside a chat's sandbox it never reads.
        ai = true
        assertEquals(PhoneReadScreenAction.NO_SANDBOX, runBlocking { action.run("{}") })
        assertEquals(0, reads)
    }

    @Test fun `unreadable screens get a clear message, never a guess`() {
        val cases = mapOf(
            ScreenRead.NotConnected to PhoneReadScreenAction.NOT_CONNECTED,
            ScreenRead.NotAllowed to PhoneReadScreenAction.NOT_ALLOWED,
            ScreenRead.NoWindow to PhoneReadScreenAction.NO_WINDOW,
            ScreenRead.Locked to PhoneReadScreenAction.LOCKED,
            ScreenRead.Window(ScreenSnapshot("app.wavepool", "Wave Pool", null, ScreenNode(text = "Unlock"))) to PhoneReadScreenAction.OWN_APP,
        )
        for ((read, message) in cases) {
            screen = read
            assertEquals(message, run())
            assertEquals(ActivityOutcome.FAILED, actionOutcome(message))
        }
        screen = ScreenRead.Window(ScreenSnapshot("com.example.game", "Game", null, ScreenNode(className = "android.view.SurfaceView")))
        assertTrue(run().startsWith("Couldn't read the screen: Game (com.example.game) shows nothing"))
        screen = ScreenRead.Window(ScreenSnapshot("com.example.empty", null, null, null))
        assertTrue(run().contains("shows nothing"))
    }

    @Test fun `denylisted apps are refused before anything is outlined`() {
        screen = ScreenRead.Window(ScreenSnapshot("com.x8bit.bitwarden", "Bitwarden", null, ScreenNode(text = "vault item")))
        val result = run()
        assertTrue(result.startsWith("Couldn't read the screen: Bitwarden (com.x8bit.bitwarden) is a password manager"))
        assertFalse(result.contains("vault item"))
    }

    @Test fun `the activity log keeps only the app it read`() {
        val result = run()
        assertEquals("Read the screen of Chrome (com.android.chrome)", SandboxActivityLog.summarizeResult(PhoneReadScreenAction.ID, ActivityOutcome.DONE, result))
        assertEquals(
            "Couldn't read the screen: the phone is locked, and the lock screen is never read.",
            SandboxActivityLog.summarizeResult(PhoneReadScreenAction.ID, ActivityOutcome.FAILED, PhoneReadScreenAction.LOCKED),
        )
        assertEquals("", SandboxActivityLog.summarizeArguments("{}"))
    }

    @Test fun `the task card says the screen is being read`() {
        assertEquals("Read your screen", LiveTask.labelFor(PhoneReadScreenAction.ID))
    }

    @Test fun `the notification shows only while connected and granted, and says when it reads`() {
        assertEquals(null, PhoneControl.notificationFor(connected = false, granted = true, reading = false))
        assertEquals(null, PhoneControl.notificationFor(connected = true, granted = false, reading = true))
        assertEquals("Phone control is on", PhoneControl.notificationFor(true, true, false)?.title)
        assertEquals(true, PhoneControl.notificationFor(true, true, true)?.reading)
    }
}
