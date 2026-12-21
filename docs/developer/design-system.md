# Design system

Wave Pool's UI uses a small, compact design system: quiet surfaces, 1dp hairline borders, tight
spacing and compact controls (in the spirit of Linear, GitHub Primer and Claude Code), on top of the
existing palettes. **Still Water** is the default colour palette again (owner decision 2026-12-20, tracker #162); Minimal Pro supplies the layout, spacing and interaction patterns, and Minimal Pro (dark and light) stays as a choice. The spec is [iteration-11-design.md](iteration-11-design.md).

## Tokens (`ui/theme`)

| Token | Where | Values |
|---|---|---|
| Colours | `Sw.*` from the current `SwPalette` (`Palettes.kt`) | surfaces `Rail < Sidebar < Content < Card < CardHigh < Elevated`, `Text`, `TextDim`, `TextMuted`, `Accent`, `AccentDeep`, status colours |
| Borders | `Sw.Border` (the palette's hairline, decorative), `Sw.BorderStrong` (outlines that identify a control, and open or focused ones), `SwBorder.width` = 1dp; `approvalBar` 3dp, `approvalCard` 2dp | |
| Spacing | `SwSpace` | `xxs` 2, `xs` 4, `sm` 8, `md` 12, `lg` 16, `xl` 24, `xxl` 32 dp |
| Corners | `SwRadius` | `sm` 6 (segments, menu rows), `md` 8 (controls), `lg` 10 (cards), `xl` 14 (dialogs), `sheet` 16 (sheet and chat-bar top corners), `composer` 18, `tile` 12 dp; shapes `control`, `segment`, `card` |
| Sizes | `SwSize` | `minTouch` 48dp, visible `control` height 36dp, `icon` 18dp inline, `iconBar` 20dp in the header and composer |
| Motion | `SwMotion` | `FEEDBACK_MS` 100, `SMALL_MS` 150, `ENTER_MS` 250 (emphasized decelerate), `EXIT_MS` 200 (emphasized accelerate), `SWAP_MS` 120 (linear crossfade), `settle()` spring with no overshoot. With system animations off (`rememberReducedMotion()`), use `SwMotion.duration(ms, reduced)` or skip the animation |
| Type | `MaterialTheme.typography` (`Theme.kt`) | compact scale: body 14/20sp, body large 15/22sp, captions 12/17sp, semibold titles; sizes in sp so the system font scale applies |

Never hard-code colours: use `Sw.*`. Prefer the tokens to one-off `dp` values in new UI.

### Palettes

`Palettes.all` lists Still Water first, then Minimal Pro, Minimal Pro Light, Midnight Indigo, Royal
Purple, Royal Blue, Plum, Forest, Ember, AMOLED Black and Daylight. Dark or light is a property of the palette
(`isDark`), so there is no separate mode switch. `Palettes.default` is `StillWater`. `ThemeStore` stores the
palette **id**; an install that already chose one keeps it, and an install that never chose gets the default. `ThemeStore` writes nothing until the user picks a palette, so installs that only had Minimal Pro because it was the default now show Still Water.
`SwPalette.borderStrongOverride` sets the control outline explicitly (`Sw.BorderStrong`); when null it is
derived as `lerp(hairline, textMuted, 0.55)`. Every shipped palette sets it explicitly.
The light Minimal Pro accent is `#0A7173`, not the dark theme's `#29B3B5`, which is only 2.4:1 on a light page.
`python3 scripts/palette-contrast.py` prints the Minimal Pro ratios.

### Contrast

Every palette meets WCAG AA for body text (4.5:1): `Text` and `TextDim` on every surface including
menus (`Elevated`); `TextMuted`, `Accent` and the status colours (`Danger`, `Warning`, `Online`) on the
page and card surfaces; `OnAccent` on `Accent`; `Text` on `AccentDeep` (selected segments).
Outlines that identify a control (`BorderStrong`) reach 3:1 on `Content`, `Card`, `CardHigh` and `Elevated`; hairlines are decorative and may stay under 3:1, so a control whose edge is its only cue must use `BorderStrong`. The accent reaches 3:1 as an icon or focus ring on every surface. `PaletteContrastTest` computes the ratios with `Contrast.ratio` and fails with the offending pair, so a
new or changed palette can't regress. If a muted colour fails, move it towards `TextDim`; if an accent
fails on the light theme, darken it.

## Controls (`ui/components/Controls.kt`)

| Control | Use for | Accessibility |
|---|---|---|
| `SwCard` | a group of settings or related rows (`SettingsCard` is a `SwCard`) | plain container |
| `SwSettingRow` | title + supporting text with a control on the right | 48dp minimum height |
| `SwToggleRow` | on/off settings (`ToggleRow` in Settings) | the whole row is the switch (`Role.Switch`), one TalkBack stop |
| `SwSegmented` | a short single choice, 2–5 options | `selectableGroup`, each segment `Role.RadioButton` with selected state, 48dp touch target around a 36dp track, optional group `contentDescription` |
| `SwSelect` / `SwSelectButton` | longer or dynamic choices instead of Material's boxy exposed drop-downs and text buttons | `Role.DropdownList`, "Expanded"/"Collapsed" state, 48dp touch target; the label and value are one text node (`"Voice · Michael"`) |
| `SwMenu` / `SwMenuItem` | drop-down and overflow menus | rows with `selected` set are choices: a check marks the current one and TalkBack reads "selected" |

Rules of thumb:

- A choice with a few fixed options → `SwSegmented`. A choice that may grow, comes from the network, or
  has long labels → `SwSelect`. Many independent options that need to wrap → keep `FilterChip`s.
- Long-running actions still use `ProgressButton`.
- Keep the visible text and semantics when swapping a control: UI tests find controls by text and role.

## Where it's used

The shell's header Tools menu (`ToolsMenuButton`, an `SwMenu`), Settings (cards, toggle rows, the playback, lock, download, approval and connection-type segmented
controls, the quality, speech, voice and model selects) and the assistant chat (connection and sandbox
selects, chat, message and context menus). Other screens still use Material controls directly and can move
over as they are redesigned (#65).

## Checking it

`ControlsTest` (Robolectric) covers roles, selection, states and touch targets. Render screens with
`scripts/render-screens.sh` and check both a dark palette and Daylight. TalkBack reading order, font
scaling at 200% and real touch feel need a device.
