package app.stillwater.ai.terminal

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** #105: which hosts a user terminal can run on, where it starts, and what the owner is told. */
class TerminalAccessTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun `only the built-in host has a shell and others never fall back`() {
        assertTrue(TerminalAccess.supportsHost(TerminalAccess.BUILT_IN_HOST_ID))
        assertFalse(TerminalAccess.supportsHost("host-remote"))
        val refused = TerminalAccess.unsupported("Homelab")
        assertTrue(refused.contains("Homelab"))
        assertTrue(refused.contains(TerminalAccess.NO_REMOTE))
        assertTrue(refused.contains("This phone"))
    }

    @Test fun `notice names host, sandbox, folder and permissions with the required wording`() {
        val text = terminalNotice("Work", "This phone", "/data/sandboxes/w")
        assertTrue(
            text.contains(
                "This terminal is yours: commands run outside the agent's approvals and aren't in the agent's task log.",
            ),
        )
        assertTrue(text.contains("Host: This phone"))
        assertTrue(text.contains("Sandbox: Work"))
        assertTrue(text.contains("Folder: /data/sandboxes/w"))
        assertTrue(text.contains("no remote connection"))
        assertTrue(text.contains("not limited by sandbox settings"))
    }

    @Test fun `info for the built-in host resolves the sandbox folder`() {
        val folder = temp.newFolder("default")
        val info = TerminalAccess.info(TerminalTarget(sandboxId = "default"), "Default", folder)
        assertTrue(info.supported)
        assertNull(info.refusal)
        assertEquals(folder.canonicalPath, info.cwd)
        assertEquals(folder.canonicalFile, info.workingDir)
        assertEquals(TerminalPermission.OWNER, info.permission)
        assertEquals(TerminalAccess.BUILT_IN_HOST_NAME, info.hostName)
    }

    @Test fun `info for a remote host says unsupported instead of using this phone`() {
        val folder = temp.newFolder("default")
        val target = TerminalTarget(hostId = "host-123", hostName = "Homelab", sandboxId = "default")
        val info = TerminalAccess.info(target, "Default", folder)
        assertFalse(info.supported)
        assertNotNull(info.refusal)
        assertTrue(info.refusal!!.contains("Homelab"))
        assertTrue(info.refusal!!.contains(TerminalAccess.NO_REMOTE))
        assertNull(info.workingDir)
    }

    @Test fun `a removed sandbox folder is refused`() {
        val info = TerminalAccess.info(TerminalTarget(sandboxId = "gone"), "Gone", null)
        assertFalse(info.supported)
        assertNotNull(info.refusal)
        assertTrue(info.refusal!!.contains("folder isn't available"))
        assertEquals("—", info.cwd)
    }

    @Test fun `working directory uses the worktree override when it exists`() {
        val sandbox = temp.newFolder("sandbox")
        val worktree = File(sandbox, ".worktrees/chat").apply { mkdirs() }
        assertEquals(sandbox.canonicalFile, TerminalAccess.resolveWorkingDir(sandbox, null))
        assertEquals(worktree.canonicalFile, TerminalAccess.resolveWorkingDir(sandbox, worktree))
        assertNull(
            "a folder outside the sandbox is refused",
            TerminalAccess.resolveWorkingDir(sandbox, temp.newFolder("outside")),
        )
    }

    @Test fun `working directory refuses a missing override, missing sandbox or a file`() {
        val sandbox = temp.newFolder("sandbox")
        assertNull(TerminalAccess.resolveWorkingDir(sandbox, File(temp.root, "missing")))
        assertNull(TerminalAccess.resolveWorkingDir(File(temp.root, "missing"), null))
        val file = temp.newFile("not-a-folder")
        assertNull(TerminalAccess.resolveWorkingDir(sandbox, file))
    }

    @Test fun `permission summary is honest about the owner's shell`() {
        val summary = TerminalPermission.OWNER.summary()
        assertTrue(summary.contains("Your own shell"))
        assertTrue(summary.contains("outside the assistant's approvals"))
        assertTrue(summary.contains("not in the agent's task log"))
        assertTrue(summary.contains("not limited by sandbox settings"))
    }
}
