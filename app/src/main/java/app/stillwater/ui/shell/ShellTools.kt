package app.stillwater.ui.shell

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.theme.Sw

/**
 * A tool in the header **Tools** menu (#90). Only tools that exist are listed; a new one (phone control, #64) gets a
 * case here and in [shellTools], and the shell decides what selecting it does.
 */
enum class ShellTool(val label: String) {
    /** The file library (this device and the allowlisted peers). Not an AI tool: listed with AI off too. */
    FILES("Files"),

    /** The owner's browser in a sandbox's profile. An AI entry point: only with AI on. */
    BROWSER("Browser"),
}

/**
 * One row of the Tools menu. [current]: the screen showing now (checked, read as "selected"). A tool that exists but
 * can't open right now is listed disabled, with the reason as [supporting] text.
 */
data class ToolEntry(
    val tool: ShellTool,
    val current: Boolean = false,
    val enabled: Boolean = true,
    val supporting: String? = null,
)

/**
 * What the Tools menu lists. Pure, so the rules are tested without the UI.
 *
 * - [aiEnabled] off: only non-AI tools (Files).
 * - The browser follows the same rules as the chat's **Open browser**: it needs a WebView with profiles
 *   ([browserSupported]), and [browserRefusal] (from `SandboxPolicy.ownerBrowserRefusal`, e.g. the sandbox's Network is
 *   off) disables it and says why.
 * - [browserSandbox]: the sandbox the browser would open in (or is open in when [browserOpen]), named so the owner knows
 *   whose sign-ins it uses.
 */
fun shellTools(
    aiEnabled: Boolean,
    current: ShellTool?,
    browserSupported: Boolean = false,
    browserRefusal: String? = null,
    browserOpen: Boolean = false,
    browserSandbox: String? = null,
): List<ToolEntry> = buildList {
    add(ToolEntry(ShellTool.FILES, current = current == ShellTool.FILES, supporting = "Your library and devices"))
    if (aiEnabled) {
        val (enabled, why) = when {
            !browserSupported -> false to BrowserActions.UNSUPPORTED
            browserOpen -> true to (browserSandbox?.let { "Open in the $it sandbox" } ?: "Open")
            browserRefusal != null -> false to browserRefusal
            else -> true to browserSandbox?.let { "In the $it sandbox" }
        }
        add(ToolEntry(ShellTool.BROWSER, current = current == ShellTool.BROWSER, enabled = enabled, supporting = why))
    }
}

/**
 * The header's Tools button and menu (#90): a 48dp icon button labelled "Tools" with its expanded state, opening a
 * compact [SwMenu]. Hidden when the menu would only hold the screen already showing (the library with AI off).
 */
@Composable
internal fun ToolsMenuButton(tools: List<ToolEntry>, onSelect: (ShellTool) -> Unit) {
    if (tools.none { !it.current }) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier = androidx.compose.ui.Modifier.semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
        ) { Icon(Icons.Rounded.Apps, contentDescription = "Tools", tint = Sw.TextDim) }
        SwMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            tools.forEach { entry ->
                SwMenuItem(
                    entry.tool.label,
                    onClick = {
                        expanded = false
                        if (!entry.current) onSelect(entry.tool)
                    },
                    selected = entry.current,
                    supporting = entry.supporting,
                    enabled = entry.enabled,
                )
            }
        }
    }
}
