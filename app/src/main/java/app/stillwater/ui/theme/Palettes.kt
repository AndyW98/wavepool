package app.stillwater.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * A complete colour theme. Surfaces step from the app's edge inward:
 * rail < sidebar < content < card < cardHigh < elevated.
 *
 * Text tokens meet WCAG AA for body text (4.5:1): [text] and [textDim] on every surface, [textMuted],
 * [accent] and the status colours on rail/sidebar/content/card/cardHigh. `PaletteContrastTest` checks it.
 */
data class SwPalette(
    val id: String,
    val name: String,
    val isDark: Boolean,
    val rail: Color,
    val sidebar: Color,
    val content: Color,
    val card: Color,
    val cardHigh: Color,
    val elevated: Color,
    val hairline: Color,
    val text: Color,
    val textDim: Color,
    val textMuted: Color,
    val accent: Color,
    val accentDeep: Color,
    val onAccent: Color,
    val online: Color = Color(0xFF43C07A),
    val offline: Color,
    val danger: Color = Color(0xFFF2716F),
    val warning: Color = Color(0xFFF0B85A),
    /**
     * Outline that identifies a control (text fields, unselected segments, the composer): 3:1 against the
     * surfaces controls sit on. Null derives it from [hairline] and [textMuted]; see [borderStrong].
     */
    val borderStrongOverride: Color? = null,
)

object Palettes {
    /** Minimal Pro, dark: deep blue-grey surfaces and a clear teal (#142, `iteration-11-design.md`). Layout patterns come from Minimal Pro; the default colours are Still Water. */
    val MinimalPro = SwPalette(
        id = "minimal_pro", name = "Minimal Pro", isDark = true,
        rail = Color(0xFF0C1318), sidebar = Color(0xFF0F171D), content = Color(0xFF11191F),
        card = Color(0xFF19242C), cardHigh = Color(0xFF1F2B34), elevated = Color(0xFF25333D),
        hairline = Color(0xFF293740),
        text = Color(0xFFDCE4E9), textDim = Color(0xFFA6B4BD), textMuted = Color(0xFF8C9BA5),
        accent = Color(0xFF29B3B5), accentDeep = Color(0xFF0E3B3E), onAccent = Color(0xFF03201F),
        offline = Color(0xFF5B6B75),
        borderStrongOverride = Color(0xFF6E7E88),
    )

    /** Minimal Pro, light. The accent is darker than the dark theme's: #29B3B5 is only 2.4:1 on a light page. */
    val MinimalProLight = SwPalette(
        id = "minimal_pro_light", name = "Minimal Pro Light", isDark = false,
        rail = Color(0xFFE5EAED), sidebar = Color(0xFFEDF1F3), content = Color(0xFFF6F8F9),
        card = Color(0xFFFFFFFF), cardHigh = Color(0xFFF1F4F6), elevated = Color(0xFFE8EDF0),
        hairline = Color(0xFFD3DCE1),
        text = Color(0xFF11191F), textDim = Color(0xFF42515B), textMuted = Color(0xFF53636D),
        accent = Color(0xFF0A7173), accentDeep = Color(0xFFCDEDEE), onAccent = Color(0xFFFFFFFF),
        online = Color(0xFF237A48), offline = Color(0xFF7C8A92), danger = Color(0xFFBE3D3D), warning = Color(0xFF8F5F0C),
        borderStrongOverride = Color(0xFF7A8790),
    )

    /** The default palette (owner decision 2026-12-20, tracker #162). */
    val StillWater = SwPalette(
        id = "still_water", name = "Still Water", isDark = true,
        rail = Color(0xFF0F1115), sidebar = Color(0xFF16191E), content = Color(0xFF1C1F25),
        card = Color(0xFF242830), cardHigh = Color(0xFF2C313A), elevated = Color(0xFF333945),
        hairline = Color(0xFF2A2F37),
        text = Color(0xFFE9EBEF), textDim = Color(0xFFA6ADB9), textMuted = Color(0xFF929AA6),
        accent = Color(0xFF52D6C6), accentDeep = Color(0xFF0C3B37), onAccent = Color(0xFF04211E),
        offline = Color(0xFF5D6472),
        borderStrongOverride = Color(0xFF7C848F), // 3:1 on content, card, cardHigh and elevated
    )

    val MidnightIndigo = SwPalette(
        id = "midnight_indigo", name = "Midnight Indigo", isDark = true,
        rail = Color(0xFF0E1020), sidebar = Color(0xFF151832), content = Color(0xFF1B1F3B),
        card = Color(0xFF232847), cardHigh = Color(0xFF2B3154), elevated = Color(0xFF343B62),
        hairline = Color(0xFF2A2F4F),
        text = Color(0xFFE8EAF6), textDim = Color(0xFFA8AED0), textMuted = Color(0xFF949BBE),
        accent = Color(0xFF8C9BFF), accentDeep = Color(0xFF262E6B), onAccent = Color(0xFF0C1040),
        offline = Color(0xFF5A6188), danger = Color(0xFFF37775),
        borderStrongOverride = Color(0xFF8188AA), // 3:1 on content, card, cardHigh and elevated
    )

    /** Royal purple surfaces with a lifted purple accent. */
    val RoyalPurple = SwPalette(
        id = "royal_purple", name = "Royal Purple", isDark = true,
        rail = Color(0xFF120A1F), sidebar = Color(0xFF1A1030), content = Color(0xFF21153C),
        card = Color(0xFF2A1C4A), cardHigh = Color(0xFF332357), elevated = Color(0xFF3D2A66),
        hairline = Color(0xFF31234F),
        text = Color(0xFFF1EBFA), textDim = Color(0xFFBCAEDB), textMuted = Color(0xFF9D8EBD),
        accent = Color(0xFFB38BFF), accentDeep = Color(0xFF4B2A85), onAccent = Color(0xFF1E0B45),
        offline = Color(0xFF6D5E92),
        borderStrongOverride = Color(0xFF8779A7), // 3:1 on content, card, cardHigh and elevated
    )

