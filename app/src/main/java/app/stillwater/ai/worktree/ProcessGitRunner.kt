package app.stillwater.ai.worktree

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * #84: runs the device's `git` with [ProcessBuilder], never a shell: `git -C <dir> <arg>…`. Output is bounded,
 * stdout and stderr are drained concurrently so a chatty git can't block, and the process is stopped after
 * [timeoutMs]. A device without `git` (the usual case outside Termux) returns [UNAVAILABLE] instead of crashing,
 * so worktrees show as unavailable with a clear reason.
 */
class ProcessGitRunner(
    private val timeoutMs: Long = 15_000,
    private val maxOutputChars: Int = 256 * 1024,
) : GitRunner {
    override suspend fun run(dir: File, args: List<String>): GitResult = withContext(Dispatchers.IO) {
        if (args.any { arg -> arg.any { it.isISOControl() } }) {
            return@withContext GitResult(-1, error = "A Git argument contained control characters.")
        }
        val command = buildList {
            add("git")
            add("-C")
            add(dir.absolutePath)
            addAll(args)
        }
        val process = try {
            ProcessBuilder(command)
                .redirectErrorStream(false)
                .apply {
                    environment()["GIT_TERMINAL_PROMPT"] = "0"
                    environment()["LC_ALL"] = "C"
                    // Read-only probes (status/diff) must not refresh and briefly lock the index behind the owner's back.
                    environment()["GIT_OPTIONAL_LOCKS"] = "0"
                }
                .start()
        } catch (_: IOException) {
            return@withContext GitResult(-1, error = UNAVAILABLE)
        } catch (_: SecurityException) {
            return@withContext GitResult(-1, error = UNAVAILABLE)
        }
        try {
            runCatching { process.outputStream.close() }
            coroutineScope {
                val stdout = async { runCatching { readLimited(process.inputStream, maxOutputChars) }.getOrDefault("") }
                val stderr = async { runCatching { readLimited(process.errorStream, maxOutputChars) }.getOrDefault("") }
                val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    process.waitFor(1, TimeUnit.SECONDS)
                    // A child that inherited the pipes would otherwise keep the blocking reads (and the mutex) forever.
                    runCatching { process.inputStream.close() }
                    runCatching { process.errorStream.close() }
                }
                val out = stdout.await()
                val err = stderr.await()
                if (!finished) GitResult(-1, out, err, error = TIMEOUT)
                else GitResult(process.exitValue(), out, err)
            }
        } catch (_: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
            GitResult(-1, error = UNAVAILABLE)
        } catch (_: IOException) {
            process.destroyForcibly()
            GitResult(-1, error = UNAVAILABLE)
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    companion object {
        const val UNAVAILABLE = "Git isn't available on this device."
        const val TIMEOUT = "Git took too long and was stopped."

        /** Reads a stream completely, keeping at most [maxChars] so a runaway command can't exhaust memory. */
        private fun readLimited(stream: InputStream, maxChars: Int): String =
            stream.bufferedReader(Charsets.UTF_8).use { reader ->
                val out = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val read = reader.read(buffer)
                    if (read < 0) break
                    val room = maxChars - out.length
                    if (room > 0) out.append(buffer, 0, minOf(read, room))
                }
                out.toString()
            }
    }
}
