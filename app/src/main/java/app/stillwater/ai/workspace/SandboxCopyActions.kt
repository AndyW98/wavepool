package app.stillwater.ai.workspace

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.LibraryFolderChoice
import app.stillwater.ai.actions.folderChoice
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.data.local.LocalLibrary
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The assistant's two copy tools between the chat's sandbox and this device's library (#19). Both are `readOnly =
 * false`, so they ask by default, and `SandboxPolicy` gives each two capabilities: `copy_sandbox_file_to_library`
 * needs LIBRARY_WRITE and CODE, `copy_library_file_to_sandbox` LIBRARY_READ and CODE (the sandbox's files follow
 * Run code). The sandbox is the chat's own, from the [SandboxCall] in the call's context; [SandboxLibraryCopy] does
 * the work.
 */
internal class SandboxCopyActions(private val library: LocalLibrary, private val copy: SandboxLibraryCopy) {
    val actions: List<AiAction> = listOf(ToLibrary(), ToSandbox())

    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun sandbox() = requireNotNull(currentCoroutineContext()[SandboxCall]) { "No sandbox for this call" }.folder()

    private inner class ToLibrary : AiAction {
        override val id = "copy_sandbox_file_to_library"
        override val description =
            "Copy a file from this chat's sandbox folder into this device's library, as a new library file. " +
                "The sandbox file stays where it is. Optional: a library folder name (created if it doesn't exist; omit for Unsorted)."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{
            "path":{"type":"string","description":"The file's path in the sandbox folder"},
            "folder":{"type":"string","description":"Library folder name; omit for Unsorted"}
            },"required":["path"],"additionalProperties":false}
        """.trimIndent()

        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<ToLibraryArguments>(argumentsJson)
            val dir = sandbox() ?: return NO_SANDBOX
            var folder: LibraryFolderChoice? = null
            return when (val result = copy.toLibrary(dir, args.path) { library.folderChoice(args.folder).also { folder = it }.id }) {
                is SandboxCopyResult.Copied ->
                    "Copied ${args.path.trim()} into the library (ID ${result.id}) in ${folder?.describe() ?: LibraryFolderChoice.UNSORTED}. " +
                        "It is being added now."
                is SandboxCopyResult.Refused -> "${result.message} Nothing was copied."
            }
        }
    }

    private inner class ToSandbox : AiAction {
        override val id = "copy_library_file_to_sandbox"
        override val description =
            "Copy a file from this device's library into this chat's sandbox folder, so code can work on it. " +
                "Use the file ID from search_library. Optional: a folder path in the sandbox (created if missing; omit for the top). " +
                "An existing file is never replaced: a taken name gets a number, such as \"report (2).pdf\"."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{
            "file_id":{"type":"string"},
            "folder":{"type":"string","description":"Folder path in the sandbox; omit for the top"}
            },"required":["file_id"],"additionalProperties":false}
        """.trimIndent()

        override suspend fun run(argumentsJson: String): String {
            val args = json.decodeFromString<ToSandboxArguments>(argumentsJson)
            val dir = sandbox() ?: return NO_SANDBOX
            return when (val result = copy.toSandbox(args.file_id, dir, args.folder.orEmpty())) {
                is SandboxCopyResult.Copied -> result.message
                is SandboxCopyResult.Refused -> "${result.message} Nothing was copied."
            }
        }
    }

    companion object {
        val IDS = listOf("copy_sandbox_file_to_library", "copy_library_file_to_sandbox")
        private const val NO_SANDBOX = "This chat has no sandbox."
    }
}

@Serializable private data class ToLibraryArguments(val path: String, val folder: String? = null)
@Serializable private data class ToSandboxArguments(val file_id: String, val folder: String? = null)
