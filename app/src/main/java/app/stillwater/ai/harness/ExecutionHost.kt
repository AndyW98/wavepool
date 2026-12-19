package app.stillwater.ai.harness

import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch

/** A harness/host wire protocol version. Versions with different [major] numbers never talk to each other. */
data class ProtocolVersion(val major: Int, val minor: Int) : Comparable<ProtocolVersion> {
    override fun compareTo(other: ProtocolVersion): Int = compareValuesBy(this, other, { it.major }, { it.minor })
    override fun toString() = "$major.$minor"
}

/** The protocol versions one side speaks, [min] to [max] inclusive. */
data class ProtocolRange(val min: ProtocolVersion, val max: ProtocolVersion) {
    init {
        require(min <= max) { "min $min is after max $max" }
    }

    operator fun contains(version: ProtocolVersion) = version in min..max

    /**
     * The version both sides use: the highest version in both ranges, or null when they don't overlap (the
     * connection is then rejected, never downgraded outside either range).
     */
    fun negotiate(other: ProtocolRange): ProtocolVersion? {
        val high = minOf(max, other.max)
        return high.takeIf { it >= maxOf(min, other.min) }
    }

    override fun toString() = if (min == max) "$min" else "$min–$max"

    companion object {
        fun exactly(major: Int, minor: Int) = ProtocolVersion(major, minor).let { ProtocolRange(it, it) }
    }
}

/** Where a harness runs. */
enum class HostKind {
    /** Inside the Wave Pool app process (the built-in host, id [AndroidExecutionHost.ID]). */
    ANDROID,

    /** In the separate Termux app on this device (#77). */
    TERMUX,

    /** On a paired desktop or homelab server over an authenticated, encrypted transport (#78). */
    REMOTE,
}

/**
 * A sandbox rule a host can enforce on everything a harness does there, not just promise. A host advertises only
 * what it enforces itself; [SandboxEnforcement.required] says which ones a sandbox's settings need. A host missing
 * one that is required can't run any harness for that sandbox (fail closed).
 */
enum class HostConstraint {
    /** Every harness tool call is reported to Wave Pool and waits for its decision; the harness can't approve itself. */
    TOOL_APPROVAL_ROUTING,

    /** Files outside the sandbox's working directory can't be read or written. */
    FILE_BOUNDARY,

    /** Harness tools (shell, fetches, package installs) can't reach the network. */
    NETWORK_DENIAL,

    /** Each network request from a harness tool can be held for Wave Pool's per-request approval. */
    NETWORK_APPROVAL,

    /** The harness's model requests stay on this device (for an "On-device model only" sandbox, #24). */
    ON_DEVICE_MODELS,
}

/** Which [HostConstraint]s a sandbox's settings need from the host its harness runs on. */
object SandboxEnforcement {
    fun required(settings: SandboxSettings): Set<HostConstraint> = buildSet {
        add(HostConstraint.TOOL_APPROVAL_ROUTING)
        add(HostConstraint.FILE_BOUNDARY)
        if (settings.network != SandboxSwitch.ON) add(HostConstraint.NETWORK_DENIAL)
        if (settings.network == SandboxSwitch.ASK) add(HostConstraint.NETWORK_APPROVAL)
        if (settings.onDeviceOnly) add(HostConstraint.ON_DEVICE_MODELS)
    }
}

/**
 * Who answered a probe. [id] must equal the [ExecutionHost.id] it was probed as; [fingerprint] is the host's key
 * fingerprint (null for the built-in host) and must equal [ExecutionHost.pinnedFingerprint] when one is pinned.
 */
data class HostIdentity(val id: String, val fingerprint: String? = null)

/** What a host reports about itself when probed. */
data class HostCapabilities(
    val identity: HostIdentity,
    /** The host software's version (the app's version for the built-in host; the host agent's for others). */
    val hostVersion: String,
    /** The protocol versions the host speaks. */
    val protocol: ProtocolRange,
    /** Harnesses installed on the host, by harness id, with their versions. */
    val harnesses: Map<String, String>,
    /** The sandbox rules the host enforces itself. */
    val enforces: Set<HostConstraint>,
)

/** The result of probing a host. */
sealed interface HostProbe {
    data class Reachable(val capabilities: HostCapabilities) : HostProbe
    data class Unreachable(val reason: String) : HostProbe
}

/** Where harnesses run: the built-in Android host, Termux (#77) or a paired remote host (#78). */
interface ExecutionHost {
    /** Stable id, stored in `SandboxEntity.executionHostId` / `AiChatEntity.executionHostId`. */
    val id: String
    val kind: HostKind
    val displayName: String

    /** The identity fingerprint pinned at pairing; a probe answering with another one is rejected. */
    val pinnedFingerprint: String? get() = null

    /**
     * The sandbox's folder on this host, passed to the harness as [SessionRequest.workingDir]; null when the host
     * has no folder for sandboxes (the built-in host runs the native tools on the app's own sandbox folders).
     */
    fun workingDirFor(sandboxId: String): String? = null

    /**
     * Asks the host who it is and what it can do. May do I/O; may throw (treated as unreachable). Called on every
     * resolution, so implementations may cache briefly but must not report capabilities they no longer have.
     */
    suspend fun probe(): HostProbe
}
