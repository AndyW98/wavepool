package app.stillwater.ai.phone

import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxCapability
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxVerdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #86/#88: the grant × tool matrix. Read tools need Read screen or Read and act; act tools (#87) need Read and act. */
class PhoneControlPolicyTest {
    private fun settings(grant: PhoneControlGrant) = SandboxSettings.ALL_ON.copy(phoneControl = grant)
    private val action = PhoneReadScreenAction({ error("not read") }, { true }, ownPackage = "app.wavepool")

    @Test fun `the read tool is classified and needs only the read grant`() {
        assertEquals(setOf(SandboxCapability.PHONE_READ), SandboxPolicy.capabilitiesOf(action))
    }

    @Test fun `read and act grants against read and act tools`() {
        val expected = mapOf(
            (PhoneControlGrant.OFF to SandboxCapability.PHONE_READ) to false,
            (PhoneControlGrant.OFF to SandboxCapability.PHONE_ACT) to false,
            (PhoneControlGrant.READ to SandboxCapability.PHONE_READ) to true,
            (PhoneControlGrant.READ to SandboxCapability.PHONE_ACT) to false,
            (PhoneControlGrant.READ_AND_ACT to SandboxCapability.PHONE_READ) to true,
            (PhoneControlGrant.READ_AND_ACT to SandboxCapability.PHONE_ACT) to true,
        )
        for ((case, allowed) in expected) {
            val verdict = SandboxPolicy.check(settings(case.first), setOf(case.second))
            assertEquals("$case", allowed, verdict == SandboxVerdict.Allowed)
            if (!allowed) assertTrue("$case", verdict is SandboxVerdict.Denied)
        }
        assertEquals(
            SandboxVerdict.Denied("this sandbox can only read the phone's screen"),
            SandboxPolicy.check(settings(PhoneControlGrant.READ), SandboxCapability.PHONE_ACT),
        )
    }

    @Test fun `the read tool follows the grant, and everything on never implies phone control`() {
        assertTrue(SandboxPolicy.check(SandboxSettings.ALL_ON, action) { null } is SandboxVerdict.Denied)
        assertTrue(SandboxPolicy.check(SandboxSettings.ALL_OFF, action) { null } is SandboxVerdict.Denied)
        assertEquals(SandboxVerdict.Allowed, SandboxPolicy.check(SandboxSettings.ALL_OFF.copy(phoneControl = PhoneControlGrant.READ), action) { null })
    }

    @Test fun `every act tool needs Read and act, under every grant`() {
        val tools = phoneActTools(PhoneActContext(FakeHands(), FakeSession(), { true }, "app.wavepool"))
        assertEquals(PHONE_ACT_TOOL_IDS, tools.map { it.id }.toSet())
        for (tool in tools) {
            assertEquals(tool.id, setOf(SandboxCapability.PHONE_ACT), SandboxPolicy.capabilitiesOf(tool))
            for (grant in PhoneControlGrant.entries) {
                val verdict = SandboxPolicy.check(settings(grant), tool) { null }
                if (grant == PhoneControlGrant.READ_AND_ACT) assertEquals("${tool.id} $grant", SandboxVerdict.Allowed, verdict)
                else assertTrue("${tool.id} $grant", verdict is SandboxVerdict.Denied)
            }
            // ALL_ON never includes phone control.
            assertTrue(SandboxPolicy.check(SandboxSettings.ALL_ON, tool) { null } is SandboxVerdict.Denied)
        }
    }

    @Test fun `an unknown phone tool fails closed whatever the grant`() {
        val unknown = object : app.stillwater.ai.actions.AiAction {
            override val id = "phone_swipe"
            override val description = ""
            override val parametersJsonSchema = "{}"
            override val readOnly = false
            override suspend fun run(argumentsJson: String) = ""
        }
        assertTrue(SandboxPolicy.check(settings(PhoneControlGrant.READ_AND_ACT), unknown) { null } is SandboxVerdict.Denied)
    }
}
