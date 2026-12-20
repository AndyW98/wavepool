package app.stillwater.ai.terminal

import app.stillwater.ai.agent.ExecutionTarget
import java.io.File

/** Which host a user terminal runs on. Only the built-in host has a shell backend in this slice (#105). */
data class TerminalTarget(
    val hostId: String = TerminalAccess.BUILT_IN_HOST_ID,
    val hostName: String = TerminalAccess.BUILT_IN_HOST_NAME,
    val sandboxId: String,
    /**
     * The starting folder when a caller chose one (for example an active worktree, #91); the sandbox folder otherwise.
     * Validated and canonicalised by [TerminalAccess.resolveWorkingDir].
     */
    val workingDir: File? = null,
    /** Short title for the panel, e.g. the sandbox's name. */
    val label: String = "",
)

/**
 * What the owner is agreeing to when they open a terminal (#105): their own shell, not the assistant's tools.
 * A user terminal isn't a sandbox boundary and none of the sandbox's settings limit it.
 */
data class TerminalPermission(
    val ownerOperated: Boolean = true,
    /** Commands don't go through the assistant's approval cards. */
    val outsideAgentApprovals: Boolean = true,
    /** Commands aren't written to the agent's task log or the sandbox's activity log. */
    val outsideAgentTaskLog: Boolean = true,
    /** The sandbox's Run code, Network and library settings don't limit this shell. */
    val limitedBySandboxSettings: Boolean = false,
) {
    fun summary(): String = listOfNotNull(
        "Your own shell".takeIf { ownerOperated },
        "outside the assistant's approvals".takeIf { outsideAgentApprovals },
        "not in the agent's task log".takeIf { outsideAgentTaskLog },
        "not limited by sandbox settings".takeIf { !limitedBySandboxSettings },
    ).joinToString(" · ").replaceFirstChar { it.uppercase() }

    companion object {
        /** The only permission set a user terminal has (#105). */
        val OWNER = TerminalPermission()
    }
}

/** A terminal session's life. */
sealed interface TerminalState {
    /** No shell process. */
    data object Closed : TerminalState

    /** The shell is being started. */
    data object Starting : TerminalState

    /** The shell is running, independently of any assistant task. */
    data class Running(val pid: Long? = null) : TerminalState

    /** The shell ended with [code] (its exit status; started from a stop, this is the process's own code). */
    data class Exited(val code: Int) : TerminalState

    /** The shell couldn't be used: refused before starting, or failed while reading or writing. */
    data class Failed(val reason: String) : TerminalState

    /** The chosen host has no shell backend yet (remote hosts and Termux; see [TerminalAccess.NO_REMOTE]). */
    data class Unsupported(val reason: String) : TerminalState

    val active: Boolean get() = this is Starting || this is Running
}

/** Everything the panel states above a terminal: where it runs, what it may do, and how to reach it. */
data class TerminalInfo(
    val target: TerminalTarget,
    val sandboxName: String,
    val hostName: String,
    /** The resolved starting folder as text, or "—" when it can't be resolved. */
    val cwd: String,
    /** The resolved starting folder, passed to the shell; null when unavailable or the host is unsupported. */
    val workingDir: File?,
    val notice: String,
    val permission: TerminalPermission = TerminalPermission.OWNER,
    /** False for a host with no shell backend, or when the sandbox or folder is unavailable. */
    val supported: Boolean,
    /** Why the terminal can't start here; null when it can. */
    val refusal: String? = null,
)

/**
 * Pure policy and wording for the user terminal (#105): which hosts it can run on, where it starts, and what the
 * owner is told. No assistant tool consults this: the terminal is not an assistant capability.
 */
object TerminalAccess {
    /** The built-in Android host: the only host with a shell backend in this slice. */
    val BUILT_IN_HOST_ID: String = ExecutionTarget.BUILT_IN.hostId
    const val BUILT_IN_HOST_NAME = "This phone"

