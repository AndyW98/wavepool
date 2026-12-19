package app.stillwater.ai.harness

import app.stillwater.ai.agent.ExecutionTarget

/**
 * The built-in host: the Wave Pool app itself. Its harness's tools run in-process through `AiAgent`, where
 * `SandboxPolicy` and the approval card check every call, so it enforces every [HostConstraint].
 */
class AndroidExecutionHost(private val appVersion: String = "?") : ExecutionHost {
    override val id = ID
    override val kind = HostKind.ANDROID
    override val displayName = "This device"

    override suspend fun probe(): HostProbe = HostProbe.Reachable(
        HostCapabilities(
            identity = HostIdentity(ID),
            hostVersion = appVersion,
            protocol = NativeWavepoolHarness.protocol,
            harnesses = mapOf(NativeWavepoolHarness.id to appVersion),
            enforces = HostConstraint.entries.toSet(),
        ),
    )

    companion object {
        val ID = ExecutionTarget.BUILT_IN.hostId
    }
}

/**
 * The default harness: Wave Pool's own tools, run by `AiAgent` inside `ChatSession`. It is registered like any other
 * adapter so resolution is uniform, but it has no external session: [start] and [attach] refuse, and a caller that
 * resolves to it ([HarnessAdapter.isNative]) takes the existing `AiAgent` path. Nothing about the native tools changes.
 */
object NativeWavepoolHarness : HarnessAdapter {
    override val id = ExecutionTarget.BUILT_IN.harnessId
    override val displayName = "Wave Pool"
    override val isNative = true
    override val protocol = ProtocolRange.exactly(1, 0)
    override val hostKinds = setOf(HostKind.ANDROID)

    private const val IN_PROCESS = "The built-in Wave Pool harness runs inside the chat; it has no external session."

    override suspend fun start(host: ExecutionHost, request: SessionRequest): HarnessStart = HarnessStart.Refused(IN_PROCESS)

    override suspend fun attach(host: ExecutionHost, sessionId: String, request: SessionRequest): HarnessStart = HarnessStart.Refused(IN_PROCESS)
}
