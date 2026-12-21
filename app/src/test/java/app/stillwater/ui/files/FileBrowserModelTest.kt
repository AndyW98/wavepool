package app.stillwater.ui.files

import app.stillwater.ai.workspace.SandboxEntry
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileBrowserModelTest {
    @Test fun `sandbox breadcrumbs nest and go up`() {
        assertEquals(listOf(Crumb("Sandbox files", "")), FileBrowserNav.sandboxCrumbs(""))
        assertEquals(
            listOf(Crumb("Sandbox files", ""), Crumb("output", "output"), Crumb("img", "output/img")),
            FileBrowserNav.sandboxCrumbs("output/img"),
        )
        assertEquals("output", FileBrowserNav.parent("output/img"))
        assertEquals("", FileBrowserNav.parent("output"))
        assertEquals("", FileBrowserNav.parent(""))
    }

    @Test fun `library breadcrumbs are All files then the folder shown`() {
        assertEquals(listOf(Crumb("All files", "")), FileBrowserNav.libraryCrumbs("All files", atRoot = true))
        assertEquals(listOf("All files", "Taxes"), FileBrowserNav.libraryCrumbs("Taxes", atRoot = false).map { it.label })
    }

    @Test fun `the storage label names the place`() {
        assertEquals("This device · Library", FileBrowserSource.library(aiOn = true).label)
        assertEquals("Laptop · streamed · read-only", FileBrowserSource.peer("Laptop", online = true).label)
        assertEquals("Laptop · offline", FileBrowserSource.peer("Laptop", online = false).label)
        assertEquals("Sandbox: Work · files", FileBrowserSource.sandbox("Work", copyToLibrary = true).label)
        val scoped = FileBrowserSource.sandbox("Work", copyToLibrary = true, scope = "Worktree: wt · .worktrees/c")
        assertEquals("Sandbox: Work · files", scoped.label)
        assertEquals("Worktree: wt · .worktrees/c", scoped.scope)
    }

    @Test fun `forEntry picks this device or the peer, never both`() {
        assertEquals(FileSourceKind.LIBRARY, FileBrowserSource.forEntry(SourceEntry(SourceId.ThisDevice, "Fold", null), SourceId.ThisDevice, true).kind)
        val peer = SourceId.Peer("p1")
        val source = FileBrowserSource.forEntry(SourceEntry(peer, "Laptop", true), peer, aiOn = true)
        assertEquals(FileSourceKind.PEER, source.kind)
        assertEquals("Laptop", source.name)
        assertEquals(true, source.online)
    }

    @Test fun `each source declares only what it supports`() {
        val library = FileCapabilities.library(aiOn = true)
        assertTrue(library.manageFolders && library.addFiles && library.tags && library.favourites && library.multiSelect)
        assertTrue(library.copyToSandbox && library.searchAllDevices)
        assertFalse(library.download || library.nestedFolders || library.activity || library.copyToLibrary || library.readOnly)
        assertFalse(FileCapabilities.library(aiOn = false).copyToSandbox)

        val peer = FileCapabilities.PEER
        assertTrue(peer.readOnly && peer.download && peer.multiSelect)
        assertFalse(peer.delete || peer.share || peer.openWith || peer.tags || peer.favourites || peer.copyToSandbox)

        val sandbox = FileCapabilities.sandbox(copyToLibrary = true)
        assertTrue(sandbox.nestedFolders && sandbox.delete && sandbox.share && sandbox.openWith && sandbox.activity && sandbox.copyToLibrary)
        assertFalse(sandbox.download || sandbox.addFiles || sandbox.manageFolders || sandbox.multiSelect || sandbox.searchAllDevices)
        assertFalse(FileCapabilities.sandbox(copyToLibrary = false).copyToLibrary)
    }

    @Test fun `arrange keeps folders first, sorts and filters by name`() {
        val entries = listOf(
            SandboxEntry("b.txt", folder = false, size = 10),
            SandboxEntry("Zeta", folder = true, size = 0),
            SandboxEntry("a.py", folder = false, size = 300),
            SandboxEntry("alpha", folder = true, size = 0),
            SandboxEntry("C.csv", folder = false, size = 20),
        )
        assertEquals(listOf("alpha", "Zeta", "a.py", "b.txt", "C.csv"), FileBrowserNav.arrange(entries, EntrySort.NAME, "").map { it.name })
        assertEquals(listOf("alpha", "Zeta", "a.py", "C.csv", "b.txt"), FileBrowserNav.arrange(entries, EntrySort.LARGEST, "").map { it.name })
        assertEquals(listOf("alpha", "Zeta", "C.csv", "a.py", "b.txt"), FileBrowserNav.arrange(entries, EntrySort.TYPE, "").map { it.name })
        assertEquals(listOf("alpha", "Zeta", "a.py"), FileBrowserNav.arrange(entries, EntrySort.NAME, " A").map { it.name })
        assertEquals(listOf("Zeta"), FileBrowserNav.arrange(entries, EntrySort.NAME, "zet").map { it.name })
    }
}
