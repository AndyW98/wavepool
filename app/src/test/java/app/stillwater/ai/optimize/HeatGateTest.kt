package app.stillwater.ai.optimize

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatGateTest {
    private val asked = mutableListOf<Long>()

    private fun TestScope.gate(status: Int? = null, headroom: (Long) -> Float?) =
        HeatGate({ asked += currentTime; headroom(currentTime) }, { status }, { currentTime })

    @Test fun `waits until the forecast is cool, asking at most every 10 seconds`() = runTest {
        val gate = gate { now -> if (now < 60_000) 0.9f else 0.5f }
        val waiting = launch { gate.awaitCool() }
        runCurrent()
        assertTrue(gate.cooling.value)
        waiting.join()
        assertFalse(gate.cooling.value)
        assertTrue("$currentTime", currentTime in 60_000..72_000)
        gate.awaitCool() // the next test asks again, and not too soon
        assertTrue(asked.zipWithNext().all { (a, b) -> b - a >= 10_000 })
    }

    @Test fun `gives up waiting in a hot room`() = runTest {
        gate { 0.95f }.awaitCool()
        assertTrue("$currentTime", currentTime in HeatGate.MAX_WAIT_MS..HeatGate.MAX_WAIT_MS + HeatGate.ASK_EVERY_MS)
    }

    @Test fun `goes by the thermal status without a forecast`() = runTest {
        gate(status = 0) { Float.NaN }.awaitCool()
        assertEquals(0L, currentTime)
        gate(status = 2) { 0f }.awaitCool()
        assertTrue(currentTime >= HeatGate.MAX_WAIT_MS)
    }

    @Test fun `rests after a test on a device that reports nothing`() = runTest {
        val gate = gate { null }
        gate.awaitCool()
        assertEquals(0L, currentTime)
        gate.awaitCool()
        assertTrue(currentTime >= HeatGate.REST_MS)
    }
}
