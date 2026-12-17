package app.stillwater.ui.browser

import app.stillwater.ai.browser.BrowserDownloadEvent
import app.stillwater.ai.browser.BrowserSandbox
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserDownloadMessageTest {
    private val box = BrowserSandbox("s1", "Work", "sandbox-s1-1")

    @Test fun `the snackbar says where the download goes and went`() {
        assertEquals("Downloading a.pdf to Work › Downloads…", browserDownloadMessage(BrowserDownloadEvent.Started(box, "a.pdf")))
        assertEquals(
            "Saved a (2).pdf in Work › Downloads. Copy it to your library from there.",
            browserDownloadMessage(BrowserDownloadEvent.Saved(box, "Downloads/a (2).pdf", 4)),
        )
        assertEquals("Network is off", browserDownloadMessage(BrowserDownloadEvent.Failed(box, "Network is off")))
    }
}
