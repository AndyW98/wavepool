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
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.hosts.AgentHarness
import app.stillwater.ai.hosts.ExecutionHostEntity
import app.stillwater.ai.hosts.ThreadEnvironment
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw

/** #80: the host and harness [chat] runs with, inheriting from [sandbox], looked up in [hosts]. */
internal fun chatEnvironment(chat: AiChatEntity, sandbox: SandboxEntity?, hosts: List<ExecutionHostEntity>) =
    ThreadEnvironment.resolve(chat.hostId, chat.harness, sandbox?.defaultHostId, sandbox?.defaultHarness) { id ->
        hosts.firstOrNull { it.id == id }
    }

/** #80: the host and harness a sandbox's chats get by default. */
internal fun sandboxEnvironment(sandbox: SandboxEntity, hosts: List<ExecutionHostEntity>) =
    ThreadEnvironment.resolve(null, null, sandbox.defaultHostId, sandbox.defaultHarness) { id -> hosts.firstOrNull { it.id == id } }

/**
 * #80: "Runs on: This phone · Wave Pool assistant" under the chat's sandbox. The menu sets this thread's own host and
 * harness, or "Sandbox default" to inherit them again. Shows why the chat can't reply when its choice can't run here.
 */
@Composable
internal fun ChatEnvironmentSelect(
    chat: AiChatEntity,
    sandbox: SandboxEntity?,
    hosts: List<ExecutionHostEntity>,
    enabled: Boolean,
    onChange: (hostId: String?, harness: AgentHarness?) -> Unit,
) {
    if (hosts.isEmpty()) return
    val environment = chatEnvironment(chat, sandbox, hosts)
    val inherited = sandbox?.let { sandboxEnvironment(it, hosts) }
    val ownHarness = chat.harness?.let(AgentHarness::fromId)
    var open by remember { mutableStateOf(false) }
    Column {
        SwSelect(environment.summary, open, { open = it }, label = "Runs on", separator = ": ", enabled = enabled) {
            Text("Host", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = Sw.TextDim)
            SwMenuItem(
                "Sandbox default", supporting = inherited?.host?.name, selected = chat.hostId == null,
                onClick = { open = false; if (chat.hostId != null) onChange(null, ownHarness) },
            )
            hosts.forEach { host ->
                SwMenuItem(host.name, selected = chat.hostId == host.id, onClick = {
                    open = false
                    if (chat.hostId != host.id) onChange(host.id, ownHarness)
                })
            }
            HorizontalDivider(color = Sw.Hairline)
            Text("Harness", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium, color = Sw.TextDim)
            SwMenuItem(
                "Sandbox default", supporting = inherited?.harness?.label, selected = chat.harness == null,
                onClick = { open = false; if (chat.harness != null) onChange(chat.hostId, null) },
            )
            AgentHarness.entries.forEach { harness ->
                SwMenuItem(harness.label, selected = chat.harness == harness.id, onClick = {
                    open = false
                    if (chat.harness != harness.id) onChange(chat.hostId, harness)
                })
            }
        }
        environment.refusal?.let {
            Text(it, Modifier.padding(start = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.bodySmall, color = Sw.Danger)
        }
    }
}
