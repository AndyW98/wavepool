package app.stillwater.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stillwater.ai.agent.ApprovalReceipt
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun ApprovalCard(
    approval: PendingApproval,
    decisionDelayMs: Long = 0,
    onDecision: (Decision) -> Unit,
) = key(approval.requestId) {
    val submitted = remember { mutableStateOf(false) }
    var decisionEnabled by remember(decisionDelayMs) { mutableStateOf(decisionDelayMs == 0L) }
    LaunchedEffect(decisionDelayMs) {
        delay(decisionDelayMs)
        decisionEnabled = true
    }
    val decide: (Decision) -> Unit = {
        if (decisionEnabled && !submitted.value) {
            submitted.value = true
            onDecision(it)
        }
    }
    Surface(
        color = Sw.Sidebar,
        contentColor = Sw.Text,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(2.dp, Sw.Warning),
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Assertive },
    ) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Permission required", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            // #88: a phone act is described by its confirmation below, not by the tool's text for the model.
            if (approval.phone == null) Text(approval.action.description, style = MaterialTheme.typography.bodyMedium)
            val tool = LiveTask.labelFor(approval.action.id)
            Text(approval.sandboxName?.let { "$tool · $it sandbox" } ?: tool, color = Sw.TextDim)
            approval.host?.let { Text("On $it", color = Sw.TextDim) }
            approval.sandboxReason?.let { Text(it.replaceFirstChar(Char::uppercase), color = Sw.TextDim) }
            // #88: a phone act shows what it will do in plain words instead of its raw arguments.
            approval.phone?.let { PhoneConfirmationDetails(it) }
            val args = if (approval.phone != null) null else remember(approval.argumentsJson) {
                runCatching { Json.parseToJsonElement(approval.argumentsJson) as? JsonObject }.getOrNull()
            }
            if (!args.isNullOrEmpty()) {
                Column(Modifier.heightIn(max = 128.dp).verticalScroll(rememberScrollState())) {
                    args.forEach { (name, value) ->
                        val content = (value as? JsonPrimitive)?.content ?: value.toString()
                        val label = approval.elementLabel?.takeIf { name == "element" }
                        val display = if (label == null) {
                            "${name.replace('_', ' ')} · ${SandboxActivityLog.redact(content)}"
                        } else "#$content · ${SandboxActivityLog.redact(label)}"
                        Text(display, color = Sw.TextDim)
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = decisionEnabled && !submitted.value, onClick = { decide(Decision.ALLOW_ONCE) }) { Text(approval.allowLabel) }
                OutlinedButton(enabled = decisionEnabled && !submitted.value, onClick = { decide(Decision.DENY) }) { Text("Deny") }
                if (approval.canAlwaysAllow && (approval.action !is BrowserAction || approval.host != null)) {
                    TextButton(enabled = decisionEnabled && !submitted.value, onClick = { decide(Decision.ALWAYS_ALLOW) }) {
                        Text(if (approval.action is BrowserAction) "Always allow on this site" else "Always allow")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ApprovalReceiptCard(receipt: ApprovalReceipt) {
    Text(
        "${receipt.outcome.label} · ${receipt.action}",
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        color = Sw.TextDim,
        style = MaterialTheme.typography.bodySmall,
    )
}
