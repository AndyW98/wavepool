package app.stillwater.ai.harness

import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.sandbox.SandboxSettings
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** Why a chat's execution target can't be used. */
enum class UnavailableReason {
    AI_OFF,
    UNKNOWN_HOST,
    UNKNOWN_HARNESS,
    HARNESS_NOT_SUPPORTED_ON_HOST,
    HOST_UNREACHABLE,
    IDENTITY_MISMATCH,
    HARNESS_NOT_INSTALLED,
    HARNESS_VERSION_UNSUPPORTED,
    PROTOCOL_UNSUPPORTED,
    POLICY_NOT_ENFORCEABLE,
}

/** What an [ExecutionTarget] resolves to: a concrete host and adapter, or why not. Never a silent fallback. */
sealed interface HarnessResolution {
    data class Available(
        val host: ExecutionHost,
        val adapter: HarnessAdapter,
        val capabilities: HostCapabilities,
        /** The protocol version both sides use. */
        val protocol: ProtocolVersion,
        /** The harness version the host reported. */
        val harnessVersion: String,
    ) : HarnessResolution

    /** [message] is shown to the owner as is. [missing] lists the constraints the host can't enforce, if that is why. */
    data class Unavailable(
        val reason: UnavailableReason,
        val message: String,
        val missing: Set<HostConstraint> = emptySet(),
    ) : HarnessResolution
}

/**
 * The execution hosts and harness adapters Wave Pool knows (built in, set up in Termux or paired). Always holds
 * the built-in [AndroidExecutionHost] and [NativeWavepoolHarness], the default target ([ExecutionTarget.BUILT_IN]);
 * they can't be removed. Later hosts and adapters are registered at runtime (a paired host, a Termux setup).
 */
