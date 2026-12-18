package app.stillwater

import app.stillwater.backup.ZipBackupTarget
import app.stillwater.peer.protocol.PeerProtocol
import app.stillwater.update.RELEASES_WEB
import org.junit.Assert.assertEquals
import org.junit.Test

/** Wave Pool's own identity on the network and on disk: it never finds or is found by other apps' peers. */
class AppIdentityTest {
    @Test fun `peers are discovered under Wave Pool's own service type`() {
        assertEquals("_wavepool._tcp.", PeerProtocol.SERVICE_TYPE)
    }

    @Test fun `the peer protocol starts again at version 1`() {
        assertEquals(1, PeerProtocol.VERSION)
    }

    @Test fun `backups are saved under Wave Pool's name`() {
        assertEquals("wave-pool-backup-2026-12-17.zip", ZipBackupTarget.backupFileName("2026-12-17"))
    }

    @Test fun `updates come from the renamed wavepool repository`() {
        assertEquals("https://github.com/AndyW98/wavepool/releases", RELEASES_WEB)
    }
}
