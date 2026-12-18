package app.stillwater.ai.agent

import app.stillwater.ai.browser.BrowserSandbox
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxSettings
import java.io.File
import kotlinx.coroutines.flow.Flow

/** Features the runtime supports. The selected model and sandbox can further restrict individual actions. */
internal data class HarnessCapabilities(
    val tools: Boolean,
    val approvals: Boolean,
    val liveProgress: Boolean,
    val checkpointRecovery: Boolean,
    val nativeSubagents: Boolean,
)

internal data class HarnessTurn(
    val sessionId: String,
    val model: String,
    val history: List<AiMessage>,
    val toolsEnabled: Boolean,
    val imagesEnabled: Boolean,
)

/**
 * An execution adapter publishes the events of a single turn in order. Collection owns the execution lifetime.
 * Implementations must finish cancellation at their own execution boundary.
 */
internal interface ExecutionHarness {
    val target: ExecutionTarget
    val capabilities: HarnessCapabilities

    fun run(
        turn: HarnessTurn,
        beforeStep: suspend () -> Unit,
        takeSteering: suspend () -> List<String>,
        decide: suspend (PendingApproval) -> Decision,
    ): Flow<AgentEvent>
}

/** Wraps the existing on-device action runner. The provider may be local or a separately configured model endpoint. */
internal class WavePoolHarness(
    private val agent: AiAgent,
    private val provider: AiProvider,
    private val sandbox: suspend () -> SandboxSettings,
    private val folder: suspend () -> File?,
    private val browser: suspend () -> BrowserSandbox?,
    private val activity: suspend (SandboxActivity) -> Unit,
) : ExecutionHarness {
    override val target = ExecutionTarget.BUILT_IN
    override val capabilities = HarnessCapabilities(
        tools = true,
        approvals = true,
        liveProgress = true,
        checkpointRecovery = true,
        nativeSubagents = false,
    )

    override fun run(
        turn: HarnessTurn,
        beforeStep: suspend () -> Unit,
        takeSteering: suspend () -> List<String>,
        decide: suspend (PendingApproval) -> Decision,
    ): Flow<AgentEvent> = agent.run(
        provider, turn.model, turn.history, turn.toolsEnabled, sandbox, turn.imagesEnabled,
        sandboxFolder = folder, activity = activity, browserSandbox = browser,
        beforeStep = beforeStep, takeSteering = takeSteering, decide = decide,
    )
}
