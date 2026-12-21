package app.stillwater.ai.harness.termux

import app.stillwater.ai.harness.ExecutionHosts
import app.stillwater.ai.harness.HostKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One step of setting up Termux after the one-time bootstrap (#154), in order. */
enum class TermuxStep(val label: String) {
    INSTALL_LINUX("Install Linux (Debian) in Termux"),
    INSTALL_OPENCODE("Install Node.js and OpenCode"),
    MAKE_WORKSPACE("Make the workspace folder"),
    START("Start OpenCode"),
    VERIFY("Check the connection"),
}

enum class StepState { PENDING, RUNNING, DONE, FAILED }

/** Where the automatic Termux setup is: each step's state, why it stopped, and the host once it's added. */
data class TermuxProgress(
    val steps: Map<TermuxStep, StepState> = TermuxStep.entries.associateWith { StepState.PENDING },
    val error: String? = null,
    val hostId: String? = null,
    val version: String? = null,
    /** True from [TermuxOnboarding.start] until the run stops, between steps too. */
    val running: Boolean = false,
) {
    val failed: Boolean get() = error != null && !running
    val done: Boolean get() = hostId != null
    val started: Boolean get() = steps.values.any { it != StepState.PENDING }
}

/**
 * Settings → AI → Hosts → **Add host** → Termux on this phone (#154): after the one-time bootstrap (Termux's
 * `allow-external-apps` and Android's "Run commands in Termux" permission), installs, makes the workspace, starts
 * OpenCode on its fixed address and checks the connection, step by step, with Retry from the step that failed.
 * Every command is one of the fixed [TermuxScript]s. Runs on the app scope, so leaving Settings doesn't stop it.
 */
class TermuxOnboarding(private val setup: TermuxSetup, private val scope: CoroutineScope) {
    private val _progress = MutableStateFlow(TermuxProgress())
    val progress: StateFlow<TermuxProgress> = _progress.asStateFlow()
    private var job: Job? = null
    private var password: String? = null

    fun readiness(): TermuxSetup.Readiness = setup.readiness()

    /** Starts the steps, or carries on from the one that failed. Does nothing while running or once done. */
    @Synchronized
    fun start(name: String = "Termux") {
        val now = _progress.value
        if (now.running || now.done || job?.isActive == true) return
        _progress.value = now.copy(running = true, error = null)
        job = scope.launch { run(name) }
    }

    /** Same as [start]: from the failed step. */
    fun retry(name: String = "Termux") = start(name)

    /** Forgets a finished or failed run, so Add host starts afresh. */
    @Synchronized
    fun reset() {
        if (job?.isActive == true) return
        _progress.value = TermuxProgress()
        password = null
    }

    /** Opens Termux for `opencode auth login`. */
    fun signIn() = setup.signIn()

    /** After signing in: restarts the new host's server so OpenCode uses the sign-in. */
    suspend fun restartAfterSignIn(): String? = _progress.value.hostId?.let { setup.restart(it) }

    private suspend fun run(name: String) {
        _progress.value = _progress.value.copy(error = null, running = true)
        try {
            runSteps(name)
        } finally {
            _progress.value = _progress.value.copy(running = false)
        }
    }

    private suspend fun runSteps(name: String) {
        for (step in TermuxStep.entries) {
            if (_progress.value.steps[step] == StepState.DONE) continue
            mark(step, StepState.RUNNING)
            val error = when (step) {
                TermuxStep.INSTALL_LINUX -> setup.runStep(TermuxScript.INSTALL_LINUX)
                TermuxStep.INSTALL_OPENCODE -> setup.runStep(TermuxScript.INSTALL_OPENCODE)
                TermuxStep.MAKE_WORKSPACE -> setup.runStep(TermuxScript.MAKE_WORKSPACE)
                TermuxStep.START -> setup.startServer(password ?: setup.password().also { password = it })
                TermuxStep.VERIFY -> when (val added = setup.addHost(checkNotNull(password), name)) {
                    is ExecutionHosts.AddResult.Added -> {
                        // Done and the host together, so nothing sees a host with the check still running.
                        _progress.value = _progress.value.copy(
                            steps = _progress.value.steps + (step to StepState.DONE), hostId = added.id, version = added.version,
                        )
                        null
                    }
                    is ExecutionHosts.AddResult.Failed -> added.message
                }
            }
            if (error != null) {
                // A failed check may mean the server stopped: start it again on Retry.
                if (step == TermuxStep.VERIFY) mark(TermuxStep.START, StepState.PENDING)
                mark(step, StepState.FAILED)
                _progress.value = _progress.value.copy(error = error)
                return
            }
            mark(step, StepState.DONE)
        }
    }

    private fun mark(step: TermuxStep, state: StepState) {
        _progress.value = _progress.value.copy(steps = _progress.value.steps + (step to state))
    }

    companion object {
        /**
         * Which kind Add host starts on (#154): Termux on this phone when Termux is installed and isn't a host yet,
         * otherwise another computer. Either can still be chosen.
         */
        fun defaultKind(termuxInstalled: Boolean, hasTermuxHost: Boolean): HostKind =
            if (termuxInstalled && !hasTermuxHost) HostKind.TERMUX else HostKind.REMOTE
    }
}
