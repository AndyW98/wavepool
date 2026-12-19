package app.stillwater.ai.harness

import app.stillwater.ai.agent.ExecutionTarget
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.testing.FakeExecutionHost
import app.stillwater.testing.FakeHarnessAdapter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessRegistryTest {
    private val remote = ExecutionTarget("fake-host", FakeHarnessAdapter.ID)
    private val networkOn = SandboxSettings(network = SandboxSwitch.ON, codeExecution = SandboxSwitch.ON)

    private fun registry(host: FakeExecutionHost = FakeExecutionHost(), adapter: FakeHarnessAdapter = FakeHarnessAdapter(), ai: Boolean = true) =
        HarnessRegistry(listOf(host), listOf(adapter), aiEnabled = { ai })

    private fun unavailable(resolution: HarnessResolution): HarnessResolution.Unavailable =
        resolution as? HarnessResolution.Unavailable ?: error("Expected unavailable, got $resolution")

    @Test fun `protocol ranges negotiate the highest common version`() {
        val v = { major: Int, minor: Int -> ProtocolVersion(major, minor) }
        assertEquals(v(1, 2), ProtocolRange(v(1, 0), v(1, 4)).negotiate(ProtocolRange(v(1, 2), v(1, 2))))
        assertEquals(v(1, 3), ProtocolRange(v(1, 0), v(1, 3)).negotiate(ProtocolRange(v(1, 1), v(2, 0))))
        assertNull(ProtocolRange(v(1, 0), v(1, 3)).negotiate(ProtocolRange(v(1, 4), v(1, 9))))
        assertNull(ProtocolRange.exactly(1, 0).negotiate(ProtocolRange.exactly(2, 0)))
    }

    @Test fun `the built-in target resolves to the native harness on the android host`() = runBlocking {
        val registry = HarnessRegistry(androidHost = AndroidExecutionHost("1.2.3"))
        for (settings in listOf(SandboxSettings.ALL_OFF, SandboxSettings.ALL_ON, SandboxSettings(network = SandboxSwitch.ASK, onDeviceOnly = true))) {
            val available = registry.resolve(ExecutionTarget.BUILT_IN, settings) as HarnessResolution.Available
            assertSame(NativeWavepoolHarness, available.adapter)
            assertTrue(available.adapter.isNative)
            assertEquals(HostKind.ANDROID, available.host.kind)
            assertEquals("1.2.3", available.harnessVersion)
            assertEquals(ProtocolVersion(1, 0), available.protocol)
        }
        assertSame(NativeWavepoolHarness, registry.default)
    }

    @Test fun `the native harness has no external session`() = runBlocking {
        val host = AndroidExecutionHost()
        val request = SessionRequest("chat", "default", "/", SandboxSettings.ALL_ON, ProtocolVersion(1, 0))
        assertTrue(NativeWavepoolHarness.start(host, request) is HarnessStart.Refused)
        assertTrue(NativeWavepoolHarness.attach(host, "x", request) is HarnessStart.Refused)
    }

    @Test fun `the built-in host and harness can't be replaced or removed`() {
        val registry = HarnessRegistry()
        registry.unregisterHost("android")
        registry.unregisterAdapter("wavepool")
        assertTrue(registry.host("android") is AndroidExecutionHost)
        assertSame(NativeWavepoolHarness, registry.adapter("wavepool"))
        assertTrue(runCatching { registry.register(FakeHarnessAdapter(id = "wavepool")) }.isFailure)
        assertTrue(runCatching { registry.register(FakeExecutionHost(id = "android")) }.isFailure)
    }

    @Test fun `a compatible host that enforces the sandbox resolves to its adapter`() = runBlocking {
        val adapter = FakeHarnessAdapter()
        val available = registry(adapter = adapter).resolve(remote, networkOn) as HarnessResolution.Available
        assertSame(adapter, available.adapter)
        assertEquals("1.0.0", available.harnessVersion)
    }

    @Test fun `nothing resolves while the AI master switch is off`() = runBlocking {
        assertEquals(UnavailableReason.AI_OFF, unavailable(registry(ai = false).resolve(remote, networkOn)).reason)
        assertEquals(UnavailableReason.AI_OFF, unavailable(registry(ai = false).resolve(ExecutionTarget.BUILT_IN, networkOn)).reason)
    }

    @Test fun `unknown hosts and harnesses are unavailable, never a fallback`() = runBlocking {
        val registry = registry()
        assertEquals(UnavailableReason.UNKNOWN_HOST, unavailable(registry.resolve(ExecutionTarget("nas", "wavepool"), networkOn)).reason)
        assertEquals(UnavailableReason.UNKNOWN_HARNESS, unavailable(registry.resolve(ExecutionTarget("android", "nope"), networkOn)).reason)
        val wrongKind = unavailable(registry.resolve(ExecutionTarget("android", FakeHarnessAdapter.ID), networkOn))
        assertEquals(UnavailableReason.HARNESS_NOT_SUPPORTED_ON_HOST, wrongKind.reason)
    }

    @Test fun `an unreachable or failing host is unavailable`() = runBlocking {
        val host = FakeExecutionHost(reachable = false)
        val down = unavailable(registry(host).resolve(remote, networkOn))
        assertEquals(UnavailableReason.HOST_UNREACHABLE, down.reason)
        assertTrue(down.message, down.message.contains("no route to host"))
        host.reachable = true
        host.failure = java.io.IOException("TLS handshake failed")
        assertEquals(UnavailableReason.HOST_UNREACHABLE, unavailable(registry(host).resolve(remote, networkOn)).reason)
        assertTrue(registry(host).discover("fake-host") is HostProbe.Unreachable)
        assertTrue(registry(host).discover("missing") is HostProbe.Unreachable)
    }

    @Test fun `a host answering with another identity or fingerprint is rejected`() = runBlocking {
        val impostor = FakeExecutionHost(capabilities = FakeExecutionHost.capabilities("other-host"))
        assertEquals(UnavailableReason.IDENTITY_MISMATCH, unavailable(registry(impostor).resolve(remote, networkOn)).reason)
        val pinned = FakeExecutionHost(
            pinnedFingerprint = "AA:BB",
            capabilities = FakeExecutionHost.capabilities("fake-host", fingerprint = "CC:DD"),
        )
        assertEquals(UnavailableReason.IDENTITY_MISMATCH, unavailable(registry(pinned).resolve(remote, networkOn)).reason)
        pinned.capabilities = FakeExecutionHost.capabilities("fake-host", fingerprint = "AA:BB")
        assertTrue(registry(pinned).resolve(remote, networkOn) is HarnessResolution.Available)
    }

    @Test fun `a missing harness or unsupported harness version is rejected`() = runBlocking {
        val bare = FakeExecutionHost(capabilities = FakeExecutionHost.capabilities("fake-host", harnesses = emptyMap()))
        assertEquals(UnavailableReason.HARNESS_NOT_INSTALLED, unavailable(registry(bare).resolve(remote, networkOn)).reason)
        val pickyAdapter = FakeHarnessAdapter(versions = setOf("2.0.0"))
        val old = unavailable(registry(adapter = pickyAdapter).resolve(remote, networkOn))
        assertEquals(UnavailableReason.HARNESS_VERSION_UNSUPPORTED, old.reason)
        assertTrue(old.message, old.message.contains("1.0.0"))
    }

    @Test fun `protocol versions outside the adapter's range are rejected`() = runBlocking {
        val newer = FakeExecutionHost(capabilities = FakeExecutionHost.capabilities("fake-host", protocol = ProtocolRange.exactly(2, 0)))
        val rejected = unavailable(registry(newer).resolve(remote, networkOn))
        assertEquals(UnavailableReason.PROTOCOL_UNSUPPORTED, rejected.reason)
        assertTrue(rejected.message, rejected.message.contains("2.0") && rejected.message.contains("1.0"))
        val older = FakeExecutionHost(capabilities = FakeExecutionHost.capabilities("fake-host", protocol = ProtocolRange.exactly(0, 9)))
        assertEquals(UnavailableReason.PROTOCOL_UNSUPPORTED, unavailable(registry(older).resolve(remote, networkOn)).reason)
        val wide = FakeExecutionHost(
            capabilities = FakeExecutionHost.capabilities("fake-host", protocol = ProtocolRange(ProtocolVersion(1, 0), ProtocolVersion(1, 5))),
        )
        val adapter = FakeHarnessAdapter(protocol = ProtocolRange(ProtocolVersion(1, 2), ProtocolVersion(1, 9)))
        assertEquals(ProtocolVersion(1, 5), (registry(wide, adapter).resolve(remote, networkOn) as HarnessResolution.Available).protocol)
    }

    @Test fun `sandbox settings decide which constraints a host must enforce`() {
        val base = setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY)
        assertEquals(base, SandboxEnforcement.required(networkOn))
        assertEquals(base + HostConstraint.NETWORK_DENIAL, SandboxEnforcement.required(SandboxSettings.ALL_OFF))
        assertEquals(
            base + HostConstraint.NETWORK_DENIAL + HostConstraint.NETWORK_APPROVAL,
            SandboxEnforcement.required(SandboxSettings(network = SandboxSwitch.ASK)),
        )
        assertEquals(base + HostConstraint.ON_DEVICE_MODELS, SandboxEnforcement.required(networkOn.copy(onDeviceOnly = true)))
    }

    @Test fun `a host that can't enforce the sandbox is unavailable (fail closed)`() = runBlocking {
        val noNetworkControl = FakeExecutionHost(
            capabilities = FakeExecutionHost.capabilities(
                "fake-host", enforces = setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY),
            ),
        )
        val registry = registry(noNetworkControl)
        assertTrue(registry.resolve(remote, networkOn) is HarnessResolution.Available)
        val off = unavailable(registry.resolve(remote, networkOn.copy(network = SandboxSwitch.OFF)))
        assertEquals(UnavailableReason.POLICY_NOT_ENFORCEABLE, off.reason)
        assertEquals(setOf(HostConstraint.NETWORK_DENIAL), off.missing)
        assertTrue(off.message, off.message.contains("blocking the network"))
        val ask = unavailable(registry.resolve(remote, networkOn.copy(network = SandboxSwitch.ASK)))
        assertEquals(setOf(HostConstraint.NETWORK_DENIAL, HostConstraint.NETWORK_APPROVAL), ask.missing)
        assertEquals(setOf(HostConstraint.ON_DEVICE_MODELS), unavailable(registry.resolve(remote, networkOn.copy(onDeviceOnly = true))).missing)

        val noBoundary = FakeExecutionHost(capabilities = FakeExecutionHost.capabilities("fake-host", enforces = emptySet()))
        val missing = unavailable(registry(noBoundary).resolve(remote, networkOn)).missing
        assertEquals(setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY), missing)
    }

    @Test fun `hosts are probed on every resolution so lost capabilities take effect`() = runBlocking {
        val host = FakeExecutionHost()
        val registry = registry(host)
        assertTrue(registry.resolve(remote, SandboxSettings.ALL_OFF) is HarnessResolution.Available)
        host.capabilities = FakeExecutionHost.capabilities("fake-host", enforces = setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY))
        assertTrue(registry.resolve(remote, SandboxSettings.ALL_OFF) is HarnessResolution.Unavailable)
        assertEquals(2, host.probes)
        registry.unregisterHost("fake-host")
        assertEquals(UnavailableReason.UNKNOWN_HOST, unavailable(registry.resolve(remote, SandboxSettings.ALL_OFF)).reason)
    }
}
