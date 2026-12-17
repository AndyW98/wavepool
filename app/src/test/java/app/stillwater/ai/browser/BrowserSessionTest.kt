package app.stillwater.ai.browser

import app.stillwater.ai.data.AiTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserSessionTest {
    private class FakeProfiles(var isSupported: Boolean = true, vararg existing: String) : WebProfiles {
        val profiles = existing.toMutableList()
        override fun supported() = isSupported
        override fun create(name: String) { profiles += name }
        var failDelete = false
        override fun delete(name: String) {
            check(!failDelete) { "Profile still shutting down" }
            profiles -= name
        }
        override fun names() = profiles.toList()
    }

    private class FakePage(val profile: String) : BrowserPage {
        var destroyed = false
        override val state: StateFlow<PageState?> = MutableStateFlow(null)
        override var navigationGate: suspend (String) -> AiTier = { AiTier.NEVER }
        override var onStopped: () -> Unit = {}
        override var ownerInControl: () -> Boolean = { false }
        override fun currentHost(): String? = null
        override suspend fun elements() = error("unused")
        override suspend fun open(url: String) = error("unused")
        override suspend fun navigate(direction: String) = error("unused")
        override suspend fun readText(find: String?) = error("unused")
        override suspend fun click(id: Int) = error("unused")
        override suspend fun type(id: Int, text: String, submit: Boolean) = error("unused")
        override suspend fun scroll(up: Boolean) = error("unused")
        override suspend fun screenshot(): ByteArray? = null
        override fun destroy() { destroyed = true }
        val ownerOpened = mutableListOf<String>()
        override fun ownerOpen(url: String) { if (ownerInControl()) ownerOpened += url }
    }

    private val pages = mutableListOf<FakePage>()
    private fun session(profiles: WebProfiles) = BrowserSession(profiles) { FakePage(it).also(pages::add) }
    private val default = BrowserSandbox("default", "Default", BrowserSandbox.profileName("default", 5))
    private val work = BrowserSandbox("work-id", "Work", BrowserSandbox.profileName("work-id", 7))

    @Test fun `a page runs in its sandbox's profile, which outlives the page`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        val page = session.start(work)!!
        assertEquals(listOf("sandbox-work-id-7"), profiles.profiles)
        assertEquals("sandbox-work-id-7", pages.single().profile)
        assertSame(page, session.active.value)
        assertEquals(work, session.sandbox.value)
        assertSame(page, session.start(work))  // one page at a time
        assertSame("a renamed sandbox keeps its page", page, session.start(work.copy(name = "Renamed")))
        assertEquals("Renamed", session.sandbox.value?.name)
        assertEquals(1, pages.size)

        session.ownerInControl.value = true
        session.end()
        assertTrue(pages.single().destroyed)
        assertEquals("sign-ins stay with the sandbox", listOf("sandbox-work-id-7"), profiles.profiles)
        assertNull(session.active.value)
        assertNull(session.sandbox.value)
        assertFalse(session.ownerInControl.value)

        session.start(work)
        assertEquals("the next page uses the same profile", "sandbox-work-id-7", pages.last().profile)
    }

    @Test fun `profiles are keyed by sandbox id and creation time`() {
        assertEquals("sandbox-default-5", default.profile)
        assertTrue(BrowserSandbox.profileName("default", 5) != BrowserSandbox.profileName("default", 6))
    }

    @Test fun `another sandbox never gets the running page`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        val workPage = session.start(work)!!
        assertSame(workPage, session.activeFor("work-id"))
        assertNull(session.activeFor("default"))

        val defaultPage = session.start(default)!!
        assertTrue("the other sandbox's page ends first", pages.first().destroyed)
        assertTrue(workPage !== defaultPage)
        assertEquals("sandbox-default-5", pages.last().profile)
        assertNull(session.activeFor("work-id"))
        assertSame(defaultPage, session.activeFor("default"))
        assertEquals(listOf("sandbox-work-id-7", "sandbox-default-5"), profiles.profiles)
    }

    @Test fun `forgetting a sandbox ends its page and deletes only its profile`() {
        val profiles = FakeProfiles(true, "sandbox-work-id-3", "sandbox-work-idx-1", "other")
        val session = session(profiles)
        session.start(default)
        session.forget("work-id")
        assertEquals("another sandbox's page keeps running", default, session.sandbox.value)
        session.start(work)
        session.forget("work-id")
        assertNull(session.active.value)
        assertTrue(pages.last().destroyed)
        assertEquals(listOf("sandbox-work-idx-1", "other", "sandbox-default-5"), profiles.profiles)
    }

    @Test fun `a profile still in use is deleted later`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        session.start(work)
        profiles.failDelete = true
        session.forget("work-id")
        assertEquals(listOf("sandbox-work-id-7"), profiles.profiles)
        profiles.failDelete = false
        session.start(default)
        assertEquals(listOf("sandbox-default-5"), profiles.profiles)
    }

    @Test fun `forgetting everything deletes every sandbox profile and old session profiles`() {
        val profiles = FakeProfiles(true, "assistant-1", "sandbox-x-1", "other", "Default")
        val session = session(profiles)
        session.start(work)
        session.forgetAll()
        assertNull(session.active.value)
        assertEquals(listOf("other", "Default"), profiles.profiles)
    }

    @Test fun `sweeping deletes profiles of deleted sandboxes and old session profiles, keeping live and running ones`() {
        val profiles = FakeProfiles(true, "assistant-1", "sandbox-gone-1", "sandbox-default-5", "sandbox-default-1", "other", "Default")
        val session = session(profiles)
        session.start(work)
        session.sweepLeftovers(setOf("sandbox-default-5"))
        assertEquals(listOf("sandbox-default-5", "other", "Default", "sandbox-work-id-7"), profiles.profiles)
    }

    @Test fun `without multi-profile support there is no browser and nothing is touched`() {
        val profiles = FakeProfiles(false, "assistant-1", "sandbox-default-5")
        val session = session(profiles)
        assertNull(session.start(default))
        assertNull(session.startForOwner(default, "https://example.com/"))
        assertNull(session.active.value)
        assertTrue(pages.isEmpty())
        session.sweepLeftovers(emptySet())
        session.forget("default")
        session.forgetAll()
        session.end()
        assertEquals(listOf("assistant-1", "sandbox-default-5"), profiles.profiles)
    }

    @Test fun `a stale element says how to recover`() {
        assertEquals("That element is gone — call browser_elements again", StaleElementException().message)
    }

    @Test fun `a page that stops ends its session`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        session.start(default)
        pages.single().onStopped()
        assertNull(session.active.value)
        assertTrue(pages.single().destroyed)
        assertEquals(listOf("sandbox-default-5"), profiles.profiles)
    }

    @Test fun `the page always sees whether the owner has taken over`() {
        val session = session(FakeProfiles())
        session.start(default)
        val page = pages.single()
        assertFalse(page.ownerInControl())
        session.ownerInControl.value = true
        assertTrue(page.ownerInControl())
        session.ownerInControl.value = false
        assertFalse(page.ownerInControl())
    }

    @Test fun `the owner's new session starts at the home page under their control`() {
        val session = session(FakeProfiles())
        val page = session.startForOwner(default, "https://www.google.com/")
        assertSame(pages.single(), page)
        assertTrue(session.ownerInControl.value)
        assertEquals(listOf("https://www.google.com/"), pages.single().ownerOpened)
        session.startForOwner(default, "https://www.google.com/")
        assertEquals("a running session keeps its page", 1, pages.single().ownerOpened.size)
        session.startForOwner(work, "https://www.google.com/")
        assertEquals("another sandbox starts its own page at home", listOf("https://www.google.com/"), pages.last().ownerOpened)
        assertEquals(2, pages.size)
    }
}
