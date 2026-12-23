package app.stillwater.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class EngineLibraryTest {
    private val all = setOf(ArmBuild.DOTPROD, ArmBuild.I8MM)

    @Test
    fun `an older processor gets only the baseline build`() {
        assertEquals(listOf("chat"), engineLibraries("chat", all, emptySet()))
    }

    @Test
    fun `a processor with dot product gets that build, then the baseline`() {
        assertEquals(listOf("chat_dotprod", "chat"), engineLibraries("chat", all, setOf(CpuFeature.DOTPROD)))
    }

    @Test
    fun `a processor with both gets the i8mm build first`() {
        val features = setOf(CpuFeature.DOTPROD, CpuFeature.I8MM)
        assertEquals(listOf("chat_i8mm", "chat_dotprod", "chat"), engineLibraries("chat", all, features))
    }

    @Test
    fun `i8mm without dot product isn't enough for the i8mm build`() {
        assertEquals(listOf("chat"), engineLibraries("chat", all, setOf(CpuFeature.I8MM)))
    }

    @Test
    fun `an engine without an i8mm build never asks for one`() {
        val features = setOf(CpuFeature.DOTPROD, CpuFeature.I8MM)
        assertEquals(listOf("voice_dotprod", "voice"), engineLibraries("voice", setOf(ArmBuild.DOTPROD), features))
    }

    @Test
    fun `loads exactly one build`() {
        val loaded = mutableListOf<String>()
        assertNull(loadFirst(listOf("chat_dotprod", "chat")) { loaded += it })
        assertEquals(listOf("chat_dotprod"), loaded)
    }

    @Test
    fun `falls back to the baseline when a faster build doesn't load`() {
        val tried = mutableListOf<String>()
        val error = loadFirst(listOf("chat_i8mm", "chat_dotprod", "chat")) {
            tried += it
            if (it != "chat") throw UnsatisfiedLinkError(it)
        }
        assertNull(error)
        assertEquals(listOf("chat_i8mm", "chat_dotprod", "chat"), tried)
    }

    @Test
    fun `reports the baseline's error when nothing loads`() {
        val baseline = UnsatisfiedLinkError("chat")
        assertSame(baseline, loadFirst(listOf("chat_dotprod", "chat")) { throw if (it == "chat") baseline else UnsatisfiedLinkError(it) })
    }

    @Test
    fun `reads the features the native check reports`() {
        assertEquals(emptySet<CpuFeature>(), CpuFeatures.decode(0))
        assertEquals(setOf(CpuFeature.DOTPROD), CpuFeatures.decode(1))
        assertEquals(setOf(CpuFeature.DOTPROD, CpuFeature.I8MM), CpuFeatures.decode(3))
    }

    @Test
    fun `without the native check only the baseline is used`() {
        // The JVM can't load libstillwater_cpu.so, as when it is missing on a phone.
        assertEquals(emptySet<CpuFeature>(), CpuFeatures.current)
    }
}
