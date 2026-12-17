package app.stillwater.ai.agent

import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.actions.OpenLibraryFileAction
import app.stillwater.ai.actions.QueueDownloadAction
import app.stillwater.ai.actions.SearchLibraryAction
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.data.local.LocalLibrary

/**
 * Every tool the assistant can be offered, in one place, so tests can check each one against
 * `SandboxPolicy` (a tool the policy doesn't classify is never offered). Workspace tools and plugins that
 * use them are listed only while [pythonEnabled]; each chat's sandbox then decides what is offered.
 */
internal fun assistantActionRegistry(
    library: LocalLibrary,
    openFiles: OpenLibraryFileAction,
    plugins: AssistantPlugins,
    browser: BrowserActions,
    workspace: AiWorkspace,
    pythonEnabled: () -> Boolean,
) = AiActionRegistry(
    listOf(SearchLibraryAction(library), openFiles, QueueDownloadAction(library), plugins.proposalAction) + browser.actions,
) {
    val python = pythonEnabled()
    workspace.actions.takeIf { python }.orEmpty() + plugins.enabledActions(python)
}
