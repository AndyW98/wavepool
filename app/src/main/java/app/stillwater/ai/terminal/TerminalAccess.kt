package app.stillwater.ai.terminal

import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.harness.HostKind
import java.io.File

/**
 * Where a user terminal runs: This phone (the phone shell, #105) or the sandbox's OpenCode host, Termux or a paired
 * computer (a PTY there, #153).
 */
data class TerminalTarget(
    val hostId: String = TerminalAccess.BUILT_IN_HOST_ID,
    val hostName: String = TerminalAccess.BUILT_IN_HOST_NAME,
    val sandboxId: String,
    /**
     * The starting folder when a caller chose one (for example an active worktree, #91); the sandbox folder otherwise.
     * This phone only: validated and canonicalised by [TerminalAccess.resolveWorkingDir].
     */
    val workingDir: File? = null,
    /** #164: on an OpenCode host, the chat's worktree inside the sandbox's folder there, e.g. `.worktrees/<chatId>`. */
    val hostWorktree: String? = null,
    /** Short title for the panel, e.g. the sandbox's name. */
    val label: String = "",
    /** The saved host's kind for a host other than This phone; null when no saved host has [hostId] (removed). */
    val hostKind: HostKind? = null,
) {
    /** Where the shell starts on a host whose folder for the sandbox is [sandboxFolder]. */
    fun hostFolder(sandboxFolder: String): String =
        hostWorktree?.takeIf(app.stillwater.ai.worktree.WorktreeRules::validStoredPath)?.let { "$sandboxFolder/$it" } ?: sandboxFolder

    /** The host's kind: [HostKind.ANDROID] for This phone, null for a host that isn't saved any more. */
    val kind: HostKind? get() = if (hostId == TerminalAccess.BUILT_IN_HOST_ID) HostKind.ANDROID else hostKind
}

/** What the terminal needs to know about an OpenCode host (#153): where the sandbox's folder is and how it's reached. */
data class TerminalHost(
    val kind: HostKind,
    val name: String,
    /** The sandbox's folder on the host, where the shell starts. */
    val folder: String,
    /** How Wave Pool reaches it, for the panel header. */
    val connection: String,
)

/** Whether a sandbox's or chat's host can open a terminal, and what to call it (#153). */
data class TerminalAvailability(
    val available: Boolean,
    /** What the terminal is, e.g. "Phone shell (sh)". */
    val title: String,
    /** One line under the action: what it connects to, or why it can't. */
    val detail: String,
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

    /** The connection to a host's shell dropped and is being made again (try [attempt] of [of]). */
    data class Reconnecting(val attempt: Int, val of: Int) : TerminalState

    /** The shell ended with [code] (its exit status; started from a stop, this is the process's own code). */
    data class Exited(val code: Int) : TerminalState

    /** The shell couldn't be used: refused before starting, or failed while reading or writing. */
    data class Failed(val reason: String) : TerminalState

    /** The chosen host can't give a shell ([TerminalAccess.availability] says why). */
    data class Unsupported(val reason: String) : TerminalState

    val active: Boolean get() = this is Starting || this is Running || this is Reconnecting
}

/** Everything the panel states above a terminal: where it runs, what it may do, and how to reach it. */
data class TerminalInfo(
    val target: TerminalTarget,
    val sandboxName: String,
    val hostName: String,
    /** The resolved starting folder as text (on the host for an OpenCode host), or "—" when it can't be resolved. */
    val cwd: String,
    /** This phone only: the resolved starting folder, passed to the shell; null otherwise or when unavailable. */
    val workingDir: File?,
    val notice: String,
    val permission: TerminalPermission = TerminalPermission.OWNER,
    /** False for a host that can't give a shell, or when the sandbox or folder is unavailable. */
    val supported: Boolean,
    /** Why the terminal can't start here; null when it can. */
    val refusal: String? = null,
    /** What the shell is and where: "Phone shell (sh)", "Termux shell", "Shell on Homelab". */
    val title: String = TerminalAccess.PHONE_SHELL_TITLE,
    /** How Wave Pool reaches the shell. */
    val connection: String = TerminalAccess.PHONE_CONNECTION,
)

/**
 * Pure policy and wording for the user terminal (#105, #153): which hosts it can run on, where it starts, and what the
 * owner is told. No assistant tool consults this: the terminal is not an assistant capability.
 *
 * This phone gets the phone shell: Android's `/system/bin/sh` in the sandbox folder, named as such and never called
 * Bash or Termux. Termux and paired computers get a real terminal (a PTY) from their OpenCode server, in the sandbox's
 * folder there. A host that isn't saved any more has no terminal; nothing falls back to this phone.
 */
object TerminalAccess {
    /** The built-in Android host. */
    val BUILT_IN_HOST_ID: String = ExecutionTarget.BUILT_IN.hostId
    const val BUILT_IN_HOST_NAME = "This phone"

    /** Shown in the panel and matching the issue's wording: the owner's shell, not the assistant's. */
    const val NOTICE = "This terminal is yours: commands run outside the agent's approvals and aren't in the agent's task log."

