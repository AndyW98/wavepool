package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.browser.SiteRules
import app.stillwater.ai.data.AiSiteRuleEntity
import app.stillwater.ai.data.AiTier
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

internal fun BrowserCapability.label() = when (this) {
    BrowserCapability.BROWSE -> "Browse"
    BrowserCapability.INTERACT -> "Interact"
}

private fun AiTier.label() = when (this) {
    AiTier.ASK -> "Ask every time"
    AiTier.ALLOW -> "Allow"
    AiTier.NEVER -> "Never"
}

@Composable
internal fun ApprovalTiers(label: String, selected: AiTier, working: Boolean, select: (AiTier) -> Unit) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    TierChips(selected, working, select)
}

@Composable
private fun TierChips(selected: AiTier, working: Boolean, select: (AiTier) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        AiTier.entries.forEach { tier ->
            FilterChip(selected = selected == tier, enabled = !working, onClick = { select(tier) }, label = { Text(tier.label()) })
        }
    }
}

@Composable
internal fun AiSiteRules(
    vm: AiSettingsViewModel, sandboxId: String, working: Boolean, onError: (AiSettingsResult.Error?) -> Unit,
) {
    val rules by remember(sandboxId) { vm.siteRules(sandboxId) }.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }

    Text("Site exceptions", style = MaterialTheme.typography.titleSmall)
    Text(
        "Rules apply to a site and its subdomains, in this sandbox only. A parent site's Never rule takes precedence.",
        style = MaterialTheme.typography.bodySmall,
        color = Sw.TextMuted,
    )
    rules.forEach { rule ->
        val capability = BrowserCapability.entries.firstOrNull { it.id == rule.capability } ?: return@forEach
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(rule.host, style = MaterialTheme.typography.bodyMedium)
                Text("${capability.label()} · ${rule.tier.label()}", style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                overriddenByNever(rule, rules)?.let {
                    Text("overridden by $it Never", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(enabled = !working, onClick = {
                scope.launch { onError(vm.deleteSiteRule(rule) as? AiSettingsResult.Error) }
            }) { Text("Remove") }
        }
    }
    TextButton(enabled = !working, onClick = { editing = true }) { Text("Add site exception") }
    if (editing) {
        SiteRuleEditor(
            onDismiss = { editing = false },
            save = { input, capability, tier -> vm.saveSiteRule(sandboxId, input, capability, tier) },
        )
    }
}

@Composable
private fun SiteRuleEditor(
    onDismiss: () -> Unit,
    save: suspend (String, BrowserCapability, AiTier) -> AiSettingsResult<Unit>,
) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var capability by remember { mutableStateOf(BrowserCapability.BROWSE) }
    var tier by remember { mutableStateOf(AiTier.ASK) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Add site exception") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = input, onValueChange = { input = it; error = null },
                    singleLine = true, enabled = !saving, label = { Text("Site address") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BrowserCapability.entries.forEach { item ->
                        FilterChip(
                            selected = item == capability, onClick = { capability = item },
                            enabled = !saving, label = { Text(item.label()) },
                        )
                    }
                }
                TierChips(tier, saving) { tier = it }
                error?.let { Text(it, color = Sw.Danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(enabled = !saving && input.isNotBlank(), onClick = {
                saving = true
                scope.launch {
                    val result = save(input, capability, tier)
                    saving = false
                    if (result is AiSettingsResult.Error) error = result.message else onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

internal fun overriddenByNever(rule: AiSiteRuleEntity, rules: List<AiSiteRuleEntity>): String? {
    if (rule.tier == AiTier.NEVER) return null
    return rules.asSequence()
        .filter { it.capability == rule.capability && it.tier == AiTier.NEVER && it.host != rule.host }
        .filter { SiteRules.matches(it.host, rule.host) }
        .maxByOrNull { it.host.length }
        ?.host
}
