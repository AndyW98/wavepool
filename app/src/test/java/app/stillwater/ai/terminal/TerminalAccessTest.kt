package app.stillwater.ai.terminal

import app.stillwater.ai.harness.HostKind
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

    @Test fun `availability per host kind is honest and a removed host has none`() {
        val phone = TerminalAccess.availability(HostKind.ANDROID, "This phone")
        assertTrue(phone.available)
        assertEquals("Phone shell (sh)", phone.title)
        assertTrue(phone.detail.contains("Not your Termux environment and not Bash"))
        assertFalse(phone.title.contains("Bash"))
        val termux = TerminalAccess.availability(HostKind.TERMUX, "Termux")
        assertTrue(termux.available)
        assertTrue(termux.detail.contains("Termux"))
        val remote = TerminalAccess.availability(HostKind.REMOTE, "Homelab")
        assertTrue(remote.available)
        assertTrue(remote.title.contains("Homelab"))
        val removed = TerminalAccess.availability(null, "")
        assertFalse(removed.available)
        assertEquals(TerminalAccess.REMOVED_HOST, removed.detail)

        val hosts = mapOf("host-t" to (HostKind.TERMUX to "Termux"), "host-r" to (HostKind.REMOTE to "Homelab"))
        assertEquals(phone, TerminalAccess.availability(TerminalAccess.BUILT_IN_HOST_ID, hosts))
        assertEquals(termux, TerminalAccess.availability("host-t", hosts))
        assertEquals(remote, TerminalAccess.availability("host-r", hosts))
        assertFalse(TerminalAccess.availability("host-gone", hosts).available)
        assertTrue(TerminalAccess.supports(TerminalTarget(sandboxId = "s")))
        assertTrue(TerminalAccess.supports(TerminalTarget(hostId = "host-t", sandboxId = "s", hostKind = HostKind.TERMUX)))
        assertFalse(TerminalAccess.supports(TerminalTarget(hostId = "host-gone", sandboxId = "s")))
    }

    @Test fun `info for an OpenCode host starts in the sandbox's folder there`() {
        val target = TerminalTarget(hostId = "host-t", hostName = "Termux", sandboxId = "work", hostKind = HostKind.TERMUX)
        val host = TerminalHost(HostKind.TERMUX, "Termux", "/root/wavepool/work", "OpenCode in Termux at 127.0.0.1:4096")
        val info = TerminalAccess.info(target, "Work", null, host)
        assertTrue(info.supported)
        assertNull(info.refusal)
        assertEquals("/root/wavepool/work", info.cwd)
        assertNull(info.workingDir)
        assertEquals("Termux shell", info.title)
        assertTrue(info.notice.contains("Connection: OpenCode in Termux"))
    }

    @Test fun `the terminal on a host starts in the chat's worktree, and only a plain one`() {
        val target = TerminalTarget(hostId = "h", sandboxId = "s", hostWorktree = ".worktrees/chat")
        assertEquals("/w/s/.worktrees/chat", target.hostFolder("/w/s"))
        assertEquals("/w/s", target.copy(hostWorktree = "../x").hostFolder("/w/s"))
        assertEquals("/w/s", target.copy(hostWorktree = null).hostFolder("/w/s"))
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
        assertTrue(text.contains("no network"))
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

    @Test fun `info for a removed host refuses instead of using this phone`() {
        val folder = temp.newFolder("default")
        val target = TerminalTarget(hostId = "host-123", hostName = "Homelab", sandboxId = "default")
        val info = TerminalAccess.info(target, "Default", folder)
        assertFalse(info.supported)
        assertEquals(TerminalAccess.REMOVED_HOST, info.refusal)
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
