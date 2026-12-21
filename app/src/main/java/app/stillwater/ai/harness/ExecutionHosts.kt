package app.stillwater.ai.harness

import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.harness.opencode.OpenCodeAdapter
import app.stillwater.ai.harness.opencode.OpenCodeApi
import app.stillwater.ai.harness.opencode.OpenCodeHost
import app.stillwater.ai.harness.remote.PinnedTls
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.useAiKey
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * The hosts set up on this device (#78 paired desktop or homelab, #77 Termux on this phone), kept in `ai_hosts` and
 * registered in [registry] as [OpenCodeHost]s while they exist. Removing one (or deleting all AI data) unregisters it,
 * forgets its sessions and moves the sandboxes and chats that ran there back to This phone.
 */
class ExecutionHosts(
    private val dao: HarnessDao,
    private val aiDao: AiDao,
    private val sandboxes: Sandboxes,
    private val keys: AiKeyStore,
    private val registry: HarnessRegistry,
    private val http: OkHttpClient,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Starts a Termux host's server when it isn't answering (#77), returning why it couldn't; null where Wave Pool
     * can't run commands in Termux.
     */
    private val startTermux: (suspend (hostId: String) -> String?)? = null,
) {
    private val registered = mutableSetOf<String>()

    init {
        registry.register(OpenCodeAdapter)
    }

    fun observe(): Flow<List<ExecutionHostEntity>> = dao.observeHosts()

    /**
     * Resolves a chat's target against the hosts saved now: the registry is brought in step with the table first, so
     * a host added or removed a moment ago counts.
     */
    suspend fun resolve(target: ExecutionTarget, settings: app.stillwater.ai.sandbox.SandboxSettings): HarnessResolution {
        val hosts = dao.hosts()
        sync(hosts)
        val first = registry.resolve(target, settings)
        val start = startTermux ?: return first
        if (first !is HarnessResolution.Unavailable || first.reason != UnavailableReason.HOST_UNREACHABLE) return first
        if (hosts.none { it.id == target.hostId && it.kind == HostKind.TERMUX.name }) return first
        // Android stops Termux in the background now and then: start OpenCode again once, then look again.
        val failed = start(target.hostId) ?: return registry.resolve(target, settings)
        return first.copy(message = "${first.message} Starting it in Termux didn’t work: $failed")
    }

    /**
     * Saved host [id] as an [OpenCodeHost] with its password and (for a paired computer) its pinned TLS client, for
     * the owner's terminal there (#153); null when no host has that id.
     */
    suspend fun openCodeHost(id: String): OpenCodeHost? = dao.host(id)?.let { runCatching { hostOf(it) }.getOrNull() }

    /** Host [id]'s server password, for starting its server again (#77). */
    suspend fun passwordOf(id: String): String? =
        dao.host(id)?.passwordCipher?.let { useAiKey { keys.decrypt(it, keyId(id)) } }

    /** Registers [hosts] and unregisters any host registered before that isn't among them. */
    fun sync(hosts: List<ExecutionHostEntity>) = synchronized(registered) {
        val ids = hosts.map { it.id }.toSet()
        (registered - ids).forEach(registry::unregisterHost)
        registered.retainAll(ids)
        hosts.forEach { entity ->
            runCatching { hostOf(entity) }.getOrNull()?.let {
                registry.register(it)
                registered += entity.id
            }
        }
    }

    /** What the owner fills in to add a host. */
    data class Setup(
        val kind: HostKind,
        val name: String,
        val url: String,
        val workspaceRoot: String,
        val password: String,
        /** The certificate fingerprint the owner confirmed; required for [HostKind.REMOTE], none for [HostKind.TERMUX]. */
        val fingerprint: String? = null,
    )

    sealed interface AddResult {
        data class Added(val id: String, val version: String) : AddResult
        data class Failed(val message: String) : AddResult
    }

    /**
     * Checks [setup] and the server it points at, and saves the host only when the server answers as an OpenCode
     * version Wave Pool supports, demands its password and enforces at least the rules every sandbox needs.
     */
    suspend fun add(setup: Setup): AddResult {
        problem(setup)?.let { return AddResult.Failed(it) }
        val id = "host-" + UUID.randomUUID().toString().take(8)
        val fingerprint = setup.fingerprint?.let(PinnedTls::normalize)
        val host = try {
            build(id, setup.kind, setup.name.trim(), setup.url.trim(), setup.workspaceRoot.trim(), fingerprint) { setup.password }
        } catch (e: IllegalArgumentException) {
            return AddResult.Failed(e.message ?: "Check the address and folder.")
        }
        val capabilities = when (val probe = safeProbe(host)) {
            is HostProbe.Unreachable -> return AddResult.Failed("${host.displayName} can’t be reached: ${probe.reason}")
            is HostProbe.Reachable -> probe.capabilities
        }
        val version = capabilities.harnesses[OpenCodeAdapter.ID].orEmpty()
        if (!OpenCodeAdapter.supportsVersion(version)) {
            return AddResult.Failed("OpenCode didn’t report its version.")
        }
        val missing = BASELINE - capabilities.enforces
        if (missing.isNotEmpty()) {
            return AddResult.Failed(
                "OpenCode on ${host.displayName} doesn’t enforce ${missing.joinToString { HarnessRegistry.describe(it) }}. " +
                    "Use the recommended opencode.json from the setup guide.",
            )
        }
        val cipher = useAiKey { keys.encrypt(setup.password, keyId(id)) }
        dao.saveHost(
            ExecutionHostEntity(id, setup.kind.name, host.displayName, host.api.base.toString(), host.workspaceRoot, fingerprint, cipher, clock()),
        )
        return AddResult.Added(id, version)
    }

    /** Why [setup] can't be used, before anything is sent; null when it can. */
    fun problem(setup: Setup): String? {
        if (setup.name.isBlank()) return "Give the host a name."
        if (setup.password.isBlank()) return "Enter the OpenCode server password (OPENCODE_SERVER_PASSWORD)."
        val url = setup.url.trim().toHttpUrlOrNull() ?: return "Enter the address, e.g. https://homelab.local:4096."
        val root = setup.workspaceRoot.trim()
        if (!root.startsWith("/") || ".." in root.split('/')) return "Enter the workspace as an absolute folder, e.g. /home/you/wavepool."
        return when (setup.kind) {
            HostKind.REMOTE -> when {
                !url.isHttps -> "Use https:// for a host on another machine."
                setup.fingerprint?.let(PinnedTls::normalize) == null -> "Confirm the host’s certificate fingerprint (SHA-256)."
                else -> null
            }
            HostKind.TERMUX -> if (url.host !in OpenCodeApi.LOCAL_HOSTS) "Termux runs on this phone: use http://127.0.0.1 and its port." else null
            HostKind.ANDROID -> "This phone is always set up."
        }
    }

    /** The certificate [url] presents, to show the owner before pairing (#78). */
    suspend fun presentedFingerprint(url: String): String = PinnedTls.presentedFingerprint(http, url)

    /** Probes host [id] again (Settings → Check). */
    suspend fun check(id: String): HostProbe = registry.discover(id)

    /** Removes host [id]: its password, its sessions and every sandbox and chat that ran there go back to This phone. */
    suspend fun remove(id: String) {
        dao.forgetSessionsOn(id)
        sandboxes.clearExecutionHost(id)
        aiDao.clearChatExecutionHost(id)
        dao.deleteHost(id)
        synchronized(registered) {
            registry.unregisterHost(id)
            registered -= id
        }
    }

    private fun hostOf(entity: ExecutionHostEntity): OpenCodeHost {
        val kind = HostKind.valueOf(entity.kind)
        val cipher = entity.passwordCipher
        return build(entity.id, kind, entity.name, entity.url, entity.workspaceRoot, entity.fingerprint) {
            cipher?.let { useAiKey { keys.decrypt(it, keyId(entity.id)) } }
        }
    }

    private fun build(
        id: String, kind: HostKind, name: String, url: String, root: String, fingerprint: String?, password: suspend () -> String?,
    ): OpenCodeHost {
        val client = if (fingerprint != null) PinnedTls.client(http, fingerprint) else http
        return OpenCodeHost(id, kind, name, OpenCodeApi(url, client, password), root, fingerprint)
    }

    private suspend fun safeProbe(host: ExecutionHost): HostProbe = try {
        host.probe()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HostProbe.Unreachable(e.message ?: e.javaClass.simpleName)
    }

    companion object {
        const val BUILT_IN_LABEL = "This phone · Wave Pool assistant"

        /** What every sandbox needs (one with Network on); stricter sandboxes need more, checked again for each chat. */
        val BASELINE = setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY)

        fun keyId(hostId: String) = "host:$hostId"

        /** The choices for a sandbox's or chat's **Runs on**: This phone first, then every host with its harness. */
        fun choices(hosts: List<ExecutionHostEntity>): List<Pair<ExecutionTarget, String>> =
            listOf(ExecutionTarget.BUILT_IN to BUILT_IN_LABEL) +
                hosts.map { ExecutionTarget(it.id, OpenCodeAdapter.ID) to "${it.name} · ${OpenCodeAdapter.displayName}" }

        /** [target]'s label among [hosts]; a host that was removed or a harness it doesn't run is named as such. */
        fun labelOf(target: ExecutionTarget, hosts: List<ExecutionHostEntity>): String =
            choices(hosts).firstOrNull { it.first == target }?.second
                ?: hosts.firstOrNull { it.id == target.hostId }?.let { "${it.name} · ${target.harnessId}" }
                ?: "Removed host"
    }
}
