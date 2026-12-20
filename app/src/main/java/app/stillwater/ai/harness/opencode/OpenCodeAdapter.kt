package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.ExecutionHost
import app.stillwater.ai.harness.HarnessAdapter
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessStart
import app.stillwater.ai.harness.HostCapabilities
import app.stillwater.ai.harness.HostIdentity
import app.stillwater.ai.harness.HostKind
import app.stillwater.ai.harness.HostProbe
import app.stillwater.ai.harness.ProtocolRange
import app.stillwater.ai.harness.SandboxEnforcement
import app.stillwater.ai.harness.SessionRequest

/**
 * A machine running `opencode serve` (#75): a paired desktop or homelab server over pinned HTTPS (#78), or this
 * device through Termux on 127.0.0.1 (#77). Sandboxes get folders under [workspaceRoot] on that machine.
 *
 * The probe reports only what the server's own config enforces for [workspaceRoot] ([OpenCodePermissions]); a server
 * that answers without its password is treated as unreachable, because anything on its network (or, for Termux,
 * any app on the device) could drive it.
 */
class OpenCodeHost(
    override val id: String,
    override val kind: HostKind,
    override val displayName: String,
    val api: OpenCodeApi,
    val workspaceRoot: String,
    override val pinnedFingerprint: String? = null,
) : ExecutionHost {
    init {
        require(kind != HostKind.ANDROID) { "The built-in host runs the native harness" }
        require(workspaceRoot.startsWith("/") && ".." !in workspaceRoot.split('/')) { "The workspace folder must be an absolute path" }
    }

    override fun workingDirFor(sandboxId: String): String {
        val folder = sandboxId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifEmpty { "sandbox" }
        return workspaceRoot.trimEnd('/') + "/" + folder
    }

    /** What [OpenCodeApi.missingOperations] found for the version last seen: re-read when the version changes. */
    @Volatile private var apiChecked: Map<String, List<String>> = emptyMap()

    override suspend fun probe(): HostProbe {
        val version = api.version()
        if (!api.requiresPassword()) {
            return HostProbe.Unreachable("OpenCode answers without a password. Start it with OPENCODE_SERVER_PASSWORD set.")
        }
        val missing = apiChecked[version] ?: api.missingOperations().also { apiChecked = mapOf(version to it) }
        if (missing.isNotEmpty()) {
            return HostProbe.Unreachable(
                "OpenCode $version doesn’t have what Wave Pool uses (${missing.take(3).joinToString()}" +
                    "${if (missing.size > 3) " and ${missing.size - 3} more" else ""}). Update OpenCode.",
            )
        }
        val rules = api.agentRules(workspaceRoot)
        return HostProbe.Reachable(
            HostCapabilities(
                identity = HostIdentity(id, pinnedFingerprint), // the pinned client refuses any other certificate
                hostVersion = version,
                protocol = OpenCodeAdapter.PROTOCOL,
                harnesses = mapOf(OpenCodeAdapter.ID to version),
                enforces = OpenCodePermissions.enforced(rules),
            ),
        )
    }
}

/**
 * OpenCode through its HTTP server (#75). Each Wave Pool chat gets one OpenCode session in its sandbox's folder on the
 * host. OpenCode keeps its own tools, model and provider sign-in (on the host); Wave Pool answers every permission
 * request through the chat's approval card and stops the session if a tool runs without one (`HarnessRun`).
 *
 * Before starting a session the adapter reads the folder's effective permission rules again and refuses when they are
 * weaker than the sandbox needs: the host's probe looked at the workspace folder, and a sandbox folder can carry its
 * own `opencode.json`.
 */
object OpenCodeAdapter : HarnessAdapter {
    const val ID = "opencode"
    override val id = ID
    override val displayName = "OpenCode"

    /** OpenCode's v2 HTTP API (`/api/...`), the one this adapter speaks. */
    val PROTOCOL = ProtocolRange.exactly(2, 0)
    override val protocol = PROTOCOL
    override val hostKinds = setOf(HostKind.TERMUX, HostKind.REMOTE)

    /**
     * Any version that reports one: whether a server speaks the API this adapter needs is detected from its OpenAPI
     * document when it's probed ([OpenCodeApi.missingOperations]), not from its version number.
     */
    override fun supportsVersion(version: String) = version.isNotBlank()

    override suspend fun start(host: ExecutionHost, request: SessionRequest): HarnessStart =
        open(host, request, create = true) { api -> api.createSession(request.workingDir) }

    override suspend fun attach(host: ExecutionHost, sessionId: String, request: SessionRequest): HarnessStart =
        open(host, request) { api ->
            if (!api.sessionExists(sessionId)) throw OpenCodeException("OpenCode no longer has this chat’s session.")
            sessionId
        }

    /** Checks the folder's permission rules against the sandbox, then gets a session id from [session]. */
    private suspend fun open(
        host: ExecutionHost,
        request: SessionRequest,
        create: Boolean = false,
        session: suspend (OpenCodeApi) -> String,
    ): HarnessStart {
        val opencode = host as? OpenCodeHost ?: return HarnessStart.Refused("${host.displayName} isn’t an OpenCode host.")
        return try {
            if (create) opencode.api.ensureFolder(opencode.workspaceRoot, request.workingDir)
            val rules = opencode.api.agentRules(request.workingDir)
            val problems = OpenCodePermissions.boundaryProblems(rules)
            val missing = SandboxEnforcement.required(request.settings) - OpenCodePermissions.enforced(rules)
            if (problems.isNotEmpty() || missing.isNotEmpty()) {
                val why = problems.ifEmpty { missing.sortedBy { it.ordinal }.map { HarnessRegistry.describe(it) } }
                HarnessStart.Refused(
                    "OpenCode’s permission settings for ${request.workingDir} are weaker than this sandbox needs: ${why.joinToString("; ")}.",
                )
            } else {
                HarnessStart.Started(OpenCodeSession(opencode.api, session(opencode.api), request.workingDir))
            }
        } catch (e: OpenCodeException) {
            HarnessStart.Refused(e.message ?: "OpenCode can’t be reached.")
        }
    }
}
