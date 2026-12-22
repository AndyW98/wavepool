package app.stillwater.ai.phone

import app.stillwater.ai.agent.actionOutcome
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #87: the act tools' checks, with a fake phone. */
class PhoneActActionsTest {
    private val hands = FakeHands(ScreenRead.Window(chatScreen()))
    private val session = FakeSession()
    private var ai = true
    private var grant = PhoneControlGrant.READ_AND_ACT
    private val ctx = PhoneActContext(hands, session, { ai }, "app.wavepool", settleMs = 0)
    private val tap = PhoneTapAction(ctx)
    private val type = PhoneTypeAction(ctx)
    private val scroll = PhoneScrollAction(ctx)
    private val navigate = PhoneNavigateAction(ctx)
    private val openApp = PhoneOpenAppAction(ctx)
    private val openLink = PhoneOpenLinkAction(ctx)

    private fun <T> inSandbox(chat: String? = null, block: suspend () -> T): T = runBlocking {
        withContext(SandboxCall({ null }, { SandboxSettings.ALL_OFF.copy(phoneControl = grant) }, chatId = chat) { _, _ -> false }) { block() }
    }

    /** The model reads the screen (as `phone_read_screen` would, through [RememberingPhoneScreen]). */
    private fun read() = runBlocking { RememberingPhoneScreen({ hands.screen }, session.memory).read() }

    private fun prepare(action: PhoneActAction, args: String) = inSandbox { action.prepare(args) }
    private fun ready(action: PhoneActAction, args: String) = (prepare(action, args) as PhonePrepared.Ready).plan
    private fun refused(action: PhoneActAction, args: String) = (prepare(action, args) as PhonePrepared.Refused).text
    private fun perform(action: PhoneActAction, plan: PhonePlan) = inSandbox { action.perform(plan, confirmed = true) }

    private inner class Chat(private val id: String) {
        fun read(duringRead: () -> Unit = {}) =
            inSandbox(id) { RememberingPhoneScreen({ hands.screen.also { duringRead() } }, session.memory).read() }
        fun prepare(action: PhoneActAction, args: String) = inSandbox(id) { action.prepare(args) }
        fun ready(action: PhoneActAction, args: String) = (prepare(action, args) as PhonePrepared.Ready).plan
        fun refused(action: PhoneActAction, args: String) = (prepare(action, args) as PhonePrepared.Refused).text
        fun perform(action: PhoneActAction, plan: PhonePlan) = inSandbox(id) { action.perform(plan, confirmed = true) }
    }

    private val one = Chat("one")
    private val two = Chat("two")
    private val send = """{"target":4}"""

    @Test fun `a read in one chat never allows an act in another`() {
        one.read()
        assertEquals(PhoneActTool.READ_FIRST, two.refused(tap, send))
        one.ready(tap, send)
    }

    @Test fun `each chat is checked against its own read`() {
        one.read()
        hands.screen = ScreenRead.Window(chatScreen(send = "Call"))
        two.read()
        // The screen is as chat two saw it; chat one saw another button in that place.
        assertEquals(PhoneActTool.TARGET_CHANGED, one.refused(tap, send))
        assertEquals("Call", two.ready(tap, send).confirmation.target)
    }

    @Test fun `an act in one chat makes every chat read again`() {
        val acts = listOf(
            tap to send, type to """{"target":3,"text":"Hi"}""", scroll to """{"direction":"down"}""",
            navigate to """{"action":"back"}""", navigate to """{"action":"home"}""", openApp to """{"app":"Chrome"}""",
        )
        for ((action, args) in acts) {
            two.read()
            one.read()
            one.perform(action, one.ready(action, args))
            assertEquals(action.id, PhoneActTool.READ_FIRST, one.refused(tap, send))
            assertEquals(action.id, PhoneActTool.READ_FIRST, two.refused(tap, send))
        }
        two.read()
        two.ready(tap, send)
    }

    @Test fun `an act that is refused leaves the other chat's read alone`() {
        one.read()
        two.read()
        val plan = one.ready(tap, send)
        hands.screen = ScreenRead.Window(chatScreen(send = "Call"))
        assertEquals(PhoneActTool.TARGET_CHANGED, one.perform(tap, plan))
        hands.screen = ScreenRead.Window(chatScreen())
        two.ready(tap, send)
        assertEquals(PhoneActTool.READ_FIRST, one.refused(tap, send))
    }

    @Test fun `an act approved before another chat acted is refused, even if the screen looks the same`() {
        one.read()
        two.read()
        val waiting = one.ready(tap, send)
        two.perform(scroll, two.ready(scroll, """{"direction":"down"}"""))
        val done = hands.performed.size
        assertEquals(PhoneActTool.SCREEN_CHANGED, one.perform(tap, waiting))
        assertEquals(done, hands.performed.size)
    }

    @Test fun `a read that overlaps another chat's act doesn't count`() {
        two.read()
        one.read(duringRead = { two.perform(tap, two.ready(tap, send)) })
        assertEquals(PhoneActTool.READ_FIRST, one.refused(tap, send))
    }

