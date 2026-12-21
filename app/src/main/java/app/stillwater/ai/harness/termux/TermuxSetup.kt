package app.stillwater.ai.harness.termux

import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.opencode.OpenCodeApi
import app.stillwater.ai.harness.opencode.OpenCodePermissions
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/**
 * Settings → AI → Hosts → **Set up Termux** (#77): installs Linux, Node.js and OpenCode in Termux, makes the workspace,
 * then (after the owner signs OpenCode in to a model provider) starts the server and adds it as a host. Every step is
 * a fixed [TermuxScript]; the server password is made here, kept with the host, and passed to Termux on stdin.
 */
class TermuxSetup(
    private val bridge: TermuxBridge,
    private val hosts: ExecutionHosts,
    private val http: OkHttpClient,
    private val newPassword: () -> String = ::randomPassword,
    private val waitMillis: Long = 60_000,
    private val pollMillis: Long = 1_000,
    /** Where the server listens; [TermuxLinux.URL] (tests point it at a fake). */
    private val url: String = TermuxLinux.URL,
) {
    private val lock = Mutex()

    enum class Readiness {
        /** Termux isn't installed. */
        NOT_INSTALLED,

        /** Termux is installed, but Wave Pool may not run commands in it yet. */
        NEEDS_PERMISSION,
        READY,
    }

    fun readiness(): Readiness = when {
        !bridge.installed() -> Readiness.NOT_INSTALLED
        !bridge.permitted() -> Readiness.NEEDS_PERMISSION
        else -> Readiness.READY
    }

    /** The install steps, in order: each may take minutes (downloads). */
    val installSteps = listOf(TermuxScript.INSTALL_LINUX, TermuxScript.INSTALL_OPENCODE, TermuxScript.MAKE_WORKSPACE)

    /** Runs [installSteps], telling [onStep] which one runs; why it stopped, or null when all went through. */
    suspend fun install(onStep: (TermuxScript) -> Unit = {}): String? = lock.withLock {
        for (step in installSteps) {
            onStep(step)
            val stdin = if (step == TermuxScript.MAKE_WORKSPACE) OpenCodePermissions.RECOMMENDED_JSON else null
            val result = bridge.run(step, stdin)
            if (!result.ok) return "${step.label} didn’t work: ${result.failure()}"
        }
        null
    }

    /** Runs one install step (#154 runs them one by one to show progress and retry from a failed one); why it failed, or null. */
    suspend fun runStep(step: TermuxScript): String? = lock.withLock {
        val stdin = if (step == TermuxScript.MAKE_WORKSPACE) OpenCodePermissions.RECOMMENDED_JSON else null
        val result = bridge.run(step, stdin)
        if (result.ok) null else "${step.label} didn’t work: ${result.failure()}"
    }

    /** A new server password, for [startServer] and [addHost]. */
    fun password(): String = newPassword()

    /** Starts OpenCode in Termux with [password] and waits until it answers; why it didn't, or null. */
    suspend fun startServer(password: String): String? = start(password)

    /** Checks the running server and saves it as the Termux host named [name] (the address is fixed: [TermuxLinux.URL]). */
    suspend fun addHost(password: String, name: String = "Termux"): ExecutionHosts.AddResult =
        hosts.add(ExecutionHosts.Setup(HostKind.TERMUX, name, url, TermuxLinux.WORKSPACE, password))

    /** Opens Termux for `opencode auth login`: OpenCode keeps the provider sign-in in Termux. */
    fun signIn() = bridge.openTerminal(TermuxScript.SIGN_IN)

    /** Starts OpenCode with a new password and adds it as a host named [name]. */
    suspend fun finish(name: String = "Termux"): ExecutionHosts.AddResult {
        val password = newPassword()
        start(password)?.let { return ExecutionHosts.AddResult.Failed(it) }
        return hosts.add(ExecutionHosts.Setup(HostKind.TERMUX, name, url, TermuxLinux.WORKSPACE, password))
    }

    /**
     * Starts host [hostId]'s server again with its saved password. With [onlyIfDown], does nothing while the server
     * answers, so a chat running there isn't cut off. Why it couldn't, or null.
     */
    suspend fun restart(hostId: String, onlyIfDown: Boolean = false): String? {
        if (readiness() != Readiness.READY) return "Wave Pool can’t run commands in Termux."
        val password = hosts.passwordOf(hostId) ?: return "This host has no saved password. Remove it and set up Termux again."
        if (onlyIfDown && answers(password)) return null
        return start(password)
    }

    /** Installs the latest OpenCode in Termux, then restarts host [hostId]'s server on it. */
    suspend fun update(hostId: String): String? {
        val result = lock.withLock { bridge.run(TermuxScript.INSTALL_OPENCODE) }
        if (!result.ok) return "${TermuxScript.INSTALL_OPENCODE.label} didn’t work: ${result.failure()}"
        return restart(hostId)
    }

    private suspend fun start(password: String): String? = lock.withLock {
        val result = bridge.run(TermuxScript.START_SERVER, password + "\n")
        if (!result.ok) return "${TermuxScript.START_SERVER.label} didn’t work: ${result.failure()}"
        var waited = 0L
        while (waited < waitMillis) {
            if (answers(password)) return null
            delay(pollMillis)
            waited += pollMillis
        }
        "OpenCode didn’t start in Termux within ${waitMillis / 1000} seconds. Its log is ${TermuxLinux.LOG_FILE} in the " +
            "${TermuxLinux.CONTAINER} Linux."
    }

    private suspend fun answers(password: String): Boolean = try {
        OpenCodeApi(url, http) { password }.version().isNotBlank()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    companion object {
        /** 32 random bytes as hex: the server password, never shown or typed. */
        fun randomPassword(): String {
            val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }
    }
}
