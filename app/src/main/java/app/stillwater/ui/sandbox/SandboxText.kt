package app.stillwater.ui.sandbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.workspace.SandboxFiles
import app.stillwater.ai.workspace.SandboxPath
import app.stillwater.ai.workspace.SandboxPathException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A sandbox text file as the in-app view shows it. */
internal sealed interface SandboxTextState {
    data object Loading : SandboxTextState
    data class Ready(val text: String, val truncated: Boolean, val size: Long) : SandboxTextState
    /** It has a NUL byte or isn't valid UTF-8: offered to other apps instead. */
    data object NotText : SandboxTextState
    data class Missing(val message: String) : SandboxTextState
}

internal object SandboxText {
    /** Text the view reads from the start of a file; a longer file says it was cut. */
    const val MAX_BYTES = 512 * 1024

    /** Up to [limit] bytes of [file] as strict UTF-8, cut on a character boundary; [SandboxTextState.NotText] otherwise. */
    fun read(file: File, limit: Int = MAX_BYTES): SandboxTextState {
        val size = file.length()
        val bytes = file.inputStream().use { input ->
            val buffer = ByteArray(minOf(size, limit.toLong()).toInt())
            var n = 0
            while (n < buffer.size) {
                val r = input.read(buffer, n, buffer.size - n)
                if (r < 0) break
                n += r
            }
            buffer.copyOf(n)
        }
        if (bytes.any { it == 0.toByte() }) return SandboxTextState.NotText
        val truncated = size > bytes.size
        var end = bytes.size
        // A cut slice may end inside a character: drop its leading bytes (at most 3 continuation bytes and a lead).
        if (truncated) {
            var back = 0
            while (back < 3 && end > 0 && (bytes[end - 1].toInt() and 0xC0) == 0x80) { end--; back++ }
            if (end > 0 && (bytes[end - 1].toInt() and 0xC0) == 0xC0) end--
        }
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 0, end)).toString()
        } catch (_: CharacterCodingException) {
            return SandboxTextState.NotText
        }
        return SandboxTextState.Ready(text, truncated, size)
    }
}

/** One sandbox text file, read-only. Reads it once; [reload] reads it again. */
internal class SandboxTextViewModel(
    private val sandboxes: Sandboxes,
    private val sandboxId: String,
    val path: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _state = MutableStateFlow<SandboxTextState>(SandboxTextState.Loading)
    val state: StateFlow<SandboxTextState> = _state.asStateFlow()

    init { reload() }

    fun reload() {
        viewModelScope.launch { _state.value = load() }
    }

    private suspend fun load(): SandboxTextState {
        val sandbox = sandboxes.get(sandboxId) ?: return SandboxTextState.Missing("This sandbox was deleted.")
        return try {
            withContext(io) {
                val file = SandboxFiles(sandboxes.folderOf(sandbox)).resolve(SandboxPath.normalize(path))
                if (!file.isFile) SandboxTextState.Missing("This file isn't there any more.") else SandboxText.read(file)
            }
        } catch (e: SandboxPathException) {
            SandboxTextState.Missing(e.message.orEmpty())
        } catch (_: IOException) {
            SandboxTextState.Missing("Couldn't read this file.")
        }
    }
}
