package app.stillwater.ui.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantStripTest {
    @Test fun `open chat goes to the companion where there is one, else home`() {
        assertEquals(StripTarget.HIDE_BROWSER, stripTarget(onChatHome = true, companionScreen = false, libraryOnNarrow = false))
        assertEquals(StripTarget.COMPANION, stripTarget(onChatHome = false, companionScreen = true, libraryOnNarrow = false))
        assertEquals(StripTarget.HOME, stripTarget(onChatHome = false, companionScreen = true, libraryOnNarrow = true))
        assertEquals(StripTarget.HOME, stripTarget(onChatHome = false, companionScreen = false, libraryOnNarrow = false))
    }
}
