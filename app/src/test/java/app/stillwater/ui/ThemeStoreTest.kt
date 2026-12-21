package app.stillwater.ui

import androidx.test.core.app.ApplicationProvider
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.ThemeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ThemeStoreTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun `defaults to Still Water and persists a selection`() {
        val store = ThemeStore(ctx)
        assertEquals(Palettes.StillWater, store.palette.value)
        store.select("plum")
        assertEquals(Palettes.Plum, store.palette.value)
        assertEquals(Palettes.Plum, ThemeStore(ctx).palette.value) // survives restart
    }

    @Test fun `an owner who chose Minimal Pro keeps it`() {
        ctx.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE).edit().putString("palette", "minimal_pro").commit()
        assertEquals(Palettes.MinimalPro, ThemeStore(ctx).palette.value)
    }

    @Test fun `an owner who chose Still Water keeps it`() {
        ctx.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE).edit().putString("palette", "still_water").commit()
        assertEquals(Palettes.StillWater, ThemeStore(ctx).palette.value)
    }

    @Test fun `unknown ids fall back to the default`() {
        val store = ThemeStore(ctx)
        store.select("no-such-theme")
        assertEquals(Palettes.default, store.palette.value)
    }

    @Test fun `palette ids are unique and only Daylight and Minimal Pro Light are light`() {
        assertEquals(Palettes.all.size, Palettes.all.map { it.id }.toSet().size)
        assertEquals("still_water", Palettes.all.first().id)
        assertEquals(listOf("minimal_pro_light", "daylight"), Palettes.all.filter { !it.isDark }.map { it.id })
        assertTrue(Palettes.default.isDark)
    }
}