    @Test fun `Stop clears every chat's read`() {
        one.read()
        two.read()
        session.stop()
        assertEquals(PhoneActTool.READ_FIRST, one.refused(tap, send))
        assertEquals(PhoneActTool.READ_FIRST, two.refused(tap, send))
    }

    @Test fun `run alone never acts`() = runBlocking {
        read()
        for (tool in phoneActTools(ctx)) assertEquals(PhoneActTool.NOT_THROUGH_AGENT, tool.run("""{"target":4}"""))
        assertTrue(hands.performed.isEmpty() && hands.launched.isEmpty() && hands.globals.isEmpty())
    }

    @Test fun `a tap on what the model read is planned with its label and categories, then done`() {
        read()
        val plan = ready(tap, """{"target":4}""")
        assertEquals("Send", plan.confirmation.target)
        assertEquals("WhatsApp (com.whatsapp)", plan.confirmation.app)
        assertTrue(SensitiveCategory.MESSAGES in plan.categories)
        assertEquals("Tap \"Send\" in WhatsApp (com.whatsapp)", plan.confirmation.summary)
        val result = perform(tap, plan)
        assertTrue(result, result.startsWith("Tapped in WhatsApp (com.whatsapp) · sending a message or email · confirmed by the owner"))
        assertEquals(NodeOp.Click, hands.performed.single().second)
        assertEquals("Send", hands.performed.single().first.contentDescription)
        assertEquals(ActivityOutcome.DONE, actionOutcome(result))
        // Each act needs a fresh read.
        assertNull(session.memory.seen(null))
        assertEquals(PhoneActTool.READ_FIRST, refused(tap, """{"target":4}"""))
    }

    @Test fun `acting needs Read and act, AI on and a sandbox`() {
        read()
        grant = PhoneControlGrant.READ
        assertTrue(refused(tap, """{"target":4}""").startsWith(SandboxPolicy.REFUSAL_PREFIX))
        grant = PhoneControlGrant.OFF
        assertTrue(refused(openApp, """{"app":"Chrome"}""").startsWith(SandboxPolicy.REFUSAL_PREFIX))
        grant = PhoneControlGrant.READ_AND_ACT
        ai = false
        assertEquals(PhoneActTool.AI_OFF, refused(tap, """{"target":4}"""))
        ai = true
        assertTrue(runBlocking { tap.prepare("""{"target":4}""") } is PhonePrepared.Refused)
        assertEquals(0, hands.reads)
    }

    @Test fun `the grant and Stop are checked again after the approval`() {
        read()
        val plan = ready(tap, """{"target":4}""")
        grant = PhoneControlGrant.READ
        assertTrue(perform(tap, plan).startsWith(SandboxPolicy.REFUSAL_PREFIX))
        grant = PhoneControlGrant.READ_AND_ACT
        read()
        val again = ready(tap, """{"target":4}""")
        session.stop()
        assertEquals(PhoneActTool.STOPPED, perform(tap, again))
        assertTrue(hands.performed.isEmpty())
    }

    @Test fun `denylisted and system apps are refused, not confirmable`() {
        for ((pkg, why) in listOf("com.paypal.android.p2pmobile" to "banking", "com.android.settings" to "system app", "com.x8bit.bitwarden" to "password")) {
            hands.screen = ScreenRead.Window(chatScreen(packageName = pkg))
            read()
            val text = refused(tap, """{"target":4}""")
            assertTrue(text, text.contains("never acts") && text.contains(why))
        }
        hands.installed = listOf(LaunchableApp("com.paypal.android.p2pmobile", "PayPal"))
        assertTrue(refused(openApp, """{"app":"PayPal"}""").contains("never acts"))
        assertTrue(hands.performed.isEmpty() && hands.launched.isEmpty())
    }

    @Test fun `Wave Pool itself and the lock screen are never acted on`() {
        hands.screen = ScreenRead.Window(chatScreen(packageName = "app.wavepool"))
        read()
        assertEquals(PhoneActTool.OWN_APP, refused(tap, """{"target":4}"""))
        hands.screen = ScreenRead.Locked
        assertEquals(PhoneActTool.LOCKED, refused(navigate, """{"action":"home"}"""))
        hands.screen = ScreenRead.NotConnected
        assertEquals(PhoneActTool.NOT_CONNECTED, refused(tap, """{"target":4}"""))
    }

    @Test fun `an app or window change between the read and the act is refused`() {
        read()
        hands.screen = ScreenRead.Window(chatScreen().copy(windowTitle = "Alice"))
        assertEquals(PhoneActTool.APP_CHANGED, refused(tap, """{"target":4}"""))
        hands.screen = ScreenRead.Window(chatScreen(packageName = "com.example.other"))
        assertEquals(PhoneActTool.APP_CHANGED, refused(tap, """{"target":4}"""))
    }