    const val PHONE_SHELL_TITLE = "Phone shell (sh)"

    /** What the phone shell is, said plainly (#153): not the owner's Termux environment and not Bash. */
    const val PHONE_SHELL_NOTE =
        "Android's own sh on this phone, in the sandbox folder. Not your Termux environment and not Bash: a plain " +
            "shell with no prompt, colours or Ctrl-C."
    const val PHONE_CONNECTION = "Inside Wave Pool on this phone (no network)"
    const val TERMUX_SHELL_TITLE = "Termux shell"
    const val TERMUX_NOTE = "Bash in Wave Pool's Linux in Termux, in this sandbox's folder there."

    /** Why a removed host has no terminal. */
    const val REMOVED_HOST =
        "This sandbox runs on a host that isn't set up any more, so there's no shell to connect to. Choose another " +
            "host under Runs on."

    /** Whether the target's host can give a shell: This phone, Termux and paired computers; not a removed host. */
    fun supports(target: TerminalTarget): Boolean = target.kind != null

    /** Whether [hostId] is This phone, whose phone shell [LocalShellTerminalBackend] runs. */
    fun isPhone(hostId: String): Boolean = hostId == BUILT_IN_HOST_ID

    /** What the terminal for a host of [kind] (null: removed) named [hostName] is, or why there's none. */
    fun availability(kind: HostKind?, hostName: String): TerminalAvailability = when (kind) {
        HostKind.ANDROID -> TerminalAvailability(true, PHONE_SHELL_TITLE, PHONE_SHELL_NOTE)
        HostKind.TERMUX -> TerminalAvailability(true, TERMUX_SHELL_TITLE, TERMUX_NOTE)
        HostKind.REMOTE -> TerminalAvailability(
            true, "Shell on ${hostName.ifBlank { "your computer" }}",
            "Your login shell on ${hostName.ifBlank { "that computer" }}, in this sandbox's folder there.",
        )
        null -> TerminalAvailability(false, "No terminal", REMOVED_HOST)
    }

    /** [availability] for a sandbox or chat running on [hostId], given the saved hosts' kinds and names. */
    fun availability(hostId: String, hosts: Map<String, Pair<HostKind, String>>): TerminalAvailability {
        if (isPhone(hostId)) return availability(HostKind.ANDROID, BUILT_IN_HOST_NAME)
        val host = hosts[hostId]
        return availability(host?.first, host?.second.orEmpty())
    }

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
    fun notice(sandboxName: String, host: String, cwd: String, connection: String = PHONE_CONNECTION): String = buildString {
        appendLine(NOTICE)
        append("Host: ").append(host.ifBlank { BUILT_IN_HOST_NAME })
        append(" · Sandbox: ").append(sandboxName.ifBlank { "?" })
        append(" · Folder: ").append(cwd.ifBlank { "—" })
        appendLine()
        append("Connection: ").append(connection).append(". Permissions: ")
        append(TerminalPermission.OWNER.summary())
        append('.')
    }

    /**
     * Describes [target] from what the database says about its sandbox ([sandboxFolder], on this phone) and, for an
     * OpenCode host, the [host] (null when it isn't saved any more). Pure: the manager looks both up.
     */
    fun info(target: TerminalTarget, sandboxName: String, sandboxFolder: File?, host: TerminalHost? = null): TerminalInfo {
        val kind = target.kind
        val hostName = target.hostName.ifBlank { host?.name ?: if (isPhone(target.hostId)) BUILT_IN_HOST_NAME else target.hostId }
        val availability = availability(kind, hostName)
        if (kind == HostKind.ANDROID) {
            val dir = resolveWorkingDir(sandboxFolder, target.workingDir)
            val refusal = when {
                sandboxFolder == null -> "This sandbox's folder isn't available. It may have been deleted."
                dir == null && target.workingDir != null -> "The chosen folder isn't available: ${target.workingDir.path}"
                dir == null -> "This sandbox's folder isn't available. It may have been deleted."
                else -> null
            }
            val cwd = dir?.path ?: sandboxFolder?.path ?: "—"
            return TerminalInfo(
                target = target, sandboxName = sandboxName.ifBlank { "?" }, hostName = hostName, cwd = cwd,
                workingDir = dir, notice = notice(sandboxName, hostName, cwd), supported = dir != null, refusal = refusal,
                title = availability.title, connection = PHONE_CONNECTION,
            )
        }
        val refusal = if (kind == null || host == null) REMOVED_HOST else null
        val cwd = host?.folder?.let(target::hostFolder) ?: "—"
        val connection = host?.connection ?: "—"
        return TerminalInfo(
            target = target, sandboxName = sandboxName.ifBlank { "?" }, hostName = hostName, cwd = cwd, workingDir = null,
            notice = notice(sandboxName, hostName, cwd, connection), supported = refusal == null, refusal = refusal,
            title = availability.title, connection = connection,
        )
    }
}

/** Top-level name matching the issue's `terminalNotice(sandboxName, host, cwd)`. */
fun terminalNotice(sandboxName: String, host: String, cwd: String): String =
    TerminalAccess.notice(sandboxName, host, cwd)