    /** Shown in the panel and matching the issue's wording: the owner's shell, not the assistant's. */
    const val NOTICE = "This terminal is yours: commands run outside the agent's approvals and aren't in the agent's task log."

    /** The short note above the start button. */
    const val LOCAL_NOTE = "Runs on this phone. Not part of the agent's approvals."

    /** The honest limit of this slice: no remote SSH or Termux host terminal yet. */
    const val NO_REMOTE = "Remote and Termux host terminals aren't available yet."

    /** Whether [hostId] has a shell backend. Only the built-in host does; a remote host never falls back to this phone. */
    fun supportsHost(hostId: String): Boolean = hostId == BUILT_IN_HOST_ID

    /** Why a chosen host can't open a terminal yet. Never a silent fallback to this phone. */
    fun unsupported(hostName: String): String =
        "${hostName.ifBlank { "That host" }} has no terminal in Wave Pool yet. $NO_REMOTE Use This phone instead."

    /**
     * The starting folder for a sandbox's terminal: the sandbox folder, or the active worktree [workingDirOverride]
     * when one was chosen (#91). Both are canonicalised and must be existing folders; anything else is refused rather
     * than guessed. The terminal is owner-operated, so this only chooses where the shell starts.
     */
    fun resolveWorkingDir(sandboxFolder: File?, workingDirOverride: File?): File? {
        val sandbox = sandboxFolder?.let { runCatching { it.canonicalFile }.getOrNull() } ?: return null
        if (!sandbox.isDirectory) return null
        if (workingDirOverride == null) return sandbox
        val dir = runCatching { workingDirOverride.canonicalFile }.getOrNull() ?: return null
        val insideSandbox = dir == sandbox || dir.path.startsWith(sandbox.path + File.separator)
        return dir.takeIf { it.isDirectory && insideSandbox }
    }

    /** The header text for a terminal: host, sandbox, folder, connection and permissions. */
    fun notice(sandboxName: String, host: String, cwd: String): String = buildString {
        appendLine(NOTICE)
        append("Host: ").append(host.ifBlank { BUILT_IN_HOST_NAME })
        append(" · Sandbox: ").append(sandboxName.ifBlank { "?" })
        append(" · Folder: ").append(cwd.ifBlank { "—" })
        appendLine()
        append("Connection: built into Wave Pool on this phone (no remote connection). Permissions: ")
        append(TerminalPermission.OWNER.summary())
        append('.')
    }

    /** Describes [target] from what the database says about its sandbox. Pure: the manager passes name and folder. */
    fun info(target: TerminalTarget, sandboxName: String, sandboxFolder: File?): TerminalInfo {
        val hostName = target.hostName.ifBlank {
            if (supportsHost(target.hostId)) BUILT_IN_HOST_NAME else target.hostId
        }
        val supported = supportsHost(target.hostId)
        val dir = if (supported) resolveWorkingDir(sandboxFolder, target.workingDir) else null
        val refusal = when {
            !supported -> unsupported(hostName)
            sandboxFolder == null -> "This sandbox's folder isn't available. It may have been deleted."
            dir == null && target.workingDir != null -> "The chosen folder isn't available: ${target.workingDir.path}"
            dir == null -> "This sandbox's folder isn't available. It may have been deleted."
            else -> null
        }
        val cwd = dir?.path ?: sandboxFolder?.path ?: "—"
        return TerminalInfo(
            target = target,
            sandboxName = sandboxName.ifBlank { "?" },
            hostName = hostName,
            cwd = cwd,
            workingDir = dir,
            notice = notice(sandboxName, hostName, cwd),
            supported = supported && dir != null,
            refusal = refusal,
        )
    }
}

/** Top-level name matching the issue's `terminalNotice(sandboxName, host, cwd)`. */
fun terminalNotice(sandboxName: String, host: String, cwd: String): String =
    TerminalAccess.notice(sandboxName, host, cwd)