    /** Deep royal blue surfaces with a bright royal blue accent. */
    val RoyalBlue = SwPalette(
        id = "royal_blue", name = "Royal Blue", isDark = true,
        rail = Color(0xFF070F24), sidebar = Color(0xFF0C1733), content = Color(0xFF101E40),
        card = Color(0xFF16274F), cardHigh = Color(0xFF1D305D), elevated = Color(0xFF253A6C),
        hairline = Color(0xFF1F3158),
        text = Color(0xFFE9EFFC), textDim = Color(0xFFA9BAE0), textMuted = Color(0xFF899BC3),
        accent = Color(0xFF769AFF), accentDeep = Color(0xFF1F3C9A), onAccent = Color(0xFF061433),
        offline = Color(0xFF56688F),
        borderStrongOverride = Color(0xFF7587AF), // 3:1 on content, card, cardHigh and elevated
    )

    val Plum = SwPalette(
        id = "plum", name = "Plum", isDark = true,
        rail = Color(0xFF140C17), sidebar = Color(0xFF1D1221), content = Color(0xFF241829),
        card = Color(0xFF2D1F33), cardHigh = Color(0xFF36273D), elevated = Color(0xFF412F48),
        hairline = Color(0xFF34253A),
        text = Color(0xFFF3E9F5), textDim = Color(0xFFC4AECB), textMuted = Color(0xFFA48EAB),
        accent = Color(0xFFF28DC0), accentDeep = Color(0xFF5A1D3D), onAccent = Color(0xFF3A0A24),
        offline = Color(0xFF6E5A75),
        borderStrongOverride = Color(0xFF8E7994), // 3:1 on content, card, cardHigh and elevated
    )

    val Forest = SwPalette(
        id = "forest", name = "Forest", isDark = true,
        rail = Color(0xFF0C120E), sidebar = Color(0xFF121A15), content = Color(0xFF17211B),
        card = Color(0xFF1F2A23), cardHigh = Color(0xFF26332B), elevated = Color(0xFF2E3D33),
        hairline = Color(0xFF253029),
        text = Color(0xFFE6F0E9), textDim = Color(0xFFA5B8AB), textMuted = Color(0xFF8A9E90),
        accent = Color(0xFF7FD98B), accentDeep = Color(0xFF1C4524), onAccent = Color(0xFF07260D),
        offline = Color(0xFF56695B),
        borderStrongOverride = Color(0xFF77897C), // 3:1 on content, card, cardHigh and elevated
    )

    val Ember = SwPalette(
        id = "ember", name = "Ember", isDark = true,
        rail = Color(0xFF130F0D), sidebar = Color(0xFF1B1613), content = Color(0xFF221C18),
        card = Color(0xFF2B231E), cardHigh = Color(0xFF342A24), elevated = Color(0xFF3E322B),
        hairline = Color(0xFF322823),
        text = Color(0xFFF5ECE6), textDim = Color(0xFFC6B3A7), textMuted = Color(0xFFA49185),
        accent = Color(0xFFFF9A62), accentDeep = Color(0xFF5C2A12), onAccent = Color(0xFF3A1505),
        offline = Color(0xFF6E625A),
        borderStrongOverride = Color(0xFF8C7B70), // 3:1 on content, card, cardHigh and elevated
    )

    val Amoled = SwPalette(
        id = "amoled", name = "AMOLED Black", isDark = true,
        rail = Color(0xFF000000), sidebar = Color(0xFF000000), content = Color(0xFF000000),
        card = Color(0xFF111214), cardHigh = Color(0xFF18191C), elevated = Color(0xFF202226),
        hairline = Color(0xFF1C1D20),
        text = Color(0xFFEDEEF0), textDim = Color(0xFFA9ADB4), textMuted = Color(0xFF7E838B),
        accent = Color(0xFF8AB4F8), accentDeep = Color(0xFF1A2F52), onAccent = Color(0xFF071A38),
        offline = Color(0xFF555A62),
        borderStrongOverride = Color(0xFF696E75), // 3:1 on content, card, cardHigh and elevated
    )

    val Daylight = SwPalette(
        id = "daylight", name = "Daylight", isDark = false,
        rail = Color(0xFFE3E6EA), sidebar = Color(0xFFEEF0F3), content = Color(0xFFF8F9FA),
        card = Color(0xFFFFFFFF), cardHigh = Color(0xFFF1F3F5), elevated = Color(0xFFE6E9ED),
        hairline = Color(0xFFDCE0E5),
        text = Color(0xFF1A1D22), textDim = Color(0xFF4D5562), textMuted = Color(0xFF5E6673),
        accent = Color(0xFF0C786C), accentDeep = Color(0xFFCDEFEA), onAccent = Color(0xFFFFFFFF),
        online = Color(0xFF237A48), offline = Color(0xFFA3AAB5), danger = Color(0xFFBE3D3D), warning = Color(0xFF93620D),
        borderStrongOverride = Color(0xFF7E8490), // 3:1 on content, card, cardHigh and elevated
    )

    val all = listOf(StillWater, MinimalPro, MinimalProLight, MidnightIndigo, RoyalPurple, RoyalBlue, Plum, Forest, Ember, Amoled, Daylight)
    /**
     * Still Water is the default for installs that never picked a palette; stored choices still win.
     * [ThemeStore] writes nothing until the user selects one, so installs that only had Minimal Pro by default move back.
     */
    val default = StillWater

    fun byId(id: String?): SwPalette = all.firstOrNull { it.id == id } ?: default
}
