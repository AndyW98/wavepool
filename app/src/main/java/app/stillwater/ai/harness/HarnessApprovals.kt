package app.stillwater.ai.harness

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxCapability
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxVerdict
import app.stillwater.ai.workspace.SandboxPath

/**
 * The sandbox check for harness tool calls. It maps a [HarnessToolKind] to the [SandboxCapability]s it needs and
 * asks [SandboxPolicy] (the one sandbox check), so a harness call is allowed exactly when the matching native tool
 * would be: files and shell follow Run code, fetches follow Network. [HarnessToolKind.OTHER] is denied.
 */
object HarnessToolPolicy {
    fun capabilitiesOf(kind: HarnessToolKind): Set<SandboxCapability>? = when (kind) {
        HarnessToolKind.READ_FILE, HarnessToolKind.WRITE_FILE, HarnessToolKind.SHELL, HarnessToolKind.SUBAGENT ->
            setOf(SandboxCapability.CODE)
        HarnessToolKind.NETWORK -> setOf(SandboxCapability.CODE, SandboxCapability.NETWORK)
        HarnessToolKind.OTHER -> null
    }

    /** The sandbox's verdict on [call]; paths outside the working directory and unclassified tools are denied. */
    fun check(settings: SandboxSettings, call: HarnessToolCall): SandboxVerdict {
        for (path in call.paths) {
            val ok = runCatching { SandboxPath.normalize(path, allowRoot = true) }.isSuccess
            if (!ok) return SandboxVerdict.Denied("${call.name} reaches outside the sandbox folder ($path)")
        }
        val capabilities = capabilitiesOf(call.kind)
            ?: return SandboxVerdict.Denied("${call.name} isn't a tool this sandbox knows")
        return SandboxPolicy.check(settings, capabilities)
    }
}

/** What the approval card shows for a harness tool call. Never run: the harness runs the tool once it is approved. */
class HarnessToolAction(harnessName: String, val call: HarnessToolCall) : AiAction {
    override val id = "harness_${call.kind.name.lowercase()}"
    override val description = "$harnessName wants to use ${call.name}"
    override val parametersJsonSchema = """{"type":"object"}"""
    override val readOnly = call.kind.readOnly
    override suspend fun run(argumentsJson: String): String = error("Shown on an approval card only")
}

/** The gate's answer before asking anyone. */
sealed interface HarnessPreflight {
    data object Allow : HarnessPreflight
    data class Ask(val sandboxReason: String?) : HarnessPreflight
    data class Refuse(val reason: String) : HarnessPreflight
}

/**
 * Routes harness approval requests through Wave Pool's own flow: [HarnessToolPolicy] (the sandbox) first, then the
 * action's approval tier, then the chat's approval card ([decide], `ChatSession`'s card in the app). A harness never
 * decides for itself: it only gets the answer this gate gives.
 */
class HarnessApprovalGate(
    private val harnessName: String,
    /** The chat's sandbox settings now; read again for every decision. */
    private val settings: suspend () -> SandboxSettings,
    /** Shows the approval card and waits for the owner. */
    private val decide: suspend (PendingApproval) -> Decision,
    /** The approval tier of a harness tool; defaults to Allow for reads and Ask otherwise. */
    private val tierFor: suspend (AiAction) -> AiTier = { AiApprovals.defaultTier(it) },
) {
    suspend fun preflight(call: HarnessToolCall): HarnessPreflight {
        val verdict = HarnessToolPolicy.check(settings(), call)
        if (verdict is SandboxVerdict.Denied) return HarnessPreflight.Refuse(SandboxPolicy.refusal(verdict))
        val sandboxAsk = (verdict as? SandboxVerdict.NeedsAsk)?.reason
        return when (tierFor(HarnessToolAction(harnessName, call))) {
            AiTier.NEVER -> HarnessPreflight.Refuse("The owner doesn't allow ${call.name}.")
            AiTier.ASK -> HarnessPreflight.Ask(sandboxAsk)
            AiTier.ALLOW -> if (sandboxAsk != null) HarnessPreflight.Ask(sandboxAsk) else HarnessPreflight.Allow
        }
    }

    /** The answer to a harness's approval request for [call]. */
    suspend fun decide(call: HarnessToolCall): HarnessDecision {
        when (val first = preflight(call)) {
            is HarnessPreflight.Refuse -> return HarnessDecision.DENY
            HarnessPreflight.Allow -> return HarnessDecision.ALLOW_ONCE
            is HarnessPreflight.Ask -> {
                val approval = PendingApproval(
                    HarnessToolAction(harnessName, call), call.argumentsJson,
                    sandboxReason = first.sandboxReason, canAlwaysAllow = false,
                )
                if (decide(approval) == Decision.DENY) return HarnessDecision.DENY
                // The sandbox may have changed while the card was open.
                return if (preflight(call) is HarnessPreflight.Refuse) HarnessDecision.DENY else HarnessDecision.ALLOW_ONCE
            }
        }
    }
}
