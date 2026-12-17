package app.stillwater.ui.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.playback.HandleSide
import app.stillwater.playback.PlaybackPrefs
import app.stillwater.playback.PlayerPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolbarOverlayTest {
    private fun active(state: InkToolbarState, needs: Boolean = false, loading: Boolean = false) =
        inkActive(hasInk = true, canDraw = true, state = state, needsDevice = needs, inkLoading = loading)

    @Test fun `the toolbar is hidden by default and opening and closing it switches drawing`() {
        val s = InkToolbarState()
        assertFalse(s.open)
        assertFalse(active(s))
        assertTrue(active(s.opened()))
        assertEquals(s, s.opened().closed())
        assertTrue(s.toggled().open)
        assertFalse(s.toggled().toggled().open)
    }

    @Test fun `opening the toolbar changes nothing but its own open flag`() {
        // The toolbar is an overlay: its state carries nothing about page size, zoom or scroll.
        assertEquals(InkToolbarState(open = true), InkToolbarState().opened())
    }

    @Test fun `an open toolbar on a drawable score makes ink live and shows the handle`() {
        assertTrue(active(InkToolbarState(open = true)))
        assertTrue(handleVisible(hasInk = true, canDraw = true, needsDevice = false))
    }

    @Test fun `ink stays off while a version needs another device or is loading, or when it can't be drawn on`() {
        val open = InkToolbarState(open = true)
        assertFalse(active(open, needs = true))
        assertFalse(active(open, loading = true))
        assertFalse(inkActive(hasInk = true, canDraw = false, state = open, needsDevice = false, inkLoading = false))
        assertFalse(handleVisible(hasInk = false, canDraw = true, needsDevice = false))
        assertFalse(handleVisible(hasInk = true, canDraw = false, needsDevice = false))
    }

    @Test fun `handle sides name the edges that carry a handle`() {
        assertEquals(true to false, HandleSide.LEFT.left to HandleSide.LEFT.right)
        assertEquals(false to true, HandleSide.RIGHT.left to HandleSide.RIGHT.right)
        assertEquals(true to true, HandleSide.BOTH.left to HandleSide.BOTH.right)
    }

    @Test fun `the handle side persists, defaulting to the right`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val first = PlaybackPrefs(ctx)
        assertEquals(PlayerPrefs(), first.value.value)
        assertEquals(HandleSide.RIGHT, first.value.value.toolbarHandle)
        first.update { it.copy(toolbarHandle = HandleSide.BOTH) }
        assertEquals(HandleSide.BOTH, PlaybackPrefs(ctx).value.value.toolbarHandle)
        first.update { it.copy(toolbarHandle = HandleSide.LEFT) }
        assertEquals(HandleSide.LEFT, PlaybackPrefs(ctx).value.value.toolbarHandle)
    }

    @Test fun `skipping rest bars is off by default and remembered`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val first = PlaybackPrefs(ctx)
        assertFalse(first.value.value.skipRestBars)
        first.update { it.copy(skipRestBars = true) }
        assertTrue(PlaybackPrefs(ctx).value.value.skipRestBars)
        first.update { it.copy(skipRestBars = false) }
        assertFalse(PlaybackPrefs(ctx).value.value.skipRestBars)
    }
}
