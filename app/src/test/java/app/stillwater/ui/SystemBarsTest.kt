package app.stillwater.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the screens ask of the system bars, through a fake controller. The real bars need a device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SystemBarsTest {
    @get:Rule val compose = createComposeRule()

    private class FakeBars : SystemBarsController {
        var visible = true
        override fun hide() { visible = false }
        override fun show() { visible = true }
    }

    private enum class Where { PLAYER_FULLSCREEN, SCORE }

    private fun host(bars: FakeBars, where: () -> Where) {
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarsController provides { bars }) {
                when (where()) {
                    Where.PLAYER_FULLSCREEN -> SystemBars(hidden = true)
                    Where.SCORE -> SystemBars(hidden = false)
                }
            }
        }
    }

    @Test fun `bars hide while fullscreen is on`() {
        val bars = FakeBars()
        host(bars) { Where.PLAYER_FULLSCREEN }
        compose.waitForIdle()
        assertEquals(false, bars.visible)
    }

    @Test fun `going from video fullscreen straight to the score shows the bars again`() {
        val bars = FakeBars()
        var where by mutableStateOf(Where.PLAYER_FULLSCREEN)
        host(bars) { where }
        compose.waitForIdle()
        assertEquals(false, bars.visible)
        where = Where.SCORE
        compose.waitForIdle()
        assertEquals(true, bars.visible)
    }

    @Test fun `the score shows the bars even when something else left them hidden`() {
        val bars = FakeBars().apply { hide() } // e.g. a hidden state that outlived its screen
        host(bars) { Where.SCORE }
        compose.waitForIdle()
        assertEquals(true, bars.visible)
    }

    @Test fun `turning fullscreen off or leaving the screen restores the bars`() {
        val bars = FakeBars()
        var on by mutableStateOf(true)
        var present by mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarsController provides { bars }) { if (present) SystemBars(hidden = on) }
        }
        compose.waitForIdle()
        assertEquals(false, bars.visible)
        on = false
        compose.waitForIdle()
        assertEquals(true, bars.visible)
        on = true
        compose.waitForIdle()
        assertEquals(false, bars.visible)
        present = false // any route that removes the screen
        compose.waitForIdle()
        assertEquals(true, bars.visible)
    }
}