    @Test fun `a target that changed or is gone since the read is refused`() {
        read()
        // The button's label changed: the item number now points at something the model didn't see.
        hands.screen = ScreenRead.Window(chatScreen(send = "Send money"))
        assertEquals(PhoneActTool.TARGET_CHANGED, refused(tap, """{"target":4}"""))
        assertEquals(PhoneActTool.TARGET_CHANGED, refused(tap, """{"target":9}"""))
        assertEquals(PhoneScreenTool.INVALID_TARGET, refused(tap, """{}"""))
    }

    @Test fun `a screen that changes while the owner is asked is refused`() {
        read()
        val plan = ready(tap, """{"target":4}""")
        hands.screen = ScreenRead.Window(chatScreen(send = "Delete"))
        assertEquals(PhoneActTool.TARGET_CHANGED, perform(tap, plan))
        // Same target, but a new warning appeared: a category the owner wasn't asked about.
        hands.screen = ScreenRead.Window(chatScreen())
        read()
        val plan2 = ready(tap, """{"target":4}""")
        hands.screen = ScreenRead.Window(chatScreen(extra = listOf(ScreenNode(text = "This can't be undone"))))
        assertEquals(PhoneActTool.SCREEN_CHANGED, perform(tap, plan2))
        assertTrue(hands.performed.isEmpty())
    }

    @Test fun `a refused action stops and nothing else is tried`() {
        read()
        hands.accepts = false
        assertEquals(PhoneActTool.BLOCKED, perform(tap, ready(tap, """{"target":4}""")))
        assertEquals(1, hands.performed.size)
        assertTrue(hands.globals.isEmpty())
    }

    @Test fun `sensitive fields the app protects are refused`() {
        hands.screen = ScreenRead.Window(chatScreen(extra = listOf(ScreenNode(text = "Card", clickable = true, sensitive = true))))
        read()
        assertEquals(PhoneActTool.PROTECTED_FIELD, refused(tap, """{"target":5}"""))
    }

    @Test fun `typing goes into the field, never a secret one, and the text is not in the result`() {
        read()
        val plan = ready(type, """{"target":3,"text":"See you at 6"}""")
        assertEquals("See you at 6", plan.confirmation.typedText)
        assertEquals("Message", plan.confirmation.target)
        val result = perform(type, plan)
        assertFalse(result.contains("See you"))
        assertEquals(NodeOp.SetText("See you at 6"), hands.performed.single().second)
        read()
        assertTrue(refused(type, """{"target":4,"text":"x"}""").contains("isn't a text field"))
        hands.screen = ScreenRead.Window(chatScreen(extra = listOf(ScreenNode(className = "android.widget.EditText", editable = true, password = true))))
        read()
        assertTrue(refused(type, """{"target":5,"text":"hunter2"}""").contains("never types into password"))
    }

    @Test fun `scrolling picks the first list, and navigation is plain`() {
        read()
        val plan = ready(scroll, """{"direction":"down"}""")
        assertTrue(scroll.navigation)
        assertTrue(SensitiveCategory.MESSAGES in plan.categories) // in a messaging app
        perform(scroll, plan)
        assertEquals(NodeOp.Scroll(forward = true), hands.performed.single().second)
        assertEquals(PhoneScrollAction.DIRECTION, refused(scroll, """{"direction":"left"}"""))
        // Home needs no read and isn't sensitive anywhere.
        val home = ready(navigate, """{"action":"home"}""")
        assertTrue(home.categories.isEmpty())
        perform(navigate, home)
        assertEquals(listOf(PhoneOp.HOME), hands.globals)
        // Back needs a read and is refused where acting is.
        assertEquals(PhoneActTool.READ_FIRST, refused(navigate, """{"action":"back"}"""))
        hands.screen = ScreenRead.Window(chatScreen(packageName = "com.android.vending"))
        read()
        assertTrue(refused(navigate, """{"action":"back"}""").contains("never acts"))
    }

    @Test fun `opening uses only intents Wave Pool builds, classified from the intent`() {
        val app = ready(openApp, """{"app":"whatsapp"}""")
        assertEquals(PhoneIntent.Launch("com.whatsapp", "WhatsApp"), app.intent)
        assertTrue(openApp.navigation.not())
        val dial = ready(openLink, """{"link":"tel:5550100"}""")
        assertEquals(setOf(SensitiveCategory.CALLS), dial.categories)
        assertTrue(dial.confirmation.action.contains("you place the call"))
        val result = perform(openLink, dial)
        assertTrue(result, result.startsWith("Opened a link in the phone app · making a phone call"))
        assertEquals(listOf<PhoneIntent>(PhoneIntent.Dial("5550100")), hands.launched)
        assertTrue(refused(openLink, """{"link":"intent://evil"}""").startsWith("Couldn't open a link"))
        assertTrue(refused(openApp, """{"app":"Nope"}""").contains("no app called"))
        assertTrue(refused(openApp, """{"app":"app.wavepool"}""").contains("no app called"))
    }
}
