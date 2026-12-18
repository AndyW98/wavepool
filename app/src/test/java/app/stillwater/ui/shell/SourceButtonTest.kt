package app.stillwater.ui.shell

import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import org.junit.Assert.assertEquals
import org.junit.Test

/** What TalkBack says about a source avatar besides its name (#94). */
class SourceButtonTest {
    @Test fun `this device says only whether it is showing`() {
        val device = SourceEntry(SourceId.ThisDevice, "Pixel", online = null)
        assertEquals("Showing", sourceStateDescription(device, selected = true))
        assertEquals("", sourceStateDescription(device, selected = false))
    }

    @Test fun `a peer also says whether it can be reached`() {
        val peer = SourceEntry(SourceId.Peer("a"), "Living-room Tablet", online = false)
        assertEquals("Offline", sourceStateDescription(peer, selected = false))
        assertEquals("Showing, Online", sourceStateDescription(peer.copy(online = true), selected = true))
    }
}
