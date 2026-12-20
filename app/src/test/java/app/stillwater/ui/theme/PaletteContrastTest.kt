package app.stillwater.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** WCAG AA contrast for every palette's text tokens, dark and light (#92). */
class PaletteContrastTest {
    private fun SwPalette.surfaces() = mapOf(
        "rail" to rail, "sidebar" to sidebar, "content" to content, "card" to card, "cardHigh" to cardHigh,
    )

    private fun failures(min: Double, tokens: (SwPalette) -> Map<String, Color>, surfaces: (SwPalette) -> Map<String, Color>) =
        Palettes.all.flatMap { p ->
            tokens(p).flatMap { (fg, fgColor) ->
                surfaces(p).mapNotNull { (bg, bgColor) ->
                    val ratio = Contrast.ratio(fgColor, bgColor)
                    if (ratio < min) "${p.name}: $fg on $bg = ${"%.2f".format(ratio)}" else null
                }
            }
        }

    @Test fun `the maths matches WCAG reference values`() {
        assertEquals(21.0, Contrast.ratio(Color.Black, Color.White), 0.01)
        assertEquals(1.0, Contrast.ratio(Color(0xFF777777), Color(0xFF777777)), 0.001)
        // #767676 on white is the classic "just passes AA" grey.
        assertEquals(4.54, Contrast.ratio(Color(0xFF767676), Color.White), 0.01)
        assertEquals(Contrast.ratio(Color.Red, Color.White), Contrast.ratio(Color.White, Color.Red), 1e-9)
    }

    @Test fun `primary and secondary text pass AA on every surface, menus included`() {
        val bad = failures(Contrast.AA_BODY, { mapOf("text" to it.text, "textDim" to it.textDim) }) {
            it.surfaces() + ("elevated" to it.elevated)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `muted text passes AA on the page and card surfaces`() {
        val bad = failures(Contrast.AA_BODY, { mapOf("textMuted" to it.textMuted) }) { it.surfaces() }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `muted text stays readable as large text on menus`() {
        val bad = failures(Contrast.AA_LARGE, { mapOf("textMuted" to it.textMuted) }) { mapOf("elevated" to it.elevated) }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `accent and status colours pass AA where they are used as text`() {
        val bad = failures(
            Contrast.AA_BODY,
            { mapOf("accent" to it.accent, "danger" to it.danger, "warning" to it.warning, "online" to it.online) },
        ) { it.surfaces() - "rail" }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `text on the accent passes AA`() {
        val bad = Palettes.all.filter { Contrast.ratio(it.onAccent, it.accent) < Contrast.AA_BODY }.map { it.name }
        assertTrue(bad.joinToString(), bad.isEmpty())
    }

    @Test fun `selected segments keep text readable on the deep accent`() {
        val bad = Palettes.all.filter { Contrast.ratio(it.text, it.accentDeep) < Contrast.AA_BODY }.map { it.name }
        assertTrue(bad.joinToString(), bad.isEmpty())
    }

    @Test fun `the strong border is visible against cards`() {
        // A UI boundary only needs 3:1 against what is next to it; the open-control outline must at least
        // stand out from the resting hairline and the card.
        Palettes.all.forEach { p ->
            assertTrue(p.name, Contrast.ratio(p.borderStrong, p.card) > Contrast.ratio(p.hairline, p.card))
        }
    }

    @Test fun `the strong border reaches 3 to 1 on every surface a control sits on`() {
        val bad = failures(
            Contrast.AA_LARGE,
            { mapOf("borderStrong" to it.borderStrong) },
        ) { mapOf("content" to it.content, "card" to it.card, "cardHigh" to it.cardHigh, "elevated" to it.elevated) }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `the accent is usable as an icon or focus ring on every surface`() {
        val bad = failures(Contrast.AA_LARGE, { mapOf("accent" to it.accent) }) { it.surfaces() + ("elevated" to it.elevated) }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test fun `a palette without an explicit strong border derives it from hairline and muted text`() {
        val p = Palettes.StillWater.copy(borderStrongOverride = null)
        assertTrue(Contrast.ratio(p.borderStrong, p.card) > Contrast.ratio(p.hairline, p.card))
        assertEquals(Color(0xFF6E7E88), Palettes.MinimalPro.borderStrong)
        assertEquals(Color(0xFF7A8790), Palettes.MinimalProLight.borderStrong)
    }

    @Test fun `Still Water is the default and Minimal Pro keeps the spec's teal`() {
        assertEquals(Palettes.StillWater, Palettes.default)
        assertEquals(Color(0xFF52D6C6), Palettes.default.accent)
        assertEquals(Color(0xFF29B3B5), Palettes.MinimalPro.accent)
        assertEquals(Color(0xFF0A7173), Palettes.MinimalProLight.accent)
    }
}
