package app.stillwater.ui.ai

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.harness.ExecutionHostEntity
import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw

/** Where a sandbox's chats run unless a chat picks its own (#128): This phone when it names none. */
internal fun sandboxTarget(sandbox: SandboxEntity): ExecutionTarget = ExecutionTarget(
    sandbox.executionHostId ?: ExecutionTarget.BUILT_IN.hostId, sandbox.harnessId ?: ExecutionTarget.BUILT_IN.harnessId,
)

/** Whether the chat picked its own host or harness rather than following its sandbox. */
internal fun chatOverridesTarget(chat: AiChatEntity) = chat.executionHostId != null || chat.harnessId != null

/** What [RunsOnSelect] explains under the choice, for the target in use. */
internal fun runsOnNote(target: ExecutionTarget): String =
    if (target == ExecutionTarget.BUILT_IN) "The assistant’s tools run on this phone, in the sandbox’s folder."
    else "This chat is sent to OpenCode on that host, in the sandbox’s folder there. Wave Pool asks you before each " +
        "change it makes, and the sandbox’s settings still apply."

/**
 * A chat's **Runs on** (#128): its sandbox's default or a host of its own. Shown only once a host is set up (or the
 * chat still names one). [onPick] gets null to follow the sandbox again.
 */
@Composable
internal fun ChatRunsOn(
    chat: AiChatEntity,
    sandbox: SandboxEntity?,
    hosts: List<ExecutionHostEntity>,
    enabled: Boolean,
    onPick: (ExecutionTarget?) -> Unit,
) {
    if (hosts.isEmpty() && !chatOverridesTarget(chat)) return
    val inherited = sandbox?.let(::sandboxTarget) ?: ExecutionTarget.BUILT_IN
    val current = inherited.withThreadOverrides(chat)
    val inheritedLabel = "Sandbox default (${ExecutionHosts.labelOf(inherited, hosts)})"
    var open by remember { mutableStateOf(false) }
    Column {
        val label = if (chatOverridesTarget(chat)) ExecutionHosts.labelOf(current, hosts) else inheritedLabel
        SwSelect(label, open, { open = it }, label = "Runs on", separator = ": ", enabled = enabled) {
            SwMenuItem(inheritedLabel, selected = !chatOverridesTarget(chat), onClick = { open = false; onPick(null) })
            HorizontalDivider(color = Sw.Hairline)
            ExecutionHosts.choices(hosts).forEach { (target, name) ->
                SwMenuItem(
                    name, selected = chatOverridesTarget(chat) && target == current,
                    onClick = { open = false; onPick(target) },
                )
            }
        }
        Text(
            runsOnNote(current), Modifier.padding(start = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
        )
        if (needsRunCode(current, sandbox)) {
            Text(
                RUN_CODE_NEEDED, Modifier.padding(start = 12.dp, bottom = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = Sw.Danger,
            )
        }
    }
}

/** An external harness reads the sandbox's files without asking, so its chats need **Run code** on (#128). */
internal fun needsRunCode(target: ExecutionTarget, sandbox: SandboxEntity?) =
    target != ExecutionTarget.BUILT_IN && sandbox?.codeExecution != app.stillwater.ai.sandbox.SandboxSwitch.ON

internal const val RUN_CODE_NEEDED = "Set Run code to On in this sandbox’s settings: OpenCode can’t reply until it is."


/** A sandbox's default **Runs on** in Settings (#128); hidden until a host is set up, unless the sandbox names one. */
@Composable
internal fun SandboxRunsOn(sandbox: SandboxEntity, hosts: List<ExecutionHostEntity>, onPick: (ExecutionTarget) -> Unit) {
    val current = sandboxTarget(sandbox)
    if (hosts.isEmpty() && current == ExecutionTarget.BUILT_IN) return
    SandboxRunsOnChoice(current, hosts, onPick)
}

/**
 * The **Runs on** control for a sandbox's default, from a [current] target rather than a saved sandbox, so the create
 * flow (#157) can use it. With [explainNoHost] and no host set up it is shown disabled with the reason instead of hidden.
 */
@Composable
internal fun SandboxRunsOnChoice(
    current: ExecutionTarget,
    hosts: List<ExecutionHostEntity>,
    onPick: (ExecutionTarget) -> Unit,
    explainNoHost: Boolean = false,
) {
    val unavailable = explainNoHost && hosts.isEmpty()
    var open by remember { mutableStateOf(false) }
    Column {
        SwSelect(
            ExecutionHosts.labelOf(current, hosts), open, { open = it }, label = "Runs on", separator = ": ",
            enabled = !unavailable,
        ) {
            ExecutionHosts.choices(hosts).forEach { (target, name) ->
                SwMenuItem(name, selected = target == current, onClick = { open = false; onPick(target) })
            }
        }
        Text(
            if (unavailable) NO_HOST_REASON
            else "Where this sandbox’s chats run unless a chat picks its own. " +
                runsOnNote(current).replace("This chat is", "Chats are"),
            Modifier.padding(start = 12.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodySmall, color = Sw.TextDim,
        )
    }
}

internal const val NO_HOST_REASON =
    "Chats run on this phone. No paired host yet: add one in Settings → AI → Hosts to run chats on a desktop or homelab."
