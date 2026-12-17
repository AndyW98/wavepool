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
        /** Every successful create and delete, in order. */
        val log = mutableListOf<String>()
        override fun supported() = isSupported
        override fun create(name: String) { profiles += name; log += "create $name" }
        var failDelete = false
        override fun delete(name: String) {
            check(!failDelete) { "Profile still shutting down" }
            profiles -= name
            log += "delete $name"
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
        override var onDownload: (BrowserDownloadRequest) -> Unit = {}
    }

    private val pages = mutableListOf<FakePage>()
    private fun session(profiles: WebProfiles) = BrowserSession(profiles) { FakePage(it).also(pages::add) }
    private val default = BrowserSandbox("default", "Default", BrowserSandbox.profileName("default", 5))
    private val work = BrowserSandbox("work-id", "Work", BrowserSandbox.profileName("work-id", 7))

    @Test fun `a page runs in its sandbox's profile, which is deleted when the page ends`() {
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
        assertEquals("sign-ins end with the session", emptyList<String>(), profiles.profiles)
        assertNull(session.active.value)
        assertNull(session.sandbox.value)
        assertFalse(session.ownerInControl.value)

        session.start(work)
        assertEquals("the next page runs in the sandbox's profile again", "sandbox-work-id-7", pages.last().profile)
        assertEquals(
            "made afresh after the old one was deleted",
            listOf("create sandbox-work-id-7", "delete sandbox-work-id-7", "create sandbox-work-id-7"), profiles.log,
        )
    }

    @Test fun `profiles are keyed by sandbox id and creation time`() {
        assertEquals("sandbox-default-5", default.profile)
        assertTrue(BrowserSandbox.profileName("default", 5) != BrowserSandbox.profileName("default", 6))
    }

    @Test fun `another sandbox never gets the running page or its profile`() {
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
        assertEquals("the ended page's profile is gone", listOf("sandbox-default-5"), profiles.profiles)
        assertEquals(
            "the work profile is deleted before the default one is made",
            listOf("create sandbox-work-id-7", "delete sandbox-work-id-7", "create sandbox-default-5"), profiles.log,
        )
    }

    @Test fun `forgetting a sandbox ends its page and deletes only its profile`() {
        val profiles = FakeProfiles(true, "sandbox-work-id-3", "sandbox-work-idx-1", "other")
        val session = session(profiles)
        session.start(default)
        session.forget("work-id")
        assertEquals("another sandbox's page keeps running", default, session.sandbox.value)
        assertFalse(pages.single().destroyed)
        assertEquals(
            "only the forgotten sandbox's profiles go", listOf("sandbox-work-idx-1", "other", "sandbox-default-5"), profiles.profiles,
        )
        session.start(work)
        assertTrue("the default page ended, and its profile with it", pages.first().destroyed)
        assertEquals(listOf("sandbox-work-idx-1", "other", "sandbox-work-id-7"), profiles.profiles)
        session.forget("work-id")
        assertNull(session.active.value)
        assertTrue(pages.last().destroyed)
        assertEquals(listOf("sandbox-work-idx-1", "other"), profiles.profiles)
    }

    @Test fun `a profile that can't be deleted when its page ends is deleted later`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        session.start(work)
        profiles.failDelete = true
        session.end()
        assertEquals("still in use: kept for now", listOf("sandbox-work-id-7"), profiles.profiles)
        profiles.failDelete = false
        session.start(work)
        assertEquals(
            "deleted before the sandbox's next session, which starts clean",
            listOf("create sandbox-work-id-7", "delete sandbox-work-id-7", "create sandbox-work-id-7"), profiles.log,
        )

        profiles.failDelete = true
        session.start(default)
        assertEquals("sandbox-default-5", pages.last().profile)
        assertEquals(listOf("sandbox-work-id-7", "sandbox-default-5"), profiles.profiles)
        profiles.failDelete = false
        session.end()
        assertEquals("the next end retries it too", emptyList<String>(), profiles.profiles)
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

    @Test fun `a page that stops ends its session and deletes its profile`() {
        val profiles = FakeProfiles()
        val session = session(profiles)
        session.start(default)
        pages.single().onStopped()
        assertNull(session.active.value)
        assertTrue(pages.single().destroyed)
        assertEquals(emptyList<String>(), profiles.profiles)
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

    @Test fun `hosts allowed under Network ask last for one session of one sandbox`() {
        val session = session(FakeProfiles())
        session.approveNetwork(work, "Example.COM.")
        assertTrue("allowed before the page starts", session.networkApproved(work, "example.com"))
        assertFalse(session.networkApproved(default, "example.com"))
        assertFalse(session.networkApproved(work, "sub.example.com"))

        session.start(work)
        assertTrue("the session the approval was for keeps it", session.networkApproved(work, "example.com"))
        session.approveNetwork(default, "other.example")
        session.start(default) // ends Work's page
        assertFalse("Work's next session asks again", session.networkApproved(work, "example.com"))
        assertTrue("Default's approval made just before its page started stays", session.networkApproved(default, "other.example"))

        session.approveNetwork(work, "stray.example")
        session.end()
        assertFalse(session.networkApproved(default, "other.example"))
        session.start(default)
        assertFalse("a new session drops another sandbox's approvals", session.networkApproved(work, "stray.example"))
    }

    @Test fun `switching the running sandbox's Network off ends its session`() {
        val session = session(FakeProfiles())
        session.enforceNetwork { true } // no page: nothing to end
        session.start(work)
        session.approveNetwork(work, "example.com")
        session.enforceNetwork { id -> id == default.id }
        assertEquals("another sandbox's Network doesn't matter", work, session.sandbox.value)
        session.enforceNetwork { false }
        assertEquals(work, session.sandbox.value)

        session.enforceNetwork { id -> id == work.id }
        assertNull(session.active.value)
        assertNull(session.sandbox.value)
        assertTrue(pages.single().destroyed)
        assertFalse(session.networkApproved(work, "example.com"))
    }

    @Test fun `a download the page offers goes to the sandbox the page runs in, and only while it runs`() {
        val downloads = mutableListOf<Pair<BrowserSandbox, String>>()
        val session = BrowserSession(FakeProfiles(), onDownload = { box, request -> downloads += box to request.url }) {
            FakePage(it).also(pages::add)
        }
        session.start(work)
        val workPage = pages.single()
        workPage.onDownload(BrowserDownloadRequest("https://example.com/a.pdf"))
        assertEquals(listOf(work to "https://example.com/a.pdf"), downloads)

        session.start(default) // Work's page ends
        workPage.onDownload(BrowserDownloadRequest("https://example.com/late.pdf"))
        pages.last().onDownload(BrowserDownloadRequest("https://example.com/b.pdf"))
        assertEquals(listOf(work to "https://example.com/a.pdf", default to "https://example.com/b.pdf"), downloads)
    }
}
