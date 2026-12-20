package app.stillwater.ai.agent

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.actions.LibraryWriteActions
import app.stillwater.ai.actions.OpenLibraryFileAction
import app.stillwater.ai.actions.QueueDownloadAction
import app.stillwater.ai.actions.SearchLibraryAction
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.ai.workspace.SandboxCopyActions
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.data.local.LocalLibrary

/**
 * Every tool the assistant can be offered, in one place, so tests can check each one against
 * `SandboxPolicy` (a tool the policy doesn't classify is never offered). Every tool and every enabled plugin
 * is always listed; each chat's sandbox then decides what is offered (e.g. Run code Off hides the workspace
 * tools, `run_python` and plugins that use them).
 */
internal fun assistantActionRegistry(
    library: LocalLibrary,
    openFiles: OpenLibraryFileAction,
    plugins: AssistantPlugins,
    browser: BrowserActions,
    workspace: AiWorkspace,
    /** Copies between the chat's sandbox and the library (#19). */
    copy: SandboxLibraryCopy,
    /** #86: `phone_read_screen`; offered only in sandboxes that grant phone control. */
    phone: List<AiAction> = emptyList(),
) = AiActionRegistry(
    listOf(SearchLibraryAction(library), openFiles, QueueDownloadAction(library)) +
        LibraryWriteActions(library).actions + SandboxCopyActions(library, copy).actions + plugins.proposalAction + browser.actions + phone,
) { workspace.actions + plugins.enabledActions() }
