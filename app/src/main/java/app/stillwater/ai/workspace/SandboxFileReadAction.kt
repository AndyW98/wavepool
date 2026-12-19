package app.stillwater.ai.workspace

import app.stillwater.ai.actions.AiAction
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Serializable
internal enum class FileReadDuration(val scope: String) {
    @SerialName("once")
    ONCE("Read one bounded slice of this file now."),
    @SerialName("task")
    TASK("Read this file during the current assistant reply. Access ends when the reply ends."),
    @SerialName("persistent")
    PERSISTENT("Save read access to this exact path in this sandbox until you revoke it in Sandbox settings."),
}

@Serializable
internal data class FileReadRequest(val path: String, val reason: String, val duration: FileReadDuration, val offset: Long = 0)

internal class SandboxFileReadAction(private val locks: SandboxLocks) : AiAction {
    override val id = ID
    override val description = "Request read-only access to one exact file path in the active sandbox. Use ordinary file tools when already permitted."
    override val parametersJsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"reason":{"type":"string","maxLength":240},"duration":{"type":"string","enum":["once","task","persistent"]},"offset":{"type":"integer","minimum":0}},"required":["path","reason","duration"],"additionalProperties":false}"""
    override val readOnly = true

    fun parse(arguments: String): FileReadRequest? =
        runCatching { Json.decodeFromString<FileReadRequest>(arguments) }.getOrNull()?.takeIf {
            SandboxPath.isValid(it.path) && it.offset >= 0 && it.reason.isNotBlank() &&
                it.reason.length <= 240 && it.reason.none(Char::isISOControl)
        }

    /** A file grant is only executable through the agent's scoped approval path. */
    override suspend fun run(argumentsJson: String): String = "This file request needs a scoped permission."

    suspend fun read(folder: File, request: FileReadRequest, stillAllowed: suspend () -> Boolean): ReadResult =
        locks.withLock(folder) {
            withContext(Dispatchers.IO) {
                if (!stillAllowed()) return@withContext ReadResult.Refused
                try {
                    val files = SandboxFiles(folder)
                    val file = files.file(request.path)
                    if (request.offset > file.length()) return@withContext ReadResult.Failed
                    ReadResult.Content(files.read(request.path, request.offset))
                } catch (_: IOException) {
                    ReadResult.Failed
                } catch (_: SandboxPathException) {
                    ReadResult.Failed
                }
            }
        }

    sealed interface ReadResult {
        data class Content(val text: String) : ReadResult
        data object Refused : ReadResult
        data object Failed : ReadResult
    }

    companion object {
        const val ID = "request_sandbox_file_read"
    }
}