class HarnessRegistry(
    hosts: List<ExecutionHost> = emptyList(),
    adapters: List<HarnessAdapter> = emptyList(),
    /** The AI master switch: nothing resolves while it is off. */
    private val aiEnabled: () -> Boolean = { true },
    androidHost: ExecutionHost = AndroidExecutionHost(),
) {
    private val hosts = ConcurrentHashMap<String, ExecutionHost>()
    private val adapters = ConcurrentHashMap<String, HarnessAdapter>()

    init {
        register(androidHost)
        register(NativeWavepoolHarness)
        hosts.forEach(::register)
        adapters.forEach(::register)
    }

    fun register(host: ExecutionHost) {
        check(host.id != ExecutionTarget.BUILT_IN.hostId || host.kind == HostKind.ANDROID) { "The built-in host id is reserved" }
        this.hosts[host.id] = host
    }

    fun register(adapter: HarnessAdapter) {
        check(adapter.id != NativeWavepoolHarness.id || adapter === NativeWavepoolHarness) { "The built-in harness id is reserved" }
        this.adapters[adapter.id] = adapter
    }

    /** Removes a host (an unpaired remote host, a removed Termux setup). The built-in host stays. */
    fun unregisterHost(id: String) {
        if (id != ExecutionTarget.BUILT_IN.hostId) hosts.remove(id)
    }

    fun unregisterAdapter(id: String) {
        if (id != NativeWavepoolHarness.id) adapters.remove(id)
    }

    fun host(id: String): ExecutionHost? = hosts[id]
    fun adapter(id: String): HarnessAdapter? = adapters[id]
    val allHosts: List<ExecutionHost> get() = hosts.values.sortedBy { it.id }
    val allAdapters: List<HarnessAdapter> get() = adapters.values.sortedBy { it.id }

    /** The default adapter: the built-in harness, which wraps the native Wave Pool tools (`AiAgent`). */
    val default: HarnessAdapter get() = NativeWavepoolHarness

    /** Probes [hostId]; an unknown host or a probe that throws is unreachable. */
    suspend fun discover(hostId: String): HostProbe {
        val host = hosts[hostId] ?: return HostProbe.Unreachable("unknown host")
        return safeProbe(host)
    }

    /**
     * Resolves [target] for a sandbox with [settings], checking in order: the master switch, the host and adapter
     * exist and fit together, the host answers as itself, the harness is installed in a supported version, the
     * protocol ranges overlap, and the host enforces every constraint the sandbox needs (fail closed).
     */
    suspend fun resolve(target: ExecutionTarget, settings: SandboxSettings): HarnessResolution {
        if (!aiEnabled()) return unavailable(UnavailableReason.AI_OFF, "The assistant is off.")
        val host = hosts[target.hostId]
            ?: return unavailable(UnavailableReason.UNKNOWN_HOST, "This chat’s execution host “${target.hostId}” isn’t set up on this device.")
        val adapter = adapters[target.harnessId]
            ?: return unavailable(UnavailableReason.UNKNOWN_HARNESS, "This chat’s harness “${target.harnessId}” isn’t available.")
        if (host.kind !in adapter.hostKinds) {
            return unavailable(UnavailableReason.HARNESS_NOT_SUPPORTED_ON_HOST, "${adapter.displayName} can’t run on ${host.displayName}.")
        }
        val capabilities = when (val probe = safeProbe(host)) {
            is HostProbe.Unreachable ->
                return unavailable(UnavailableReason.HOST_UNREACHABLE, "${host.displayName} can’t be reached: ${probe.reason}")
            is HostProbe.Reachable -> probe.capabilities
        }
        val identity = capabilities.identity
        if (identity.id != host.id || (host.pinnedFingerprint != null && identity.fingerprint != host.pinnedFingerprint)) {
            return unavailable(
                UnavailableReason.IDENTITY_MISMATCH,
                "${host.displayName} answered with a different identity, so nothing was sent. Pair it again if it was reinstalled.",
            )
        }
        val version = capabilities.harnesses[adapter.id]
            ?: return unavailable(UnavailableReason.HARNESS_NOT_INSTALLED, "${adapter.displayName} isn’t installed on ${host.displayName}.")
        if (!adapter.supportsVersion(version)) {
            return unavailable(
                UnavailableReason.HARNESS_VERSION_UNSUPPORTED,
                "${adapter.displayName} $version on ${host.displayName} isn’t a version Wave Pool supports.",
            )
        }
        val protocol = adapter.protocol.negotiate(capabilities.protocol)
            ?: return unavailable(
                UnavailableReason.PROTOCOL_UNSUPPORTED,
                "${host.displayName} speaks protocol ${capabilities.protocol}; Wave Pool’s ${adapter.displayName} adapter " +
                    "needs ${adapter.protocol}. Update the one that is older.",
            )
        val missing = SandboxEnforcement.required(settings) - capabilities.enforces
        if (missing.isNotEmpty()) {
            return HarnessResolution.Unavailable(
                UnavailableReason.POLICY_NOT_ENFORCEABLE,
                "${host.displayName} can’t enforce this sandbox’s settings (${missing.sortedBy { it.ordinal }.joinToString { describe(it) }}), " +
                    "so its harness tools are unavailable here.",
                missing,
            )
        }
        return HarnessResolution.Available(host, adapter, capabilities, protocol, version)
    }

    private suspend fun safeProbe(host: ExecutionHost): HostProbe = try {
        host.probe()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        HostProbe.Unreachable(e.message ?: e.javaClass.simpleName)
    }

    private fun unavailable(reason: UnavailableReason, message: String) = HarnessResolution.Unavailable(reason, message)

    companion object {
        fun describe(constraint: HostConstraint): String = when (constraint) {
            HostConstraint.TOOL_APPROVAL_ROUTING -> "approval of every tool call"
            HostConstraint.FILE_BOUNDARY -> "keeping files inside the sandbox folder"
            HostConstraint.NETWORK_DENIAL -> "blocking the network"
            HostConstraint.NETWORK_APPROVAL -> "asking before each network request"
            HostConstraint.ON_DEVICE_MODELS -> "keeping model requests on this device"
        }
    }
}
