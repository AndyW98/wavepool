package app.stillwater.ai.phone

import kotlinx.coroutines.CompletableDeferred

/** A phone for the act tools: a scripted screen, and a record of every act. */
class FakeHands(var screen: ScreenRead = ScreenRead.NoWindow) : PhoneHands {
    val performed = mutableListOf<Pair<ScreenNode, NodeOp>>()
    val globals = mutableListOf<PhoneOp>()
    val launched = mutableListOf<PhoneIntent>()
    var accepts = true
    var launchResult = LaunchResult.STARTED
    var installed = listOf(LaunchableApp("com.whatsapp", "WhatsApp"), LaunchableApp("com.android.chrome", "Chrome"))
    /** Called before each read, e.g. to change the screen between prepare and perform. */
    var beforeRead: () -> Unit = {}
    var reads = 0

    override suspend fun read(): ScreenRead { reads++; beforeRead(); return screen }
    override suspend fun perform(node: ScreenNode, op: NodeOp): Boolean { performed += node to op; return accepts }
    override suspend fun global(op: PhoneOp): Boolean { globals += op; return accepts }
    override suspend fun launch(intent: PhoneIntent): LaunchResult { launched += intent; return launchResult }
    override suspend fun apps(): List<LaunchableApp> = installed
}

class FakeSession : PhoneActSession {
    override val memory = PhoneScreenMemory()
    override var stopCount = 0L
    var actingNow = false
    val opened = mutableListOf<PhoneConfirmation>()
    var answer: CompletableDeferred<Boolean>? = null

    override suspend fun <T> acting(block: suspend () -> T): T {
        actingNow = true
        try { return block() } finally { actingNow = false }
    }

    override fun openConfirmation(confirmation: PhoneConfirmation): CompletableDeferred<Boolean> =
        CompletableDeferred<Boolean>().also { opened += confirmation; answer = it }

    override fun closeConfirmation(answer: CompletableDeferred<Boolean>) { answer.complete(false) }

    /** The kill switch, as [PhoneControl.stop] does it. */
    fun stop() { stopCount++; memory.forgetAll(); answer?.complete(false) }
}

/** A messaging screen: a message field, a Send button and a list. */
fun chatScreen(send: String = "Send", packageName: String = "com.whatsapp", extra: List<ScreenNode> = emptyList()) = ScreenSnapshot(
    packageName, "WhatsApp", "Bob",
    ScreenNode(
        children = listOf(
            ScreenNode(className = "android.widget.ListView", scrollable = true, children = listOf(ScreenNode(text = "Hi there"))),
            ScreenNode(className = "android.widget.EditText", hint = "Message", editable = true, focusable = true, viewId = "com.whatsapp:id/entry"),
            ScreenNode(className = "android.widget.ImageButton", contentDescription = send, clickable = true, viewId = "com.whatsapp:id/send"),
        ) + extra,
    ),
)
