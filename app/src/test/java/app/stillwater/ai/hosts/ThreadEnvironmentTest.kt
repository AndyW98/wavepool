package app.stillwater.ai.hosts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThreadEnvironmentTest {
    private val phone = ExecutionHostEntity(ExecutionHosts.THIS_DEVICE_ID, "This phone", HostKind.THIS_DEVICE.name, 1, 1)
    private val second = ExecutionHostEntity("tablet", "Second phone", HostKind.THIS_DEVICE.name, 1, 1)
    private val future = ExecutionHostEntity("desk", "Desktop", "REMOTE_FROM_A_NEWER_VERSION", 1, 1)
    private val hosts = listOf(phone, second, future).associateBy { it.id }

    private fun resolve(threadHost: String? = null, threadHarness: String? = null, sandboxHost: String? = null, sandboxHarness: String? = null) =
        ThreadEnvironment.resolve(threadHost, threadHarness, sandboxHost, sandboxHarness, hosts::get)

    @Test fun `with nothing chosen a thread runs on this phone with the Wave Pool assistant`() {
        val env = resolve()
        assertEquals(phone, env.host)
        assertEquals(EnvironmentSource.APP, env.hostSource)
        assertEquals(AgentHarness.WAVE_POOL, env.harness)
        assertEquals(EnvironmentSource.APP, env.harnessSource)
        assertNull(env.refusal)
        assertEquals("This phone · Wave Pool assistant", env.summary)
    }

    @Test fun `a thread inherits its sandbox's defaults`() {
        val env = resolve(sandboxHost = "tablet", sandboxHarness = AgentHarness.WAVE_POOL.id)
        assertEquals(second, env.host)
        assertEquals(EnvironmentSource.SANDBOX, env.hostSource)
        assertEquals(EnvironmentSource.SANDBOX, env.harnessSource)
    }

    @Test fun `a thread's own host and harness win, each on its own`() {
        val hostOnly = resolve(threadHost = ExecutionHosts.THIS_DEVICE_ID, sandboxHost = "tablet", sandboxHarness = "wave_pool")
        assertEquals(phone, hostOnly.host)
        assertEquals(EnvironmentSource.THREAD, hostOnly.hostSource)
        assertEquals(EnvironmentSource.SANDBOX, hostOnly.harnessSource)

        val harnessOnly = resolve(threadHarness = "wave_pool", sandboxHost = "tablet")
        assertEquals(second, harnessOnly.host)
        assertEquals(EnvironmentSource.SANDBOX, harnessOnly.hostSource)
        assertEquals(EnvironmentSource.THREAD, harnessOnly.harnessSource)
    }

    @Test fun `a host that no longer exists fails closed instead of falling back`() {
        val env = resolve(threadHost = "gone")
        assertNull(env.host)
        assertEquals("gone", env.hostId)
        assertEquals(ThreadEnvironment.MISSING_HOST, env.refusal)
        assertEquals("Missing host · Wave Pool assistant", env.summary)
    }

    @Test fun `an unknown harness or host kind can't run`() {
        assertEquals(ThreadEnvironment.UNKNOWN_HARNESS, resolve(threadHarness = "opencode").refusal)
        val remote = resolve(sandboxHost = "desk")
        assertTrue(remote.refusal!!.startsWith("Desktop can't run chats"))
    }
}
